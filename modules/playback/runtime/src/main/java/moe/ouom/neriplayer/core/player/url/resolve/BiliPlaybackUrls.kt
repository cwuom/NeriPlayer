@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.url.resolve

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.logging.logFailure
import moe.ouom.neriplayer.common.logging.playbackLogReference
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerRuntimeSession
import moe.ouom.neriplayer.core.player.ltw.ListenTogetherPlaybackGate
import moe.ouom.neriplayer.core.player.media.PlaybackMediaItemFactory
import moe.ouom.neriplayer.core.player.network.isPlaybackNetworkUsable
import moe.ouom.neriplayer.core.player.playback.BiliSponsorBlockPlaybackController
import moe.ouom.neriplayer.core.player.playback.BiliVideoSkipPlaybackController
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackAttemptOwner
import moe.ouom.neriplayer.core.player.quality.TrafficAwarePlaybackQuality
import moe.ouom.neriplayer.core.player.runtime.refresh.RefreshResolverSideEffects
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner
import moe.ouom.neriplayer.data.identity.sameIdentityAs
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.bilibili.playback.BiliAudioStreamInfo
import moe.ouom.neriplayer.data.model.bilibili.playback.ResolvedBiliSong
import moe.ouom.neriplayer.data.model.bilibili.skip.BiliSponsorBlockTarget
import moe.ouom.neriplayer.data.model.bilibili.skip.BiliVideoSkipTarget
import moe.ouom.neriplayer.data.model.extension.SongLabels
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource
import moe.ouom.neriplayer.data.model.playback.PlayerEvent
import moe.ouom.neriplayer.data.model.playback.SongUrlResult
import moe.ouom.neriplayer.platform.bilibili.api.client.BiliClient
import moe.ouom.neriplayer.platform.bilibili.playback.BiliPlaybackRepository
import moe.ouom.neriplayer.platform.bilibili.playback.resolver.BiliStoredPlaybackIds
import moe.ouom.neriplayer.platform.bilibili.playback.resolver.biliStoredPlaybackIdsOrNull
import moe.ouom.neriplayer.platform.bilibili.playback.resolver.resolveBiliSong
import moe.ouom.neriplayer.core.player.url.MAX_LISTEN_TOGETHER_BILI_STREAM_URL_CANDIDATES
import moe.ouom.neriplayer.core.player.url.PlaybackUrlEventsPort
import moe.ouom.neriplayer.core.player.url.buildBiliPlaybackAudioInfo
import moe.ouom.neriplayer.core.player.url.buildBiliRepresentationIdentity
import moe.ouom.neriplayer.core.player.url.buildListenTogetherBiliQualityOrder
import moe.ouom.neriplayer.core.player.url.decorateListenTogetherStreamUrl
import moe.ouom.neriplayer.core.player.url.inferBiliQualityKey

internal class BiliPlaybackUrls(
    private val engine: PlayerEngineHandles,
    private val runtimeSession: PlayerRuntimeSession,
    private val biliClient: () -> BiliClient,
    private val biliRepo: () -> BiliPlaybackRepository,
    private val trafficAwarePlaybackQuality: TrafficAwarePlaybackQuality,
    private val nowPlaying: NowPlayingStateOwner,
    private val playbackAttempt: PlaybackAttemptOwner,
    private val listenTogetherGate: ListenTogetherPlaybackGate,
    private val events: PlaybackUrlEventsPort
) {
    internal suspend fun getBiliAudioUrl(
        song: SongItem,
        suppressError: Boolean = false,
        sideEffects: RefreshResolverSideEffects = RefreshResolverSideEffects(),
        playbackRequestTokenOverride: Long? = null
    ): SongUrlResult = withContext(Dispatchers.IO) {
        try {
            val streams = resolveBiliStreamsWithSpeculativePlayUrl(
                storedIds = song.biliStoredPlaybackIdsOrNull(),
                speculationScope = runtimeSession.ioScope,
                resolveSong = { resolvePart(song) },
                onResolved = { resolved -> publishResolvedBiliSkipTargets(song, resolved, playbackRequestTokenOverride) },
                fetchStreams = { bvid, cid ->
                    biliRepo().getAudioWithDecision(
                        bvid,
                        cid,
                        preferredKeyOverride = trafficAwarePlaybackQuality.effectiveBiliQuality()
                    )
                }
            )
            if (streams == null) {
                NPLogger.w("NERI-PlayerManager", "Bili video info unavailable: id=${song.id}, song=${song.name}, suppressError=$suppressError")
                if (!suppressError) {
                    sideEffects.emitError {
                        events.postPlayerEvent(
                            PlayerEvent.ShowError(
                                events.getLocalizedString(CoreCommonR.string.player_playback_video_info_unavailable)
                            )
                        )
                    }
                }
                return@withContext SongUrlResult.Failure
            }
            val (availableStreams, audioStream) = streams

            if (audioStream?.url != null) {
                NPLogger.d(
                    "NERI-PlayerManager-BiliAudioUrl",
                    "id=${song.id}, streams=${availableStreams.size}, selected=${audioStream.id}/${audioStream.qualityTag}/" +
                        "${audioStream.bitrateKbps}kbps, url=${playbackLogReference(audioStream.url)}"
                )
                SongUrlResult.Success(
                    url = audioStream.url,
                    candidateUrls = audioStream.candidateUrls,
                    mimeType = audioStream.mimeType,
                    expectedContentLength = null,
                    audioInfo = buildBiliPlaybackAudioInfo(audioStream, availableStreams) {
                        events.getLocalizedString(it)
                    },
                    representationIdentity = buildBiliRepresentationIdentity(audioStream)
                )
            } else {
                NPLogger.w("NERI-PlayerManager", "Bili returned no playable audio: id=${song.id}, song=${song.name}, streams=${availableStreams.size}")
                if (!suppressError) {
                    sideEffects.emitError {
                        events.postPlayerEvent(PlayerEvent.ShowError(events.getLocalizedString(CoreCommonR.string.error_no_play_url)))
                    }
                }
                SongUrlResult.Failure
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            NPLogger.e("NERI-PlayerManager", "Failed to get Bili play url: id=${song.id}, song=${song.name}", e)
            if (!suppressError && isPlaybackNetworkUsable(engine.application)) {
                sideEffects.emitError {
                    events.postPlayerEvent(
                        PlayerEvent.ShowError(
                            events.getLocalizedString(
                                CoreCommonR.string.player_playback_url_error_detail,
                                e.message.orEmpty()
                            )
                        )
                    )
                }
            }
            SongUrlResult.Failure
        }
    }

    /** 模组改了显示的歌名也按原来的找，否则刷新地址会换成另一个分 P，接在同一份缓存后面。播放历史和跳过片段也要这样找 */
    private suspend fun resolvePart(song: SongItem): ResolvedBiliSong? = resolveBiliSong(SongLabels.original(song), biliClient())

    /** 最低音质的地址，取不到时为空 */
    internal suspend fun lowestQualityUrls(song: SongItem): List<String> = withContext(Dispatchers.IO) {
        val resolved = resolvePart(song)?.takeIf { it.cid != 0L }
        if (resolved == null) emptyList() else lowestQualityUrls(BiliStoredPlaybackIds(resolved.videoInfo.bvid, resolved.cid))
    }

    internal suspend fun lowestQualityUrls(ids: BiliStoredPlaybackIds): List<String> = withContext(Dispatchers.IO) {
        val (streams, _) = biliRepo().getAudioWithDecision(ids.bvid, ids.cid, preferredKeyOverride = "low")
        lowestBitrateStream(streams)?.let { stream -> (listOf(stream.url) + stream.candidateUrls).distinct() }.orEmpty()
    }

    /** 平台现在按用户选的音质能给到哪一档；认不出视频时为空 */
    internal suspend fun availableQuality(song: SongItem): String? = withContext(Dispatchers.IO) {
        val ids = song.biliStoredPlaybackIdsOrNull() ?: resolvePart(song)
            ?.takeIf { it.cid != 0L }
            ?.let { BiliStoredPlaybackIds(it.videoInfo.bvid, it.cid) }
            ?: return@withContext null
        val (_, stream) = biliRepo().getAudioWithDecision(
            ids.bvid,
            ids.cid,
            preferredKeyOverride = trafficAwarePlaybackQuality.effectiveBiliQuality()
        )
        stream?.let(::inferBiliQualityKey)
    }

    /** 跳过片段只认 view 的解析结果，不认歌曲里保存的可能已失效的 id */
    private fun publishResolvedBiliSkipTargets(
        song: SongItem,
        resolved: ResolvedBiliSong,
        playbackRequestTokenOverride: Long?
    ) {
        val current = nowPlaying.currentSong.value
        if (listenTogetherGate.isActive() || current?.sameIdentityAs(song) != true) return
        // 预取下一首时也会来到这里，同一视频的另一个分 P 不能换掉正在放的
        if (PlaybackMediaItemFactory.biliPartTag(current) != PlaybackMediaItemFactory.biliPartTag(song)) return
        val requestToken = playbackRequestTokenOverride ?: playbackAttempt.requestToken
        BiliSponsorBlockPlaybackController.onBiliTrackResolved(
            song = song,
            target = BiliSponsorBlockTarget(
                bvid = resolved.videoInfo.bvid,
                cid = resolved.cid,
                durationMs = resolved.pageInfo
                    ?.durationSec
                    ?.toLong()
                    ?.times(1_000L)
                    ?.takeIf { it > 0L }
                    ?: song.durationMs
            ),
            requestToken = requestToken,
            scope = runtimeSession.ioScope
        )
        BiliVideoSkipPlaybackController.onBiliTrackResolved(
            song = song,
            target = BiliVideoSkipTarget(
                bvid = resolved.videoInfo.bvid,
                cid = resolved.cid
            ),
            requestToken = requestToken
        )
    }

    internal fun prepareBiliPlaybackSkipsForResolvedPlayback(
        song: SongItem,
        playbackRequestTokenOverride: Long? = null
    ) {
        if (
            !PlaybackMediaItemFactory.isBiliSource(song) ||
            listenTogetherGate.isActive() ||
            nowPlaying.currentSong.value?.sameIdentityAs(song) != true
        ) {
            return
        }
        val requestToken = playbackRequestTokenOverride ?: playbackAttempt.requestToken
        BiliSponsorBlockPlaybackController.prepareActiveBiliTrackTarget(
            song = song,
            requestToken = requestToken,
            scope = runtimeSession.ioScope
        )
        BiliVideoSkipPlaybackController.prepareActiveBiliTrackTarget(
            song = song,
            requestToken = requestToken,
            scope = runtimeSession.ioScope
        )
    }

    internal suspend fun resolveBiliListenTogetherShareableStreams(
        song: SongItem
    ): ShareableListenTogetherStreamResolution = withContext(Dispatchers.IO) {
        val resolvedSong = resolvePart(song)
            ?: return@withContext ShareableListenTogetherStreamResolution(emptyList(), false)
        if (resolvedSong.cid == 0L) {
            return@withContext ShareableListenTogetherStreamResolution(emptyList(), false)
        }
        val availableStreams = runCatching {
            biliRepo().getAudioWithDecision(
                bvid = resolvedSong.videoInfo.bvid,
                cid = resolvedSong.cid,
                preferredKeyOverride = trafficAwarePlaybackQuality.effectiveBiliQuality()
            ).first
        }.logFailure("NERI-PlayerManager") { "resolve shareable Bili streams failed: id=${song.id}, cid=${resolvedSong.cid}" }
            .getOrElse { emptyList() }
        val streamUrls = buildBiliListenTogetherStreamUrls(
            selectedStreams = selectBiliListenTogetherShareableStreams(
                availableStreams = availableStreams,
                preferredQualityKey = trafficAwarePlaybackQuality.effectiveBiliQuality()
            )
        )
        ShareableListenTogetherStreamResolution(
            streamUrls = streamUrls,
            isPreviewOnly = false
        )
    }
}

/** 杜比和无损不能当最低音质用；码率读不出来的排在最后 */
internal fun lowestBitrateStream(streams: List<BiliAudioStreamInfo>): BiliAudioStreamInfo? = streams
    .filter { it.url.isNotBlank() && it.qualityTag.isNullOrBlank() }
    .minByOrNull { stream -> stream.bitrateKbps.takeIf { it > 0 } ?: Int.MAX_VALUE }

internal fun selectBiliListenTogetherShareableStreams(
    availableStreams: List<BiliAudioStreamInfo>,
    preferredQualityKey: String = "high"
): List<BiliAudioStreamInfo> {
    val streamsByQuality = availableStreams
        .filter { it.url.isNotBlank() }
        .groupBy(::inferBiliQualityKey)
        .mapValues { (_, streams) -> streams.sortedByDescending { it.bitrateKbps } }
    val selected = buildListenTogetherBiliQualityOrder(
        preferredQualityKey = preferredQualityKey,
        availableQualityKeys = streamsByQuality.keys
    ).mapNotNull { quality -> streamsByQuality[quality]?.firstOrNull() }
    return selected
        .distinctBy { it.url }
        .take(MAX_LISTEN_TOGETHER_BILI_STREAM_URL_CANDIDATES)
}

internal fun buildBiliListenTogetherStreamUrls(
    selectedStreams: List<BiliAudioStreamInfo>,
    maxCount: Int = MAX_LISTEN_TOGETHER_BILI_STREAM_URL_CANDIDATES
): List<String> {
    if (maxCount <= 0) return emptyList()
    return buildList {
        selectedStreams.forEach { stream ->
            val qualityKey = inferBiliQualityKey(stream)
            val streamUrl = stream.url.trim()
            if (
                streamUrl.startsWith("https://", ignoreCase = true) ||
                streamUrl.startsWith("http://", ignoreCase = true)
            ) {
                add(
                    decorateListenTogetherStreamUrl(
                        streamUrl = streamUrl,
                        source = PlaybackAudioSource.BILIBILI,
                        qualityKey = qualityKey
                    )
                )
            }
        }
    }.distinct().take(maxCount)
}
