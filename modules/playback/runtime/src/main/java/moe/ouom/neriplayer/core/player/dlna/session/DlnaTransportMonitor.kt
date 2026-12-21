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
            // 曲尾预测锚点：把渲染器按秒上报的位置跳变时刻对齐到单调时钟，用于提前切歌
            var anchorTrackGen = -1L
            var anchorSeekSeq = -1L
            var anchorPositionMs = 0L
            var anchorBoundaryMonoMs = 0L
            var lastPositionChangeMonoMs = 0L
            var lastPollPositionMs = -1L
            var lastPollMonoMs = 0L
            while (isActive &&
                session.connectionGeneration == connectionGen &&
                session.castState.activeDevice?.udn == device.udn
            ) {
                val activeTrackGen = session.trackGeneration
                // 采样前绑定 seek 序号：若本次轮询期间用户发起了 seek，这份采样的位置可能已过期，不能参与回绕判定
                val pollSeekSeq = seek.seekSequence
                val nearEndFastPoll = isNearTrackEndPollWindow(
                    transportState = session.castState.transportState,
                    positionMs = session.castState.remotePositionMs,
                    durationMs = session.castState.currentSnapshot?.durationMs?.takeIf { it > 0L }
                        ?: session.castState.remoteDurationMs
                )
                val transport = controlClient.getTransportState(device).getOrNull()
                val posInfo = controlClient.getPositionInfo(device).getOrNull()
                // 曲尾快轮询期间省掉音量查询，缩短每轮串行 SOAP 耗时
                val vol = if (!nearEndFastPoll && session.castState.volumeSupported) {
                    controlClient.getVolume(device).getOrNull()
                } else null

                if (session.connectionGeneration != connectionGen) break
                val nowMonoMs = monotonicBootElapsedMs()
                val previousPollMonoMs = lastPollMonoMs
                lastPollMonoMs = nowMonoMs
                if (transport == DlnaTransportState.PLAYING &&
                    posInfo != null &&
                    posInfo.positionReported &&
                    pollSeekSeq == seek.seekSequence
                ) {
                    val samplePosMs = posInfo.positionMs.coerceAtLeast(0L)
                    if (anchorTrackGen != activeTrackGen || anchorSeekSeq != pollSeekSeq) {
                        anchorTrackGen = activeTrackGen
                        anchorSeekSeq = pollSeekSeq
                        anchorPositionMs = samplePosMs
                        anchorBoundaryMonoMs = nowMonoMs
                        lastPositionChangeMonoMs = nowMonoMs
                    } else if (samplePosMs > lastPollPositionMs && samplePosMs - lastPollPositionMs <= 2_000L) {
                        // 秒级位置跳变发生在两次轮询之间，取中点作为边界时刻，误差约为半个轮询间隔
                        anchorPositionMs = samplePosMs
                        anchorBoundaryMonoMs = if (previousPollMonoMs > 0L) (previousPollMonoMs + nowMonoMs) / 2 else nowMonoMs
                        lastPositionChangeMonoMs = anchorBoundaryMonoMs
                    } else if (samplePosMs < lastPollPositionMs || samplePosMs - lastPollPositionMs > 2_000L) {
                        anchorPositionMs = samplePosMs
                        anchorBoundaryMonoMs = nowMonoMs
                        lastPositionChangeMonoMs = nowMonoMs
                    }
                    lastPollPositionMs = samplePosMs
                } else if (transport != DlnaTransportState.PLAYING) {
                    anchorTrackGen = -1L
                }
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

                if (transport != null && progress.currentTrackUriLoadedGen == activeTrackGen) {
                    if (handleQueuedTrackTransition(device, connectionGen, activeTrackGen, transport, posInfo, vol)) {
                        withTimeoutOrNull(DLNA_POLL_INTERVAL_MS) { pollNudgeChannel.receive() }
                        continue
                    }
                    // 已观测到该渲染器会在曲尾循环重播：在预测到达曲尾前提前切到预取的下一首，
                    // 让 Stop/SetURI/Play 在渲染器回绕之前抵达。仅当位置持续推进且预取流就绪时触发。
                    if (transport == DlnaTransportState.PLAYING &&
                        posInfo != null &&
                        posInfo.positionReported &&
                        !session.userPausedOrStopped &&
                        pollSeekSeq == seek.seekSequence &&
                        !seek.isSeekInFlight(nowMonoMs) &&
                        (progress.hasStartedPlayingInGeneration || playCmdSentForGen) &&
                        progress.rendererReplaysAtEof(device.udn) &&
                        anchorTrackGen == activeTrackGen &&
                        anchorSeekSeq == pollSeekSeq &&
                        anchorPositionMs > 0L &&
                        nowMonoMs - lastPositionChangeMonoMs <= 2_000L &&
                        tracks.hasReadyQueuedNext(connectionGen, activeTrackGen)
                    ) {
                        val predictedDurationMs = session.castState.currentSnapshot?.durationMs?.takeIf { it > 0L }
                            ?: posInfo.durationMs.takeIf { it > 0L }
                            ?: 0L
                        val predictedPosMs = anchorPositionMs + (nowMonoMs - anchorBoundaryMonoMs).coerceAtLeast(0L)
                        val estimatedRemainingMs = predictedDurationMs - predictedPosMs
                        if (predictedDurationMs > 0L && estimatedRemainingMs in 0L..DLNA_PRECUT_LEAD_MS) {
                            if (tracks.cutOverToQueuedNextIfReady(device, connectionGen, activeTrackGen)) {
                                NPLogger.i(
                                    DLNA_CAST_LOG_TAG,
                                    "pre-cut to queued next before predicted EOF: gen=$activeTrackGen, estimatedRemainingMs=$estimatedRemainingMs"
                                )
                                anchorTrackGen = -1L
                                continue
                            }
                        }
                    }
                    publishTrackPoll(
                        device, connectionGen, activeTrackGen, transport, posInfo, vol, nowMonoMs,
                        elapsedSinceLastPlayingMs, playCmdSentForGen, elapsedSincePlayCmdMs, pollSeekSeq
                    )
                } else if (vol != null && session.connectionGeneration == connectionGen) {
                    session.updateCastState { it.copy(remoteVolume = vol) }
                }
                val nextPollDelayMs = dlnaPollIntervalMs(
                    userPausedOrStopped = session.userPausedOrStopped,
                    desiredRemotePlaying = session.desiredRemotePlaying,
                    transportState = transport,
                    positionMs = posInfo?.positionMs ?: session.castState.remotePositionMs,
                    durationMs = posInfo?.durationMs?.takeIf { it > 0L }
                        ?: session.castState.currentSnapshot?.durationMs
                        ?: session.castState.remoteDurationMs
                )
                withTimeoutOrNull(nextPollDelayMs) { pollNudgeChannel.receive() }
            }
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
        val durMs = posInfo?.durationMs?.takeIf { it > 0L }
            ?: session.castState.currentSnapshot?.durationMs
            ?: session.castState.remoteDurationMs
        val reportedTrackUri = posInfo?.trackUri
        // seek 期间渲染器会继续上报 seek 前的旧位置：轮询跨过 seek、或采样仍未对齐 seek 目标时，
        // 都不能把这份采样用于回绕判定/曲末判定，也不能覆盖 lastPlayingPositionMs。
        val seekSequenceChangedDuringPoll = pollSeekSeq != seek.seekSequence
        val seekInFlight = seek.isSeekInFlight(nowMonoMs)
        val seekTargetReached = seekInFlight && positionSampleValid && seek.matchesPendingSeekTarget(posMs)
        if (seekTargetReached && !seekSequenceChangedDuringPoll) seek.clearPendingSeek()
        val suppressRewind = seekSequenceChangedDuringPoll || (seekInFlight && !seekTargetReached)
        // 小爱等渲染器播完仍报 PLAYING 并把 RelTime 从曲尾拉回 00:00 重播同一 URI。
        // 这里冻结曲尾采样，让状态机有机会把“回绕重播”识别成曲末。
        val rewindDetectionEnabled = !suppressRewind &&
            transport == DlnaTransportState.PLAYING &&
            !session.userPausedOrStopped &&
            (progress.hasStartedPlayingInGeneration || playCmdSentForGen) &&
            positionSampleValid
        // 首次回绕：曲尾 → 片头窗口内；后续确认：允许在候选位置上正常前进（轮询间隔下可能已到 2~3s）
        val firstRewindSample = rewindDetectionEnabled &&
            DlnaCastStateMachine.isPlayingPositionRewind(
                positionMs = posMs,
                lastPlayingPositionMs = progress.lastPlayingPositionMs,
                durationMs = durMs,
                trackUri = reportedTrackUri,
                lastPlayingTrackUri = progress.lastPlayingTrackUri
            )
        val confirmationSample = rewindDetectionEnabled &&
            progress.consecutivePlayingRewindPolls > 0 &&
            DlnaCastStateMachine.isPlayingPositionRewindConfirmation(
                positionMs = posMs,
                candidatePositionMs = progress.playingRewindCandidatePositionMs,
                durationMs = durMs,
                trackUri = reportedTrackUri,
                candidateTrackUri = progress.lastPlayingTrackUri
            )
        val playingRewind = firstRewindSample || confirmationSample
        if (playingRewind) progress.markRendererReplayedAtEof(device.udn)
        // 曲尾 5s 快轮询已经把基线冻结在曲尾附近；同一 URI 从曲尾有效跳回片头时无需再等第二轮采样，
        // 否则旧歌从 00:00 重播的时间会再叠加一轮 SOAP 往返。首份采样即直接切歌。
        val immediateRewindCutover = firstRewindSample &&
            durMs > 0L &&
            progress.lastPlayingPositionMs >= (durMs - DLNA_NEAR_END_POLL_TAIL_MS).coerceAtLeast(0L) &&
            progress.hasStartedPlayingInGeneration
        if (immediateRewindCutover) {
            NPLogger.i(
                DLNA_CAST_LOG_TAG,
                "renderer rewound at track end, cutting over immediately: gen=$activeTrackGen, " +
                    "lastPlayingPositionMs=${progress.lastPlayingPositionMs}, positionMs=$posMs, durationMs=$durMs"
            )
            // 优先用已经预取并注册好的下一首流直接切换，省掉重新解析 URL + 转码预处理的时间
            if (!tracks.cutOverToQueuedNextIfReady(device, connectionGen, activeTrackGen)) {
                dispatchTrackEndedFromPoll(connectionGen, activeTrackGen)
            }
            return
        }
        if (playingRewind) {
            val rewindPolls = progress.consecutivePlayingRewindPolls + 1
            progress.recordPlayingRewindPoll(posMs.coerceAtLeast(0L))
            if (rewindPolls == 1) {
                NPLogger.i(
                    DLNA_CAST_LOG_TAG,
                    "renderer replayed same track from start while PLAYING: gen=$activeTrackGen, " +
                        "lastPlayingPositionMs=${progress.lastPlayingPositionMs}, positionMs=$posMs, durationMs=$durMs"
                )
                // 第一份回绕采样已冻结曲尾基线，立刻取第二份确认采样，避免旧歌多播一轮轮询间隔
                nudgePolling()
            }
        } else {
            val naturalRewindCandidatePending = progress.consecutivePlayingRewindPolls > 0
            progress.resetPlayingRewindPolls()
            // 成功 seek 到片头后也会收到有效的 PLAYING/00:00 采样；它必须进入失败回滚基线，
            // 否则下一次 seek 被拒时会恢复到上一次的曲尾 179s，把正常播放的 0s/3s 拼成曲末回绕。
            // 自然回绕候选进行中时不能记录，否则会冲掉冻结的曲尾基线导致漏判真实曲末。
            if (transport == DlnaTransportState.PLAYING &&
                posMs == 0L &&
                positionSampleValid &&
                !suppressRewind &&
                !naturalRewindCandidatePending
            ) {
                progress.recordObservedZeroPosition(nowMonoMs)
            }
            if (transport == DlnaTransportState.PLAYING && posMs > 0L && positionSampleValid && !suppressRewind) {
                progress.recordLastPlayingSample(posMs, nowMonoMs)
                progress.recordPlayingTrackUri(reportedTrackUri)
            }
        }
        if (!session.userPausedOrStopped &&
            (progress.hasStartedPlayingInGeneration || playCmdSentForGen) &&
            !suppressRewind &&
            positionSampleValid &&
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
                trackUri = reportedTrackUri,
                lastPlayingTrackUri = progress.lastPlayingTrackUri,
                consecutivePlayingRewindPolls = progress.consecutivePlayingRewindPolls,
                playingRewindCandidatePositionMs = progress.playingRewindCandidatePositionMs,
                positionSampleValid = positionSampleValid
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
            is DlnaCastStateMachine.PollDecision.TrackEnded -> {
                dispatchTrackEndedFromPoll(connectionGen, decision.generationId)
            }
            DlnaCastStateMachine.PollDecision.KeepPolling -> {
                if (vol != null) {
                    session.updateCastState { it.copy(remoteVolume = vol) }
                }
            }
        }
    }

    private suspend fun dispatchTrackEndedFromPoll(connectionGen: Long, endedGen: Long) {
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
