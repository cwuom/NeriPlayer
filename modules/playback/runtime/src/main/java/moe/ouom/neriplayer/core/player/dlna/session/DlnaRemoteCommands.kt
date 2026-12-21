package moe.ouom.neriplayer.core.player.dlna.session

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.dlna.protocol.UpnpControlClient
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.dlna.DlnaConnectionStatus
import moe.ouom.neriplayer.data.model.playback.dlna.DlnaDevice
import moe.ouom.neriplayer.data.model.playback.dlna.DlnaTransportState

internal interface DlnaRemoteCommandPort {
    fun isCastRunning(): Boolean
    fun restartCast(song: SongItem, positionMs: Long, connectionGen: Long)
    fun scheduleNextTrackPrequeue(device: DlnaDevice, connectionGen: Long, trackGen: Long)
}

internal class DlnaRemoteCommands(
    private val session: DlnaCastSession,
    private val progress: DlnaTransportProgress,
    private val seek: DlnaSeekState,
    private val controlClient: UpnpControlClient,
    private val lockController: () -> DlnaNetworkAndLockController,
    private val trackPort: DlnaRemoteCommandPort,
    private val pollNudge: DlnaPollNudge
) {
    private val volumeMutex = Mutex()

    @Volatile
    private var pendingVolumeCommand: PendingVolumeCommand? = null

    fun clearPendingVolume() {
        pendingVolumeCommand = null
    }

    fun playRemote() {
        val device: DlnaDevice
        val expectedConnGen: Long
        val expectedTrackGen: Long
        synchronized(session.sessionStateLock) {
            val state = session.castState
            device = state.activeDevice ?: return
            session.updateDesiredRemotePlaying(true)
            session.markUserPausedOrStopped(false)
            progress.markStartedPlaying(false)
            progress.confirmPlayCommandGeneration(-1L)
            progress.recordPlayCommandTime(0L)
            progress.resetStoppedPolls()
            progress.resetEndPausedPolls()
            if (!session.rendererMediaConfirmed) {
                session.saveHandoffSnapshot(session.pendingHandoffSnapshot?.copy(wasPlaying = true))
            }
            if (state.connectionStatus == DlnaConnectionStatus.CONNECTING) {
                session.deferConnectCast(session.pendingConnectCastRequest?.copy(autoPlay = true))
                return
            }
            expectedConnGen = session.connectionGeneration
            expectedTrackGen = session.trackGeneration
        }
        NPLogger.d(DLNA_CAST_LOG_TAG, "remote play requested: gen=$expectedTrackGen, loadedGen=${progress.currentTrackUriLoadedGen}")
        lockController().acquireCastLocks(forceRenew = true)
        val expectedUdn = device.udn
        session.scope.launch {
            val current = session.castState
            if (current.currentSnapshot == null ||
                progress.currentTrackUriLoadedGen != expectedTrackGen ||
                current.transportState == DlnaTransportState.NO_MEDIA_PRESENT
            ) {
                if (trackPort.isCastRunning()) {
                    // castSongInternal is already running and will observe session.updateDesiredRemotePlaying(true)
                    return@launch
                }
                val song = session.playerHost?.currentSong() ?: return@launch
                val resumeMs = current.remotePositionMs.takeIf { it > 0L }
                    ?: (session.playerHost?.currentPositionMs() ?: 0L)
                trackPort.restartCast(song, resumeMs, expectedConnGen)
                return@launch
            }
            session.transportMutex.withLock {
                if (!session.isCurrentSessionAndTrack(expectedConnGen, expectedTrackGen, expectedUdn)) return@launch
                controlClient.play(device)
            }.onSuccess {
                if (!session.isCurrentSessionAndTrack(expectedConnGen, expectedTrackGen, expectedUdn)) return@onSuccess
                val pendingSeek = seek.pendingPausedSeekMs
                if (pendingSeek != null) {
                    seek.deferPausedSeek(null)
                    val prePausedSeekSeq = seek.seekSequence
                    val seekStale = { !session.isCurrentSessionAndTrack(expectedConnGen, expectedTrackGen, expectedUdn) }
                    awaitReadyForPostPlaySeek(device, controlClient, seekStale) { session.desiredRemotePlaying }
                    if (!seekStale() && seek.seekSequence == prePausedSeekSeq) {
                        controlClient.seekRelTime(device, pendingSeek)
                    }
                }
                if (!session.isCurrentSessionAndTrack(expectedConnGen, expectedTrackGen, expectedUdn)) return@onSuccess
                val playStale = { !session.isCurrentSessionAndTrack(expectedConnGen, expectedTrackGen, expectedUdn) }
                val current = session.castState
                if (reconcilePauseRequestedDuringPlay(device, playStale, current.remotePositionMs, current.remoteDurationMs)) return@onSuccess
                synchronized(session.sessionStateLock) {
                    if (session.isCurrentSessionAndTrack(expectedConnGen, expectedTrackGen, expectedUdn)) {
                        progress.confirmPlayCommandGeneration(expectedTrackGen)
                        progress.recordPlayCommandTime(monotonicBootElapsedMs())
                        progress.recordPlayCommandStart(session.castState.remotePositionMs.coerceAtLeast(0L))
                        progress.resetStoppedPolls()
                    }
                }
                session.updateCastState { it.copy(transportState = DlnaTransportState.PLAYING, errorMessage = null) }
                withContext(Dispatchers.Main) {
                    if (session.isCurrentSessionAndTrack(expectedConnGen, expectedTrackGen, expectedUdn)) {
                        session.playerHost?.onDlnaPlaybackStateChanged(
                            isPlaying = true,
                            positionMs = session.castState.remotePositionMs,
                            durationMs = session.castState.remoteDurationMs
                        )
                    }
                }
                if (session.isCurrentSessionAndTrack(expectedConnGen, expectedTrackGen, expectedUdn)) {
                    trackPort.scheduleNextTrackPrequeue(device, expectedConnGen, expectedTrackGen)
                    pollNudge.nudgePolling()
                }
            }.onFailure { err ->
                if (session.isCurrentSessionAndTrack(expectedConnGen, expectedTrackGen, expectedUdn)) {
                    session.updateCastState { it.copy(errorMessage = err.message) }
                }
            }
        }
    }

    // Play 还在往返时用户按了暂停：那次 pause 可能因渲染器尚未进入 PLAYING 而失败，这里补发并按暂停发布
    suspend fun reconcilePauseRequestedDuringPlay(device: DlnaDevice, isStale: () -> Boolean, positionMs: Long, durationMs: Long): Boolean {
        if (session.desiredRemotePlaying || isStale()) return false
        controlClient.pause(device)
        if (isStale()) return true
        session.updateCastState { it.copy(transportState = DlnaTransportState.PAUSED_PLAYBACK, remotePositionMs = positionMs) }
        withContext(Dispatchers.Main) {
            if (!isStale()) session.playerHost?.onDlnaPlaybackStateChanged(isPlaying = false, positionMs = positionMs, durationMs = durationMs)
        }
        pollNudge.nudgePolling()
        return true
    }

    fun pauseRemote() {
        val device: DlnaDevice
        val expectedConnGen: Long
        val expectedTrackGen: Long
        synchronized(session.sessionStateLock) {
            val state = session.castState
            device = state.activeDevice ?: return
            session.updateDesiredRemotePlaying(false)
            session.markUserPausedOrStopped(true)
            progress.recordUserPause(monotonicBootElapsedMs())
            progress.resetEndPausedPolls()
            if (!session.rendererMediaConfirmed) {
                session.saveHandoffSnapshot(session.pendingHandoffSnapshot?.copy(wasPlaying = false))
            }
            if (state.connectionStatus == DlnaConnectionStatus.CONNECTING) {
                session.deferConnectCast(session.pendingConnectCastRequest?.copy(autoPlay = false))
                return
            }
            expectedConnGen = session.connectionGeneration
            expectedTrackGen = session.trackGeneration
        }
        NPLogger.d(DLNA_CAST_LOG_TAG, "remote pause requested: gen=$expectedTrackGen, loadedGen=${progress.currentTrackUriLoadedGen}")
        // 暂停期间不需要低延迟 Wi-Fi 和唤醒锁，继续持有只会耗电；恢复播放时 playRemote 会重新获取
        lockController().releaseCastLocks()
        val expectedUdn = device.udn
        session.scope.launch {
            if (progress.currentTrackUriLoadedGen != expectedTrackGen) {
                // castSongInternal will observe session.updateDesiredRemotePlaying(false upon URI load)
                return@launch
            }
            controlClient.pause(device).onSuccess {
                if (!session.isCurrentSessionAndTrack(expectedConnGen, expectedTrackGen, expectedUdn)) return@onSuccess
                session.updateCastState { it.copy(transportState = DlnaTransportState.PAUSED_PLAYBACK) }
                withContext(Dispatchers.Main) {
                    if (session.isCurrentSessionAndTrack(expectedConnGen, expectedTrackGen, expectedUdn)) {
                        session.playerHost?.onDlnaPlaybackStateChanged(
                            isPlaying = false,
                            positionMs = session.castState.remotePositionMs,
                            durationMs = session.castState.remoteDurationMs
                        )
                    }
                }
            }.onFailure { err ->
                if (session.isCurrentSessionAndTrack(expectedConnGen, expectedTrackGen, expectedUdn)) {
                    session.updateCastState { it.copy(errorMessage = err.message) }
                }
            }
        }
    }

    fun seekRemote(positionMs: Long) {
        val target = positionMs.coerceAtLeast(0L)
        val device: DlnaDevice
        val expectedConnGen: Long
        val activeTrackGen: Long
        val nowBootMs = monotonicBootElapsedMs()
        var seekSeq = -1L
        // Seek 失败时要把进度基线恢复到 seek 前的真实观察值。否则未确认的 target
        // （例如拖到曲尾 179s）会留在 lastPlayingPositionMs 中，Seek 被渲染器快速拒绝后，
        // 随后的片头正常采样（1s/3s）会被拼成“曲尾→片头回绕”，误判 TrackEnded 切歌。
        var positionBeforeSeek = 0L
        var sampleTimeBeforeSeek = 0L
        synchronized(session.sessionStateLock) {
            val state = session.castState
            device = state.activeDevice ?: return
            seekSeq = seek.nextSeekSequence()
            positionBeforeSeek = progress.lastPlayingPositionMs
            sampleTimeBeforeSeek = progress.lastPlayingSampleMonoMs
            seek.markSeekRequested(seekSeq, target, nowBootMs)
            seek.deferPausedSeek(null)
            progress.recordLastPlayingPosition(target)
            progress.resetPlayingRewindPolls()
            progress.recordLastPlayingSampleTime(if (target > 0L) nowBootMs else 0L)
            if (progress.playCommandConfirmedGen == session.trackGeneration) {
                progress.recordPlayCommandStart(target)
                progress.recordPlayCommandTime(nowBootMs)
            }
            progress.resetEndPausedPolls()
            session.updateCastState { it.copy(remotePositionMs = target) }
            if (!session.rendererMediaConfirmed) {
                session.saveHandoffSnapshot(session.pendingHandoffSnapshot?.copy(positionMs = target))
            }
            if (state.connectionStatus == DlnaConnectionStatus.CONNECTING) {
                session.deferConnectCast(session.pendingConnectCastRequest?.copy(startPositionMs = target))
                return
            }
            expectedConnGen = session.connectionGeneration
            activeTrackGen = session.trackGeneration
            seek.recordLatestRequest(target, activeTrackGen)

            // If current track is still preparing/buffering before SetAVTransportURI, defer seek until loaded
            if (progress.currentTrackUriLoadedGen != activeTrackGen || state.currentSnapshot == null) {
                seek.deferTrackSeek(target, activeTrackGen)
                return
            }
        }
        val expectedUdn = device.udn

        session.scope.launch {
            controlClient.seekRelTime(device, target).onSuccess {
                // Seek 从 SOAP 成功返回才真正生效：从此刻重新计时生效后的抑制窗口，
                // 避免 SOAP 在途耗时把原来 3s 窗口吃光、导致 seek 到开头被误判成曲尾回绕。
                seek.markSeekSoapCompleted(seekSeq, monotonicBootElapsedMs())
            }.onFailure { err ->
                if (!session.isCurrentSessionAndTrack(expectedConnGen, activeTrackGen, expectedUdn)) return@onFailure
                if (seek.seekSequence == seekSeq) {
                    // Seek 未生效：先把进度基线恢复到 seek 前的真实采样，再解除抑制。
                    // 未确认的 target 不能留在 rewind source 里，否则片头采样会被误判成曲末回绕。
                    progress.recordLastPlayingSample(positionBeforeSeek, sampleTimeBeforeSeek)
                    progress.resetPlayingRewindPolls()
                    seek.clearPendingSeek()
                }
                if (!session.desiredRemotePlaying || session.castState.transportState == DlnaTransportState.PAUSED_PLAYBACK) {
                    seek.deferPausedSeek(target)
                } else {
                    session.updateCastState { it.copy(errorMessage = err.message) }
                }
            }
        }
    }

    fun setRemoteVolume(volume: Int) {
        val device = session.castState.activeDevice ?: return
        val connGen = session.connectionGeneration
        val clamped = DlnaCastStateMachine.clampRemoteVolume(volume)
        pendingVolumeCommand = PendingVolumeCommand(
            deviceUdn = device.udn,
            connectionGen = connGen,
            volume = clamped
        )
        session.updateCastState { it.copy(remoteVolume = clamped) }
        session.scope.launch {
            volumeMutex.withLock {
                val cmd = pendingVolumeCommand ?: return@withLock
                if (cmd.deviceUdn != device.udn || cmd.connectionGen != connGen) {
                    // Belongs to a newer device/session; leave untouched for that worker
                    return@withLock
                }
                pendingVolumeCommand = null
                if (session.castState.activeDevice?.udn != device.udn ||
                    session.connectionGeneration != connGen
                ) {
                    return@withLock
                }
                controlClient.setVolume(device, cmd.volume).onFailure { err ->
                    if (session.connectionGeneration == connGen &&
                        session.castState.activeDevice?.udn == device.udn
                    ) {
                        session.updateCastState { it.copy(errorMessage = err.message) }
                    }
                }
            }
        }
    }
}
