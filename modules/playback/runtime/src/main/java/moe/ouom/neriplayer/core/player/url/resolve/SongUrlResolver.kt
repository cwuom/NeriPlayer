@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.url.resolve

import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.logging.playbackLogReference
import moe.ouom.neriplayer.core.player.debug.debugStackHint
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.ltw.ListenTogetherPlaybackGate
import moe.ouom.neriplayer.core.player.media.LocalPlaybackMediaResolver
import moe.ouom.neriplayer.core.player.media.PlaybackMediaItemFactory
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackAttemptOwner
import moe.ouom.neriplayer.core.player.prefetch.GenericUrlPrefetchOwner
import moe.ouom.neriplayer.core.player.resolver.netease.neteaseAutoBiliIdsOrNull
import moe.ouom.neriplayer.core.player.runtime.refresh.RefreshResolverSideEffects
import moe.ouom.neriplayer.core.player.runtime.refresh.RefreshSideEffectGate
import moe.ouom.neriplayer.core.player.runtime.refresh.YouTubePlaybackRecoveryStrategy
import moe.ouom.neriplayer.core.player.runtime.source.SongUrlRetryBudget
import moe.ouom.neriplayer.core.player.runtime.source.retrySongUrlResolution
import moe.ouom.neriplayer.core.player.url.refresh.CurrentPlaybackMediaOwner
import moe.ouom.neriplayer.core.player.url.songUrlResultLabel
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.ltw.playback.shouldPreferListenTogetherSourceBeforeNeteaseFallback
import moe.ouom.neriplayer.data.ltw.playback.shouldSuppressListenTogetherResolverError
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.isModSong
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherChannels
import moe.ouom.neriplayer.data.model.playback.SongUrlResult
import moe.ouom.neriplayer.data.model.playback.storage.PlayerLocalPlaybackResolution as LocalPlaybackReferenceResolution
import moe.ouom.neriplayer.data.model.server.isServerSong
import moe.ouom.neriplayer.core.player.url.ListenTogetherStreams
import moe.ouom.neriplayer.core.player.url.ServerPlayback
import moe.ouom.neriplayer.core.player.url.StoragePermissionEvents
import moe.ouom.neriplayer.core.player.url.buildLocalPlaybackAudioInfo
import moe.ouom.neriplayer.core.player.url.cache.PlaybackMediaItems
import moe.ouom.neriplayer.core.player.url.cache.PlaybackUrlCache
import moe.ouom.neriplayer.core.player.url.isPermissionLost
import moe.ouom.neriplayer.core.player.url.logLocalPlaybackResolution
import moe.ouom.neriplayer.core.player.url.logSongUrlResolutionRequest
import moe.ouom.neriplayer.core.player.url.mergeListenTogetherFallbackResult
import moe.ouom.neriplayer.core.player.url.recoverNeteaseSourceAfterMissingLocal
import moe.ouom.neriplayer.core.player.url.shouldUseDirectStreamShortcut

internal class SongUrlResolver(
    private val engine: PlayerEngineHandles,
    private val currentMedia: CurrentPlaybackMediaOwner,
    private val playbackAttempt: PlaybackAttemptOwner,
    private val listenTogetherGate: ListenTogetherPlaybackGate,
    private val listenTogetherStreams: ListenTogetherStreams,
    private val playbackMediaItems: PlaybackMediaItems,
    private val playbackUrlCache: PlaybackUrlCache,
    private val localPlayback: LocalPlaybackUrls,
    private val genericUrlPrefetch: GenericUrlPrefetchOwner,
    private val storagePermissionEvents: StoragePermissionEvents,
    private val serverPlayback: ServerPlayback,
    private val netease: NeteasePlaybackUrls,
    private val bili: BiliPlaybackUrls,
    private val youtube: YouTubePlaybackUrls,
    private val mods: ModPlaybackUrls
) {
    /** 一起听听众共享链接时先等房主的音源，网易云的本地和 B 站替代音源都往后放 */
    internal fun defersNeteaseAlternateSources(): Boolean =
        shouldPreferListenTogetherSourceBeforeNeteaseFallback(
            listenerAudioLinkSharingActive = listenTogetherGate.isAudioLinkFallbackEnabled()
        )

    internal suspend fun resolveSongUrl(
        song: SongItem,
        forceRefresh: Boolean = false,
        youtubeRecoveryStrategy: YouTubePlaybackRecoveryStrategy? = null,
        sideEffects: RefreshResolverSideEffects = RefreshResolverSideEffects(),
        allowGenericPrefetchCache: Boolean = true,
        playbackRequestTokenOverride: Long? = null,
        deferNeteaseAutoBiliAlternates: Boolean = false,
        shouldApplyCacheMutation: () -> Boolean = { true },
        preferYouTubeM4a: Boolean = false,
        requireYouTubeDirect: Boolean = false,
        retryBudget: SongUrlRetryBudget = SongUrlRetryBudget()
    ): SongUrlResult {
        val serverSong = song.isServerSong()
        logSongUrlResolutionRequest(
            song, forceRefresh, currentMedia.mediaUrl.value,
            playbackRequestTokenOverride ?: playbackAttempt.requestToken, debugStackHint()
        )
        val initialListenTogetherFallback = listenTogetherStreams.listenTogetherFallbackResult(song)
        val suppressListenTogetherResolverErrors = shouldSuppressListenTogetherResolverError(
            listenerAudioLinkSharingActive = listenTogetherGate.isAudioLinkFallbackEnabled(),
            controllerLinkConfirmedUnavailable =
                listenTogetherGate.isAuthoritativeStreamConfirmedUnavailable(song)
        )
        val shouldDeferNeteaseAlternateSources = defersNeteaseAlternateSources()
        if (LocalSongSupport.isLocalSong(song, engine.application)) {
            val sourceContext = LocalPlaybackMediaResolver.sourceContext(song, engine.application)
            val rawLocalReference = sourceContext?.reference
            val localResolution = localPlayback.resolvePermittedLocalPlaybackWithRetry(
                song = song,
                sourceContext = sourceContext
            )
            logLocalPlaybackResolution(
                song, playbackRequestTokenOverride ?: playbackAttempt.requestToken, rawLocalReference, localResolution
            )
            if (localResolution is LocalPlaybackReferenceResolution.Playable) {
                val localMediaUri = localResolution.reference
                val playbackAudioInfo = localMediaUri.toLocalPlaybackUri()
                    ?.let { buildLocalPlaybackAudioInfo(it, engine.application) }
                    ?: buildLocalPlaybackAudioInfo(song, engine.application)
                bili.prepareBiliPlaybackSkipsForResolvedPlayback(song, playbackRequestTokenOverride)
                return SongUrlResult.Success(
                    url = LocalPlaybackMediaResolver.playableUrl(localMediaUri) ?: localMediaUri,
                    audioInfo = playbackAudioInfo
                )
            }
            if (localResolution is LocalPlaybackReferenceResolution.Missing || localResolution.isPermissionLost()) {
                recoverNeteaseSourceAfterMissingLocal(song, rawLocalReference, sourceContext)?.let { recoveredSong ->
                    NPLogger.w(
                        "NERI-PlayerManager",
                        "Downloaded reference is not playable (${localResolution.javaClass.simpleName}), retry as Netease: " +
                            "id=${song.id}, song=${song.name}, stale=${playbackLogReference(rawLocalReference)}"
                    )
                    storagePermissionEvents.reportLocalPermissionLostFallback(localResolution, rawLocalReference, sideEffects)
                    return resolveSongUrl(
                        song = recoveredSong,
                        forceRefresh = forceRefresh,
                        youtubeRecoveryStrategy = youtubeRecoveryStrategy,
                        sideEffects = sideEffects,
                        allowGenericPrefetchCache = allowGenericPrefetchCache,
                        playbackRequestTokenOverride = playbackRequestTokenOverride,
                        deferNeteaseAutoBiliAlternates = deferNeteaseAutoBiliAlternates,
                        shouldApplyCacheMutation = shouldApplyCacheMutation,
                        retryBudget = retryBudget
                    )
                }
            } else {
                NPLogger.w(
                    "NERI-PlayerManager",
                    "Local reference is temporarily unavailable; remote fallback is blocked: " +
                        "id=${song.id}, song=${song.name}; see LocalPlaybackTrace for storage evidence"
                )
            }
            return storagePermissionEvents.reportLocalPlaybackFailure(song, localResolution, rawLocalReference, sideEffects)
        }

        val localResult = localPlayback.checkLocalCache(song, sideEffects)
        if (localResult != null) {
            bili.prepareBiliPlaybackSkipsForResolvedPlayback(song, playbackRequestTokenOverride)
            NPLogger.d(
                "NERI-PlayerManager",
                "resolveSongUrl: local copy decides playback: id=${song.id}, song=${song.name}, result=${songUrlResultLabel(localResult)}"
            )
            return mergeListenTogetherFallbackResult(
                localResult = localResult,
                listenTogetherFallback = initialListenTogetherFallback,
                preferredQualityKey = listenTogetherStreams.listenTogetherPreferredQualityKey(song)
            )
        }
        if (
            !serverSong && shouldUseDirectStreamShortcut(
                forceRefresh = forceRefresh,
                hasListenTogetherFallback = initialListenTogetherFallback != null
            ) && isDirectStreamUrl(song.streamUrl)
        ) {
            bili.prepareBiliPlaybackSkipsForResolvedPlayback(song, playbackRequestTokenOverride)
            NPLogger.d(
                "NERI-PlayerManager",
                "resolveSongUrl: use song stream url directly: id=${song.id}, url=${playbackLogReference(song.streamUrl)}"
            )
            return SongUrlResult.Success(song.streamUrl.orEmpty())
        }
        return resolveCachedOrRemotePlayback(
            song = song,
            serverSong = serverSong,
            forceRefresh = forceRefresh,
            youtubeRecoveryStrategy = youtubeRecoveryStrategy,
            sideEffects = sideEffects,
            allowGenericPrefetchCache = allowGenericPrefetchCache,
            playbackRequestTokenOverride = playbackRequestTokenOverride,
            deferNeteaseAutoBiliAlternates = deferNeteaseAutoBiliAlternates,
            shouldApplyCacheMutation = shouldApplyCacheMutation,
            preferYouTubeM4a = preferYouTubeM4a,
            requireYouTubeDirect = requireYouTubeDirect,
            initialListenTogetherFallback = initialListenTogetherFallback,
            suppressListenTogetherResolverErrors = suppressListenTogetherResolverErrors,
            shouldDeferNeteaseAlternateSources = shouldDeferNeteaseAlternateSources,
            retryBudget = retryBudget
        )
    }

    /**
     * 正在播放的这份录音的最低音质地址，按顺序试；[playingKey] 是它的缓存键。
     *
     * 只给需要另听一遍整首歌的功能用，不碰播放状态、缓存和提示。认不出是哪份录音时为空，
     * 因为换源或一起听转来的音频可能是另一个版本
     */
    internal suspend fun lowestQualityUrls(song: SongItem, playingKey: String): List<String> {
        neteaseAutoBiliIdsOrNull(playingKey)?.let { return bili.lowestQualityUrls(it) }
        return if (PlaybackMediaItemFactory.isOwnPlatformKey(song, playingKey)) platformLowestQualityUrls(song) else emptyList()
    }

    /** 不在播放的歌，直接取它自己平台上的那份录音；认不出是哪个平台时为空 */
    internal suspend fun lowestQualityUrls(song: SongItem): List<String> {
        // 老数据里的 YouTube 歌曲没有渠道标识，只能从地址认出来
        val known = song.playbackSourceKey() != ListenTogetherChannels.LOCAL || PlaybackMediaItemFactory.isYouTubeSource(song)
        return if (known) platformLowestQualityUrls(song) else emptyList()
    }

    private suspend fun platformLowestQualityUrls(song: SongItem): List<String> = when {
        PlaybackMediaItemFactory.isYouTubeSource(song) -> youtube.lowestQualityUrls(song)
        PlaybackMediaItemFactory.isBiliSource(song) -> bili.lowestQualityUrls(song)
        else -> netease.lowestQualityUrls(song)
    }

    private suspend fun resolveCachedOrRemotePlayback(
        song: SongItem,
        serverSong: Boolean,
        forceRefresh: Boolean,
        youtubeRecoveryStrategy: YouTubePlaybackRecoveryStrategy?,
        sideEffects: RefreshResolverSideEffects,
        allowGenericPrefetchCache: Boolean,
        playbackRequestTokenOverride: Long?,
        deferNeteaseAutoBiliAlternates: Boolean,
        shouldApplyCacheMutation: () -> Boolean,
        preferYouTubeM4a: Boolean,
        requireYouTubeDirect: Boolean,
        initialListenTogetherFallback: SongUrlResult.Success?,
        suppressListenTogetherResolverErrors: Boolean,
        shouldDeferNeteaseAlternateSources: Boolean,
        retryBudget: SongUrlRetryBudget
    ): SongUrlResult {
        val isYouTubeTrack = PlaybackMediaItemFactory.isYouTubeSource(song)
        val effectiveYouTubePreferM4a = youtubeRecoveryStrategy?.preferM4a ?: preferYouTubeM4a
        val cacheKey = playbackMediaItems.computeCacheKey(
            song = song,
            youtubeQualityOverride = youtubeRecoveryStrategy?.preferredQualityOverride,
            youtubePreferM4aOverride = effectiveYouTubePreferM4a
        )
        val primaryCachedResult = playbackUrlCache.tryReadVerifiedOfflineCacheResult(
            cacheKey = cacheKey,
            song = song,
            forceRefresh = forceRefresh,
            shouldApplyCacheMutation = shouldApplyCacheMutation
        )
        if (primaryCachedResult != null) {
            NPLogger.d("NERI-PlayerManager", "命中完整缓存，直接走离线缓存地址: $cacheKey")
            bili.prepareBiliPlaybackSkipsForResolvedPlayback(song, playbackRequestTokenOverride)
            return mergeListenTogetherFallbackResult(
                localResult = primaryCachedResult,
                listenTogetherFallback = initialListenTogetherFallback,
                preferredQualityKey = listenTogetherStreams.listenTogetherPreferredQualityKey(song)
            )
        }
        val fallbackNormalYouTubeCached = if (isYouTubeTrack && effectiveYouTubePreferM4a && !forceRefresh) {
            val normalKey = playbackMediaItems.computeCacheKey(
                song = song,
                youtubeQualityOverride = youtubeRecoveryStrategy?.preferredQualityOverride,
                youtubePreferM4aOverride = false
            )
            if (normalKey != cacheKey) {
                playbackUrlCache.tryReadVerifiedOfflineCacheResult(
                    cacheKey = normalKey,
                    song = song,
                    forceRefresh = false,
                    shouldApplyCacheMutation = shouldApplyCacheMutation
                )
            } else null
        } else null
        if (fallbackNormalYouTubeCached != null && isMp4CompatibleMime(fallbackNormalYouTubeCached.mimeType)) {
            NPLogger.d("NERI-PlayerManager", "命中完整普通 YouTube M4A 缓存，直接复用: ${fallbackNormalYouTubeCached.cacheKeyOverride}")
            return mergeListenTogetherFallbackResult(
                localResult = fallbackNormalYouTubeCached,
                listenTogetherFallback = initialListenTogetherFallback,
                preferredQualityKey = listenTogetherStreams.listenTogetherPreferredQualityKey(song)
            )
        }
        var prefetchConfirmedFailure = false
        if (!forceRefresh && allowGenericPrefetchCache && !isYouTubeTrack) {
            when (val prefetchedResult = genericUrlPrefetch.consume(cacheKey, song)) {
                is SongUrlResult.Success -> {
                    bili.prepareBiliPlaybackSkipsForResolvedPlayback(song)
                    return mergeListenTogetherFallbackResult(
                        localResult = prefetchedResult,
                        listenTogetherFallback = initialListenTogetherFallback,
                        preferredQualityKey = listenTogetherStreams.listenTogetherPreferredQualityKey(song)
                    )
                }
                SongUrlResult.Failure -> prefetchConfirmedFailure = true
                else -> Unit
            }
        }
        if (serverSong) {
            if (!serverPlayback.hasUsableServerProfile(song, sideEffects)) return SongUrlResult.Failure
            return serverPlayback.resolveServerSongUrl(song, forceRefresh, sideEffects)
        }
        // 网易云在自己的流程里就会问模组，要赶在找 B 站替代之前
        val asksModsAfterwards = !shouldDeferNeteaseAlternateSources &&
            (isYouTubeTrack || PlaybackMediaItemFactory.isBiliSource(song))
        return mods.rescuing(song, asksModsAfterwards, sideEffects) { platformSideEffects ->
            resolveRemotePlayback(
                song = song,
                forceRefresh = forceRefresh,
                youtubeRecoveryStrategy = youtubeRecoveryStrategy,
                sideEffects = platformSideEffects,
                playbackRequestTokenOverride = playbackRequestTokenOverride,
                deferNeteaseAutoBiliAlternates = deferNeteaseAutoBiliAlternates,
                preferYouTubeM4a = preferYouTubeM4a,
                requireYouTubeDirect = requireYouTubeDirect,
                initialListenTogetherFallback = initialListenTogetherFallback,
                suppressListenTogetherResolverErrors = suppressListenTogetherResolverErrors,
                shouldDeferNeteaseAlternateSources = shouldDeferNeteaseAlternateSources,
                isYouTubeTrack = isYouTubeTrack,
                fallbackNormalYouTubeCached = fallbackNormalYouTubeCached,
                retryBudget = retryBudget,
                prefetchConfirmedFailure = prefetchConfirmedFailure,
                savedCopy = { playbackUrlCache.tryReadVerifiedOfflineCacheResult(it, song, forceRefresh, shouldApplyCacheMutation) }
            )
        }
    }

    private suspend fun resolveRemotePlayback(
        song: SongItem,
        forceRefresh: Boolean,
        youtubeRecoveryStrategy: YouTubePlaybackRecoveryStrategy?,
        sideEffects: RefreshResolverSideEffects,
        playbackRequestTokenOverride: Long?,
        deferNeteaseAutoBiliAlternates: Boolean,
        preferYouTubeM4a: Boolean,
        requireYouTubeDirect: Boolean,
        initialListenTogetherFallback: SongUrlResult.Success?,
        suppressListenTogetherResolverErrors: Boolean,
        shouldDeferNeteaseAlternateSources: Boolean,
        isYouTubeTrack: Boolean,
        fallbackNormalYouTubeCached: SongUrlResult.Success?,
        retryBudget: SongUrlRetryBudget,
        prefetchConfirmedFailure: Boolean,
        savedCopy: suspend (cacheKey: String) -> SongUrlResult.Success?
    ): SongUrlResult {
        val resolverSideEffects = if (
            initialListenTogetherFallback != null || suppressListenTogetherResolverErrors
        ) {
            RefreshResolverSideEffects(RefreshSideEffectGate { false })
        } else {
            sideEffects
        }
        val suppressResolverError = fallbackNormalYouTubeCached != null ||
            initialListenTogetherFallback != null ||
            suppressListenTogetherResolverErrors
        // 在途预取刚确认服务端拒绝，不再把音质级联和换源重跑一遍
        // 模组的歌要再问一次：为什么放不了是模组说的，预取时没有提示过
        val result = if (prefetchConfirmedFailure && !song.isModSong()) {
            netease.reportDefinitiveFailure(suppressResolverError, resolverSideEffects) { retryBudget.limit = it }
        } else retrySongUrlResolution(
            retryCount = retryBudget.maxRetries,
            shouldRetry = retryBudget::allowsRetry
        ) { retryAttempt ->
            val isFinalAttempt = retryAttempt == retryBudget.maxRetries
            if (retryAttempt > 0) {
                NPLogger.w(
                    "NERI-PlayerManager",
                    "resolveSongUrl: retry=$retryAttempt/${retryBudget.maxRetries}, id=${song.id}, song=${song.name}, source=${song.album}"
                )
            }
            val suppressError = suppressResolverError || !isFinalAttempt
            // 一起听听众要先等房主的音源，模组换源和其他替代音源一样往后放
            val replaced = if (retryAttempt == 0 && !shouldDeferNeteaseAlternateSources) {
                mods.replacement(song, unavailable = false)
            } else null
            when {
                replaced != null -> replaced
                song.isModSong() ->
                    mods.resolveOwnSong(song, suppressResolverError, resolverSideEffects, retryBudget, retryAttempt + 1, savedCopy)
                isYouTubeTrack -> youtube.getYouTubeMusicAudioUrl(
                    song = song,
                    suppressError = suppressError,
                    forceRefresh = forceRefresh,
                    youtubeRecoveryStrategy = youtubeRecoveryStrategy,
                    sideEffects = resolverSideEffects,
                    preferM4aOverride = preferYouTubeM4a,
                    requireDirectOverride = requireYouTubeDirect
                )
                PlaybackMediaItemFactory.isBiliSource(song) -> bili.getBiliAudioUrl(
                    song = song,
                    suppressError = suppressError,
                    sideEffects = resolverSideEffects,
                    playbackRequestTokenOverride = playbackRequestTokenOverride
                )
                else -> netease.getNeteaseSongUrl(
                    song = song,
                    suppressError = suppressResolverError,
                    sideEffects = resolverSideEffects,
                    allowLocalFallback = !shouldDeferNeteaseAlternateSources,
                    allowAutoBiliFallback = !shouldDeferNeteaseAlternateSources,
                    deferAutoBiliAlternates = deferNeteaseAutoBiliAlternates && !listenTogetherGate.isActive(),
                    retryFollows = { kind -> retryBudget.recordFailure(kind, retryNumber = retryAttempt + 1) },
                    limited = { retryBudget.limit = it }
                )
            }
        }

        val listenTogetherFallback = listenTogetherStreams.listenTogetherFallbackResult(song)
        val resolvedResult = mergeListenTogetherFallbackResult(
            localResult = result,
            listenTogetherFallback = listenTogetherFallback,
            preferredQualityKey = listenTogetherStreams.listenTogetherPreferredQualityKey(song)
        )
        if (listenTogetherFallback != null) {
            val localCandidateCount = (result as? SongUrlResult.Success)
                ?.playbackCandidates()
                ?.size
                ?: 0
            val fallbackCandidateCount = listenTogetherFallback.playbackCandidates().size
            val action = if (result is SongUrlResult.Success) "append" else "use"
            NPLogger.w(
                "NERI-PlayerManager",
                "resolveSongUrl: $action isolated listen-together fallback candidates: " +
                    "song=${song.name}, localCandidates=$localCandidateCount, " +
                    "fallbackCandidates=$fallbackCandidateCount"
            )
        }

        return if (resolvedResult is SongUrlResult.Failure && fallbackNormalYouTubeCached != null) {
            NPLogger.d(
                "NERI-PlayerManager",
                "远端 M4A 解析失败，回退到已完整的普通 YouTube 缓存: ${fallbackNormalYouTubeCached.cacheKeyOverride}"
            )
            fallbackNormalYouTubeCached
        } else {
            resolvedResult
        }
    }
}

private fun isMp4CompatibleMime(mimeType: String?): Boolean {
    val clean = mimeType?.substringBefore(';')?.trim()?.lowercase() ?: return false
    return clean == "audio/mp4" || clean == "audio/m4a" || clean == "audio/x-m4a"
}

internal fun isDirectStreamUrl(url: String?): Boolean {
    val normalized = url?.trim().orEmpty()
    return normalized.startsWith("https://", ignoreCase = true) ||
        normalized.startsWith("http://", ignoreCase = true)
}
