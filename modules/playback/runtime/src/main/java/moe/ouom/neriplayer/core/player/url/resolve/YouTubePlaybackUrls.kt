@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.url.resolve

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.logging.playbackLogReference
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.media.PlaybackMediaItemFactory
import moe.ouom.neriplayer.core.player.network.isPlaybackNetworkUsable
import moe.ouom.neriplayer.core.player.quality.TrafficAwarePlaybackQuality
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackProgressOwner
import moe.ouom.neriplayer.core.player.runtime.refresh.RefreshResolverSideEffects
import moe.ouom.neriplayer.core.player.runtime.refresh.RefreshSideEffectGate
import moe.ouom.neriplayer.core.player.runtime.refresh.YouTubePlaybackRecoveryStrategy
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource
import moe.ouom.neriplayer.data.model.playback.PlayerEvent
import moe.ouom.neriplayer.data.model.playback.SongUrlResult
import moe.ouom.neriplayer.platform.youtube.api.transport.extractYouTubeMusicVideoId
import moe.ouom.neriplayer.platform.youtube.repository.YouTubeMusicPlaybackRepository
import moe.ouom.neriplayer.core.player.url.MAX_LISTEN_TOGETHER_YOUTUBE_STREAM_URL_CANDIDATES
import moe.ouom.neriplayer.core.player.url.PlaybackUrlEventsPort
import moe.ouom.neriplayer.core.player.url.buildListenTogetherYouTubeQualityOrder
import moe.ouom.neriplayer.core.player.url.buildYouTubePlaybackAudioInfo
import moe.ouom.neriplayer.core.player.url.buildYouTubeRepresentationIdentity
import moe.ouom.neriplayer.core.player.url.decorateListenTogetherStreamUrl
import moe.ouom.neriplayer.core.player.url.listenTogetherYouTubeRecoveryStrategy
import moe.ouom.neriplayer.core.player.url.youTubeResolveFailureMessage

internal class YouTubePlaybackUrls(
    private val engine: PlayerEngineHandles,
    private val youtubeMusicPlaybackRepository: () -> YouTubeMusicPlaybackRepository,
    private val trafficAwarePlaybackQuality: TrafficAwarePlaybackQuality,
    private val playbackProgressOwner: PlaybackProgressOwner,
    private val events: PlaybackUrlEventsPort
) {
    internal suspend fun getYouTubeMusicAudioUrl(
        song: SongItem,
        suppressError: Boolean = false,
        forceRefresh: Boolean = false,
        youtubeRecoveryStrategy: YouTubePlaybackRecoveryStrategy? = null,
        sideEffects: RefreshResolverSideEffects = RefreshResolverSideEffects(),
        preferM4aOverride: Boolean = false,
        // DLNA 只能把单个文件交给渲染器，HLS 播放列表里的分片地址无法被渲染器解析
        requireDirectOverride: Boolean = false
    ): SongUrlResult = withContext(Dispatchers.IO) {
        val videoId = extractYouTubeMusicVideoId(song.mediaUri)
        if (videoId.isNullOrBlank()) {
            NPLogger.w("NERI-PlayerManager", "YouTube Music video id missing: id=${song.id}, song=${song.name}, mediaUri=${playbackLogReference(song.mediaUri)}")
            if (!suppressError) {
                sideEffects.emitError {
                    events.postPlayerEvent(PlayerEvent.ShowError(events.getLocalizedString(CoreCommonR.string.error_no_play_url)))
                }
            }
            return@withContext SongUrlResult.Failure
        }

        val resolveStartedAtMs = System.currentTimeMillis()
        try {
            val preferredQuality = youtubeRecoveryStrategy?.preferredQualityOverride
                ?: trafficAwarePlaybackQuality.effectiveYouTubeQuality()
            val requireDirect = resolveYouTubeRequireDirect(youtubeRecoveryStrategy, requireDirectOverride)
            // 首播保留用户选择; 出错恢复或 DLNA 投送时切到兼容性更高的 m4a 直链
            val preferM4a = youtubeRecoveryStrategy?.preferM4a ?: preferM4aOverride
            youtubeRecoveryStrategy?.rejectedStreamUrl?.let { rejectedUrl ->
                youtubeMusicPlaybackRepository().reportRejectedStream(videoId, rejectedUrl)
            }
            val resolvedPlayableAudio = youtubeMusicPlaybackRepository().getBestPlayableAudio(
                videoId = videoId,
                preferredQualityOverride = preferredQuality,
                forceRefresh = forceRefresh,
                requireDirect = requireDirect,
                preferM4a = preferM4a,
                shareInFlight = youtubeRecoveryStrategy == null,
                allowUnverifiedDirectFallback =
                    youtubeRecoveryStrategy?.allowUnverifiedDirectFallback ?: true
            )?.takeIf { it.url.isNotBlank() }
            if (resolvedPlayableAudio != null) {
                sideEffects.updateDuration {
                    playbackProgressOwner.maybeUpdateSongDuration(song, resolvedPlayableAudio.durationMs)
                }
                NPLogger.d(
                    "NERI-PlayerManager",
                    "Resolved YouTube Music stream: videoId=$videoId, quality=$preferredQuality, recovery=${youtubeRecoveryStrategy != null}, preferM4a=$preferM4a, type=${resolvedPlayableAudio.streamType}, mime=${resolvedPlayableAudio.mimeType}, contentLength=${resolvedPlayableAudio.contentLength}, elapsedMs=${System.currentTimeMillis() - resolveStartedAtMs}"
                )
                // DLNA 由渲染器自己拉流，恢复和一起听分享也不会马上在本机打开这条直链
                if (!requireDirectOverride && youtubeRecoveryStrategy == null) {
                    youtubeMusicPlaybackRepository().warmStreamConnection(resolvedPlayableAudio)
                }
                SongUrlResult.Success(
                    url = resolvedPlayableAudio.url,
                    durationMs = resolvedPlayableAudio.durationMs.takeIf { it > 0L },
                    mimeType = resolvedPlayableAudio.mimeType,
                    expectedContentLength = resolvedPlayableAudio.contentLength,
                    audioInfo = buildYouTubePlaybackAudioInfo(resolvedPlayableAudio) {
                        events.getLocalizedString(it)
                    },
                    representationIdentity = buildYouTubeRepresentationIdentity(resolvedPlayableAudio),
                    cacheKeyOverride = youtubeRecoveryStrategy?.let { strategy ->
                        PlaybackMediaItemFactory.youtubeCacheKey(
                            videoId = videoId,
                            preferredQuality = strategy.preferredQualityOverride,
                            preferM4a = strategy.preferM4a
                        )
                    }
                )
            } else {
                NPLogger.w(
                    "NERI-PlayerManager",
                    "Resolve YouTube Music stream returned empty: videoId=$videoId, elapsedMs=${System.currentTimeMillis() - resolveStartedAtMs}"
                )
                if (!suppressError) {
                    sideEffects.emitError {
                        events.postPlayerEvent(PlayerEvent.ShowError(events.getLocalizedString(CoreCommonR.string.error_no_play_url)))
                    }
                }
                SongUrlResult.Failure
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            NPLogger.e(
                "NERI-PlayerManager",
                "Failed to get YouTube Music play url: videoId=$videoId, elapsedMs=${System.currentTimeMillis() - resolveStartedAtMs}",
                e
            )
            if (!suppressError && isPlaybackNetworkUsable(engine.application)) {
                sideEffects.emitError {
                    events.postPlayerEvent(
                        PlayerEvent.ShowError(
                            youTubeResolveFailureMessage(e) { resId, arg ->
                                events.getLocalizedString(resId, arg)
                            }
                        )
                    )
                }
            }
            SongUrlResult.Failure
        }
    }

    /** 最低音质的直链，取不到时为空；单独解析，不认领也不影响正在播放的那次 */
    internal suspend fun lowestQualityUrls(song: SongItem): List<String> {
        val result = getYouTubeMusicAudioUrl(
            song = song,
            suppressError = true,
            youtubeRecoveryStrategy = YouTubePlaybackRecoveryStrategy(
                preferredQualityOverride = "low", requireDirect = true, preferM4a = false
            ),
            sideEffects = RefreshResolverSideEffects(RefreshSideEffectGate { false })
        )
        return (result as? SongUrlResult.Success)?.playbackUrls().orEmpty()
    }

    internal suspend fun resolveYouTubeListenTogetherShareableStreams(
        song: SongItem, progressiveRelay: Boolean, firstQualityOnly: Boolean, forceRefresh: Boolean,
        recovery: YouTubePlaybackRecoveryStrategy?
    ): ShareableListenTogetherStreamResolution {
        val streamUrls = linkedSetOf<String>()
        val resolvedQualityKeys = linkedSetOf<String>()
        val preferredQualityKey = recovery?.preferredQualityOverride ?: trafficAwarePlaybackQuality.effectiveYouTubeQuality()
        for (requestedQuality in buildListenTogetherYouTubeQualityOrder(preferredQualityKey)) {
            if (streamUrls.size >= MAX_LISTEN_TOGETHER_YOUTUBE_STREAM_URL_CANDIDATES || (firstQualityOnly && streamUrls.isNotEmpty())) break
            val result = getYouTubeMusicAudioUrl(
                song = song,
                suppressError = true,
                forceRefresh = forceRefresh,
                youtubeRecoveryStrategy = listenTogetherYouTubeRecoveryStrategy(requestedQuality, progressiveRelay, recovery),
                sideEffects = RefreshResolverSideEffects(RefreshSideEffectGate { false })
            ) as? SongUrlResult.Success ?: continue
            val streamUrl = result.url.takeIf(::isDirectStreamUrl) ?: continue
            val actualQualityKey = result.audioInfo?.qualityKey
                ?.trim()
                ?.lowercase()
                ?.ifBlank { requestedQuality }
                ?: requestedQuality
            if (!resolvedQualityKeys.add(actualQualityKey)) continue
            streamUrls += decorateListenTogetherStreamUrl(
                streamUrl = streamUrl,
                source = PlaybackAudioSource.YOUTUBE_MUSIC,
                qualityKey = actualQualityKey
            )
        }
        if (streamUrls.isEmpty()) {
            return ShareableListenTogetherStreamResolution(emptyList(), false)
        }
        return ShareableListenTogetherStreamResolution(
            streamUrls = streamUrls.toList(),
            isPreviewOnly = false
        )
    }
}

internal fun resolveYouTubeRequireDirect(
    strategy: YouTubePlaybackRecoveryStrategy?,
    requireDirectOverride: Boolean
): Boolean = (strategy?.requireDirect ?: false) || requireDirectOverride
