package moe.ouom.neriplayer.core.player.dlna.session

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.dlna.protocol.UpnpControlClient
import moe.ouom.neriplayer.core.player.dlna.server.DlnaMediaServer
import moe.ouom.neriplayer.core.player.dlna.session.trackend.DlnaReplayDetector
import moe.ouom.neriplayer.core.player.dlna.session.trackend.DlnaTrackEndClock
import moe.ouom.neriplayer.data.model.playback.dlna.DlnaDevice
import moe.ouom.neriplayer.data.model.playback.dlna.DlnaTransportState

internal fun interface DlnaPollNudge {
    fun nudgePolling()
}

internal fun interface DlnaRendererDisconnectPort {
    suspend fun handleRendererUnreachable(device: DlnaDevice, connectionGen: Long)
}

internal class DlnaTransportMonitor(
    private val session: DlnaCastSession,
    private val progress: DlnaTransportProgress,
    private val seek: DlnaSeekState,
    private val tracks: DlnaTrackCasting,
    private val controlClient: UpnpControlClient,
    private val mediaServer: DlnaMediaServer,
    private val lockController: () -> DlnaNetworkAndLockController,
    private val disconnectPort: DlnaRendererDisconnectPort
) {
    private val rendererReachability = DlnaRendererReachability()
    private val replayDetector = DlnaReplayDetector(progress, seek)
    private val genaRenewal = DlnaGenaRenewalScheduler(session.scope, controlClient::renewGena) {
        NPLogger.w(DLNA_CAST_LOG_TAG, "GENA renew failed", it)
    }
    private val pollNudgeChannel = Channel<Unit>(Channel.CONFLATED)
    private var pollJob: Job? = null

    var activeGenaSid: String? = null
        private set
    var activeGenaEventSubUrl: String? = null
        private set

    fun nudgePolling() {
        pollNudgeChannel.trySend(Unit)
    }

    fun cancelPolling() {
        pollJob?.cancel()
    }

    fun clearGenaSubscription() {
        activeGenaSid = null
        activeGenaEventSubUrl = null
        genaRenewal.cancel()
    }

    fun startPollingLoop(device: DlnaDevice, connectionGen: Long) {
        pollJob?.cancel()
        rendererReachability.reset()
        pollJob = session.scope.launch {
            val trackEndClock = DlnaTrackEndClock()
            while (isActive &&
                session.connectionGeneration == connectionGen &&
                session.castState.activeDevice?.udn == device.udn
            ) {
                val activeTrackGen = session.trackGeneration
                // 采样前绑定 seek 序号：若本次轮询期间用户发起了 seek，这份采样的位置可能已过期，不能参与回绕判定
                val pollSeekSeq = seek.seekSequence
                val nearReplay = isNearReplayPoint(device, trackEndClock.remainingMs(activeTrackGen, pollSeekSeq, metadataDurationMs(), monotonicBootElapsedMs()))
                val transport = controlClient.getTransportState(device).getOrNull()
                val posInfo = controlClient.getPositionInfo(device).getOrNull()
                // 曲尾快轮询期间省掉音量查询，缩短每轮串行 SOAP 耗时
                val vol = if (!nearReplay && session.castState.volumeSupported) {
                    controlClient.getVolume(device).getOrNull()
                } else null

                if (session.connectionGeneration != connectionGen) break
                val nowMonoMs = monotonicBootElapsedMs()
                val leftoverPosition = transport == DlnaTransportState.PLAYING && replayDetector.isLeftoverOfPreviousTrack(posInfo, nowMonoMs)
                trackEndClock.observe(activeTrackGen, pollSeekSeq, transport, posInfo.takeUnless { leftoverPosition }, nowMonoMs)
                val elapsedSinceLastPlayingMs = elapsedSinceLastPlayingSampleMs(progress.lastPlayingPositionMs, progress.lastPlayingSampleMonoMs, nowMonoMs)
                val playCmdSentForGen = (progress.playCommandConfirmedGen == activeTrackGen)
                val elapsedSincePlayCmdMs = if (playCmdSentForGen && progress.playCommandSentBootMs > 0L) (nowMonoMs - progress.playCommandSentBootMs).coerceAtLeast(0L) else 0L
                val soapReachable = transport != null || posInfo != null || vol != null
                if (rendererReachability.record(soapReachable, nowMonoMs, mediaServer.lastPeerActivityBootMs)) {
                    disconnectPort.handleRendererUnreachable(device, connectionGen)
                    break
                }
                val startupGrace = isStartupPauseGraceActive(progress.hasStartedPlayingInGeneration, playCmdSentForGen, elapsedSincePlayCmdMs)
                val confirmedMidPause = session.rendererMediaConfirmed && isMidTrackPause(transport, posInfo?.positionMs, posInfo?.durationMs, startupGrace, progress.lastPlayingPositionMs, elapsedSinceLastPlayingMs, playCmdSentForGen, progress.playCommandStartPosMs, elapsedSincePlayCmdMs)
                lockController().followTransport(transport, session.desiredRemotePlaying, confirmedMidPause)
                if (shouldAdoptExternalResume(transport, progress.currentTrackUriLoadedGen == activeTrackGen, session.userPausedOrStopped, session.desiredRemotePlaying, nowMonoMs, progress.lastUserPauseAtMs)) {
                    NPLogger.i(DLNA_CAST_LOG_TAG, "playback resumed on the renderer itself: gen=$activeTrackGen")
                    synchronized(session.sessionStateLock) {
                        session.updateDesiredRemotePlaying(true)
                        session.markUserPausedOrStopped(false)
                    }
                }

                val remainingMs = trackEndClock.remainingMs(activeTrackGen, pollSeekSeq, metadataDurationMs(), nowMonoMs)
                if (transport != null && progress.currentTrackUriLoadedGen == activeTrackGen) {
                    if (handleQueuedTrackTransition(device, connectionGen, activeTrackGen, transport, posInfo, vol)) {
                        withTimeoutOrNull(DLNA_POLL_INTERVAL_MS) { pollNudgeChannel.receive() }
                        continue
                    }
                    if (!leftoverPosition) {
                        if (transport == DlnaTransportState.PLAYING && posInfo?.positionReported == true &&
                            preCutBeforeReplay(device, connectionGen, activeTrackGen, pollSeekSeq, remainingMs)
                        ) continue
                        publishTrackPoll(
                            device, connectionGen, activeTrackGen, transport, posInfo, vol, nowMonoMs,
                            elapsedSinceLastPlayingMs, playCmdSentForGen, elapsedSincePlayCmdMs, pollSeekSeq
                        )
                    }
                } else if (vol != null && session.connectionGeneration == connectionGen) {
                    session.updateCastState { it.copy(remoteVolume = vol) }
                }
                val pollIntervalMs = dlnaPollIntervalMs(session.userPausedOrStopped, session.desiredRemotePlaying, isNearReplayPoint(device, remainingMs))
                withTimeoutOrNull(pollIntervalMs) { pollNudgeChannel.receive() }
            }
        }
    }

    /** 只有已确认会在曲尾重播的渲染器才进入快轮询；位置停住不动时剩余时间为 null，退回普通轮询 */
    private fun isNearReplayPoint(device: DlnaDevice, remainingMs: Long?): Boolean =
        remainingMs != null && remainingMs <= DLNA_NEAR_END_POLL_TAIL_MS && progress.rendererReplaysAtEof(device.udn)

    private fun resolveDurationMs(reportedDurationMs: Long?): Long =
        reportedDurationMs?.takeIf { it > 0L }
            ?: session.castState.currentSnapshot?.durationMs?.takeIf { it > 0L }
            ?: session.castState.remoteDurationMs

    private fun metadataDurationMs(): Long = session.castState.currentSnapshot?.durationMs ?: 0L

    /**
     * 已确认该渲染器会在曲尾重播时，在预测到达曲尾前提前切到预取的下一首，
     * 让 Stop/SetURI/Play 在渲染器回绕之前抵达。返回 true 表示本轮已处理完。
     */
    private suspend fun preCutBeforeReplay(
        device: DlnaDevice,
        connectionGen: Long,
        activeTrackGen: Long,
        pollSeekSeq: Long,
        remainingMs: Long?
    ): Boolean {
        if (remainingMs == null || remainingMs !in 0L..DLNA_PRECUT_LEAD_MS) return false
        if (!progress.rendererReplaysAtEof(device.udn)) return false
        // 单曲循环时渲染器自己的重播就是下一轮，不用抢在曲尾前切
        if (tracks.isCurrentSongQueuedNext()) return false
        if (pollSeekSeq != seek.seekSequence || seek.isSeekInFlight(monotonicBootElapsedMs())) return false
        return cutOverToQueuedNext(device, connectionGen, activeTrackGen, pollSeekSeq)
    }

    /** 返回 false 表示没有可用的预取曲目、渲染器未被改动，由调用方按原路径继续 */
    private suspend fun cutOverToQueuedNext(device: DlnaDevice, connectionGen: Long, activeTrackGen: Long, seekSequence: Long): Boolean =
        when (tracks.cutOverToQueuedNext(device, connectionGen, activeTrackGen, seekSequence)) {
            DlnaCutoverResult.NOT_READY -> false
            DlnaCutoverResult.SWITCHED -> true
            DlnaCutoverResult.INTERRUPTED -> {
                // 旧歌已经停下但下一首没切成功，按正常曲末推进队列
                if (!tracks.keepInterruptedTrack(connectionGen, activeTrackGen, seekSequence)) {
                    dispatchTrackEndedFromPoll(connectionGen, activeTrackGen)
                }
                true
            }
        }

    private suspend fun handleQueuedTrackTransition(
        device: DlnaDevice,
        connectionGen: Long,
        activeTrackGen: Long,
        transport: DlnaTransportState,
        posInfo: UpnpControlClient.PositionInfo?,
        vol: Int?
    ): Boolean {
        val pendingNext = tracks.queuedNext
        if (pendingNext != null &&
            pendingNext.forGenerationId == activeTrackGen &&
            pendingNext.sentToRenderer &&
            posInfo != null &&
            DlnaCastStateMachine.matchesNextTrackUri(
                reportedTrackUri = posInfo.trackUri,
                expectedNextUrl = pendingNext.streamUrl,
                expectedNextPath = pendingNext.streamPath
            )
        ) {
            if (transport == DlnaTransportState.PLAYING ||
                transport == DlnaTransportState.TRANSITIONING
            ) {
                tracks.promoteGaplessNextTrack(device, connectionGen, pendingNext, posInfo, vol)
                progress.observeTransportState(transport)
                return true
            } else if (!session.userPausedOrStopped && transport == DlnaTransportState.PAUSED_PLAYBACK) {
                // 渲染器切入 NextURI（封面与元数据已加载）却停在 00:00 暂停态：补发 Play 并晋升为当前曲目
                val resumed = session.transportMutex.withLock {
                    session.connectionGeneration == connectionGen && controlClient.play(device).isSuccess
                }
                if (resumed) tracks.promoteGaplessNextTrack(device, connectionGen, pendingNext, posInfo, vol)
                else dispatchTrackEndedFromPoll(connectionGen, activeTrackGen)
                return true
            } else if (!session.userPausedOrStopped &&
                (transport == DlnaTransportState.STOPPED ||
                    transport == DlnaTransportState.NO_MEDIA_PRESENT)
            ) {
                // Renderer advanced TrackURI to NextURI at EOF and halted instead of playing
                dispatchTrackEndedFromPoll(connectionGen, activeTrackGen)
                return true
            }
        }
        return false
    }

    private suspend fun publishTrackPoll(
        device: DlnaDevice,
        connectionGen: Long,
        activeTrackGen: Long,
        transport: DlnaTransportState,
        posInfo: UpnpControlClient.PositionInfo?,
        vol: Int?,
        nowMonoMs: Long,
        elapsedSinceLastPlayingMs: Long,
        playCmdSentForGen: Boolean,
        elapsedSincePlayCmdMs: Long,
        pollSeekSeq: Long
    ) {
        val stoppedLike = transport == DlnaTransportState.STOPPED ||
            transport == DlnaTransportState.NO_MEDIA_PRESENT
        progress.recordStoppedPoll(stoppedLike)

        val positionSampleValid = posInfo?.positionReported == true
        val posMs = posInfo?.positionMs ?: session.castState.remotePositionMs
        val durMs = resolveDurationMs(posInfo?.durationMs)
        val canJudgeTrackEnd = !session.userPausedOrStopped && (progress.hasStartedPlayingInGeneration || playCmdSentForGen)
        // 与 seekRemote 的记账互斥，否则 seek 前的曲尾位置可能在 seek 之后又写回基线
        val sampleSettled = synchronized(session.sessionStateLock) {
            replayDetector.record(
                DlnaReplayDetector.Sample(transport, posMs, durMs, posInfo?.trackUri, positionSampleValid, pollSeekSeq, nowMonoMs),
                canDetectReplay = canJudgeTrackEnd
            )
        }
        // seek 生效前渲染器可能短暂停下重新缓冲，此时的 STOPPED/00:00 不是播完；真停了会在之后的轮询里判定
        if (stoppedLike && !sampleSettled) return
        if (canJudgeTrackEnd &&
            sampleSettled &&
            transport == DlnaTransportState.PAUSED_PLAYBACK &&
            DlnaCastStateMachine.isPausedAtTrackEnd(
                positionMs = posMs,
                durationMs = durMs,
                lastPlayingPositionMs = progress.lastPlayingPositionMs,
                elapsedSinceLastPlayingPollMs = elapsedSinceLastPlayingMs,
                playCommandSentInGeneration = playCmdSentForGen,
                playCommandStartPositionMs = progress.playCommandStartPosMs,
                elapsedSincePlayCommandMs = elapsedSincePlayCmdMs
            )
        ) {
            progress.recordEndPausedPoll()
        } else {
            progress.resetEndPausedPolls()
        }

        val decision = DlnaCastStateMachine.evaluatePoll(
            DlnaCastStateMachine.PollObservation(
                previousState = progress.lastObservedTransportState,
                currentState = transport,
                positionMs = posMs,
                durationMs = durMs,
                userPausedOrStopped = session.userPausedOrStopped,
                generationId = activeTrackGen,
                activeGenerationId = session.trackGeneration,
                hasStartedPlayingInGeneration = progress.hasStartedPlayingInGeneration,
                consecutiveStoppedPolls = progress.consecutiveStoppedPolls,
                lastPlayingPositionMs = progress.lastPlayingPositionMs,
                consecutiveEndPausedPolls = progress.consecutiveEndPausedPolls,
                elapsedSinceLastPlayingPollMs = elapsedSinceLastPlayingMs,
                playCommandSentInGeneration = playCmdSentForGen,
                playCommandStartPositionMs = progress.playCommandStartPosMs,
                elapsedSincePlayCommandMs = elapsedSincePlayCmdMs,
                trackUri = posInfo?.trackUri,
                lastPlayingTrackUri = progress.lastPlayingTrackUri,
                consecutivePlayingRewindPolls = progress.consecutivePlayingRewindPolls,
                playingRewindCandidatePositionMs = progress.playingRewindCandidatePositionMs,
                positionSampleValid = positionSampleValid,
                rendererReplaysAtEof = progress.rendererReplaysAtEof(device.udn)
            )
        )
        if (decision !is DlnaCastStateMachine.PollDecision.KeepPolling ||
            transport == DlnaTransportState.TRANSITIONING
        ) {
            if (progress.lastObservedTransportState != transport) {
                NPLogger.d(
                    DLNA_CAST_LOG_TAG,
                    "renderer state ${progress.lastObservedTransportState} -> $transport: gen=$activeTrackGen, positionMs=$posMs, durationMs=$durMs"
                )
            }
            progress.observeTransportState(transport)
        }

        when (decision) {
            is DlnaCastStateMachine.PollDecision.SyncPlayback -> {
                if (decision.markStartedPlaying) {
                    val firstStart = !progress.hasStartedPlayingInGeneration
                    progress.markStartedPlaying(true)
                    session.markRendererMediaConfirmed(true)
                    session.saveHandoffSnapshot(null)
                    if (firstStart || (tracks.queuedNext?.forGenerationId != activeTrackGen)) {
                        tracks.scheduleNextTrackPrequeue(device, connectionGen, activeTrackGen)
                    }
                }
                session.updateCastState {
                    it.copy(
                        transportState = transport,
                        remotePositionMs = decision.positionMs,
                        remoteDurationMs = decision.durationMs,
                        remoteVolume = vol ?: it.remoteVolume
                    )
                }
                withContext(Dispatchers.Main) {
                    if (session.isCurrentSessionAndTrack(connectionGen, activeTrackGen, device.udn)) {
                        session.playerHost?.onDlnaPlaybackStateChanged(
                            isPlaying = decision.isPlaying,
                            positionMs = decision.positionMs,
                            durationMs = decision.durationMs
                        )
                    }
                }
            }
            is DlnaCastStateMachine.PollDecision.TrackEnded ->
                finishTrackFromPoll(device, connectionGen, decision.generationId, replayed = transport == DlnaTransportState.PLAYING, durMs, pollSeekSeq)
            DlnaCastStateMachine.PollDecision.KeepPolling -> {
                if (vol != null) {
                    session.updateCastState { it.copy(remoteVolume = vol) }
                }
            }
        }
    }

    private suspend fun finishTrackFromPoll(
        device: DlnaDevice,
        connectionGen: Long,
        endedGen: Long,
        replayed: Boolean,
        durationMs: Long,
        pollSeekSeq: Long
    ) {
        if (replayed) {
            NPLogger.i(
                DLNA_CAST_LOG_TAG,
                "renderer replayed the finished track while PLAYING: gen=$endedGen, " +
                    "lastPlayingPositionMs=${progress.lastPlayingPositionMs}, durationMs=$durationMs"
            )
            // 时长未知时回绕也可能是用户在音响上从头播放，不能据此认定设备行为
            if (durationMs > 0L) progress.markRendererReplayedAtEof(device.udn)
            if (tracks.adoptReplayAsNext(device, connectionGen, endedGen)) return
            // 优先切到已经预取好的下一首，省掉重新解析 URL 的时间，避免旧歌继续重播
            if (cutOverToQueuedNext(device, connectionGen, endedGen, pollSeekSeq)) return
            // 刚按下的暂停或拖动优先于自动切到下一首
            if (session.userPausedOrStopped || seek.seekSequence != pollSeekSeq) return
        }
        dispatchTrackEndedFromPoll(connectionGen, endedGen)
    }

    private suspend fun dispatchTrackEndedFromPoll(connectionGen: Long, endedGen: Long) {
        // 判定期间用户可能已经切歌，旧代际的结束不能清掉新曲目的状态
        if (session.connectionGeneration != connectionGen || session.trackGeneration != endedGen) return
        NPLogger.i(DLNA_CAST_LOG_TAG, "renderer finished track: gen=$endedGen, lastPlayingPositionMs=${progress.lastPlayingPositionMs}")
        progress.markStartedPlaying(false)
        progress.clearPlayCommand()
        progress.resetStoppedPolls()
        progress.resetEndPausedPolls()
        progress.clearLastPlayingSample()
        tracks.cancelNextPrequeue()
        tracks.clearQueuedNext()
        session.updateCastState { it.copy(transportState = DlnaTransportState.STOPPED) }
        withContext(Dispatchers.Main) {
            if (session.connectionGeneration == connectionGen) {
                session.playerHost?.onDlnaTrackEnded(endedGen)
            }
        }
    }

    fun subscribeGenaIfAvailable(device: DlnaDevice, connectionGen: Long, callbackPath: String) {
        genaRenewal.subscribeInitial(
            device = device,
            callbackPath = callbackPath,
            controlClient = controlClient,
            mediaServer = mediaServer,
            sessionLock = session.sessionStateLock,
            isCurrentConnection = { session.connectionGeneration == connectionGen },
            isActiveSid = { sid -> activeGenaSid == sid },
            onSubscribed = { eventSubUrl, sid ->
                activeGenaSid = sid
                activeGenaEventSubUrl = eventSubUrl
            }
        )
    }

    fun handleGenaNotify(values: Map<String, String>) {
        rendererReachability.reset()
        val transportRaw = values["TransportState"]
        val volumeRaw = values["Volume"]?.toIntOrNull()
        val parsedTransport = transportRaw?.let(controlClient::parseTransportState)
        session.updateCastState { state ->
            state.copy(
                transportState = parsedTransport ?: state.transportState,
                remoteVolume = volumeRaw?.let(DlnaCastStateMachine::clampRemoteVolume) ?: state.remoteVolume
            )
        }
        if (parsedTransport != null) nudgePolling()
    }
}
