package moe.ouom.neriplayer.core.player.lifecycle.engine

import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.audio.loudness.PlaybackLoudnessMemory
import moe.ouom.neriplayer.core.player.audio.wake.PlaybackTransitionWakeLock
import moe.ouom.neriplayer.core.player.currentPositionMsOr
import moe.ouom.neriplayer.core.player.debug.playWhenReadyChangeReasonName
import moe.ouom.neriplayer.core.player.debug.playbackStateName
import moe.ouom.neriplayer.core.player.debug.playbackSuppressionReasonName
import moe.ouom.neriplayer.core.player.dlna.session.DlnaCastManager
import moe.ouom.neriplayer.core.player.lan.LanPlaybackBinding
import moe.ouom.neriplayer.core.player.persistence.scheduleStatePersist
import moe.ouom.neriplayer.core.player.playback.playImpl
import moe.ouom.neriplayer.core.player.playback.startProgressUpdates
import moe.ouom.neriplayer.core.player.playback.suppressPlaybackForAudioRouteLoss
import moe.ouom.neriplayer.core.player.policy.command.shouldClearResumePlaybackRequestOnPlayWhenReadyPause
import moe.ouom.neriplayer.core.player.policy.command.shouldResumeSilentlyForListenTogetherNoisyPause
import moe.ouom.neriplayer.core.player.policy.pending.shouldAcceptPlayerCallback
import moe.ouom.neriplayer.core.player.policy.pending.shouldExposePlayerCallbackState
import moe.ouom.neriplayer.core.player.prefetch.prefetchNextGenericTrackUrl
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusWriter
import moe.ouom.neriplayer.core.player.watchdog.cancelPlaybackStartupWatchdog
import moe.ouom.neriplayer.core.player.watchdog.resetPlaybackRuntimeWatchdog
import moe.ouom.neriplayer.core.player.watchdog.schedulePlaybackRuntimeWatchdog
import moe.ouom.neriplayer.core.player.watchdog.schedulePlaybackStartupWatchdog
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.lyrics.lyricon.LyriconManager

/** 只做转发：回调仍在播放器的应用线程上同步执行，处理逻辑与 PlayerManager 状态的读写时机不变 */
internal class PlaybackPlayerListener(private val manager: PlayerManager) : Player.Listener {
    override fun onPlayerError(error: PlaybackException) = manager.handlePlayerError(error)

    override fun onPlaybackStateChanged(state: Int) = manager.handlePlaybackStateChanged(state)

    override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) =
        manager.handlePlaybackSuppressionReasonChanged(playbackSuppressionReason)

    override fun onIsPlayingChanged(isPlaying: Boolean) = manager.handleIsPlayingChanged(isPlaying)

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) =
        manager.handlePlayWhenReadyChanged(playWhenReady, reason)

    override fun onIsLoadingChanged(isLoading: Boolean) {
        manager.playbackTransportOwner.onMediaLoadingChanged(isLoading)
    }

    override fun onTimelineChanged(timeline: Timeline, reason: Int) = manager.handleTimelineChanged(timeline)

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) =
        manager.handleMediaItemTransition(mediaItem)

    override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
        manager.queueStore.setShuffleMode(shuffleModeEnabled)
    }

    override fun onRepeatModeChanged(repeatMode: Int) {
        manager.syncExoRepeatMode()
        manager._repeatModeFlow.value = manager.repeatModeSetting
    }
}

private fun PlayerManager.logPlaybackStateTransition(event: String) {
    val playerSnapshot = if (isPlayerInitialized()) {
        val positionMs = player.currentPositionMsOr(-1L)
        val bufferedMs = runCatching { player.totalBufferedDuration }
            .getOrDefault(-1L)
        "state=${playbackStateName(player.playbackState)}, " +
            "isPlaying=${player.isPlaying}, playWhenReady=${player.playWhenReady}, " +
            "suppression=${playbackSuppressionReasonName(player.playbackSuppressionReason)}, " +
            "positionMs=$positionMs, bufferedMs=$bufferedMs"
    } else {
        "state=UNINITIALIZED"
    }
    NPLogger.d(
        "NERI-PlaybackState",
        "event=$event, requestToken=$playbackRequestToken, " +
            "loadedToken=$loadedMediaRequestToken, " +
            "resumeRequested=$resumePlaybackRequested, " +
            "pending=${isPendingMediaLoadActive()}, " +
            "routeMute=${audioRouteMuteSuppressedFlow.value}, $playerSnapshot"
    )
}

private fun PlayerManager.handlePlaybackStateChanged(state: Int) {
    if (DlnaCastManager.isCastingActive()) return
    if (!shouldExposePlayerCallbackState(playbackRequestToken, loadedMediaRequestToken, isPendingMediaLoadActive())) {
        NPLogger.d(
            "NERI-PlayerManager",
            "Ignoring stale playback state during pending media load: requestToken=$playbackRequestToken, loadedToken=$loadedMediaRequestToken, state=${playbackStateName(state)}"
        )
        return
    }
    logPlaybackStateTransition("playback_state_changed:${playbackStateName(state)}")
    _playerPlaybackStateFlow.value = state
    if (state == Player.STATE_BUFFERING && player.playWhenReady) {
        schedulePlaybackStartupWatchdog(reason = "state_buffering")
        schedulePlaybackRuntimeWatchdog(reason = "state_buffering")
    }
    if (state == Player.STATE_READY) {
        if (shouldAcceptPlayerCallback(playbackRequestToken, loadedMediaRequestToken, isPendingMediaLoadActive())) {
            maybeBackfillCurrentSongDurationFromPlayer()
            prefetchNextGenericTrackUrl()
        }
        if (player.playWhenReady || player.isPlaying) {
            startProgressUpdates()
            schedulePlaybackStartupWatchdog(reason = "state_ready")
            schedulePlaybackRuntimeWatchdog(reason = "state_ready")
        }
    }
    if (state == Player.STATE_ENDED) {
        if (shouldAcceptPlayerCallback(playbackRequestToken, loadedMediaRequestToken, isPendingMediaLoadActive())) {
            cancelPlaybackStartupWatchdog(reason = "state_ended")
            resetPlaybackRuntimeWatchdog(reason = "state_ended")
            handleTrackEndedIfNeeded(source = "playback_state_changed")
        }
    }
}

private fun PlayerManager.handlePlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
    if (!isPlayerInitialized() || DlnaCastManager.isCastingActive()) return
    if (!shouldExposePlayerCallbackState(playbackRequestToken, loadedMediaRequestToken, isPendingMediaLoadActive())) {
        NPLogger.d(
            "NERI-PlayerManager",
            "Ignoring stale playback suppression callback during pending media load: " +
                "requestToken=$playbackRequestToken, " +
                "loadedToken=$loadedMediaRequestToken, " +
                "suppression=${playbackSuppressionReasonName(playbackSuppressionReason)}"
        )
        return
    }
    logPlaybackStateTransition(
        "playback_suppression_changed:" +
            playbackSuppressionReasonName(playbackSuppressionReason)
    )
    if (playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE) {
        resetPlaybackRuntimeWatchdog(reason = "playback_suppression_entered")
    } else if (player.playWhenReady && playbackProgressAdvanceReported) {
        schedulePlaybackRuntimeWatchdog(reason = "suppression_cleared")
    }
}

private fun PlayerManager.handleIsPlayingChanged(isPlaying: Boolean) {
    if (LanPlaybackBinding.externalAudio ||
        DlnaCastManager.isCastingActive()
    ) return
    if (!shouldAcceptPlayerCallback(playbackRequestToken, loadedMediaRequestToken, isPendingMediaLoadActive())) return
    logPlaybackStateTransition("is_playing_changed:$isPlaying")
    playbackStatus.publishPlaying(PlaybackStatusWriter.ENGINE, isPlaying)
    LyriconManager.setPlaybackState(isPlaying)
    syncPlaybackStatsEnginePlayingState(isPlaying)
    if (isPlaying) {
        startProgressUpdates()
        schedulePlaybackStartupWatchdog(reason = "is_playing_true")
        schedulePlaybackRuntimeWatchdog(reason = "is_playing_true")
    } else if (player.playWhenReady) {
        schedulePlaybackRuntimeWatchdog(reason = "is_playing_false")
    } else {
        stopProgressUpdates()
        resetPlaybackRuntimeWatchdog(reason = "is_playing_false_without_intent")
    }
    val positionMs = resolveDisplayedPlaybackPosition(player.currentPosition)
    val shouldResumePlayback = shouldResumePlaybackSnapshot()
    scheduleStatePersist(
        positionMs = positionMs,
        shouldResumePlayback = shouldResumePlayback
    )
}

private fun PlayerManager.handlePlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
    if (LanPlaybackBinding.externalAudio ||
        DlnaCastManager.isCastingActive()
    ) return
    if (!shouldExposePlayerCallbackState(playbackRequestToken, loadedMediaRequestToken, isPendingMediaLoadActive())) {
        NPLogger.d(
            "NERI-PlayerManager",
            "Ignoring stale playWhenReady during pending media load: requestToken=$playbackRequestToken, loadedToken=$loadedMediaRequestToken, playWhenReady=$playWhenReady, reason=${playWhenReadyChangeReasonName(reason)}"
        )
        return
    }
    logPlaybackStateTransition(
        "play_when_ready_changed:$playWhenReady:" +
            playWhenReadyChangeReasonName(reason)
    )
    _playWhenReadyFlow.value = playWhenReady
    if (playWhenReady) {
        startProgressUpdates()
        schedulePlaybackStartupWatchdog(reason = "play_when_ready_true")
        schedulePlaybackRuntimeWatchdog(reason = "play_when_ready_true")
    } else {
        cancelPlaybackStartupWatchdog(reason = "play_when_ready_false")
        resetPlaybackRuntimeWatchdog(reason = "play_when_ready_false")
        if (!player.isPlaying) {
            stopProgressUpdates()
        }
    }
    if (!playWhenReady) {
        NPLogger.d(
            "NERI-PlayerManager",
            "playWhenReady=false, reason=${playWhenReadyChangeReasonName(reason)}, state=${playbackStateName(player.playbackState)}, mediaId=${player.currentMediaItem?.mediaId}, stack=[${debugStackHint()}]"
        )
        if (shouldResumeSilentlyForListenTogetherNoisyPause(
                playWhenReady = playWhenReady,
                playWhenReadyChangeReason = reason,
                muteListenTogetherListenerForAudioRouteLoss =
                    shouldMuteListenTogetherListenerForAudioRouteLoss()
            )
        ) {
            NPLogger.d(
                "NERI-PlayerManager",
                "restore Listen Together listener playWhenReady after noisy route by muting locally"
            )
            suppressPlaybackForAudioRouteLoss(
                reason = "listen_together_exoplayer_becoming_noisy"
            )
            playImpl(
                commandSource = PlaybackCommandSource.LOCAL_SAFETY,
                allowFadeIn = false
            )
            return
        }
        if (
            shouldClearResumePlaybackRequestOnPlayWhenReadyPause(
                playWhenReady = playWhenReady,
                playWhenReadyChangeReason = reason,
                pendingPauseJobActive = pendingPauseJob?.isActive == true,
                playJobActive = playJob?.isActive == true
            )
        ) {
            updateResumePlaybackRequested(false)
        }
    }
    if (!playWhenReady && !resumePlaybackRequested) {
        PlaybackTransitionWakeLock.release(
            playbackRequestToken,
            "play_when_ready_false"
        )
    }
    if (
        !playWhenReady &&
        reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM &&
        player.playbackState == Player.STATE_ENDED &&
        shouldAcceptPlayerCallback(
            playbackRequestToken,
            loadedMediaRequestToken,
            isPendingMediaLoadActive()
        )
    ) {
        handleTrackEndedIfNeeded(source = "play_when_ready_end_of_item")
    }
}

private fun PlayerManager.handleTimelineChanged(timeline: Timeline) {
    maybeBackfillCurrentSongDurationFromPlayer()
    if (timeline.isEmpty) {
        resetPlaybackRuntimeWatchdog(reason = "timeline_empty")
    }
    if (player.playWhenReady || player.isPlaying) {
        startProgressUpdates()
    }
}

private fun PlayerManager.handleMediaItemTransition(mediaItem: MediaItem?) {
    // 曲目与实际音源都在 setMediaItem 之前写好, 这里取到的就是新曲目
    PlaybackLoudnessMemory.startTrack(
        song = mediaItem?.let { _currentSongFlow.value },
        source = mediaItem?.let { _currentPlaybackAudioInfo.value?.source }
    )
    resetPlaybackRuntimeWatchdog(reason = "media_item_transition")
    playbackStatus.publishPosition(PlaybackStatusWriter.ENGINE, player.currentPosition.coerceAtLeast(0L))
    maybeBackfillCurrentSongDurationFromPlayer()
    if (player.playWhenReady || player.isPlaying) {
        startProgressUpdates()
    }
}
