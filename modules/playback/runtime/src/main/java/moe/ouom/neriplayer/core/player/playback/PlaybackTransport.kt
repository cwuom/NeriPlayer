@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.playback

import android.os.SystemClock
import androidx.media3.common.Player
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.logging.playbackLogReference
import moe.ouom.neriplayer.core.player.MEDIA_URL_STALE_MS
import moe.ouom.neriplayer.core.player.audio.wake.PlaybackTransitionWakeLock
import moe.ouom.neriplayer.core.player.debug.debugStackHint
import moe.ouom.neriplayer.core.player.debug.playbackStateName
import moe.ouom.neriplayer.core.player.dlna.playback.DlnaPlaybackBridge
import moe.ouom.neriplayer.core.player.lan.LanPlaybackBinding
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerRuntimeSession
import moe.ouom.neriplayer.core.player.ltw.ListenTogetherPlaybackGate
import moe.ouom.neriplayer.core.player.network.PlaybackNetworkResumeOwner
import moe.ouom.neriplayer.core.player.persistence.PlayerStatePersistence
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackAttemptOwner
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackCandidateFailover
import moe.ouom.neriplayer.core.player.playback.start.ManagedPlaybackStart
import moe.ouom.neriplayer.core.player.playback.start.PlaybackCommandGuardPort
import moe.ouom.neriplayer.core.player.playback.start.PlaybackLifecyclePort
import moe.ouom.neriplayer.core.player.playback.start.SongPlaybackStart
import moe.ouom.neriplayer.core.player.playback.start.emitPlaybackCommand
import moe.ouom.neriplayer.core.player.playback.volume.PlaybackVolumeOwner
import moe.ouom.neriplayer.core.player.playback.volume.shouldDeferAudioRouteMuteRestore
import moe.ouom.neriplayer.core.player.policy.command.resolveNoFadePlaybackStartPlan
import moe.ouom.neriplayer.core.player.policy.command.resolvePauseVolumePlan
import moe.ouom.neriplayer.core.player.policy.command.resolvePlaybackContinuationStartPlan
import moe.ouom.neriplayer.core.player.policy.command.shouldPausePlaybackWhenToggling
import moe.ouom.neriplayer.core.player.policy.command.shouldShowPauseButtonForPlaybackControls
import moe.ouom.neriplayer.core.player.policy.pending.resolvePendingPauseAction
import moe.ouom.neriplayer.core.player.policy.pending.resolvePendingPlayAction
import moe.ouom.neriplayer.core.player.preferences.PlayerPreferencesOwner
import moe.ouom.neriplayer.core.player.prefetch.PlaybackDemandTracker
import moe.ouom.neriplayer.core.player.prefetch.YouTubePrefetchOwner
import moe.ouom.neriplayer.core.player.queue.state.PlayerQueueStateStore
import moe.ouom.neriplayer.core.player.resolver.youtube.YouTubeSeekRefreshPolicy
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackProgressOwner
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusOwner
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusWriter
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner
import moe.ouom.neriplayer.core.player.state.PlaybackResumeOwner
import moe.ouom.neriplayer.core.player.state.PlayerEventChannels
import moe.ouom.neriplayer.core.player.url.refresh.CurrentPlaybackMediaOwner
import moe.ouom.neriplayer.core.player.url.refresh.PlaybackUrlRefreshState
import moe.ouom.neriplayer.core.player.url.refresh.PlaybackUrlRefresher
import moe.ouom.neriplayer.core.player.usb.path.UsbExclusiveAudioPathTracker
import moe.ouom.neriplayer.core.player.watchdog.PlaybackStartupWatchdog
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.data.model.playback.usb.UsbExclusiveAudioPathState
import moe.ouom.neriplayer.lyrics.lyricon.LyriconManager

internal class PlaybackTransport(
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
    private val playbackCandidates: PlaybackCandidateFailover,
    private val urlRefresh: PlaybackUrlRefreshState,
    private val currentMedia: CurrentPlaybackMediaOwner,
    private val listenTogetherGate: ListenTogetherPlaybackGate,
    private val playbackDemand: PlaybackDemandTracker,
    private val youtubePrefetch: YouTubePrefetchOwner,
    private val dlnaPlayback: DlnaPlaybackBridge,
    private val serverRecovery: ServerPlaybackRecovery,
    private val urlRefresher: PlaybackUrlRefresher,
    private val managedStart: ManagedPlaybackStart,
    private val progressUpdates: PlaybackProgressUpdates,
    private val songPlaybackStart: SongPlaybackStart,
    private val eventChannels: PlayerEventChannels,
    private val lifecycle: PlaybackLifecyclePort,
    private val commandGuard: PlaybackCommandGuardPort,
    private val songPublication: PlaybackSongPublicationPort
) {
    private val currentPlaylist get() = queueStore.snapshot().playlist
    private val currentIndex get() = queueStore.snapshot().currentIndex
    private val currentSongFlow get() = nowPlaying.currentSong
    private val playbackPositionFlow get() = playbackStatus.positionMs
    private val playbackDurationFlow get() = playbackProgressOwner.duration
    private val player get() = engine.player
    private val initialized get() = engine.initialized
    private val application get() = engine.application
    private val ioScope get() = runtimeSession.ioScope
    private val resumePlaybackRequested get() = playbackResume.resumeRequested
    private val playbackRequestToken get() = playbackAttempt.requestToken
    private val usbExclusivePlaybackEnabled get() = playerPreferences.output.usbExclusivePlaybackEnabled
    private val playbackStatsOwner get() = runtimeSession.playbackStatsOwner

    fun pauseForAudioRouteLoss(reason: String) {
        if (moe.ouom.neriplayer.core.player.dlna.session.DlnaCastManager.isCastingActive()) return
        if (listenTogetherGate.shouldMuteListenerForAudioRouteLoss()) {
            NPLogger.d(
                "NERI-PlayerManager",
                "pauseForAudioRouteLoss(): keep Listen Together listener playing silently, reason=$reason, currentSong=${currentSongFlow.value?.name}"
            )
            return
        }
        nowPlaying.publishPlayWhenReady(false)
        playbackStatus.publishPlaying(PlaybackStatusWriter.PLAYBACK_CONTROL, false)
        if (playerPreferences.lyricOutput.lyriconEnabled) {
            LyriconManager.setPlaybackState(false)
        }
        nowPlaying.publishPlaybackControlPlaying(
            shouldShowPauseButtonForPlaybackControls(
                resumePlaybackRequested = resumePlaybackRequested,
                pendingPauseJobActive = playbackVolume.isPendingPauseActive()
            )
        )
        pauseImpl(
            forcePersist = false,
            commandSource = PlaybackCommandSource.LOCAL,
            allowFadeOut = false,
            preserveMutedVolume = true,
            debugReason = "audio_route_loss:$reason",
            flushPlayerOutput = true,
        )
    }

    /** 大屏可能还在等歌单加载。耳机没了就作废这次点播，否则加载完会从扬声器响起来。投屏时声音不从这台设备出来 */
    fun dropWaitingPlayback() {
        if (moe.ouom.neriplayer.core.player.dlna.session.DlnaCastManager.isCastingActive()) return
        eventChannels.noteControl(PlaybackCommandSource.LOCAL)
    }

    private fun persistPausedPlaybackState(
        forcePersist: Boolean,
        positionMs: Long,
        shouldResumePlayback: Boolean,
        reason: String
    ) {
        if (!forcePersist) {
            statePersistence.scheduleStatePersist(
                positionMs = positionMs,
                shouldResumePlayback = shouldResumePlayback
            )
            return
        }
        val request = statePersistence.prepareStatePersist(positionMs, shouldResumePlayback) ?: return
        ioScope.launch {
            try {
                runCatching { playbackStatsOwner.drainBlocking(reason, writesEnabled = initialized) }
                    .onFailure { error ->
                        NPLogger.w(
                            "NERI-PlayerManager",
                            "pause persistence could not drain playback stats: reason=$reason",
                            error
                        )
                    }
                statePersistence.persistStateNow(request, reason)
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                NPLogger.w(
                    "NERI-PlayerManager",
                    "pause persistence failed: reason=$reason",
                    error
                )
            }
        }
    }

    fun playImpl(
        commandSource: PlaybackCommandSource = PlaybackCommandSource.LOCAL,
        bypassLoudVolumeWarning: Boolean = false,
        allowFadeIn: Boolean = true,
        resumePositionOverrideMs: Long? = null
    ) {
        lifecycle.ensureInitialized()
        if (!initialized) return
        if (LanPlaybackBinding.route("PLAY_PAUSE", commandSource)) return
        if (commandSource == PlaybackCommandSource.LOCAL && listenTogetherGate.requestSafetyPauseResume()) {
            return
        }
        if (commandSource == PlaybackCommandSource.LOCAL && commandGuard.shouldBlockLocalRoomControl(commandSource)) return
        if (commandGuard.requestUsbExclusiveLoudPlaybackConfirmation(
                commandSource = commandSource,
                bypassWarning = bypassLoudVolumeWarning,
                continuePlayback = {
                    playImpl(
                        commandSource = commandSource,
                        bypassLoudVolumeWarning = true,
                        allowFadeIn = allowFadeIn,
                        resumePositionOverrideMs = resumePositionOverrideMs
                    )
                }
            )
        ) {
            return
        }
        if (playbackAttempt.isPendingMediaLoadActive() && playbackAttempt.isPlayJobActive()) {
            resumePendingMediaLoad(commandSource)
            return
        }
        val resumeVolumeFromPendingPause = if (
            playbackVolume.isPendingPauseActive() &&
            engine.isPlayerInitialized()
        ) {
            runCatching { player.volume.coerceIn(0f, 1f) }.getOrNull()
        } else {
            null
        }
        playbackVolume.cancelPendingPauseRequest(resetVolumeToFull = resumeVolumeFromPendingPause == null)
        playbackResume.allowAutoResumeForSession()
        PlaybackNetworkResumeOwner.disarm("play")
        playbackResume.updateResumeRequested(true)
        if (!usbExclusivePlaybackEnabled) {
            lifecycle.clearUsbExclusiveInterruptedPlaybackIntent("manual_play")
        }
        if (dlnaPlayback.tryInterceptPlay(commandSource)) return
        val song = currentSongFlow.value
        val preparedInPlayer = managedStart.isPreparedInPlayer()
        NPLogger.d(
            "NERI-PlayerManager",
            "play requested: source=$commandSource, prepared=$preparedInPlayer, queueSize=${currentPlaylist.size}, currentIndex=$currentIndex, song=${song?.name}, stack=[${debugStackHint()}]"
        )
        if (preparedInPlayer && song != null && !LocalSongSupport.isLocalSong(song, application)) {
            val url = currentMedia.mediaUrl.value
            if (!url.isNullOrBlank()) {
                if (
                    currentMedia.isStale(SystemClock.elapsedRealtime(), MEDIA_URL_STALE_MS) ||
                    YouTubeSeekRefreshPolicy.shouldRefreshUrlBeforeResume(song, url)
                ) {
                    urlRefresher.refreshCurrentSongUrlImpl(
                        resumePositionMs = player.currentPosition,
                        allowFallback = false,
                        reason = "stale_resume",
                        bypassCooldown = true,
                        resumedPlaybackCommandSource = commandSource
                    )
                    return
                }
            }
        }
        when {
            preparedInPlayer -> {
                resumePreparedPlayback(commandSource, allowFadeIn, resumeVolumeFromPendingPause)
            }
            currentPlaylist.isNotEmpty() && currentIndex != -1 -> {
                val manualResumeDecision = serverRecovery.resolveManualResumeWithServerRecovery(song, preparedInPlayer)
                val resumePositionMs = resumePositionOverrideMs ?: manualResumeDecision.resumePositionMs
                songPlaybackStart.playAtIndex(
                    currentIndex,
                    resumePositionMs = resumePositionMs,
                    commandSource = commandSource,
                    forceStartupProtectionFade = manualResumeDecision.forceStartupProtectionFade,
                    startPlanOverride = if (allowFadeIn) null else resolveNoFadePlaybackStartPlan(),
                    allowRememberedLongFormPosition = resumePositionOverrideMs == null &&
                        commandSource == PlaybackCommandSource.LOCAL
                )
                eventChannels.emitPlaybackCommand(
                    type = "PLAY",
                    source = commandSource,
                    positionMs = resumePositionMs,
                    currentIndex = currentIndex
                )
            }
            currentPlaylist.isNotEmpty() -> {
                songPlaybackStart.playAtIndex(
                    index = 0,
                    commandSource = commandSource,
                    startPlanOverride = if (allowFadeIn) null else resolveNoFadePlaybackStartPlan()
                )
                eventChannels.emitPlaybackCommand(
                    type = "PLAY",
                    source = commandSource,
                    positionMs = 0L,
                    currentIndex = 0
                )
            }
            else -> NPLogger.w("NERI-PlayerManager", "play ignored: queue is empty, source=$commandSource")
        }
    }

    private fun resumePendingMediaLoad(commandSource: PlaybackCommandSource) {
        val action = resolvePendingPlayAction(pendingLoadActive = true)
        NPLogger.d("NERI-PlayerManager", "play requested while media is loading: source=$commandSource, token=$playbackRequestToken")
        playbackVolume.cancelPendingPauseRequest(resetVolumeToFull = true)
        playbackResume.allowAutoResumeForSession()
        playbackResume.updateResumeRequested(action.resumePlaybackRequested)
        statePersistence.scheduleStatePersist(
            positionMs = playbackPositionFlow.value,
            shouldResumePlayback = true
        )
        eventChannels.emitPlaybackCommand(
            type = "PLAY",
            source = commandSource,
            positionMs = playbackPositionFlow.value,
            currentIndex = currentIndex
        )
    }

    private fun resumePreparedPlayback(
        commandSource: PlaybackCommandSource,
        allowFadeIn: Boolean,
        resumeVolumeFromPendingPause: Float?,
    ) {
        managedStart.syncExoRepeatMode()
        managedStart.startPlayerPlaybackWithFade(
            if (allowFadeIn) {
                resolvePlaybackContinuationStartPlan(
                    plan = managedStart.resolveCurrentPlaybackStartPlan(),
                    currentVolume = resumeVolumeFromPendingPause
                )
            } else {
                resolveNoFadePlaybackStartPlan()
            }
        )
        val resumePositionMs = player.currentPosition.coerceAtLeast(0L)
        playbackStatus.publishPosition(PlaybackStatusWriter.PLAYBACK_CONTROL, resumePositionMs)
        playbackAttempt.resetProgressBaseline(resumePositionMs)
        progressUpdates.startProgressUpdates()
        playbackStartupWatchdog.schedule(reason = "manual_resume_prepared")
        statePersistence.scheduleStatePersist(
            positionMs = resumePositionMs,
            shouldResumePlayback = true
        )
        eventChannels.emitPlaybackCommand(
            type = "PLAY",
            source = commandSource,
            positionMs = resumePositionMs,
            currentIndex = currentIndex
        )
    }

    fun pauseImpl(
        forcePersist: Boolean = false,
        commandSource: PlaybackCommandSource = PlaybackCommandSource.LOCAL,
        allowFadeOut: Boolean = true,
        preserveMutedVolume: Boolean = false,
        debugReason: String = "pause_internal",
        flushPlayerOutput: Boolean = false,
    ) {
        lifecycle.ensureInitialized()
        if (!initialized) return
        if (LanPlaybackBinding.safetyPause(commandSource)) return
        if (LanPlaybackBinding.route("PAUSE", commandSource)) return
        val internalUsbTransition = debugReason.startsWith("usb_toggle_")
        if (!internalUsbTransition && commandGuard.shouldBlockLocalRoomControl(commandSource)) return
        playbackResume.clearRestored()
        if (dlnaPlayback.tryInterceptPause(commandSource, debugReason)) return
        if (playbackAttempt.isPendingMediaLoadActive()) {
            pausePendingMediaLoad(forcePersist, commandSource, debugReason, flushPlayerOutput, internalUsbTransition)
            return
        }
        NPLogger.d(
            "NERI-PlayerManager",
            "pause requested: forcePersist=$forcePersist, source=$commandSource, allowFadeOut=$allowFadeOut, preserveMutedVolume=$preserveMutedVolume, reason=$debugReason, currentSong=${currentSongFlow.value?.name}, isPlaying=${player.isPlaying}, playWhenReady=${player.playWhenReady}, stack=[${debugStackHint()}]"
        )
        playbackVolume.cancelPendingPauseRequest()
        playbackStartupWatchdog.cancel(reason = debugReason)
        playbackResume.updateResumeRequested(false)
        PlaybackTransitionWakeLock.release(playbackRequestToken, "pause:$debugReason")
        if (!internalUsbTransition) {
            lifecycle.clearUsbExclusiveInterruptedPlaybackIntent("pause:$debugReason")
        }
        playbackAttempt.advanceRequestToken()
        playbackAttempt.cancelPlayJob()
        val effectiveAllowFadeOut = allowFadeOut && !shouldBypassUsbExclusivePauseFade(debugReason)
        val pauseVolumePlan = resolvePauseVolumePlan(
            allowFadeOut = effectiveAllowFadeOut,
            preserveMutedVolume = preserveMutedVolume,
            playbackFadeInEnabled = playbackFade.current.fadeInEnabled,
            playbackFadeOutDurationMs = playbackFade.current.fadeOutDurationMs,
            isPlayerInitialized = engine.isPlayerInitialized()
        )
        if (pauseVolumePlan.shouldFadeOut) {
            val scheduledPauseToken = playbackRequestToken
            playbackVolume.schedulePauseAfterFadeOut {
                playbackVolume.fadeOutCurrentPlaybackIfNeeded(
                    enabled = true,
                    fadeOutDurationMs = playbackFade.current.fadeOutDurationMs
                )
                if (scheduledPauseToken != playbackRequestToken) {
                    NPLogger.d(
                        "NERI-PlayerManager",
                        "暂停请求已过期，跳过淡出后的暂停: requestToken=$scheduledPauseToken, currentToken=$playbackRequestToken"
                    )
                    return@schedulePauseAfterFadeOut
                }
                pauseInternal(
                    forcePersist = forcePersist,
                    resetVolumeBeforePause = pauseVolumePlan.resetVolumeBeforePause,
                    restoreVolumeAfterPause = pauseVolumePlan.restoreVolumeAfterPause,
                    debugReason = debugReason,
                    flushPlayerOutput = flushPlayerOutput,
                )
            }
        } else {
            pauseInternal(
                forcePersist = forcePersist,
                resetVolumeBeforePause = pauseVolumePlan.resetVolumeBeforePause,
                restoreVolumeAfterPause = pauseVolumePlan.restoreVolumeAfterPause,
                debugReason = debugReason,
                flushPlayerOutput = flushPlayerOutput,
            )
        }
        eventChannels.emitPlaybackCommand(
            type = "PAUSE",
            source = commandSource,
            positionMs = playbackPositionFlow.value,
            currentIndex = currentIndex
        )
    }

    private fun pausePendingMediaLoad(
        forcePersist: Boolean,
        commandSource: PlaybackCommandSource,
        debugReason: String,
        flushPlayerOutput: Boolean,
        internalUsbTransition: Boolean,
    ) {
        val action = resolvePendingPauseAction(
            pendingLoadActive = true,
            exposedPositionMs = playbackPositionFlow.value
        )
        NPLogger.d(
            "NERI-PlayerManager",
            "pause requested while media is loading: reason=$debugReason, source=$commandSource, token=$playbackRequestToken, stack=[${debugStackHint()}]"
        )
        playbackStartupWatchdog.cancel(reason = debugReason)
        playbackVolume.cancelPendingPauseRequest(resetVolumeToFull = true)
        playbackResume.updateResumeRequested(action.resumePlaybackRequested)
        if (!action.resumePlaybackRequested) {
            PlaybackTransitionWakeLock.release(
                playbackRequestToken,
                "pending_pause:$debugReason"
            )
        }
        if (!internalUsbTransition) {
            lifecycle.clearUsbExclusiveInterruptedPlaybackIntent("pending_pause:$debugReason")
        }
        playbackAttempt.advanceRequestToken()
        playbackAttempt.cancelPlayJob()
        playbackAttempt.cancelPendingMediaLoad(retainedPositionMs = action.persistPositionMs)
        nowPlaying.publishPlayWhenReady(action.resumePlaybackAfterLoad)
        playbackStatus.publishPlaying(PlaybackStatusWriter.PLAYBACK_CONTROL, false)
        if (flushPlayerOutput) {
            runCatching {
                player.playWhenReady = false
                player.stop()
            }
            nowPlaying.publishPlayerPlaybackState(Player.STATE_IDLE)
        }
        if (playerPreferences.lyricOutput.lyriconEnabled) {
            LyriconManager.setPlaybackState(false)
        }
        playbackVolume.clearAudioRouteMuteSuppression(
            reason = debugReason,
            preserveExplicitRestore = shouldDeferAudioRouteMuteRestore(
                playbackVolume.audioRouteMuteRequiresExplicitRestore
            )
        )
        persistPausedPlaybackState(
            forcePersist = forcePersist,
            positionMs = action.persistPositionMs,
            shouldResumePlayback = action.persistShouldResumePlayback,
            reason = debugReason
        )
        eventChannels.emitPlaybackCommand(
            type = "PAUSE",
            source = commandSource,
            positionMs = action.persistPositionMs,
            currentIndex = currentIndex
        )
    }

    private fun shouldBypassUsbExclusivePauseFade(debugReason: String): Boolean {
        if (!usbExclusivePlaybackEnabled && !debugReason.contains("usb", ignoreCase = true)) {
            return false
        }
        val pathState = UsbExclusiveAudioPathTracker.state.value
        return pathState.effectivePath == UsbExclusiveAudioPathState.EFFECTIVE_NATIVE_USB ||
            pathState.fallbackReason?.contains("native", ignoreCase = true) == true ||
            pathState.fallbackReason?.contains("usb", ignoreCase = true) == true ||
            debugReason.contains("usb", ignoreCase = true)
    }

    private fun pauseInternal(
        forcePersist: Boolean,
        resetVolumeBeforePause: Boolean,
        restoreVolumeAfterPause: Boolean,
        debugReason: String,
        flushPlayerOutput: Boolean,
    ) {
        playbackVolume.detachPendingPause()
        playbackResume.updateResumeRequested(false)
        val currentSong = currentSongFlow.value
        val currentPosition = player.currentPosition.coerceAtLeast(0L)
        val expectedDuration = expectedPauseDuration(currentSong)
        playbackAttempt.advanceRequestToken()
        playbackAttempt.cancelPlayJob()
        playbackVolume.cancelVolumeFade(resetToFull = resetVolumeBeforePause)
        val stackHint = pauseStackHint(Throwable().stackTrace)
        NPLogger.d(
            "NERI-PlayerManager",
            "pauseInternal: reason=$debugReason, song=${currentSongNameForProgressLog()}, positionMs=$currentPosition, state=${playbackStateName(player.playbackState)}, playWhenReady=${player.playWhenReady}, forcePersist=$forcePersist, resetVolumeBeforePause=$resetVolumeBeforePause, restoreVolumeAfterPause=$restoreVolumeAfterPause, stack=[$stackHint]"
        )
        player.playWhenReady = false
        pausePlayerOutput(flushPlayerOutput)
        pauseLyriconIfEnabled()
        playbackStatsOwner.onPlayingChanged(false, debugReason, writesEnabled = initialized)
        flushShortLocalSongIfNeeded(currentSong, expectedDuration, currentPosition)
        if (restoreVolumeAfterPause) playbackVolume.restoreFullVolumeUnlessMuted()
        playbackVolume.clearAudioRouteMuteSuppression(
            reason = debugReason,
            preserveExplicitRestore = shouldDeferAudioRouteMuteRestore(
                playbackVolume.audioRouteMuteRequiresExplicitRestore
            )
        )
        playbackProgressOwner.persistLongFormProgress(
            song = currentSong,
            positionMs = currentPosition,
            durationMs = maxOf(
                expectedDuration.coerceAtLeast(0L),
                playbackDurationFlow.value
            )
        )
        persistPausedPlaybackState(
            forcePersist = forcePersist,
            positionMs = currentPosition,
            shouldResumePlayback = false,
            reason = debugReason
        )
    }

    private fun expectedPauseDuration(song: SongItem?): Long =
        playbackProgressOwner.resolveExpectedPauseDuration(song?.durationMs, player.duration)

    private fun pausePlayerOutput(flushPlayerOutput: Boolean) {
        if (flushPlayerOutput) {
            player.stop()
            nowPlaying.publishPlayerPlaybackState(Player.STATE_IDLE)
            progressUpdates.stopProgressUpdatesImpl()
        } else {
            player.pause()
        }
    }

    private fun pauseLyriconIfEnabled() {
        if (playerPreferences.lyricOutput.lyriconEnabled) LyriconManager.setPlaybackState(false)
    }

    private fun flushShortLocalSongIfNeeded(
        song: SongItem?, expectedDuration: Long, currentPosition: Long
    ) {
        if (song == null) return
        flushLocalShortSongIfNeeded(song, expectedDuration, currentPosition)
    }

    private fun flushLocalShortSongIfNeeded(
        song: SongItem, expectedDuration: Long, currentPosition: Long
    ) {
        if (!LocalSongSupport.isLocalSong(song, application)) return
        flushShortSongIfNeeded(expectedDuration, currentPosition)
    }

    private fun flushShortSongIfNeeded(expectedDuration: Long, currentPosition: Long) {
        if (!playbackProgressOwner.shouldFlushShortLocalSong(expectedDuration)) return
        runCatching { player.seekTo(currentPosition.coerceAtMost(expectedDuration.coerceAtLeast(0L))) }
        playbackStatus.publishPosition(PlaybackStatusWriter.ENGINE, currentPosition)
    }

    fun togglePlayPauseImpl(allowFade: Boolean = true) {
        if (LanPlaybackBinding.toggle()) return
        lifecycle.ensureInitialized()
        if (!initialized) return
        if (dlnaPlayback.tryInterceptTogglePlayPause()) return
        if (playbackVolume.isAudioRouteMuteSuppressed()) {
            playbackVolume.restoreAudioRouteMute()
            return
        }
        if (shouldPausePlaybackWhenToggling(
                resumePlaybackRequested = resumePlaybackRequested,
                pendingPauseJobActive = playbackVolume.isPendingPauseActive(),
                playerIsPlaying = player.isPlaying,
                playerPlayWhenReady = player.playWhenReady,
                playJobActive = playbackAttempt.isPlayJobActive()
            )
        ) {
            pauseImpl(
                allowFadeOut = allowFade,
                debugReason = if (allowFade) "toggle_play_pause" else "skip_interval_editor"
            )
        } else {
            playImpl(allowFadeIn = allowFade)
        }
    }

    fun stopPlaybackPreservingQueueImpl(clearMediaUrl: Boolean = false) {
        urlRefresh.clearServerRecoveryPosition()
        logQueueStopStart(clearMediaUrl)
        playbackVolume.cancelPendingPauseRequest(resetVolumeToFull = true)
        playbackDemand.clear(reason = "stop_playback_preserving_queue")
        playbackAttempt.advanceRequestToken()
        cancelActivePlayForQueueStop()
        playbackAttempt.finishPendingMediaLoad()
        playbackStartupWatchdog.cancel(reason = "stop_playback_preserving_queue")
        playbackCandidates.clear()
        cancelPrefetchForQueueStop()
        playbackAttempt.forgetHandledTrackEnd()
        playbackResume.updateResumeRequested(false)
        PlaybackTransitionWakeLock.release(
            playbackRequestToken,
            "stop_playback_preserving_queue"
        )
        runtimeSession.playbackTransportOwner.resetForRelease()
        progressUpdates.stopProgressUpdatesImpl()
        playbackVolume.cancelVolumeFade(resetToFull = true)
        playbackVolume.clearAudioRouteMuteSuppression(reason = "stop_playback_preserving_queue")
        playbackProgressOwner.persistCurrentLongFormProgress()
        playbackStatsOwner.onPlayingChanged(false, "stop_playback_preserving_queue", writesEnabled = initialized)
        stopPlayerForQueuePreservation()
        dlnaPlayback.onQueueStopRequested()
        restoreQueueAfterStop(clearMediaUrl)
        playbackAttempt.resetPlayFailures()
        logQueueStopComplete()
        statePersistence.scheduleStatePersist()
    }

    private fun logQueueStopStart(clearMediaUrl: Boolean) {
        NPLogger.d(
            "NERI-PlayerManager",
            "stopPlaybackPreservingQueue(): clearMediaUrl=$clearMediaUrl, queueSize=${currentPlaylist.size}, currentIndex=$currentIndex, currentSong=${currentSongNameForProgressLog()}, mediaUrlPresent=${hasQueueStopMediaUrl()}, stack=[${debugStackHint()}]"
        )
    }

    private fun cancelActivePlayForQueueStop() {
        playbackAttempt.cancelPlayJob()
    }

    private fun cancelPrefetchForQueueStop() {
        youtubePrefetch.cancelQueueWindow()
    }

    private fun stopPlayerForQueuePreservation() {
        runCatching { player.playWhenReady = false }
        runCatching { player.stop() }
        runCatching { player.clearMediaItems() }
        playbackStatus.publishPlaying(PlaybackStatusWriter.PLAYBACK_CONTROL, false)
        pauseLyriconIfEnabled()
        nowPlaying.publishPlayWhenReady(false)
        nowPlaying.publishPlayerPlaybackState(Player.STATE_IDLE)
        playbackProgressOwner.clearPendingSeekPosition()
        playbackStatus.publishPosition(PlaybackStatusWriter.PLAYBACK_CONTROL, 0L)
    }

    private fun restoreQueueAfterStop(clearMediaUrl: Boolean) {
        if (currentPlaylist.isEmpty()) clearEmptyQueueAfterStop()
        else restoreNonemptyQueueAfterStop(clearMediaUrl)
    }

    private fun clearEmptyQueueAfterStop() {
        playbackResume.clearRestored()
        queueStore.select(-1)
        songPublication.setCurrentSongForPlayback(null)
        clearQueueStopMediaUrl()
    }

    private fun restoreNonemptyQueueAfterStop(clearMediaUrl: Boolean) {
        queueStore.select(currentIndex.coerceIn(0, currentPlaylist.lastIndex))
        songPublication.setCurrentSongForPlayback(currentPlaylist.getOrNull(currentIndex))
        if (clearMediaUrl) clearQueueStopMediaUrl()
    }

    private fun clearQueueStopMediaUrl() {
        currentMedia.clear()
    }

    private fun logQueueStopComplete() {
        NPLogger.d(
            "NERI-PlayerManager",
            "stopPlaybackPreservingQueue(): completed, queueSize=${currentPlaylist.size}, currentIndex=$currentIndex, retainedSong=${currentSongNameForProgressLog()}, mediaUrlPresent=${hasQueueStopMediaUrl()}"
        )
    }

    private fun currentSongNameForProgressLog(): String? = currentSongFlow.value?.name

    private fun hasQueueStopMediaUrl(): Boolean = hasNonBlankMediaUrl(currentMedia.mediaUrl.value)

    fun stopCurrentPlaybackForListenTogetherAwaitingStream() {
        NPLogger.d(
            "NERI-PlayerManager",
            "stopCurrentPlaybackForListenTogetherAwaitingStream(): currentSong=${currentSongFlow.value?.name}, mediaUrl=${playbackLogReference(currentMedia.mediaUrl.value)}, targetStableKey=${listenTogetherGate.targetStableKey()}, stack=[${debugStackHint()}]"
        )
        playbackVolume.cancelPendingPauseRequest(resetVolumeToFull = true)
        playbackDemand.clear(reason = "listen_together_awaiting_stream")
        playbackStartupWatchdog.cancel(reason = "listen_together_awaiting_stream")
        playbackCandidates.clear()
        progressUpdates.stopProgressUpdatesImpl()
        playbackVolume.cancelVolumeFade(resetToFull = true)
        playbackProgressOwner.persistCurrentLongFormProgress()
        runCatching { player.stop() }
        runCatching { player.clearMediaItems() }
        playbackStatus.publishPlaying(PlaybackStatusWriter.LISTEN_TOGETHER, false)
        currentMedia.clearMediaUrl()
        playbackAttempt.cancelPendingMediaLoad(retainedPositionMs = 0L)
        playbackProgressOwner.clearPendingSeekPosition()
        playbackStatus.publishPosition(PlaybackStatusWriter.LISTEN_TOGETHER, 0L)
    }
}

internal fun hasNonBlankMediaUrl(url: String?): Boolean = !url.isNullOrBlank()

// 宿主适配器只做一行转发，跳过它们的帧，日志才能看到真正发起暂停的入口
internal fun pauseStackHint(frames: Array<StackTraceElement>): String = frames.asSequence()
    .filterNot { it.fileName?.endsWith("HostPort.kt") == true }
    .take(6)
    .joinToString(" <- ") { "${it.fileName}:${it.lineNumber}" }
