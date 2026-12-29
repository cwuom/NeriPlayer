@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.playback

import android.os.SystemClock
import androidx.media3.common.Player
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.PlayerScriptPort
import moe.ouom.neriplayer.core.player.currentPositionMsOrZero
import moe.ouom.neriplayer.core.player.debug.debugStackHint
import moe.ouom.neriplayer.core.player.durationMsOrZero
import moe.ouom.neriplayer.core.player.heartbeat.PlaybackDislikes
import moe.ouom.neriplayer.core.player.heartbeat.PlaybackHeartbeat
import moe.ouom.neriplayer.core.player.heartbeat.queueSkipsIn
import moe.ouom.neriplayer.core.player.lan.LanPlaybackBinding
import moe.ouom.neriplayer.core.player.lan.queue.LanPlayerQueueBinding
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerRuntimeSession
import moe.ouom.neriplayer.core.player.ltw.ListenTogetherPlaybackGate
import moe.ouom.neriplayer.core.player.persistence.PlaybackStateWriter
import moe.ouom.neriplayer.core.player.persistence.PlayerStatePersistence
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackAttemptOwner
import moe.ouom.neriplayer.core.player.playback.start.ManagedPlaybackStart
import moe.ouom.neriplayer.core.player.playback.start.PlaybackCommandGuardPort
import moe.ouom.neriplayer.core.player.playback.start.PlaybackLifecyclePort
import moe.ouom.neriplayer.core.player.playback.start.SongPlaybackStart
import moe.ouom.neriplayer.core.player.playback.start.emitPlaybackCommand
import moe.ouom.neriplayer.core.player.prefetch.GenericUrlPrefetchOwner
import moe.ouom.neriplayer.core.player.queue.policy.PlayerQueueNavigationOwner
import moe.ouom.neriplayer.core.player.queue.policy.QueueSkips
import moe.ouom.neriplayer.core.player.queue.policy.failure.resolvePlaybackFailureAdvanceAction
import moe.ouom.neriplayer.core.player.queue.state.PlayerQueueStateStore
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackProgressOwner
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusOwner
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusWriter
import moe.ouom.neriplayer.core.player.runtime.stats.shouldSkipDuplicateTrackEnd
import moe.ouom.neriplayer.core.player.runtime.stats.trackEndKeyForSong
import moe.ouom.neriplayer.core.player.session.AppQueueSongIdentity
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner
import moe.ouom.neriplayer.core.player.state.PlayerEventChannels
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.data.model.playback.queue.ListenTogetherTrackFinishPlan
import moe.ouom.neriplayer.data.model.playback.queue.PlaybackFailureAdvanceAction
import moe.ouom.neriplayer.data.model.playback.queue.PlayerQueueSnapshot
import moe.ouom.neriplayer.data.model.playback.queue.QueueNavigationStep
import moe.ouom.neriplayer.data.model.playback.queue.QueueTrackCompletion

internal class PlaybackQueueNavigation(
    private val engine: PlayerEngineHandles,
    private val runtimeSession: PlayerRuntimeSession,
    private val nowPlaying: NowPlayingStateOwner,
    private val playbackFade: PlaybackFadePreferencesOwner,
    private val queueStore: PlayerQueueStateStore,
    private val playbackStatus: PlaybackStatusOwner,
    private val playbackAttempt: PlaybackAttemptOwner,
    private val statePersistence: PlayerStatePersistence,
    private val playbackProgressOwner: PlaybackProgressOwner,
    private val listenTogetherGate: ListenTogetherPlaybackGate,
    private val heartbeat: PlaybackHeartbeat,
    private val managedStart: ManagedPlaybackStart,
    private val songPlaybackStart: SongPlaybackStart,
    private val playbackTransport: PlaybackTransport,
    private val eventChannels: PlayerEventChannels,
    private val statePersistenceWriter: PlaybackStateWriter,
    private val lifecycle: PlaybackLifecyclePort,
    private val commandGuard: PlaybackCommandGuardPort,
    private val songPublication: PlaybackSongPublicationPort,
    private val genericUrlPrefetch: GenericUrlPrefetchOwner
) {
    private val currentPlaylist get() = queueStore.snapshot().playlist
    private val currentIndex get() = queueStore.snapshot().currentIndex
    private val currentSongFlow get() = nowPlaying.currentSong
    private val playbackPositionFlow get() = playbackStatus.positionMs
    private val playbackDurationFlow get() = playbackProgressOwner.duration
    private val repeatModeSetting get() = nowPlaying.repeatModeSetting
    private val player get() = engine.player
    private val initialized get() = engine.initialized
    private val sleepTimerManager get() = runtimeSession.sleepTimerManager
    private val playbackStatsOwner get() = runtimeSession.playbackStatsOwner
    private val shuffleModeFlow get() = queueStore.shuffleModeFlow

    /** 不喜欢名单里的歌，切歌时跳过 */
    private val skips: QueueSkips get() = queueSkipsIn(currentPlaylist)

    fun handleTrackEndedIfNeededImpl(source: String) {
        val currentKey = currentTrackEndKey()
        if (!admitTrackEnd(source, currentKey)) return
        NPLogger.d(
            "NERI-PlayerManager",
            "开始处理曲目结束事件: source=$source, key=$currentKey, index=$currentIndex, queueSize=${currentPlaylist.size}"
        )
        playbackStatsOwner.onTrackEnded(writesEnabled = initialized)
        PlayerScriptPort.onSongCompleted(currentSongFlow.value)
        handleTrackEnded()
    }

    private fun currentTrackEndKey(): String =
        trackEndKeyForSong(player.currentMediaItem?.mediaId, currentSongFlow.value, AppQueueSongIdentity::stableKey)

    private fun admitTrackEnd(source: String, currentKey: String): Boolean {
        if (!acceptTrackEndIdentity(source, currentKey)) return false
        return acceptTrackEndTiming(source, currentKey)
    }

    private fun acceptTrackEndIdentity(source: String, currentKey: String): Boolean {
        if (isDuplicateTrackEnd(currentKey)) {
            NPLogger.d(
                "NERI-PlayerManager",
                "忽略重复的曲目结束事件: source=$source, key=$currentKey"
            )
            return false
        }
        return true
    }

    private fun isDuplicateTrackEnd(currentKey: String): Boolean =
        shouldSkipDuplicateTrackEnd(
            repeatOne = repeatModeSetting == Player.REPEAT_MODE_ONE,
            lastHandledKey = playbackAttempt.lastHandledTrackEndKey,
            currentKey = currentKey
        )

    private fun acceptTrackEndTiming(source: String, currentKey: String): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (now - playbackAttempt.lastTrackEndHandledAtMs < 500L) {
            NPLogger.d(
                "NERI-PlayerManager",
                "忽略过近的曲目结束事件: source=$source, key=$currentKey, delta=${now - playbackAttempt.lastTrackEndHandledAtMs}ms"
            )
            return false
        }
        playbackAttempt.recordTrackEndHandled(currentKey, now)
        return true
    }

    private fun handleListenTogetherTrackFinishedIfNeeded(): Boolean {
        if (!canHandleListenTogetherTrackFinish()) return false
        sendListenTogetherTrackFinish()
        return true
    }

    private fun canHandleListenTogetherTrackFinish(): Boolean {
        if (!listenTogetherGate.isActive()) return false
        return PlayerQueueNavigationOwner.hasSelectedTrack(currentPlaylist.size, currentIndex)
    }

    private fun sendListenTogetherTrackFinish() {
        val finishPositionMs = PlayerQueueNavigationOwner.trackFinishPosition(
            song = currentSongFlow.value,
            playerDurationMs = player.durationMsOrZero,
            playerPositionMs = player.currentPositionMsOrZero,
        )
        val finishPlan = resolvedListenTogetherFinishPlan()
        NPLogger.d(
            "NERI-PlayerManager",
            "listen together track finished: currentIndex=$currentIndex, nextIndex=${finishPlan.nextIndex}, shouldAdvance=${finishPlan.shouldAdvance}, finishPositionMs=$finishPositionMs"
        )
        playbackTransport.pauseImpl(commandSource = PlaybackCommandSource.REMOTE_SYNC)
        playbackStatus.publishPosition(PlaybackStatusWriter.LISTEN_TOGETHER, finishPositionMs)
        eventChannels.emitPlaybackCommand(
            type = "TRACK_FINISHED",
            source = PlaybackCommandSource.LOCAL,
            currentIndex = finishPlan.nextIndex,
            positionMs = finishPositionMs,
            shouldPlay = finishPlan.shouldAdvance
        )
    }

    private fun resolvedListenTogetherFinishPlan(): ListenTogetherTrackFinishPlan {
        val finishPlan = PlayerQueueNavigationOwner.listenTogetherFinishPlan(
            queueSize = currentPlaylist.size,
            currentIndex = currentIndex,
            repeatMode = repeatModeSetting,
        )
        return if (reshuffledListenTogetherFinish(finishPlan)) {
            finishPlan.copy(nextIndex = currentIndex)
        } else {
            finishPlan
        }
    }

    private fun reshuffledListenTogetherFinish(finishPlan: ListenTogetherTrackFinishPlan): Boolean {
        if (!finishPlan.shouldAdvance) return false
        return reshuffleListenTogetherControllerFinish()
    }

    private fun reshuffleListenTogetherControllerFinish(): Boolean {
        if (!listenTogetherGate.isCurrentUserController()) return false
        return reshuffleCurrentQueueForRepeatAllCycle()
    }

    fun handleTrackEnded() {
        playbackProgressOwner.clearPendingSeekPosition()
        val finishedSong = currentSongFlow.value
        val finishedDurationMs = PlayerQueueNavigationOwner.finishedDuration(
            song = finishedSong,
            reportedDurationMs = playbackDurationFlow.value,
        )
        playbackProgressOwner.persistLongFormProgress(
            song = finishedSong,
            positionMs = finishedDurationMs,
            durationMs = finishedDurationMs
        )
        playbackStatus.publishPosition(PlaybackStatusWriter.PLAYBACK_CONTROL, 0L)
        val isLastInPlaylist = PlayerQueueNavigationOwner.isLastToPlay(currentPlaylist.size, currentIndex, skips)
        NPLogger.d(
            "NERI-PlayerManager",
            "handleTrackEnded: currentIndex=$currentIndex, queueSize=${currentPlaylist.size}, repeatMode=$repeatModeSetting, shuffle=${player.shuffleModeEnabled}, isLastInPlaylist=$isLastInPlaylist"
        )
        finishTrackEndAfterLanGate(isLastInPlaylist)
    }

    private fun finishTrackEndAfterLanGate(isLastInPlaylist: Boolean) {
        if (LanPlaybackBinding.ended()) return
        finishTrackEnd(isLastInPlaylist)
    }

    private fun finishTrackEnd(isLastInPlaylist: Boolean) {
        if (handleListenTogetherTrackFinishedIfNeeded()) return
        finishLocalTrackEnd(isLastInPlaylist)
    }

    private fun finishLocalTrackEnd(isLastInPlaylist: Boolean) {
        if (sleepTimerManager.shouldStopOnTrackEnd(isLastInPlaylist)) {
            NPLogger.i("NERI-PlayerManager", "sleep timer stops playback at track end: isLastInPlaylist=$isLastInPlaylist")
            playbackTransport.pauseImpl()
            PlaybackDislikes.installed?.onTimerStopped(sleepTimerManager.timerState.value.mode, queueStore.snapshot())
            sleepTimerManager.cancel()
            return
        }
        dispatchTrackCompletion()
    }

    private fun dispatchTrackCompletion() {
        val action = PlayerQueueNavigationOwner.trackCompletion(
            queueSize = currentPlaylist.size,
            currentIndex = currentIndex,
            repeatMode = repeatModeSetting,
            skips = skips,
        )
        if (action == QueueTrackCompletion.STOP) {
            PlaybackDislikes.installed?.onFinished(queueStore.snapshot())
            playbackTransport.stopPlaybackPreservingQueueImpl()
            return
        }
        runtimeSession.playbackTransportOwner.markAutoTrackAdvance()
        playAfterTrackCompletion(action)
    }

    private fun playAfterTrackCompletion(action: QueueTrackCompletion) {
        if (action == QueueTrackCompletion.REPLAY_CURRENT) {
            songPlaybackStart.playAtIndex(
                index = currentIndex,
                commandSource = playbackAttempt.commandSource,
                allowRememberedLongFormPosition = false
            )
            return
        }
        nextImpl(
            force = PlayerQueueNavigationOwner.forceWrapAfterCompletion(action),
            commandSource = playbackAttempt.commandSource,
            bypassLoudVolumeWarning = true
        )
    }

    fun advanceAfterPlaybackFailure(
        source: String,
        commandSource: PlaybackCommandSource = playbackAttempt.commandSource
    ) {
        playbackProgressOwner.clearPendingSeekPosition()
        playbackProgressOwner.persistCurrentLongFormProgress()
        playbackStatus.publishPosition(PlaybackStatusWriter.PLAYBACK_CONTROL, 0L)

        val action = resolvePlaybackFailureAdvanceAction(
            currentIndex = currentIndex,
            playlistSize = currentPlaylist.size,
            repeatMode = repeatModeSetting,
            skips = skips
        )
        NPLogger.d(
            "NERI-PlayerManager",
            "advanceAfterPlaybackFailure: source=$source, action=$action, failures=${playbackAttempt.consecutivePlayFailures}, currentIndex=$currentIndex, queueSize=${currentPlaylist.size}, repeatMode=$repeatModeSetting, shuffle=${player.shuffleModeEnabled}"
        )

        dispatchFailureAdvance(action, commandSource)
    }

    private fun dispatchFailureAdvance(
        action: PlaybackFailureAdvanceAction,
        commandSource: PlaybackCommandSource,
    ) {
        if (action == PlaybackFailureAdvanceAction.STOP) {
            PlaybackDislikes.installed?.onFinished(queueStore.snapshot())
            playbackTransport.stopPlaybackPreservingQueueImpl(clearMediaUrl = true)
            return
        }
        runtimeSession.playbackTransportOwner.markAutoTrackAdvance()
        nextImpl(
            force = PlayerQueueNavigationOwner.forceWrapAfterFailure(action),
            commandSource = commandSource,
            bypassLoudVolumeWarning = true,
        )
    }

    fun publishShuffledCurrentSong(shuffledQueue: PlayerQueueSnapshot?) {
        if (shuffledQueue == null) return
        songPublication.bumpCurrentQueueDisplayRevision()
        songPublication.setCurrentSongForPlayback(shuffledQueue.playlist.getOrNull(shuffledQueue.currentIndex))
    }

    private fun reshuffleCurrentQueueForRepeatAllCycle(): Boolean {
        if (!mayReshuffleCurrentQueueForRepeatAllCycle()) return false
        return performRepeatAllShuffle()
    }

    private fun performRepeatAllShuffle(): Boolean {
        val shuffledQueue = queueStore.update { snapshot ->
            PlayerQueueNavigationOwner.repeatAllShuffle(
                queue = snapshot,
                skips = queueSkipsIn(snapshot.playlist),
            )
        } ?: return false
        songPublication.bumpCurrentQueueDisplayRevision()
        NPLogger.d(
            "NERI-PlayerManager",
            "reshuffleCurrentQueueForRepeatAllCycle: queueSize=${shuffledQueue.playlist.size}, currentIndex=${shuffledQueue.currentIndex}"
        )
        return true
    }

    private fun mayReshuffleCurrentQueueForRepeatAllCycle(): Boolean =
        PlayerQueueNavigationOwner.mayRepeatAllShuffle(
            shuffleEnabled = player.shuffleModeEnabled,
            repeatMode = repeatModeSetting,
            listenerCannotControlQueue = listenerCannotControlQueue(),
        )

    private fun listenerCannotControlQueue(): Boolean {
        if (!listenTogetherGate.isActive()) return false
        return PlayerQueueNavigationOwner.listenerCannotControlQueue(listenTogetherGate.isCurrentUserController())
    }

    fun nextImpl(
        force: Boolean = false,
        commandSource: PlaybackCommandSource = PlaybackCommandSource.LOCAL,
        bypassLoudVolumeWarning: Boolean = false,
        allowRememberedLongFormPosition: Boolean = false
    ) {
        lifecycle.ensureInitialized()
        if (!initialized) return
        requestNextTrackAfterLanGate(force, commandSource, bypassLoudVolumeWarning, allowRememberedLongFormPosition)
    }

    private fun requestNextTrackAfterLanGate(
        force: Boolean,
        commandSource: PlaybackCommandSource,
        bypassLoudVolumeWarning: Boolean,
        allowRememberedLongFormPosition: Boolean
    ) {
        if (LanPlaybackBinding.step(1, commandSource, force)) return
        requestNextTrack(force, commandSource, bypassLoudVolumeWarning, allowRememberedLongFormPosition)
    }

    private fun requestNextTrack(
        force: Boolean,
        commandSource: PlaybackCommandSource,
        bypassLoudVolumeWarning: Boolean,
        allowRememberedLongFormPosition: Boolean,
    ) {
        if (commandGuard.shouldBlockLocalRoomControl(commandSource)) return
        val step = PlayerQueueNavigationOwner.nextStep(currentPlaylist.size, currentIndex, repeatModeSetting, force, skips)
        confirmNextTrack(step, force, commandSource, bypassLoudVolumeWarning, allowRememberedLongFormPosition)
    }

    private fun confirmNextTrack(
        step: QueueNavigationStep?,
        force: Boolean,
        commandSource: PlaybackCommandSource,
        bypassLoudVolumeWarning: Boolean,
        allowRememberedLongFormPosition: Boolean,
    ) {
        if (step == null) {
            NPLogger.d("NERI-Player", "Already at the end of the playlist.")
            return
        }
        confirmNextTrackVolume(step, force, commandSource, bypassLoudVolumeWarning, allowRememberedLongFormPosition)
    }

    private fun confirmNextTrackVolume(
        step: QueueNavigationStep,
        force: Boolean,
        commandSource: PlaybackCommandSource,
        bypassLoudVolumeWarning: Boolean,
        allowRememberedLongFormPosition: Boolean,
    ) {
        logQueueNavigation("next", commandSource)
        if (commandGuard.requestUsbExclusiveLoudPlaybackConfirmation(
                commandSource = commandSource,
                bypassWarning = bypassLoudVolumeWarning,
                continuePlayback = {
                    nextImpl(force, commandSource, true, allowRememberedLongFormPosition)
                }
            )
        ) return
        applyNextTrack(step, force, commandSource, allowRememberedLongFormPosition)
    }

    private fun applyNextTrack(
        step: QueueNavigationStep,
        force: Boolean,
        commandSource: PlaybackCommandSource,
        allowRememberedLongFormPosition: Boolean,
    ) {
        val useTransitionFade = queueNavigationTransitionFade()
        val before = queueStore.snapshot()
        queueStore.select(resolvedNextIndex(step))
        PlaybackDislikes.installed?.onAdvanced(before, queueStore.snapshot())
        songPlaybackStart.playAtIndex(
            currentIndex,
            useTrackTransitionFade = useTransitionFade,
            commandSource = commandSource,
            allowRememberedLongFormPosition = allowRememberedLongFormPosition
        )
        eventChannels.emitPlaybackCommand(
            type = "NEXT",
            source = commandSource,
            queue = currentPlaylist.toList(),
            currentIndex = currentIndex,
            positionMs = playbackPositionFlow.value,
            force = force
        )
    }

    private fun resolvedNextIndex(step: QueueNavigationStep): Int =
        if (step.reshuffleAtWrap) reshuffledWrapIndex(step) else step.index

    private fun reshuffledWrapIndex(step: QueueNavigationStep): Int =
        if (reshuffleCurrentQueueForRepeatAllCycle()) currentIndex else step.index

    fun previousImpl(
        commandSource: PlaybackCommandSource = PlaybackCommandSource.LOCAL,
        bypassLoudVolumeWarning: Boolean = false
    ) {
        lifecycle.ensureInitialized()
        if (!initialized) return
        requestPreviousTrackAfterLanGate(commandSource, bypassLoudVolumeWarning)
    }

    private fun requestPreviousTrackAfterLanGate(
        commandSource: PlaybackCommandSource,
        bypassLoudVolumeWarning: Boolean
    ) {
        if (LanPlaybackBinding.step(-1, commandSource)) return
        requestPreviousTrack(commandSource, bypassLoudVolumeWarning)
    }

    private fun requestPreviousTrack(
        commandSource: PlaybackCommandSource,
        bypassLoudVolumeWarning: Boolean,
    ) {
        if (commandGuard.shouldBlockLocalRoomControl(commandSource)) return
        val targetIndex = PlayerQueueNavigationOwner.previousIndex(currentPlaylist.size, currentIndex, repeatModeSetting, skips)
        confirmPreviousTrack(targetIndex, commandSource, bypassLoudVolumeWarning)
    }

    private fun confirmPreviousTrack(
        targetIndex: Int?,
        commandSource: PlaybackCommandSource,
        bypassLoudVolumeWarning: Boolean,
    ) {
        if (targetIndex == null) {
            NPLogger.d("NERI-Player", "Already at the start of the playlist.")
            return
        }
        confirmPreviousTrackVolume(targetIndex, commandSource, bypassLoudVolumeWarning)
    }

    private fun confirmPreviousTrackVolume(
        targetIndex: Int,
        commandSource: PlaybackCommandSource,
        bypassLoudVolumeWarning: Boolean,
    ) {
        logQueueNavigation("previous", commandSource)
        if (commandGuard.requestUsbExclusiveLoudPlaybackConfirmation(
                commandSource = commandSource,
                bypassWarning = bypassLoudVolumeWarning,
                continuePlayback = { previousImpl(commandSource, true) }
            )
        ) return
        applyPreviousTrack(targetIndex, commandSource)
    }

    private fun applyPreviousTrack(targetIndex: Int, commandSource: PlaybackCommandSource) {
        val useTransitionFade = queueNavigationTransitionFade()
        queueStore.select(targetIndex)
        PlaybackDislikes.installed?.onReturned(currentPlaylist.getOrNull(targetIndex))
        songPlaybackStart.playAtIndex(currentIndex, useTrackTransitionFade = useTransitionFade, commandSource = commandSource)
        eventChannels.emitPlaybackCommand(
            type = "PREVIOUS",
            source = commandSource,
            queue = currentPlaylist.toList(),
            currentIndex = currentIndex,
            positionMs = playbackPositionFlow.value
        )
    }

    private fun queueNavigationTransitionFade(): Boolean =
        PlayerQueueNavigationOwner.shouldUseTransitionFade(
            fadeEnabled = playbackFade.current.crossfadeNextEnabled,
            isPlaying = player.isPlaying,
            playWhenReady = player.playWhenReady,
        )

    private fun logQueueNavigation(action: String, commandSource: PlaybackCommandSource) {
        NPLogger.d(
            "NERI-PlayerManager",
            "$action requested: source=$commandSource, isShuffle=${player.shuffleModeEnabled}, currentIndex=$currentIndex, queueSize=${currentPlaylist.size}, stack=[${debugStackHint()}]"
        )
    }

    fun cycleRepeatModeImpl(
        commandSource: PlaybackCommandSource = PlaybackCommandSource.LOCAL
    ) {
        lifecycle.ensureInitialized()
        if (!initialized) return
        cycleRepeatModeIfAllowed(commandSource)
    }

    private fun cycleRepeatModeIfAllowed(commandSource: PlaybackCommandSource) {
        if (LanPlayerQueueBinding.cycleRepeat(commandSource)) return
        if (commandGuard.shouldBlockLocalRoomControl(commandSource)) return
        changeRepeatMode(PlayerQueueNavigationOwner.nextRepeatMode(repeatModeSetting), commandSource)
    }

    /** 直接设为指定循环模式，供能给出目标模式的外部控制器使用；已经是该模式时不产生任何动作 */
    fun setRepeatModeImpl(
        repeatMode: Int,
        commandSource: PlaybackCommandSource = PlaybackCommandSource.LOCAL
    ) {
        lifecycle.ensureInitialized()
        if (!initialized) return
        if (LanPlayerQueueBinding.repeat(repeatMode, commandSource)) return
        // 先比较再判断房间权限，车机重发当前模式时不弹无权操作的提示
        if (repeatModeSetting == repeatMode || commandGuard.shouldBlockLocalRoomControl(commandSource)) return
        changeRepeatMode(repeatMode, commandSource)
    }

    private fun changeRepeatMode(newMode: Int, commandSource: PlaybackCommandSource) {
        val previousMode = repeatModeSetting
        nowPlaying.updateRepeatModeSetting(newMode)
        managedStart.syncExoRepeatMode()
        nowPlaying.publishRepeatMode(newMode)
        moe.ouom.neriplayer.core.player.dlna.session.DlnaCastManager.invalidateQueuedNext()
        NPLogger.d(
            "NERI-PlayerManager",
            "changeRepeatMode: previousMode=$previousMode, newMode=$newMode, exoRepeatMode=${player.repeatMode}"
        )
        statePersistence.scheduleStatePersist()
        eventChannels.emitPlaybackCommand(
            type = "PLAYBACK_MODE",
            source = commandSource,
            repeatMode = newMode,
            shuffleEnabled = player.shuffleModeEnabled
        )
    }

    fun setShuffleImpl(
        enabled: Boolean,
        commandSource: PlaybackCommandSource = PlaybackCommandSource.LOCAL
    ) {
        lifecycle.ensureInitialized()
        if (!initialized) return
        setShuffleIfAllowed(enabled, commandSource)
    }

    private fun setShuffleIfAllowed(enabled: Boolean, commandSource: PlaybackCommandSource) {
        if (LanPlayerQueueBinding.shuffle(enabled, commandSource)) return
        if (commandGuard.shouldBlockLocalRoomControl(commandSource)) return
        heartbeat.turnOffHeartbeatBeforeShuffle(enabled, commandSource)
        applyShuffleRequest(enabled, commandSource)
    }

    private fun applyShuffleRequest(enabled: Boolean, commandSource: PlaybackCommandSource) {
        if (player.shuffleModeEnabled == enabled) {
            handleUnchangedShuffleMode(enabled)
            return
        }
        changeShuffleMode(enabled, commandSource)
    }

    private fun handleUnchangedShuffleMode(enabled: Boolean) {
        if (!enabled) clearStaleShuffleRestoreSnapshot()
    }

    private fun clearStaleShuffleRestoreSnapshot() {
        val hadRestoreSnapshot = queueStore.clearShuffleRestore()
        if (hadRestoreSnapshot) {
            statePersistenceWriter.invalidate()
            statePersistence.scheduleStatePersist()
        }
    }

    private fun changeShuffleMode(enabled: Boolean, commandSource: PlaybackCommandSource) {
        NPLogger.d(
            "NERI-PlayerManager",
            "setShuffle: enabled=$enabled, currentIndex=$currentIndex, queueSize=${currentPlaylist.size}"
        )
        updateQueueShuffleMode(enabled, commandSource)
        player.shuffleModeEnabled = enabled
        genericUrlPrefetch.retargetNextTrack()
        moe.ouom.neriplayer.core.player.dlna.session.DlnaCastManager.invalidateQueuedNext()
        statePersistence.scheduleStatePersist()
        eventChannels.emitPlaybackCommand(
            type = "PLAYBACK_MODE",
            source = commandSource,
            queue = currentPlaylist.toList(),
            currentIndex = currentIndex,
            repeatMode = repeatModeSetting,
            shuffleEnabled = enabled
        )
    }

    private fun updateQueueShuffleMode(enabled: Boolean, commandSource: PlaybackCommandSource) {
        if (commandSource == PlaybackCommandSource.REMOTE_SYNC) {
            queueStore.setShuffleMode(enabled, clearRestore = true)
            return
        }
        publishShuffledCurrentSong(queueStore.setLocalShuffle(enabled, currentSongFlow.value))
    }

    fun applyListenTogetherPlaybackModeImpl(
        repeatMode: Int?,
        shuffleEnabled: Boolean?
    ) {
        val update = PlayerQueueNavigationOwner.remoteModeUpdate(
            currentRepeatMode = repeatModeSetting,
            currentShuffleEnabled = shuffleModeFlow.value,
            requestedRepeatMode = repeatMode,
            requestedShuffleEnabled = shuffleEnabled,
        ) ?: return
        NPLogger.d("NERI-PlayerManager", "apply room playback mode: repeatMode=${update.repeatMode}, shuffle=${update.shuffleEnabled}")
        applyRemoteRepeatMode(update.repeatMode)
        applyRemoteShuffleMode(update.shuffleEnabled)
        statePersistence.scheduleStatePersist()
    }

    private fun applyRemoteRepeatMode(repeatMode: Int?) {
        if (repeatMode == null) return
        nowPlaying.updateRepeatModeSetting(repeatMode)
        syncRemoteRepeatModeIfInitialized()
        nowPlaying.publishRepeatMode(repeatModeSetting)
    }

    private fun syncRemoteRepeatModeIfInitialized() {
        if (engine.isPlayerInitialized()) managedStart.syncExoRepeatMode()
    }

    private fun applyRemoteShuffleMode(enabled: Boolean?) {
        if (enabled == null) return
        queueStore.setShuffleMode(enabled)
        syncRemoteShuffleModeIfInitialized(enabled)
    }

    private fun syncRemoteShuffleModeIfInitialized(enabled: Boolean) {
        if (engine.isPlayerInitialized()) player.shuffleModeEnabled = enabled
    }
}

internal interface PlaybackSongPublicationPort {
    fun setCurrentSongForPlayback(song: SongItem?, syncLyricon: Boolean = true)
    fun bumpCurrentQueueDisplayRevision()
}
