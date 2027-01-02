@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.url.resolve

import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.media.PlaybackMediaItemFactory
import moe.ouom.neriplayer.core.player.network.isPlaybackNetworkUsable
import moe.ouom.neriplayer.core.player.quality.TrafficAwarePlaybackQuality
import moe.ouom.neriplayer.core.player.resolver.netease.NeteaseFallbackResolver
import moe.ouom.neriplayer.core.player.runtime.refresh.RefreshResolverSideEffects
import moe.ouom.neriplayer.core.player.runtime.source.SongUrlFailureKind
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.ltw.mapping.MAX_LISTEN_TOGETHER_STREAM_URL_CANDIDATES
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModFailure
import moe.ouom.neriplayer.data.model.extension.PlaybackLimit
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource
import moe.ouom.neriplayer.data.model.playback.PlayerEvent
import moe.ouom.neriplayer.data.model.playback.SongUrlResult
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient
import moe.ouom.neriplayer.platform.netease.api.playback.parser.NeteasePlaybackResponseParser
import moe.ouom.neriplayer.core.player.url.ListenTogetherStreams
import moe.ouom.neriplayer.core.player.url.NETEASE_QUALITY_FALLBACK_ORDER
import moe.ouom.neriplayer.core.player.url.PlaybackUrlEventsPort
import moe.ouom.neriplayer.core.player.url.buildListenTogetherNeteaseQualityGroups
import moe.ouom.neriplayer.core.player.url.buildNeteaseQualityCandidates
import moe.ouom.neriplayer.core.player.url.buildNeteaseSuccessResult
import moe.ouom.neriplayer.core.player.url.decorateListenTogetherStreamUrl
import moe.ouom.neriplayer.core.player.url.neteaseFailureKind
import moe.ouom.neriplayer.core.player.url.neteaseStreamUrl
import moe.ouom.neriplayer.core.player.url.resolveNeteasePlaybackQualityKey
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
    private val events: PlaybackUrlEventsPort,
    private val mods: ModPlaybackUrls,
    /** 其它已登录账号的独立会话工厂，按需创建并在查完统一释放 */
    private val alternateAccountClients: () -> List<() -> NeteaseClient> = { emptyList() }
) {
    internal suspend fun getNeteaseSongUrl(
        song: SongItem,
        suppressError: Boolean = false,
        sideEffects: RefreshResolverSideEffects = RefreshResolverSideEffects(),
        allowLocalFallback: Boolean = true,
        allowPreviewFallback: Boolean = true,
        allowAutoBiliFallback: Boolean = true,
        deferAutoBiliAlternates: Boolean = false,
        retryFollows: (SongUrlFailureKind) -> Boolean = { false },
        limited: (PlaybackLimit) -> Unit = {}
    ): SongUrlResult = withContext(Dispatchers.IO) {
        try {
            val effectiveQuality = trafficAwarePlaybackQuality.effectiveNeteaseQuality()
            val qualityCandidates = buildNeteaseQualityCandidates(effectiveQuality)
            var previewFallback: SongUrlResult.Success? = null
            var previewRank = Int.MAX_VALUE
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

                        if (index < previewRank) {
                            previewRank = index
                            previewFallback = success
                        }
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

            val askedMods = allowAutoBiliFallback && mods.canRescue(song)
            val fallback = resolveNeteaseFallbackLookup(
                song, qualityCandidates, previewFallback, previewRank, requiresLogin, lastFailureReason,
                allowLocalFallback, allowAutoBiliFallback, deferAutoBiliAlternates
            ) { previewFallback = it }
            fallback.result?.let { return@withContext it }
            val searchedAutoBiliSource = fallback.searchedAutoBiliSource

            if (allowPreviewFallback) {
                previewFallback?.let { return@withContext it }
            }

            refusalOf(requiresLogin, lastFailureReason)?.let(limited)
            if (requiresLogin) return@withContext SongUrlResult.RequiresLogin

            finishNeteaseFailure(
                lastFailureReason, suppressError, sideEffects, retryFollows,
                searchedAlternates = searchedAutoBiliSource || askedMods
            )
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            NPLogger.e("NERI-PlayerManager", "Failed to get Netease url: id=${song.id}, song=${song.name}", e)
            val retrying = retryFollows(SongUrlFailureKind.TRANSIENT)
            if (!suppressError && !retrying && isPlaybackNetworkUsable(engine.application)) {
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

    /** 最低音质的整首地址；只有试听片段、要登录或没有版权时为空 */
    internal suspend fun lowestQualityUrls(song: SongItem): List<String> = withContext(Dispatchers.IO) {
        val response = neteaseClient().getSongDownloadUrl(song.id, level = NETEASE_QUALITY_FALLBACK_ORDER.last())
        val parsed = NeteasePlaybackResponseParser.parsePlayback(response, song.durationMs)
            as? NeteasePlaybackResponseParser.PlaybackResult.Success
        if (parsed == null || parsed.notice == NeteasePlaybackResponseParser.Notice.PREVIEW_CLIP) {
            NPLogger.d("NERI-PlayerManager", "网易云没有整首的最低音质: id=${song.id}, preview=${parsed != null}")
            return@withContext emptyList()
        }
        listOf(neteaseStreamUrl(parsed.url))
    }

    /** 平台现在肯给的整首音质，从用户选的音质往下问，问到 [betterThan] 就停；没有更好的时为空 */
    internal suspend fun availableQuality(song: SongItem, betterThan: String): String? = withContext(Dispatchers.IO) {
        buildNeteaseQualityCandidates(trafficAwarePlaybackQuality.effectiveNeteaseQuality())
            .takeWhile { it != betterThan }
            .firstNotNullOfOrNull { level ->
                val response = neteaseClient().getSongDownloadUrl(song.id, level = level)
                val parsed = NeteasePlaybackResponseParser.parsePlayback(response, song.durationMs)
                    as? NeteasePlaybackResponseParser.PlaybackResult.Success
                parsed
                    ?.takeIf { it.notice != NeteasePlaybackResponseParser.Notice.PREVIEW_CLIP }
                    ?.let { resolveNeteasePlaybackQualityKey(it, requestedQualityKey = level) }
            }
    }

    /** 无版权或只有试听片段时，先找本地匹配，再问模组，最后按设置找 B 站替代音源 */
    private suspend fun resolveNeteaseAlternateSource(
        song: SongItem,
        allowLocalFallback: Boolean,
        allowAutoBiliFallback: Boolean,
        deferAutoBiliAlternates: Boolean
    ): SongUrlResult? {
        NPLogger.d(
            "NERI-PlayerManager",
            "网易云无完整音源，查找替代: id=${song.id}, allowLocal=$allowLocalFallback, allowAutoBili=$allowAutoBiliFallback, " +
                "autoBiliEnabled=${neteaseFallbackResolver.isAutoBiliSourceEnabled()}, deferAlternates=$deferAutoBiliAlternates"
        )
        if (allowLocalFallback) {
            neteaseFallbackResolver.tryResolveNeteaseMatchedLocalSource(song)?.let { return it }
        }
        if (!allowAutoBiliFallback) return null
        mods.replacement(song, unavailable = true)?.let { return it }
        return neteaseFallbackResolver.tryResolveNeteaseAutoBiliSource(song, deferAlternates = deferAutoBiliAlternates)
    }

    private data class NeteaseFallbackLookup(
        val result: SongUrlResult?,
        val searchedAutoBiliSource: Boolean
    )

    /** 当前账号失败后的兜底链：先试其它账号，再试本地/模组/B 站；无权限场景先给模组机会 */
    private suspend fun resolveNeteaseFallbackLookup(
        song: SongItem,
        qualityCandidates: List<String>,
        previewFallback: SongUrlResult.Success?,
        previewRank: Int,
        requiresLogin: Boolean,
        lastFailureReason: NeteasePlaybackResponseParser.FailureReason?,
        allowLocalFallback: Boolean,
        allowAutoBiliFallback: Boolean,
        deferAutoBiliAlternates: Boolean,
        onPreview: (SongUrlResult.Success) -> Unit
    ): NeteaseFallbackLookup {
        if (shouldTryAlternateNeteaseSource(previewFallback, requiresLogin, lastFailureReason)) {
            resolveNeteaseOtherAccountSource(song, qualityCandidates, previewRank, onPreview)?.let {
                return NeteaseFallbackLookup(it, searchedAutoBiliSource = false)
            }
            resolveNeteaseAlternateSource(song, allowLocalFallback, allowAutoBiliFallback, deferAutoBiliAlternates)?.let {
                return NeteaseFallbackLookup(
                    it,
                    searchedAutoBiliSource = allowAutoBiliFallback && neteaseFallbackResolver.isAutoBiliSourceEnabled()
                )
            }
            return NeteaseFallbackLookup(
                result = null,
                searchedAutoBiliSource = allowAutoBiliFallback && neteaseFallbackResolver.isAutoBiliSourceEnabled()
            )
        }
        if (allowAutoBiliFallback) {
            mods.replacement(song, unavailable = true)?.let {
                return NeteaseFallbackLookup(it, searchedAutoBiliSource = false)
            }
        }
        return NeteaseFallbackLookup(result = null, searchedAutoBiliSource = false)
    }

    private fun shouldTryAlternateNeteaseSource(
        previewFallback: SongUrlResult.Success?,
        requiresLogin: Boolean,
        lastFailureReason: NeteasePlaybackResponseParser.FailureReason?
    ): Boolean = previewFallback != null || requiresLogin ||
        lastFailureReason == NeteasePlaybackResponseParser.FailureReason.NO_PERMISSION

    /**
     * 当前账号无版权、无权限或登录失效时，依次尝试其它已登录账号。
     *
     * 只对「整首播放」的地址立即返回；只有试听片段时通过 [onPreview] 留作兜底，
     * 让本地 / 模组 / B 站换源先有机会提供完整歌曲。临时客户端查完统一释放连接池。
     */
    private suspend fun resolveNeteaseOtherAccountSource(
        song: SongItem,
        qualityCandidates: List<String>,
        existingPreviewRank: Int,
        onPreview: (SongUrlResult.Success) -> Unit
    ): SongUrlResult.Success? {
        val factories = try {
            alternateAccountClients()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            NPLogger.w("NERI-PlayerManager", "Unable to prepare NetEase alternate accounts: id=${song.id}", error)
            emptyList()
        }
        val createdClients = mutableListOf<NeteaseClient>()
        var bestPreviewRank = existingPreviewRank
        try {
            for (factory in factories) {
                currentCoroutineContext().ensureActive()
                val client = try {
                    factory().also { createdClients += it }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    NPLogger.w("NERI-PlayerManager", "Unable to create NetEase alternate client: id=${song.id}", error)
                    continue
                }
                for ((index, quality) in qualityCandidates.withIndex()) {
                    currentCoroutineContext().ensureActive()
                    val parsed = try {
                        NeteasePlaybackResponseParser.parsePlayback(
                            client.getSongDownloadUrl(song.id, level = quality),
                            song.durationMs
                        )
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        NPLogger.d("NERI-PlayerManager", "Netease alternate account request failed: id=${song.id}", error)
                        break
                    }
                    when (parsed) {
                        is NeteasePlaybackResponseParser.PlaybackResult.Success -> {
                            val success = buildNeteaseResolutionSuccess(song, parsed, quality)
                            if (parsed.notice != NeteasePlaybackResponseParser.Notice.PREVIEW_CLIP) {
                                NPLogger.d("NERI-PlayerManager", "Netease alternate account resolved full audio: id=${song.id}, level=$quality")
                                return success
                            }
                            if (index < bestPreviewRank) {
                                bestPreviewRank = index
                                onPreview(success)
                            }
                            if (index >= qualityCandidates.lastIndex) break
                        }

                        is NeteasePlaybackResponseParser.PlaybackResult.RequiresLogin -> {
                            if (!shouldRetryNeteaseWithLowerQualityAfterLogin(index, qualityCandidates.lastIndex)) {
                                break
                            }
                        }

                        is NeteasePlaybackResponseParser.PlaybackResult.Failure -> {
                            if (index >= qualityCandidates.lastIndex ||
                                !shouldRetryNeteaseWithLowerQuality(parsed.reason)
                            ) {
                                break
                            }
                        }
                    }
                }
            }
        } finally {
            createdClients.forEach { client -> client.evictConnections() }
        }
        return null
    }

    /** 预取刚确认服务端拒绝时沿用它的结论，提示和本轮解析失败时一致 */
    internal fun reportDefinitiveFailure(
        suppressError: Boolean,
        sideEffects: RefreshResolverSideEffects,
        limited: (PlaybackLimit) -> Unit = {}
    ): SongUrlResult {
        val reason = NeteasePlaybackResponseParser.FailureReason.NO_PERMISSION
        refusalOf(requiresLogin = false, reason)?.let(limited)
        return finishNeteaseFailure(reason, suppressError, sideEffects, retryFollows = { false })
    }

    private fun refusalOf(requiresLogin: Boolean, reason: NeteasePlaybackResponseParser.FailureReason?): PlaybackLimit? = when {
        requiresLogin -> ModFailure.Login
        reason == NeteasePlaybackResponseParser.FailureReason.NO_PERMISSION -> ModFailure.Unavailable
        else -> null
    }?.let { PlaybackLimit(PlaybackLimit.Kind.Refused, it.id) }

    /** 先让重试器按失败类别决定还试不试，确定不再重试的那一轮才提示，保证同一首只提示一次 */
    private fun finishNeteaseFailure(
        lastFailureReason: NeteasePlaybackResponseParser.FailureReason?,
        suppressError: Boolean,
        sideEffects: RefreshResolverSideEffects,
        retryFollows: (SongUrlFailureKind) -> Boolean,
        searchedAlternates: Boolean = false
    ): SongUrlResult {
        val serverKind = neteaseFailureKind(lastFailureReason)
        // 网易云的拒绝是确定的，但模组和 B 站换源靠搜索和网络，没找到可能只是一时失败，给换源留一次机会
        val kind = if (serverKind == SongUrlFailureKind.DEFINITIVE && searchedAlternates) {
            SongUrlFailureKind.UNCONFIRMED
        } else {
            serverKind
        }
        val retrying = retryFollows(kind)
        NPLogger.w(
            "NERI-PlayerManager",
            "网易云取流失败: reason=$lastFailureReason, kind=$kind, retrying=$retrying, searchedAlternates=$searchedAlternates"
        )
        if (!suppressError && !retrying) {
            reportNeteaseResolutionFailure(lastFailureReason, sideEffects)
        }
        return SongUrlResult.Failure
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
