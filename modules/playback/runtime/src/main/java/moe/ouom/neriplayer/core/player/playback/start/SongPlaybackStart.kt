@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.playback.start

import android.os.SystemClock
import androidx.annotation.VisibleForTesting
import androidx.media3.common.MediaItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.logging.playbackLogReference
import moe.ouom.neriplayer.core.player.MAX_CONSECUTIVE_FAILURES
import moe.ouom.neriplayer.core.player.audio.wake.PlaybackTransitionWakeLock
import moe.ouom.neriplayer.core.player.debug.debugStackHint
import moe.ouom.neriplayer.core.player.dlna.playback.DlnaPlaybackBridge
import moe.ouom.neriplayer.core.player.host.PlayerDownloadAccess
import moe.ouom.neriplayer.core.player.host.PlayerFeedback
import moe.ouom.neriplayer.core.player.lan.LanPlaybackBinding
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerRuntimeSession
import moe.ouom.neriplayer.core.player.ltw.ListenTogetherPlaybackGate
import moe.ouom.neriplayer.core.player.ltw.listenTogetherStableKeyOrNull
import moe.ouom.neriplayer.core.player.lyrics.output.ExternalLyricOutputOwner
import moe.ouom.neriplayer.core.player.media.PlaybackMediaItemFactory
import moe.ouom.neriplayer.core.player.persistence.PlayerStatePersistence
import moe.ouom.neriplayer.core.player.persistence.metadata.SongMetadataMutations
import moe.ouom.neriplayer.core.player.persistence.metadata.SongMetadataPublication
import moe.ouom.neriplayer.core.player.playback.BiliSponsorBlockPlaybackController
import moe.ouom.neriplayer.core.player.playback.BiliVideoSkipPlaybackController
import moe.ouom.neriplayer.core.player.playback.LateLongFormResume
import moe.ouom.neriplayer.core.player.playback.PlaybackFadePreferencesOwner
import moe.ouom.neriplayer.core.player.playback.PlaybackFailureRecoveryOwner
import moe.ouom.neriplayer.core.player.playback.PlaybackProgressUpdates
import moe.ouom.neriplayer.core.player.playback.PlaybackResolutionFailure
import moe.ouom.neriplayer.core.player.playback.PlaybackSongPublicationPort
import moe.ouom.neriplayer.core.player.playback.ServerPlaybackRecovery
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackAttemptOwner
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackCandidateFailover
import moe.ouom.neriplayer.core.player.playback.localizedPlaybackString
import moe.ouom.neriplayer.core.player.playback.volume.PlaybackVolumeOwner
import moe.ouom.neriplayer.core.player.policy.command.PlaybackStartPlan
import moe.ouom.neriplayer.core.player.policy.command.USB_TRACK_TRANSITION_PROTECTION_FADE_DURATION_MS
import moe.ouom.neriplayer.core.player.policy.pending.resolvePendingMediaLoadEntryAction
import moe.ouom.neriplayer.core.player.policy.pending.shouldApplyResolvedMedia
import moe.ouom.neriplayer.core.player.policy.pending.shouldApplyResolvedMediaSideEffects
import moe.ouom.neriplayer.core.player.preferences.PlayerPreferencesOwner
import moe.ouom.neriplayer.core.player.prefetch.GenericUrlPrefetchOwner
import moe.ouom.neriplayer.core.player.prefetch.PlaybackDemandTracker
import moe.ouom.neriplayer.core.player.prefetch.YouTubePrefetchOwner
import moe.ouom.neriplayer.core.player.queue.state.PlayerQueueStateStore
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackProgressOwner
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusOwner
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusWriter
import moe.ouom.neriplayer.core.player.runtime.refresh.RefreshResolverSideEffects
import moe.ouom.neriplayer.core.player.runtime.source.SongUrlRetryBudget
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner
import moe.ouom.neriplayer.core.player.state.PlaybackResumeOwner
import moe.ouom.neriplayer.core.player.state.PlayerEventChannels
import moe.ouom.neriplayer.core.player.url.CachedPlaybackDescriptorSynchronizationResult
import moe.ouom.neriplayer.core.player.url.ListenTogetherStreams
import moe.ouom.neriplayer.core.player.url.PlaybackCacheDescriptors
import moe.ouom.neriplayer.core.player.url.allowsCustomCacheKey
import moe.ouom.neriplayer.core.player.url.cache.PlaybackMediaItems
import moe.ouom.neriplayer.core.player.url.mergeListenTogetherFallbackResult
import moe.ouom.neriplayer.core.player.url.playbackAudioDescription
import moe.ouom.neriplayer.core.player.url.refresh.CurrentPlaybackMediaOwner
import moe.ouom.neriplayer.core.player.url.refresh.PlaybackUrlRefreshState
import moe.ouom.neriplayer.core.player.url.refresh.PlaybackUrlRefresher
import moe.ouom.neriplayer.core.player.url.resolve.SongUrlResolver
import moe.ouom.neriplayer.core.player.url.resolve.isDirectStreamUrl
import moe.ouom.neriplayer.core.player.url.resolvePlaybackAudioInfoForListenTogetherStreamCandidate
import moe.ouom.neriplayer.core.player.watchdog.PlaybackRuntimeWatchdog
import moe.ouom.neriplayer.core.player.watchdog.PlaybackStartupWatchdog
import moe.ouom.neriplayer.data.identity.sameIdentityAs
import moe.ouom.neriplayer.data.local.audioimport.LocalAudioImportManager
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.runLocalPlaylistMutationSafely
import moe.ouom.neriplayer.data.ltw.playback.shouldShowListenTogetherPreviewClipNotice
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModLimitAnswer
import moe.ouom.neriplayer.data.model.extension.PlaybackLimit
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioInfo
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.data.model.playback.PlayerEvent
import moe.ouom.neriplayer.data.model.playback.SongUrlResult
import moe.ouom.neriplayer.platform.youtube.api.transport.extractYouTubeMusicVideoId
import moe.ouom.neriplayer.platform.youtube.api.transport.youtubeMusicThumbnailUrl

internal class SongPlaybackStart(
    private val engine: PlayerEngineHandles,
    private val runtimeSession: PlayerRuntimeSession,
    private val nowPlaying: NowPlayingStateOwner,
    private val playerPreferences: PlayerPreferencesOwner,
    private val playbackFade: PlaybackFadePreferencesOwner,
    private val playbackVolume: PlaybackVolumeOwner,
    private val queueStore: PlayerQueueStateStore,
    private val playbackStatus: PlaybackStatusOwner,
    private val playbackAttempt: PlaybackAttemptOwner,
    private val statePersistence: PlayerStatePersistence,
    private val playbackProgressOwner: PlaybackProgressOwner,
    private val playbackResume: PlaybackResumeOwner,
    private val playbackStartupWatchdog: PlaybackStartupWatchdog,
    private val playbackRuntimeWatchdog: PlaybackRuntimeWatchdog,
    private val playbackCandidates: PlaybackCandidateFailover,
    private val urlRefresh: PlaybackUrlRefreshState,
    private val currentMedia: CurrentPlaybackMediaOwner,
    private val externalLyricOutput: ExternalLyricOutputOwner,
    private val listenTogetherGate: ListenTogetherPlaybackGate,
    private val playbackDemand: PlaybackDemandTracker,
    private val youtubePrefetch: YouTubePrefetchOwner,
    private val genericUrlPrefetch: GenericUrlPrefetchOwner,
    private val dlnaPlayback: DlnaPlaybackBridge,
    private val serverRecovery: ServerPlaybackRecovery,
    private val urlRefresher: PlaybackUrlRefresher,
    private val songUrlResolver: SongUrlResolver,
    private val listenTogetherStreams: ListenTogetherStreams,
    private val playbackCacheDescriptors: PlaybackCacheDescriptors,
    private val playbackMediaItems: PlaybackMediaItems,
    private val lateLongFormResume: LateLongFormResume,
    private val mutations: SongMetadataMutations,
    private val localRepo: () -> LocalPlaylistRepository,
    private val downloads: () -> PlayerDownloadAccess,
    private val metadataPublication: SongMetadataPublication,
    private val managedStart: ManagedPlaybackStart,
    private val progressUpdates: PlaybackProgressUpdates,
    private val eventChannels: PlayerEventChannels,
    private val failureRecovery: PlaybackFailureRecoveryOwner,
    private val modGate: ModPlaybackGate,
    private val lifecycle: PlaybackLifecyclePort,
    private val songPublication: PlaybackSongPublicationPort,
    private val transportPort: SongPlaybackStartTransportPort
) {
    private val currentPlaylist get() = queueStore.snapshot().playlist
    private val currentSongFlow get() = nowPlaying.currentSong
    private val player get() = engine.player
    private val application get() = engine.application
    private val ioScope get() = runtimeSession.ioScope
    private val mainScope get() = runtimeSession.mainScope
    private val resumePlaybackRequested get() = playbackResume.resumeRequested
    private val playbackRequestToken get() = playbackAttempt.requestToken
    private val usbExclusivePlaybackEnabled get() = playerPreferences.output.usbExclusivePlaybackEnabled

    fun playAtIndex(
        index: Int,
        resumePositionMs: Long = 0L,
        useTrackTransitionFade: Boolean = false,
        commandSource: PlaybackCommandSource = PlaybackCommandSource.LOCAL,
        forceStartupProtectionFade: Boolean = false,
        startPlanOverride: PlaybackStartPlan? = null,
        startPaused: Boolean = false,
        allowRememberedLongFormPosition: Boolean =
            commandSource == PlaybackCommandSource.LOCAL
    ) {
        if (currentPlaylist.isEmpty() || index !in currentPlaylist.indices) {
            NPLogger.w("NERI-Player", "playAtIndex called with invalid index: $index")
            return
        }

        if (playbackAttempt.consecutivePlayFailures >= MAX_CONSECUTIVE_FAILURES) {
            NPLogger.e(
                "NERI-PlayerManager",
                "Too many consecutive playback failures: ${playbackAttempt.consecutivePlayFailures}"
            )
            mainScope.launch {
                PlayerFeedback.showToast(
                    context = application,
                    message = localizedPlaybackString(application, CoreCommonR.string.toast_playback_stopped)
                )
            }
            transportPort.stopPlaybackPreservingQueue(clearMediaUrl = true)
            return
        }

        val song = currentPlaylist[index]
        if (LanPlaybackBinding.playExternal(song, commandSource)) return
        urlRefresh.clearServerRecoveryPosition()
        val resolvedResumePositionMs = playbackProgressOwner.resolveRememberedStartPosition(
            song = song,
            requestedPositionMs = resumePositionMs,
            allowRememberedPosition = allowRememberedLongFormPosition
        )
        val useUsbTransitionProtection = usbExclusivePlaybackEnabled &&
            (player.isPlaying || player.playWhenReady)
        NPLogger.d(
            "NERI-PlayerManager",
                "playAtIndex: index=$index, id=${song.id}, song=${song.name}, resumePositionMs=$resolvedResumePositionMs, " +
                "transitionFade=$useTrackTransitionFade, usbTransitionProtection=" +
                "$useUsbTransitionProtection, source=$commandSource, " +
                "forceStartupProtectionFade=$forceStartupProtectionFade, " +
                "nextToken=${playbackRequestToken + 1}, stack=[${debugStackHint()}]"
        )
        playbackDemand.replace(
            cacheKey = song
                .takeUnless { LocalSongSupport.isLocalSong(it, application) || isDirectStreamUrl(it.streamUrl) }
                ?.let { playbackMediaItems.computeCacheKey(it) },
            reason = "play_at_index_request"
        )
        youtubePrefetch.kickoffPlaybackIntentWarmup(song, source = "play_at_index")
        playbackVolume.cancelPendingPauseRequest()
        val previousSong = currentSongFlow.value
        val retainCurrentAudioInfo = commandSource == PlaybackCommandSource.REMOTE_SYNC &&
            previousSong?.sameIdentityAs(song) == true
        songPublication.setCurrentSongForPlayback(song, syncLyricon = false)
        currentMedia.publishMediaUrl(null)
        if (!retainCurrentAudioInfo) {
            currentMedia.publishAudioInfo(null)
        }
        currentMedia.clearResolvedAt()
        playbackResume.updateResumeRequested(!startPaused)
        lifecycle.clearUsbExclusiveInterruptedPlaybackIntent("play_at_index")
        playbackResume.clearRestored()
        statePersistence.scheduleStatePersist(
            positionMs = resolvedResumePositionMs,
            shouldResumePlayback = !startPaused
        )
        songPublication.bumpCurrentQueueDisplayRevision()

        playbackAttempt.cancelPlayJobKeepingHandle()
        youtubePrefetch.cancelForPlaybackDemand(song, reason = "play_at_index")
        genericUrlPrefetch.cancelUnlessReusableFor(song, reason = "play_at_index")
        playbackAttempt.advanceRequestToken()
        val requestToken = playbackRequestToken
        lateLongFormResume.resumeLongFormWhenHistoryLoads(song, allowRememberedLongFormPosition, requestToken)
        BiliSponsorBlockPlaybackController.onPlaybackRequestStarted(song, requestToken)
        BiliVideoSkipPlaybackController.onPlaybackRequestStarted(song, requestToken)
        if (PlaybackMediaItemFactory.isBiliSource(song) && !listenTogetherGate.isActive()) {
            BiliVideoSkipPlaybackController.prepareActiveBiliTrackTarget(
                song = song,
                requestToken = requestToken,
                scope = ioScope
            )
        }
        PlaybackTransitionWakeLock.acquire(
            context = application,
            requestToken = requestToken,
            reason = "play_at_index"
        )
        maybeHydrateSongForPlayback(index, song, requestToken)
        urlRefresher.cancelUrlRefreshIfNotReusableForPendingLoad(
            song = song,
            resumePositionMs = resolvedResumePositionMs,
            requestGeneration = requestToken,
            commandSource = commandSource
        )
        playbackProgressOwner.clearPendingSeekPosition()
        val request = PlaybackStartRequest(
            song, requestToken, resolvedResumePositionMs, useTrackTransitionFade,
            useUsbTransitionProtection, commandSource, forceStartupProtectionFade, startPlanOverride, startPaused
        )
        if (dlnaPlayback.tryInterceptPlayAtIndex(
                song, resolvedResumePositionMs, startPaused, requestToken
            ) { mayCast(request) }
        ) return
        enterPendingMediaLoad(resolvedResumePositionMs)
        playbackAttempt.attachPlayJob(launchPlaybackResolution(request))
    }

    /** 投送时先问完再去取地址，不让放就跳到下一首 */
    private suspend fun mayCast(request: PlaybackStartRequest): Boolean {
        val asks = request.commandSource == PlaybackCommandSource.LOCAL && !request.startPaused
        val allowed = modGate.unlessRefused(request.song, asks = { asks && !isShared() }) { true } ?: false
        if (!allowed) skipRefusedSong(request)
        return allowed
    }

    private fun launchPlaybackResolution(request: PlaybackStartRequest): Job {
        val requestToken = request.requestToken
        var keepTransitionWakeLockUntilPlaybackProgress = false
        return ioScope.launch {
            try {
                val outcome = resolvePlayback(request, this) { keepTransitionWakeLockUntilPlaybackProgress = true }
                if (outcome == PlaybackResolutionOutcome.ABANDONED) return@launch
            } finally {
                if (
                    !keepTransitionWakeLockUntilPlaybackProgress ||
                    requestToken != playbackRequestToken ||
                    !resumePlaybackRequested
                ) {
                    PlaybackTransitionWakeLock.release(requestToken, "play_request_finished")
                } else {
                    NPLogger.d(
                        "NERI-PlaybackWakeLock",
                        "keep transition wake lock until position advances: token=$requestToken"
                    )
                }
            }
        }
    }

    private suspend fun resolvePlayback(
        request: PlaybackStartRequest,
        scope: CoroutineScope,
        onPlaybackStarted: () -> Unit,
    ): PlaybackResolutionOutcome {
        val song = request.song
        val requestToken = request.requestToken
        val commandSource = request.commandSource
        val localPlayback = commandSource == PlaybackCommandSource.LOCAL && !request.startPaused
        modGate.chooseQuality?.invoke(song, localPlayback && !listenTogetherGate.isActive())
        val asksMods = { localPlayback && !isShared() }
        val budget = SongUrlRetryBudget()
        val errors = ArrayList<() -> Unit>()
        val sideEffects = RefreshResolverSideEffects()
        val localResult = modGate.unlessRefused(song, asksMods) {
            songUrlResolver.resolveSongUrl(
                song = song,
                deferNeteaseAutoBiliAlternates = playerPreferences.quality.neteaseAutoSourceSwitchEnabled && localPlayback &&
                    !listenTogetherGate.isActive(),
                playbackRequestTokenOverride = requestToken,
                shouldApplyCacheMutation = {
                    shouldApplyResolvedMedia(requestToken, playbackRequestToken) && scope.isActive
                },
                sideEffects = if (modGate.asksWhenLimited) sideEffects.holdingErrors(errors) else sideEffects,
                retryBudget = budget
            )
        } ?: return skipRefusedSong(request)
        val result = mergeListenTogetherFallbackResult(
            localResult = localResult,
            listenTogetherFallback = listenTogetherStreams.listenTogetherFallbackResult(song),
            preferredQualityKey = listenTogetherStreams.listenTogetherPreferredQualityKey(song)
        )
        val limit = limitOf(result, budget)
        val answer = modGate.whenLimited(song, limit, asksMods)
        if (!shouldApplyResolvedMedia(requestToken, playbackRequestToken) || !scope.isActive) {
            NPLogger.d(
                "NERI-PlayerManager",
                "播放请求已过期，跳过本次 URL 解析结果: song=${song.name}, requestToken=$requestToken, currentToken=$playbackRequestToken, active=${scope.isActive}"
            )
            return PlaybackResolutionOutcome.ABANDONED
        }
        if (answer == ModLimitAnswer.Skip) return skipRefusedSong(request, limit)
        errors.forEach(sideEffects::emitError)
        val stops = answer == ModLimitAnswer.Stop
        if (result !is SongUrlResult.Success) return handleUnresolved(request, result, limit, stops)
        if (!stops) return startResolvedMedia(request, result, scope, onPlaybackStarted)
        withContext(Dispatchers.Main) {
            if (requestToken == playbackRequestToken) transportPort.stopPlaybackPreservingQueue(clearMediaUrl = true)
        }
        result.noticeMessage?.let { eventChannels.emitPlayerEvent(PlayerEvent.ShowNotice(it, result.noticeAction)) }
        return PlaybackResolutionOutcome.FINISHED
    }

    /** 放不了的，或者没有地址可放的 */
    private suspend fun handleUnresolved(
        request: PlaybackStartRequest, result: SongUrlResult, limit: PlaybackLimit?, stops: Boolean
    ): PlaybackResolutionOutcome {
        val song = request.song
        val requestToken = request.requestToken
        val resolvedResumePositionMs = request.resolvedResumePositionMs
        val commandSource = request.commandSource
        when (result) {
            is SongUrlResult.Success -> Unit
            SongUrlResult.WaitingForAuthoritativeStream -> {
                withContext(Dispatchers.Main) {
                    transportPort.stopCurrentPlaybackForListenTogetherAwaitingStream()
                }
                NPLogger.d(
                    "NERI-PlayerManager",
                    "Waiting for authoritative listen-together stream: song=${song.name}, stableKey=${song.listenTogetherStableKeyOrNull()}"
                )
                statePersistence.scheduleStatePersist(
                    positionMs = resolvedResumePositionMs,
                    shouldResumePlayback = true
                )
            }
            is SongUrlResult.RequiresLogin -> {
                if (
                    listenTogetherGate.shouldAwaitSharedStreamFallback(
                        song = song,
                        localResolutionRequiresSharedStream = true
                    )
                ) {
                    withContext(Dispatchers.Main) {
                        transportPort.stopCurrentPlaybackForListenTogetherAwaitingStream()
                    }
                    statePersistence.scheduleStatePersist(
                        positionMs = resolvedResumePositionMs,
                        shouldResumePlayback = true
                    )
                    return PlaybackResolutionOutcome.ABANDONED
                }
                withContext(Dispatchers.Main) {
                    failureRecovery.onResolutionFailure(
                        requestToken = requestToken,
                        failure = PlaybackResolutionFailure.LOGIN_REQUIRED,
                        commandSource = commandSource,
                        limit = limit,
                        stops = stops
                    )
                }
            }
            is SongUrlResult.Failure -> {
                if (serverRecovery.preserveServerPlaybackForRetry(song, resolvedResumePositionMs, requestToken)) {
                    return PlaybackResolutionOutcome.ABANDONED
                }
                if (
                    listenTogetherGate.shouldAwaitSharedStreamFallback(
                        song = song,
                        localResolutionRequiresSharedStream = true
                    )
                ) {
                    withContext(Dispatchers.Main) {
                        transportPort.stopCurrentPlaybackForListenTogetherAwaitingStream()
                    }
                    statePersistence.scheduleStatePersist(
                        positionMs = resolvedResumePositionMs,
                        shouldResumePlayback = true
                    )
                    return PlaybackResolutionOutcome.ABANDONED
                }
                withContext(Dispatchers.Main) {
                    failureRecovery.onResolutionFailure(
                        requestToken = requestToken,
                        failure = PlaybackResolutionFailure.URL_UNAVAILABLE,
                        commandSource = commandSource,
                        limit = limit,
                        stops = stops
                    )
                }
            }
        }
        return PlaybackResolutionOutcome.FINISHED
    }

    /** 和别人一起听时放什么是大家的事，不问模组 */
    private fun isShared() = LanPlaybackBinding.active || listenTogetherGate.isActive()

    private suspend fun skipRefusedSong(request: PlaybackStartRequest, limit: PlaybackLimit? = null): PlaybackResolutionOutcome {
        withContext(Dispatchers.Main) {
            if (request.requestToken != playbackRequestToken) return@withContext
            modGate.skip(request.song, currentPlaylist, request.requestToken) { wholeQueue ->
                failureRecovery.onRefused(request.requestToken, request.commandSource, wholeQueue, limit?.takeIf { it.kind == PlaybackLimit.Kind.Refused })
                playbackRequestToken
            }
        }
        return PlaybackResolutionOutcome.FINISHED
    }

    private suspend fun startResolvedMedia(
        request: PlaybackStartRequest,
        result: SongUrlResult.Success,
        scope: CoroutineScope,
        onPlaybackStarted: () -> Unit,
    ): PlaybackResolutionOutcome {
        val song = request.song
        val requestToken = request.requestToken
        val resolvedResumePositionMs = request.resolvedResumePositionMs
        val useUsbTransitionProtection = request.useUsbTransitionProtection
        if (!shouldApplyResolvedMedia(requestToken, playbackRequestToken) || !scope.isActive) {
            NPLogger.d(
                "NERI-PlayerManager",
                "播放请求已过期，跳过媒体项装载: song=${song.name}, requestToken=$requestToken, currentToken=$playbackRequestToken, active=${scope.isActive}"
            )
            return PlaybackResolutionOutcome.ABANDONED
        }

        playbackVolume.fadeOutCurrentPlaybackIfNeeded(
            enabled = request.useTrackTransitionFade || useUsbTransitionProtection,
            fadeOutDurationMs = if (useUsbTransitionProtection) {
                USB_TRACK_TRANSITION_PROTECTION_FADE_DURATION_MS
            } else {
                playbackFade.current.crossfadeOutDurationMs
            }
        )
        if (!shouldApplyResolvedMedia(requestToken, playbackRequestToken) || !scope.isActive) {
            NPLogger.d("NERI-PlayerManager", "播放请求在淡出期间过期: id=${song.id}, requestToken=$requestToken, currentToken=$playbackRequestToken")
            return PlaybackResolutionOutcome.ABANDONED
        }

        var appliedResolvedMedia = false
        var switchedToAuthoritativeStreamWait = false
        withContext(Dispatchers.Main) {
            if (!shouldApplyResolvedMediaSideEffects(
                    requestGeneration = requestToken,
                    currentRequestGeneration = playbackRequestToken,
                    requestActive = true
                )
            ) {
                return@withContext
            }
            if (
                listenTogetherGate.shouldAwaitSharedStreamFallback(
                    song = song,
                    localResolutionRequiresSharedStream = result.isPreviewClip
                )
            ) {
                switchedToAuthoritativeStreamWait = true
                transportPort.stopCurrentPlaybackForListenTogetherAwaitingStream()
                return@withContext
            }
            publishResolvedMediaNotice(song, result)
            val cacheKey = result.cacheKeyOverride ?: playbackMediaItems.computeCacheKey(song)
            playbackDemand.replace(
                cacheKey = cacheKey.takeUnless {
                    LocalSongSupport.isLocalSong(song, application) || isDirectStreamUrl(song.streamUrl)
                },
                reason = "play_at_index_resolved"
            )
            val candidate = prepareResolvedCandidate(request, result, cacheKey)
            if (!shouldApplyResolvedMediaSideEffects(
                    requestGeneration = requestToken,
                    currentRequestGeneration = playbackRequestToken,
                    requestActive = isActive
                )
            ) {
                return@withContext
            }
            val mediaItem = playbackMediaItems.buildMediaItem(
                currentSongFlow.value ?: song,
                candidate.url,
                cacheKey,
                candidate.mimeType,
                allowCustomCacheKey = candidate.cacheSynchronization.allowsCustomCacheKey()
            )
            externalLyricOutput.syncLyriconSong(currentSongFlow.value ?: song)
            currentMedia.publishMediaUrl(candidate.url)
            currentMedia.publishAudioInfo(candidate.audioInfo)
            lifecycle.updateAudioOffloadPreferences("resolved_stream_source")
            currentMedia.markResolvedAt(SystemClock.elapsedRealtime(), result.expiresAtMs)
            statePersistence.scheduleStatePersist(
                positionMs = resolvedResumePositionMs,
                shouldResumePlayback = !request.startPaused
            )
            prepareResolvedMedia(request, mediaItem, candidate.url, onPlaybackStarted)
            appliedResolvedMedia = true
        }
        if (switchedToAuthoritativeStreamWait) {
            statePersistence.scheduleStatePersist(
                positionMs = resolvedResumePositionMs,
                shouldResumePlayback = true
            )
            return PlaybackResolutionOutcome.ABANDONED
        }
        if (!appliedResolvedMedia) {
            NPLogger.d("NERI-PlayerManager", "播放请求在装载前过期: id=${song.id}, requestToken=$requestToken, currentToken=$playbackRequestToken")
            return PlaybackResolutionOutcome.ABANDONED
        }
        maybeWarmNextYouTubeMusicAfterCurrentResolved()
        return PlaybackResolutionOutcome.FINISHED
    }

    private suspend fun prepareResolvedCandidate(
        request: PlaybackStartRequest,
        result: SongUrlResult.Success,
        cacheKey: String,
    ): ResolvedPlaybackCandidate {
        playbackCandidates.configure(
            result,
            request.resolvedResumePositionMs,
            request.commandSource
        )
        val selectedCandidate = playbackAttempt.currentCandidate()
        val selectedUrl = selectedCandidate?.url ?: result.url
        val selectedAudioInfo = resolvePlaybackAudioInfoForListenTogetherStreamCandidate(
            candidate = selectedCandidate,
            resolvedAudioInfo = result.audioInfo,
            existingAudioInfo = currentMedia.audioInfo.value
        )
        val selectedMimeType = selectedCandidate?.mimeType ?: result.mimeType
        val selectedExpectedContentLength =
            selectedCandidate?.expectedContentLength ?: result.expectedContentLength
        val selectedRepresentationIdentity =
            selectedCandidate?.representationIdentity ?: result.representationIdentity
        val cacheSynchronization = playbackCacheDescriptors.synchronizeCachedPlaybackDescriptor(
            cacheKey = cacheKey,
            ownerSong = request.song,
            audioInfo = selectedAudioInfo,
            expectedContentLength = selectedExpectedContentLength,
            representationIdentity = selectedRepresentationIdentity,
            shouldApplyMutation = {
                shouldApplyResolvedMediaSideEffects(
                    requestGeneration = request.requestToken,
                    currentRequestGeneration = playbackRequestToken,
                    requestActive = true
                )
            }
        )
        NPLogger.i(
            "NERI-PlayerManager",
            "playback media resolved: token=${request.requestToken}, id=${request.song.id}, song=${request.song.name}, " +
                "audio=${playbackAudioDescription(selectedAudioInfo)}, mime=$selectedMimeType, preview=${result.isPreviewClip}, " +
                "candidates=${playbackAttempt.candidates.size}, contentLength=$selectedExpectedContentLength, " +
                "cacheKey=$cacheKey, cacheSync=$cacheSynchronization, url=${playbackLogReference(selectedUrl)}, " +
                "elapsedMs=${SystemClock.elapsedRealtime() - request.startedAtMs}"
        )
        return ResolvedPlaybackCandidate(selectedUrl, selectedMimeType, selectedAudioInfo, cacheSynchronization)
    }

    private fun publishResolvedMediaNotice(song: SongItem, result: SongUrlResult.Success) {
        result.noticeMessage?.let { message ->
            if (shouldShowListenTogetherPreviewClipNotice(
                    isPreviewClip = result.isPreviewClip,
                    listenerAudioLinkSharingActive =
                        listenTogetherGate.isAudioLinkFallbackEnabled(),
                    controllerLinkConfirmedUnavailable =
                        listenTogetherGate.isAuthoritativeStreamConfirmedUnavailable(song)
                )
            ) {
                val event = PlayerEvent.ShowNotice(message, result.noticeAction)
                ioScope.launch { eventChannels.emitPlayerEvent(event) }
            }
        }
        playbackProgressOwner.maybeUpdateSongDuration(song, result.durationMs ?: 0L)
    }

    private fun prepareResolvedMedia(
        request: PlaybackStartRequest,
        mediaItem: MediaItem,
        selectedUrl: String,
        onPlaybackStarted: () -> Unit,
    ) {
        val startPlan = request.startPlanOverride ?: managedStart.resolveCurrentPlaybackStartPlan(
            useTrackTransitionFade = request.useTrackTransitionFade,
            useUsbTransitionProtection = request.useUsbTransitionProtection,
            forceStartupProtectionFade = request.forceStartupProtectionFade &&
                request.resolvedResumePositionMs > 0L
        )
        managedStart.preparePlayerForManagedStart(startPlan)
        playbackAttempt.resetTrackEndDeduplication()
        runtimeSession.playbackTransportOwner.applyWakeModeForUrl(selectedUrl)
        player.setMediaItem(mediaItem)
        playbackAttempt.markMediaLoaded(request.requestToken)
        managedStart.syncExoRepeatMode()
        val startPositionMs = playbackProgressOwner.pendingSeekPositionOrNull()
            ?: request.resolvedResumePositionMs
        if (startPositionMs > 0L) {
            player.seekTo(startPositionMs)
            playbackStatus.publishPosition(PlaybackStatusWriter.PLAYBACK_CONTROL, startPositionMs)
        }
        playbackAttempt.resetProgressBaseline(startPositionMs)
        playbackProgressOwner.clearPendingSeekPosition()
        player.prepare()
        NPLogger.d(
            "NERI-PlayerManager",
            "player prepare: token=${request.requestToken}, startPositionMs=$startPositionMs, autoPlay=$resumePlaybackRequested"
        )
        if (resumePlaybackRequested) {
            managedStart.startPlayerPlaybackWithFade(startPlan)
            progressUpdates.startProgressUpdates()
            playbackStartupWatchdog.schedule(reason = "media_resolved")
            onPlaybackStarted()
        } else {
            player.playWhenReady = false
            player.pause()
        }
    }

    @VisibleForTesting
    fun maybeHydrateSongForPlayback(
        index: Int,
        song: SongItem,
        requestToken: Long
    ) {
        if (PlaybackMediaItemFactory.isYouTubeSource(song) && song.coverUrl.isNullOrBlank() && song.customCoverUrl.isNullOrBlank()) {
            val videoId = extractYouTubeMusicVideoId(song.mediaUri).orEmpty()
            if (videoId.isNotBlank()) {
                val thumbnailUrl = youtubeMusicThumbnailUrl(videoId)
                metadataPublication.hydrateSongMetadataImpl(
                    originalSong = song,
                    updatedSong = song.copy(
                        coverUrl = thumbnailUrl,
                        originalCoverUrl = song.originalCoverUrl ?: thumbnailUrl
                    )
                )
            }
            return
        }
        if (!LocalSongSupport.isLocalSong(song, application)) {
            return
        }

        val currentSongAtRequest = currentSongFlow.value?.takeIf { it.sameIdentityAs(song) }
        ioScope.launch {
            val isPublishedManagedDownload = downloads().hasDownloadedSongCached(song)
            // 目录和 URI 线索只决定是否做轻量文本补全，不代表下载已经完成
            val isManagedDownloadSource = isPublishedManagedDownload ||
                downloads().isLikelyManagedDownloadSongFast(application, song)
            // 已发布下载的标题和封面来自目录索引，来源线索命中时也只补侧载文本
            // 避免 TagLib 读取整段音频和内嵌歌词抢占歌词快路径
            val hydratedSong = if (isManagedDownloadSource) {
                LocalAudioImportManager.hydrateLocalSongTextMetadata(
                    context = application,
                    song = song,
                    resolveCoverFallback = false,
                    includeEmbeddedFallback = false
                )
            } else {
                LocalAudioImportManager.hydrateLocalSongMetadata(application, song)
            }
            if (hydratedSong == song) {
                return@launch
            }

            withContext(Dispatchers.Main) {
                if (requestToken != playbackRequestToken) return@withContext
                publishHydratedLocalPlaybackSong(index, song, hydratedSong, currentSongAtRequest, requestToken)
            }
        }
    }

    private suspend fun publishHydratedLocalPlaybackSong(
        index: Int,
        originalSong: SongItem,
        hydratedSong: SongItem,
        currentSongAtRequest: SongItem?,
        requestToken: Long
    ) = mutations.runSongMetadataMutation {
        val applied = withContext(Dispatchers.Main.immediate) publish@{
            val currentSong = currentSongFlow.value?.takeIf { it.sameIdentityAs(originalSong) }
            if (requestToken != playbackRequestToken || currentSong !== currentSongAtRequest) {
                return@publish false
            }
            // 队列保留同值新快照的引用，明确保存后也不能让旧读取重新覆盖
            val updated = queueStore.updatePlaylist { playlist ->
                if (playlist.getOrNull(index) !== originalSong) return@updatePlaylist null
                playlist.toMutableList().also { it[index] = hydratedSong }
            } ?: return@publish false
            if (currentSong != null) {
                songPublication.setCurrentSongForPlayback(updated.playlist[index], syncLyricon = false)
            }
            true
        }
        if (!applied) return@runSongMetadataMutation

        runLocalPlaylistMutationSafely("hydratePlaybackSongMetadata") {
            localRepo().updateSongMetadata(originalSong, hydratedSong)
        }
        statePersistence.scheduleStatePersist()
    }

    private fun enterPendingMediaLoad(requestedPositionMs: Long) {
        val action = resolvePendingMediaLoadEntryAction(requestedPositionMs)
        playbackStartupWatchdog.cancel(reason = "pending_media_load")
        playbackRuntimeWatchdog.reset(reason = "pending_media_load")
        playbackCandidates.clear()
        playbackAttempt.beginMediaLoad(action.positionMs)
        if (action.stopProgressUpdates) progressUpdates.stopProgressUpdatesImpl()
        playbackVolume.cancelVolumeFade(resetToFull = true)
        if (action.stopPlayer) runCatching { player.stop() }
        if (action.clearMediaItems) runCatching { player.clearMediaItems() }
        playbackStatus.publishPlaying(PlaybackStatusWriter.PLAYBACK_CONTROL, action.isPlaying)
        nowPlaying.publishPlayWhenReady(action.playWhenReady)
        nowPlaying.publishPlayerPlaybackState(action.playbackState)
        playbackStatus.publishPosition(PlaybackStatusWriter.PLAYBACK_CONTROL, action.positionMs)
    }

    private fun maybeWarmNextYouTubeMusicAfterCurrentResolved() {
        val currentSong = currentSongFlow.value ?: return
        if (!PlaybackMediaItemFactory.isYouTubeSource(currentSong) || currentMedia.resolvedAtMs <= 0) {
            return
        }
        val nextStartIndex = queueStore.snapshot().currentIndex + 1
        if (nextStartIndex !in currentPlaylist.indices) {
            return
        }
        youtubePrefetch.prefetchQueueWindow(
            playlist = currentPlaylist,
            startIndex = nextStartIndex,
            source = "after_current_resolved"
        )
    }
}

private enum class PlaybackResolutionOutcome { FINISHED, ABANDONED }

private class ResolvedPlaybackCandidate(
    val url: String,
    val mimeType: String?,
    val audioInfo: PlaybackAudioInfo?,
    val cacheSynchronization: CachedPlaybackDescriptorSynchronizationResult,
)

private class PlaybackStartRequest(
    val song: SongItem,
    val requestToken: Long,
    val resolvedResumePositionMs: Long,
    val useTrackTransitionFade: Boolean,
    val useUsbTransitionProtection: Boolean,
    val commandSource: PlaybackCommandSource,
    val forceStartupProtectionFade: Boolean,
    val startPlanOverride: PlaybackStartPlan?,
    val startPaused: Boolean,
) {
    val startedAtMs = SystemClock.elapsedRealtime()
}

internal interface SongPlaybackStartTransportPort {
    fun stopPlaybackPreservingQueue(clearMediaUrl: Boolean)
    fun stopCurrentPlaybackForListenTogetherAwaitingStream()
}
