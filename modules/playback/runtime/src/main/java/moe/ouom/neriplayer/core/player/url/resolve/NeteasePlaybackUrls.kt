@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.url.resolve

import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.media.PlaybackMediaItemFactory
import moe.ouom.neriplayer.core.player.network.isPlaybackNetworkUsable
import moe.ouom.neriplayer.core.player.quality.TrafficAwarePlaybackQuality
import moe.ouom.neriplayer.core.player.resolver.netease.NeteaseFallbackResolver
import moe.ouom.neriplayer.core.player.runtime.refresh.RefreshResolverSideEffects
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.ltw.mapping.MAX_LISTEN_TOGETHER_STREAM_URL_CANDIDATES
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource
import moe.ouom.neriplayer.data.model.playback.PlayerEvent
import moe.ouom.neriplayer.data.model.playback.SongUrlResult
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient
import moe.ouom.neriplayer.platform.netease.api.playback.parser.NeteasePlaybackResponseParser
import moe.ouom.neriplayer.core.player.url.ListenTogetherStreams
import moe.ouom.neriplayer.core.player.url.PlaybackUrlEventsPort
import moe.ouom.neriplayer.core.player.url.buildListenTogetherNeteaseQualityGroups
import moe.ouom.neriplayer.core.player.url.buildNeteaseQualityCandidates
import moe.ouom.neriplayer.core.player.url.buildNeteaseSuccessResult
import moe.ouom.neriplayer.core.player.url.decorateListenTogetherStreamUrl
import moe.ouom.neriplayer.core.player.url.sanitizeNeteasePlaybackLogSummary
import moe.ouom.neriplayer.core.player.url.shouldRetryNeteaseWithLowerQuality
import moe.ouom.neriplayer.core.player.url.shouldRetryNeteaseWithLowerQualityAfterLogin
import moe.ouom.neriplayer.core.player.url.tryRegisterNeteaseListenTogetherQualityCandidate

internal class NeteasePlaybackUrls(
    private val engine: PlayerEngineHandles,
    private val neteaseClient: () -> NeteaseClient,
    private val trafficAwarePlaybackQuality: TrafficAwarePlaybackQuality,
    private val neteaseFallbackResolver: NeteaseFallbackResolver,
    private val listenTogetherStreams: ListenTogetherStreams,
    private val events: PlaybackUrlEventsPort
) {
    internal suspend fun getNeteaseSongUrl(
        song: SongItem,
        suppressError: Boolean = false,
        sideEffects: RefreshResolverSideEffects = RefreshResolverSideEffects(),
        allowLocalFallback: Boolean = true,
        allowPreviewFallback: Boolean = true,
        allowAutoBiliFallback: Boolean = true,
        deferAutoBiliAlternates: Boolean = false
    ): SongUrlResult = withContext(Dispatchers.IO) {
        try {
            val effectiveQuality = trafficAwarePlaybackQuality.effectiveNeteaseQuality()
            val qualityCandidates = buildNeteaseQualityCandidates(effectiveQuality)
            var previewFallback: SongUrlResult.Success? = null
            var lastFailureReason: NeteasePlaybackResponseParser.FailureReason? = null
            var requiresLogin = false

            for ((index, quality) in qualityCandidates.withIndex()) {
                val startedAtMs = SystemClock.elapsedRealtime()
                val resp = neteaseClient().getSongDownloadUrl(
                    song.id,
                    level = quality
                )
                val parsed = NeteasePlaybackResponseParser.parsePlayback(resp, song.durationMs)
                NPLogger.d(
                    "NERI-PlayerManager",
                    "${sanitizeNeteasePlaybackLogSummary(song.id, quality, parsed)}, elapsedMs=${SystemClock.elapsedRealtime() - startedAtMs}"
                )

                when (parsed) {
                    is NeteasePlaybackResponseParser.PlaybackResult.RequiresLogin -> {
                        requiresLogin = true
                        if (shouldRetryNeteaseWithLowerQualityAfterLogin(
                                qualityIndex = index,
                                lastQualityIndex = qualityCandidates.lastIndex
                            )
                        ) {
                            NPLogger.w(
                                "NERI-PlayerManager",
                                "当前音质需要登录，继续尝试更低音质: id=${song.id}, level=$quality"
                            )
                            continue
                        }
                        break
                    }

                    is NeteasePlaybackResponseParser.PlaybackResult.Success -> {
                        val success = buildNeteaseResolutionSuccess(song, parsed, quality)
                        if (parsed.notice != NeteasePlaybackResponseParser.Notice.PREVIEW_CLIP) {
                            if (quality != effectiveQuality) {
                                NPLogger.w(
                                    "NERI-PlayerManager",
                                    "当前音质不可用，已自动降级: id=${song.id}, preferred=$effectiveQuality, resolved=$quality"
                                )
                            }
                            return@withContext success
                        }

                        previewFallback = success
                        if (index < qualityCandidates.lastIndex) {
                            NPLogger.w(
                                "NERI-PlayerManager",
                                "当前音质仅返回试听片段，继续尝试更低音质: id=${song.id}, level=$quality"
                            )
                            continue
                        }
                    }

                    is NeteasePlaybackResponseParser.PlaybackResult.Failure -> {
                        lastFailureReason = parsed.reason
                        if (index < qualityCandidates.lastIndex &&
                            shouldRetryNeteaseWithLowerQuality(parsed.reason)
                        ) {
                            NPLogger.w(
                                "NERI-PlayerManager",
                                "当前音质不可播放，继续尝试更低音质: id=${song.id}, level=$quality, reason=${parsed.reason}"
                            )
                            continue
                        }
                        break
                    }
                }
            }

            if (previewFallback != null ||
                lastFailureReason == NeteasePlaybackResponseParser.FailureReason.NO_PERMISSION
            ) {
                if (allowLocalFallback) {
                    neteaseFallbackResolver.tryResolveNeteaseMatchedLocalSource(song)?.let {
                        return@withContext it
                    }
                }
                if (allowAutoBiliFallback) {
                    neteaseFallbackResolver.tryResolveNeteaseAutoBiliSource(song, deferAlternates = deferAutoBiliAlternates)?.let {
                        return@withContext it
                    }
                }
            }

            if (allowPreviewFallback) {
                previewFallback?.let { return@withContext it }
            }

            if (requiresLogin) {
                return@withContext SongUrlResult.RequiresLogin
            }

            if (!suppressError) {
                reportNeteaseResolutionFailure(lastFailureReason, sideEffects)
            }
            SongUrlResult.Failure
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            NPLogger.e("NERI-PlayerManager", "Failed to get url", e)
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

    private fun buildNeteaseResolutionSuccess(
        song: SongItem,
        parsed: NeteasePlaybackResponseParser.PlaybackResult.Success,
        quality: String
    ): SongUrlResult.Success {
        return buildNeteaseSuccessResult(
            parsed = parsed,
            resolvedQualityKey = quality,
            fallbackDurationMs = song.durationMs,
            getLocalizedString = { events.getLocalizedString(it) }
        ).let { result ->
            if (parsed.notice == NeteasePlaybackResponseParser.Notice.PREVIEW_CLIP) {
                result.copy(
                    cacheKeyOverride = PlaybackMediaItemFactory.neteasePreviewCacheKey(
                        songId = song.id,
                        preferredQuality = quality
                    )
                )
            } else {
                result
            }
        }
    }

    private fun reportNeteaseResolutionFailure(
        lastFailureReason: NeteasePlaybackResponseParser.FailureReason?,
        sideEffects: RefreshResolverSideEffects
    ) {
        val messageRes = when (lastFailureReason) {
            NeteasePlaybackResponseParser.FailureReason.NO_PERMISSION ->
                CoreCommonR.string.player_netease_no_permission_switch_platform
            NeteasePlaybackResponseParser.FailureReason.NO_PLAY_URL,
            NeteasePlaybackResponseParser.FailureReason.UNKNOWN,
            null -> CoreCommonR.string.error_no_play_url
        }
        sideEffects.emitError {
            events.postPlayerEvent(PlayerEvent.ShowError(events.getLocalizedString(messageRes)))
        }
    }

    internal suspend fun resolveNeteaseListenTogetherShareableStreams(
        song: SongItem, firstQualityOnly: Boolean
    ): ShareableListenTogetherStreamResolution = withContext(Dispatchers.IO) {
        if (LocalSongSupport.isLocalSong(song, engine.application)) {
            return@withContext ShareableListenTogetherStreamResolution(
                streamUrls = emptyList(),
                isPreviewOnly = false
            )
        }
        val streamUrls = linkedSetOf<String>()
        val resolvedQualityKeys = linkedSetOf<String>()
        var previewOnly = false
        val qualityGroups = buildListenTogetherNeteaseQualityGroups(trafficAwarePlaybackQuality.effectiveNeteaseQuality())
        for (qualityGroup in qualityGroups) {
            if (streamUrls.size >= MAX_LISTEN_TOGETHER_STREAM_URL_CANDIDATES || (firstQualityOnly && streamUrls.isNotEmpty())) break
            for (requestedQuality in qualityGroup) {
                val parsed = listenTogetherStreams.resolveNeteaseListenTogetherPlaybackResponse(song, requestedQuality) ?: continue
                when (parsed) {
                    is NeteasePlaybackResponseParser.PlaybackResult.Success -> {
                        if (parsed.notice == NeteasePlaybackResponseParser.Notice.PREVIEW_CLIP) {
                            previewOnly = true
                            continue
                        }
                        val resolved = buildNeteaseSuccessResult(
                            parsed = parsed,
                            resolvedQualityKey = requestedQuality,
                            fallbackDurationMs = song.durationMs,
                            getLocalizedString = { events.getLocalizedString(it) }
                        )
                        if (isDirectStreamUrl(resolved.url)) {
                            val actualQualityKey = resolved.audioInfo?.qualityKey
                                ?.trim()
                                ?.lowercase()
                                ?.ifBlank { requestedQuality }
                                ?: requestedQuality
                            if (tryRegisterNeteaseListenTogetherQualityCandidate(
                                    resolvedQualityKeys = resolvedQualityKeys,
                                    actualQualityKey = actualQualityKey
                                )
                            ) {
                                streamUrls += decorateListenTogetherStreamUrl(
                                    streamUrl = resolved.url,
                                    source = PlaybackAudioSource.NETEASE,
                                    qualityKey = actualQualityKey
                                )
                                break
                            }
                        }
                    }
                    NeteasePlaybackResponseParser.PlaybackResult.RequiresLogin,
                    is NeteasePlaybackResponseParser.PlaybackResult.Failure -> Unit
                }
            }
        }
        ShareableListenTogetherStreamResolution(
            streamUrls = streamUrls.toList(),
            isPreviewOnly = previewOnly
        )
    }
}
