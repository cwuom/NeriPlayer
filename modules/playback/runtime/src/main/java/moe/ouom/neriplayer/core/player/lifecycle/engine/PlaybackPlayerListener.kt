package moe.ouom.neriplayer.core.player.lifecycle.engine

import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.PlayerScriptPort
import moe.ouom.neriplayer.core.player.audio.loudness.PlaybackLoudnessMemory
import moe.ouom.neriplayer.core.player.audio.wake.PlaybackTransitionWakeLock
import moe.ouom.neriplayer.core.player.currentPositionMsOr
import moe.ouom.neriplayer.core.player.debug.debugStackHint
import moe.ouom.neriplayer.core.player.debug.playWhenReadyChangeReasonName
import moe.ouom.neriplayer.core.player.debug.playbackStateName
import moe.ouom.neriplayer.core.player.debug.playbackSuppressionReasonName
import moe.ouom.neriplayer.core.player.dlna.session.DlnaCastManager
import moe.ouom.neriplayer.core.player.lan.LanPlaybackBinding
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerRuntimeSession
import moe.ouom.neriplayer.core.player.ltw.ListenTogetherPlaybackGate
import moe.ouom.neriplayer.core.player.persistence.PlayerStatePersistence
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackAttemptOwner
import moe.ouom.neriplayer.core.player.playback.volume.PlaybackVolumeOwner
import moe.ouom.neriplayer.core.player.policy.command.shouldClearResumePlaybackRequestOnPlayWhenReadyPause
import moe.ouom.neriplayer.core.player.policy.command.shouldResumeSilentlyForListenTogetherNoisyPause
import moe.ouom.neriplayer.core.player.prefetch.GenericUrlPrefetchOwner
import moe.ouom.neriplayer.core.player.queue.state.PlayerQueueStateStore
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackProgressOwner
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusOwner
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusWriter
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner
import moe.ouom.neriplayer.core.player.state.PlaybackResumeOwner
import moe.ouom.neriplayer.core.player.url.refresh.CurrentPlaybackMediaOwner
import moe.ouom.neriplayer.core.player.watchdog.PlaybackRuntimeWatchdog
import moe.ouom.neriplayer.core.player.watchdog.PlaybackStartupWatchdog
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.lyrics.lyricon.LyriconManager

/** 回调在播放器的应用线程上同步执行，保持状态读写时机 */
internal class PlaybackPlayerListener(
    private val engine: PlayerEngineHandles,
    private val runtimeSession: PlayerRuntimeSession,
    private val nowPlaying: NowPlayingStateOwner,
    private val playbackAttempt: PlaybackAttemptOwner,
    private val playbackResume: PlaybackResumeOwner,
    private val playbackVolume: PlaybackVolumeOwner,
    private val playbackStatus: PlaybackStatusOwner,
    private val playbackProgressOwner: PlaybackProgressOwner,
    private val playbackStartupWatchdog: PlaybackStartupWatchdog,
    private val playbackRuntimeWatchdog: PlaybackRuntimeWatchdog,
    private val genericUrlPrefetch: GenericUrlPrefetchOwner,
    private val statePersistence: PlayerStatePersistence,
    private val currentMedia: CurrentPlaybackMediaOwner,
    private val queueStore: PlayerQueueStateStore,
    private val listenTogetherGate: ListenTogetherPlaybackGate,
    private val errorHandling: PlaybackPlayerErrorHandling,
    private val port: PlaybackPlayerListenerPort
) : Player.Listener {
    override fun onPlayerError(error: PlaybackException) = errorHandling.handlePlayerError(error)

    override fun onPlaybackStateChanged(state: Int) = handlePlaybackStateChanged(state)

    override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) =
        handlePlaybackSuppressionReasonChanged(playbackSuppressionReason)

    override fun onIsPlayingChanged(isPlaying: Boolean) = handleIsPlayingChanged(isPlaying)

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) =
        handlePlayWhenReadyChanged(playWhenReady, reason)

    override fun onIsLoadingChanged(isLoading: Boolean) {
        runtimeSession.playbackTransportOwner.onMediaLoadingChanged(isLoading)
    }

    override fun onTimelineChanged(timeline: Timeline, reason: Int) = handleTimelineChanged(timeline)

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        // 单曲循环由引擎自己重来，不会走到曲目结束那里
        if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) {
            PlayerScriptPort.onSongCompleted(nowPlaying.currentSong.value)
            playbackProgressOwner.persistFinished(nowPlaying.currentSong.value)
        }
        handleMediaItemTransition(mediaItem)
    }

    override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
        queueStore.setShuffleMode(shuffleModeEnabled)
    }

    override fun onRepeatModeChanged(repeatMode: Int) {
        port.syncExoRepeatMode()
        nowPlaying.publishRepeatMode(nowPlaying.repeatModeSetting)
    }

    private fun logPlaybackStateTransition(event: String) {
        val playerSnapshot = if (engine.isPlayerInitialized()) {
            val positionMs = engine.player.currentPositionMsOr(-1L)
            val bufferedMs = runCatching { engine.player.totalBufferedDuration }
                .getOrDefault(-1L)
            "state=${playbackStateName(engine.player.playbackState)}, " +
                "isPlaying=${engine.player.isPlaying}, playWhenReady=${engine.player.playWhenReady}, " +
                "suppression=${playbackSuppressionReasonName(engine.player.playbackSuppressionReason)}, " +
                "positionMs=$positionMs, bufferedMs=$bufferedMs"
        } else {
            "state=UNINITIALIZED"
        }
        NPLogger.d(
            "NERI-PlaybackState",
            "event=$event, requestToken=${playbackAttempt.requestToken}, " +
                "loadedToken=${playbackAttempt.loadedMediaRequestToken}, " +
                "resumeRequested=${playbackResume.resumeRequested}, " +
                "pending=${playbackAttempt.isPendingMediaLoadActive()}, " +
                "routeMute=${playbackVolume.audioRouteMuteSuppressedFlow.value}, $playerSnapshot"
        )
    }

    private fun handlePlaybackStateChanged(state: Int) {
        if (DlnaCastManager.isCastingActive()) return
        if (!playbackAttempt.exposesPlayerCallbackState()) {
            NPLogger.d(
                "NERI-PlayerManager",
                "Ignoring stale playback state during pending media load: requestToken=${playbackAttempt.requestToken}, loadedToken=${playbackAttempt.loadedMediaRequestToken}, state=${playbackStateName(state)}"
            )
            return
        }
        logPlaybackStateTransition("playback_state_changed:${playbackStateName(state)}")
        nowPlaying.publishPlayerPlaybackState(state)
        if (state == Player.STATE_BUFFERING && engine.player.playWhenReady) {
            playbackStartupWatchdog.schedule(reason = "state_buffering")
            playbackRuntimeWatchdog.schedule(reason = "state_buffering")
        }
        if (state == Player.STATE_READY) {
            if (playbackAttempt.acceptsPlayerCallback()) {
                playbackProgressOwner.maybeBackfillCurrentSongDurationFromPlayer()
                genericUrlPrefetch.prefetchNextTrack()
            }
            if (engine.player.playWhenReady || engine.player.isPlaying) {
                port.startProgressUpdates()
                playbackStartupWatchdog.schedule(reason = "state_ready")
                playbackRuntimeWatchdog.schedule(reason = "state_ready")
            }
        }
        if (state == Player.STATE_ENDED) {
            if (playbackAttempt.acceptsPlayerCallback()) {
                playbackStartupWatchdog.cancel(reason = "state_ended")
                playbackRuntimeWatchdog.reset(reason = "state_ended")
                port.handleTrackEndedIfNeeded(source = "playback_state_changed")
            }
        }
    }

    private fun handlePlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
        if (!engine.isPlayerInitialized() || DlnaCastManager.isCastingActive()) return
        if (!playbackAttempt.exposesPlayerCallbackState()) {
            NPLogger.d(
                "NERI-PlayerManager",
                "Ignoring stale playback suppression callback during pending media load: " +
                    "requestToken=${playbackAttempt.requestToken}, " +
                    "loadedToken=${playbackAttempt.loadedMediaRequestToken}, " +
                    "suppression=${playbackSuppressionReasonName(playbackSuppressionReason)}"
            )
            return
        }
        logPlaybackStateTransition(
            "playback_suppression_changed:" +
                playbackSuppressionReasonName(playbackSuppressionReason)
        )
        if (playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE) {
            playbackStartupWatchdog.cancel(reason = "playback_suppression_entered")
            playbackRuntimeWatchdog.reset(reason = "playback_suppression_entered")
        } else if (engine.player.playWhenReady) {
            if (playbackAttempt.progressAdvanceReported) playbackRuntimeWatchdog.schedule(reason = "suppression_cleared")
            else playbackStartupWatchdog.schedule(reason = "suppression_cleared")
        }
    }

    private fun handleIsPlayingChanged(isPlaying: Boolean) {
        if (LanPlaybackBinding.externalAudio ||
            DlnaCastManager.isCastingActive()
        ) return
        if (!playbackAttempt.acceptsPlayerCallback()) return
        logPlaybackStateTransition("is_playing_changed:$isPlaying")
        playbackStatus.publishPlaying(PlaybackStatusWriter.ENGINE, isPlaying)
        LyriconManager.setPlaybackState(isPlaying)
        port.syncPlaybackStatsEnginePlayingState(isPlaying)
        if (isPlaying) {
            port.startProgressUpdates()
            playbackStartupWatchdog.schedule(reason = "is_playing_true")
            playbackRuntimeWatchdog.schedule(reason = "is_playing_true")
        } else if (engine.player.playWhenReady) {
            playbackRuntimeWatchdog.schedule(reason = "is_playing_false")
        } else {
            port.stopProgressUpdates()
            playbackRuntimeWatchdog.reset(reason = "is_playing_false_without_intent")
        }
        val positionMs = playbackProgressOwner.resolveDisplayedPosition(engine.player.currentPosition)
        val shouldResumePlayback = statePersistence.shouldResumePlaybackSnapshot()
        statePersistence.scheduleStatePersist(
            positionMs = positionMs,
            shouldResumePlayback = shouldResumePlayback
        )
    }

    private fun handlePlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        if (LanPlaybackBinding.externalAudio ||
            DlnaCastManager.isCastingActive()
        ) return
        if (!playbackAttempt.exposesPlayerCallbackState()) {
            NPLogger.d(
                "NERI-PlayerManager",
                "Ignoring stale playWhenReady during pending media load: requestToken=${playbackAttempt.requestToken}, loadedToken=${playbackAttempt.loadedMediaRequestToken}, playWhenReady=$playWhenReady, reason=${playWhenReadyChangeReasonName(reason)}"
            )
            return
        }
        logPlaybackStateTransition(
            "play_when_ready_changed:$playWhenReady:" +
                playWhenReadyChangeReasonName(reason)
        )
        nowPlaying.publishPlayWhenReady(playWhenReady)
        if (playWhenReady) {
            port.startProgressUpdates()
            playbackStartupWatchdog.schedule(reason = "play_when_ready_true")
            playbackRuntimeWatchdog.schedule(reason = "play_when_ready_true")
        } else {
            playbackStartupWatchdog.cancel(reason = "play_when_ready_false")
            playbackRuntimeWatchdog.reset(reason = "play_when_ready_false")
            if (!engine.player.isPlaying) {
                port.stopProgressUpdates()
            }
        }
        if (!playWhenReady) {
            NPLogger.d(
                "NERI-PlayerManager",
                "playWhenReady=false, reason=${playWhenReadyChangeReasonName(reason)}, state=${playbackStateName(engine.player.playbackState)}, mediaId=${engine.player.currentMediaItem?.mediaId}, stack=[${debugStackHint()}]"
            )
            if (shouldResumeSilentlyForListenTogetherNoisyPause(
                    playWhenReady = playWhenReady,
                    playWhenReadyChangeReason = reason,
                    muteListenTogetherListenerForAudioRouteLoss =
                        listenTogetherGate.shouldMuteListenerForAudioRouteLoss()
                )
            ) {
                NPLogger.d(
                    "NERI-PlayerManager",
                    "restore Listen Together listener playWhenReady after noisy route by muting locally"
                )
                playbackVolume.suppressPlaybackForAudioRouteLoss(
                    reason = "listen_together_exoplayer_becoming_noisy"
                )
                port.playImpl(
                    commandSource = PlaybackCommandSource.LOCAL_SAFETY,
                    allowFadeIn = false
                )
                return
            }
            if (
                shouldClearResumePlaybackRequestOnPlayWhenReadyPause(
                    playWhenReady = playWhenReady,
                    playWhenReadyChangeReason = reason,
                    pendingPauseJobActive = playbackVolume.isPendingPauseActive(),
                    playJobActive = playbackAttempt.isPlayJobActive()
                )
            ) {
                playbackResume.updateResumeRequested(false)
            }
        }
        if (!playWhenReady && !playbackResume.resumeRequested) {
            PlaybackTransitionWakeLock.release(
                playbackAttempt.requestToken,
                "play_when_ready_false"
            )
        }
        if (
            !playWhenReady &&
            reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM &&
            engine.player.playbackState == Player.STATE_ENDED &&
            playbackAttempt.acceptsPlayerCallback()
        ) {
            port.handleTrackEndedIfNeeded(source = "play_when_ready_end_of_item")
        }
    }

    private fun handleTimelineChanged(timeline: Timeline) {
        playbackProgressOwner.maybeBackfillCurrentSongDurationFromPlayer()
        if (timeline.isEmpty) {
            playbackRuntimeWatchdog.reset(reason = "timeline_empty")
        }
        if (engine.player.playWhenReady || engine.player.isPlaying) {
            port.startProgressUpdates()
        }
    }

    private fun handleMediaItemTransition(mediaItem: MediaItem?) {
        // 曲目与实际音源都在 setMediaItem 之前写好, 这里取到的就是新曲目
        PlaybackLoudnessMemory.startTrack(
            song = mediaItem?.let { nowPlaying.currentSong.value },
            source = mediaItem?.let { currentMedia.audioInfo.value?.source }
        )
        playbackRuntimeWatchdog.reset(reason = "media_item_transition")
        playbackStatus.publishPosition(PlaybackStatusWriter.ENGINE, engine.player.currentPosition.coerceAtLeast(0L))
        playbackProgressOwner.maybeBackfillCurrentSongDurationFromPlayer()
        if (engine.player.playWhenReady || engine.player.isPlaying) {
            port.startProgressUpdates()
        }
    }
}

internal interface PlaybackPlayerListenerPort {
    fun startProgressUpdates()
    fun stopProgressUpdates()
    fun handleTrackEndedIfNeeded(source: String)
    fun playImpl(commandSource: PlaybackCommandSource, allowFadeIn: Boolean)
    fun syncExoRepeatMode()
    fun syncPlaybackStatsEnginePlayingState(isPlaying: Boolean)
}
