package moe.ouom.neriplayer.core.player.dlna.session

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.dlna.audio.LosslessSourceResolver
import moe.ouom.neriplayer.core.player.dlna.protocol.DidlLiteBuilder
import moe.ouom.neriplayer.core.player.dlna.protocol.UpnpControlClient
import moe.ouom.neriplayer.core.player.dlna.server.DlnaLanAddressResolver
import moe.ouom.neriplayer.core.player.dlna.server.DlnaMediaServer
import moe.ouom.neriplayer.data.identity.sameIdentityAs
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.dlna.DlnaConnectionStatus
import moe.ouom.neriplayer.data.model.playback.dlna.DlnaDevice
import moe.ouom.neriplayer.data.model.playback.dlna.DlnaTransportState
import java.util.concurrent.atomic.AtomicLong
import moe.ouom.neriplayer.common.R as CoreCommonR

internal class DlnaTrackCasting(
    private val session: DlnaCastSession,
    private val progress: DlnaTransportProgress,
    private val seek: DlnaSeekState,
    private val commands: DlnaRemoteCommands,
    private val controlClient: UpnpControlClient,
    private val mediaServer: DlnaMediaServer,
    private val sourceResolver: () -> LosslessSourceResolver,
    private val lockController: () -> DlnaNetworkAndLockController,
    private val initialized: () -> Boolean,
    private val localize: (Int, Array<out Any>) -> String,
    private val pollNudge: DlnaPollNudge,
    private val playerHost: DlnaSessionPlayerHost,
    private val lanIpFor: (String) -> String? = DlnaLanAddressResolver::resolveLanIpv4ForTarget
) {
    private var castJob: Job? = null
    private var nextPrequeueJob: Job? = null
    private val prequeueGate = DlnaPrequeueGate()
    private val queueRevisionCounter = AtomicLong(0L)
    private val nextUriMutex = Mutex()
    private val seekGuard = DlnaSeekGuard(progress, seek, session.sessionStateLock)

    var activeStreamPath: String? = null
        private set
    @Volatile
    var queuedNext: QueuedNextTrack? = null
        private set

    private fun localized(resId: Int, vararg args: Any): String = localize(resId, args)

    fun advanceQueueRevision(): Long = queueRevisionCounter.incrementAndGet()

    fun cancelCast() {
        castJob?.cancel()
    }

    fun cancelNextPrequeue() {
        nextPrequeueJob?.cancel()
    }

    fun isCastRunning(): Boolean = castJob?.isActive == true

    fun forgetSessionStreams() {
        activeStreamPath = null
        queuedNext = null
    }

    fun startCast(
        song: SongItem,
        startPositionMs: Long,
        autoPlay: Boolean,
        preassignedGen: Long?,
        expectedConnectionGen: Long,
        admit: suspend () -> Boolean = { true }
    ) {
        castJob = session.scope.launch {
            if (admit()) castSongInternal(song, startPositionMs, autoPlay, preassignedGen, expectedConnectionGen)
        }
    }

    fun startPendingCast(request: PendingCastRequest, autoPlay: Boolean, connectionGen: Long) =
        startCast(request.song, request.startPositionMs, autoPlay, request.trackGen, connectionGen, request.admit)

    /** [admit] 不让放时什么都不交给渲染器，换哪一首由它安排 */
    fun castSong(song: SongItem, startPositionMs: Long = 0L, autoPlay: Boolean = true, admit: suspend () -> Boolean = { true }) {
        if (!session.castState.isCastingActive) return
        castJob?.cancel()
        nextPrequeueJob?.cancel()
        val connGen: Long
        val newTrackGen: Long
        val deferredUntilConnected: Boolean
        synchronized(session.sessionStateLock) {
            val state = session.castState
            if (!state.isCastingActive) return
            session.updateDesiredRemotePlaying(autoPlay)
            session.markUserPausedOrStopped(!autoPlay)
            seek.deferPausedSeek(null)
            seek.retirePendingSeek()
            seek.clearPendingTrackSeek()
            seek.clearLatestRequest()
            progress.markTrackUriLoaded(-1L)
            progress.clearPlayCommand()

            if (!session.rendererMediaConfirmed) {
                session.saveHandoffSnapshot(LocalHandoffSnapshot(
                    positionMs = startPositionMs.coerceAtLeast(0L),
                    wasPlaying = autoPlay
                ))
            }

            newTrackGen = session.nextTrackGeneration()
            connGen = session.connectionGeneration

            // If device handshake is still in progress, update pending request without aborting handshake
            if (state.connectionStatus == DlnaConnectionStatus.CONNECTING) {
                session.deferConnectCast(PendingCastRequest(
                    song = song,
                    startPositionMs = startPositionMs,
                    autoPlay = autoPlay,
                    trackGen = newTrackGen,
                    admit = admit
                ))
                deferredUntilConnected = true
            } else {
                deferredUntilConnected = false
            }

            session.updateCastState {
                it.copy(
                    currentGenerationId = newTrackGen,
                    currentSnapshot = null,
                    qualityReport = null,
                    transportState = DlnaTransportState.TRANSITIONING,
                    remotePositionMs = startPositionMs.coerceAtLeast(0L),
                    errorMessage = null
                )
            }
        }
        NPLogger.i(
            DLNA_CAST_LOG_TAG,
            "cast track: id=${song.id}, song=${song.name}, gen=$newTrackGen, positionMs=$startPositionMs, " +
                "autoPlay=$autoPlay, waitForConnection=$deferredUntilConnected"
        )
        if (deferredUntilConnected) return
        lockController().acquireCastLocks(forceRenew = true)

        startCast(
            song = song,
            startPositionMs = startPositionMs,
            autoPlay = autoPlay,
            preassignedGen = newTrackGen,
            expectedConnectionGen = connGen,
            admit = admit
        )
    }

    fun invalidateQueuedNext() {
        if (!initialized() || !session.isCastingActive()) return
        val newRev = queueRevisionCounter.incrementAndGet()
        nextPrequeueJob?.cancel()
        val device = session.castState.activeDevice ?: return
        val activeGen = session.trackGeneration
        val connGen = session.connectionGeneration
        session.scope.launch {
            nextUriMutex.withLock {
                val oldNext = queuedNext
                if (oldNext != null &&
                    session.connectionGeneration == connGen &&
                    session.trackGeneration == activeGen &&
                    oldNext.connectionGen == connGen &&
                    oldNext.forGenerationId == activeGen &&
                    oldNext.queueRevision < newRev
                ) {
                    queuedNext = null
                    if (oldNext.sentToRenderer && session.connectionGeneration == connGen) {
                        session.transportMutex.withLock {
                            if (session.connectionGeneration == connGen && queuedNext == null) {
                                runCatching { controlClient.setNextAvTransportUri(device, "", "") }
                            }
                        }
                    }
                    if (oldNext.streamPath.isNotBlank() && oldNext.streamPath != activeStreamPath) {
                        mediaServer.unregisterStream(oldNext.streamPath)
                    }
                }
            }
            if ((progress.hasStartedPlayingInGeneration || progress.playCommandConfirmedGen == activeGen) &&
                !session.userPausedOrStopped &&
                newRev == queueRevisionCounter.get() &&
                connGen == session.connectionGeneration &&
                activeGen == session.trackGeneration
            ) {
                scheduleNextTrackPrequeue(device, connGen, activeGen)
            }
        }
    }

    fun onQueueFinishedStop() {
        if (!initialized() || !session.isCastingActive()) return
        val device = session.castState.activeDevice ?: return
        castJob?.cancel()
        nextPrequeueJob?.cancel()
        val expectedConnGen: Long
        val oldPath: String?
        synchronized(session.sessionStateLock) {
            session.deferConnectCast(null)
            val stopGen = session.nextTrackGeneration()
            expectedConnGen = session.connectionGeneration
            queueRevisionCounter.incrementAndGet()
            progress.markTrackUriLoaded(-1L)
            progress.clearPlayCommand()
            seek.clearPendingTrackSeek()
            seek.clearLatestRequest()
            clearQueuedNext()
            oldPath = activeStreamPath
            activeStreamPath = null
            session.markUserPausedOrStopped(true)
            session.updateDesiredRemotePlaying(false)
            seek.deferPausedSeek(null)
            progress.markStartedPlaying(false)
            progress.resetStoppedPolls()
            progress.resetEndPausedPolls()
            progress.clearLastPlayingSample()
            session.updateCastState {
                it.copy(
                    currentGenerationId = stopGen,
                    currentSnapshot = null,
                    transportState = DlnaTransportState.STOPPED,
                    remotePositionMs = 0L
                )
            }
        }
        mediaServer.unregisterStream(oldPath)
        lockController().releaseCastLocks()
        session.scope.launch {
            session.transportMutex.withLock {
                if (session.connectionGeneration == expectedConnGen) controlClient.stop(device)
            }
        }
    }

    private suspend fun castSongInternal(
        song: SongItem,
        startPositionMs: Long,
        autoPlay: Boolean,
        preassignedGen: Long? = null,
        expectedConnectionGen: Long = session.connectionGeneration
    ) {
        if (expectedConnectionGen != session.connectionGeneration) return
        val device = session.castState.activeDevice ?: return
        val host = session.playerHost ?: return
        val gen = preassignedGen ?: session.nextTrackGeneration()
        if (gen != session.trackGeneration) return

        nextPrequeueJob?.cancel()
        clearQueuedNext()
        progress.markTrackUriLoaded(-1L)
        progress.clearPlayCommand()
        if (preassignedGen == null) {
            session.updateDesiredRemotePlaying(autoPlay)
            session.markUserPausedOrStopped(!autoPlay)
            seek.deferPausedSeek(null)
        }
        progress.markStartedPlaying(false)
        progress.resetStoppedPolls()
        progress.resetEndPausedPolls()
        progress.clearLastPlayingSample()
        progress.observeTransportState(DlnaTransportState.TRANSITIONING)

        val initialPreviewPosMs = (seek.pendingTrackSeekFor(gen) ?: startPositionMs).coerceAtLeast(0L)
        session.updateCastState {
            it.copy(
                currentGenerationId = gen,
                transportState = DlnaTransportState.TRANSITIONING,
                remotePositionMs = initialPreviewPosMs,
                statusMessage = localized(CoreCommonR.string.dlna_status_resolving_lossless),
                errorMessage = null
            )
        }

        val isStale = {
            gen != session.trackGeneration ||
                expectedConnectionGen != session.connectionGeneration
        }

        try {
            val urlResolution = host.resolveSongUrlForDlna(song, forPrequeue = false)
            if (isStale()) return
            val urlResult = when (urlResolution) {
                is DlnaUrlResolution.Success -> urlResolution.result
                DlnaUrlResolution.RequiresLogin -> {
                    failCastGeneration(gen, expectedConnectionGen, device, localized(CoreCommonR.string.dlna_err_login_required))
                    return
                }
                is DlnaUrlResolution.Failure -> {
                    val msg = urlResolution.customMessage
                        ?: localized(CoreCommonR.string.dlna_err_no_playable_url, song.name)
                    failCastGeneration(gen, expectedConnectionGen, device, msg)
                    return
                }
            }

            val options = session.castState.optionsFor(device.udn)
            val requestedLossless = isRequestedLosslessForSong(song, playerHost)
            val outcome = sourceResolver().prepareForCast(
                song = song,
                generationId = gen,
                urlResult = urlResult,
                requestedLosslessQuality = requestedLossless,
                device = device,
                options = options,
                isCancelled = isStale
            )
            if (isStale()) {
                if (outcome is LosslessSourceResolver.ResolutionOutcome.Ready) {
                    outcome.use { runCatching { it.streamContent.ephemeralFileToDeleteOnUnregister?.delete() } }
                }
                return
            }

            when (outcome) {
                is LosslessSourceResolver.ResolutionOutcome.Blocked -> {
                    NPLogger.w(DLNA_CAST_LOG_TAG, "cast blocked by quality policy: id=${song.id}, gen=$gen, reason=${outcome.reason}")
                    retireActiveTransportMedia(device, gen, expectedConnectionGen)
                    if (isStale()) return
                    session.updateCastState {
                        it.copy(
                            currentSnapshot = null,
                            qualityReport = outcome.qualityReport,
                            transportState = DlnaTransportState.STOPPED,
                            remotePositionMs = 0L,
                            remoteDurationMs = 0L,
                            errorMessage = outcome.reason,
                            statusMessage = null
                        )
                    }
                    withContext(Dispatchers.Main) {
                        if (!isStale()) {
                            host.onDlnaPlaybackStateChanged(isPlaying = false, positionMs = 0L, durationMs = 0L)
                            host.onDlnaCastError(outcome.reason)
                        }
                    }
                    return
                }
                is LosslessSourceResolver.ResolutionOutcome.Failed -> {
                    failCastGeneration(gen, expectedConnectionGen, device, outcome.reason)
                    return
                }
                is LosslessSourceResolver.ResolutionOutcome.Ready -> outcome.use {
                    castPreparedTrack(it, device, host, gen, expectedConnectionGen, startPositionMs, isStale)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            NPLogger.e(DLNA_CAST_LOG_TAG, "cast track failed: id=${song.id}, gen=$gen", e)
            if (!isStale()) {
                failCastGeneration(gen, expectedConnectionGen, device, e.message ?: "DLNA cast error")
            }
        }
    }

    private suspend fun castPreparedTrack(
        outcome: LosslessSourceResolver.ResolutionOutcome.Ready,
        device: DlnaDevice,
        host: PlayerSyncHost,
        gen: Long,
        expectedConnectionGen: Long,
        startPositionMs: Long,
        isStale: () -> Boolean
    ) {
        mediaServer.start()
        val lanIp = lanIpFor(device.host)
            ?: run {
                runCatching { outcome.streamContent.ephemeralFileToDeleteOnUnregister?.delete() }
                failCastGeneration(gen, expectedConnectionGen, device, localized(CoreCommonR.string.dlna_err_no_lan_ip))
                return
            }

        val previousStreamPath = activeStreamPath
        val newStreamPath = mediaServer.registerStream(
            extension = outcome.streamExtension,
            content = outcome.streamContent
        )
        if (isStale()) {
            mediaServer.unregisterStream(newStreamPath)
            return
        }
        val newCoverPath = outcome.coverBytes?.let(mediaServer::registerArtwork)
        val snapshot = outcome.snapshot.copy(
            streamPath = newStreamPath,
            coverPath = newCoverPath
        )
        val streamUrl = mediaServer.buildUrl(lanIp, newStreamPath)
        val coverUrl = newCoverPath?.let { mediaServer.buildUrl(lanIp, it) }
        val didl = DidlLiteBuilder.buildDidlLite(snapshot, streamUrl, coverUrl)

        NPLogger.d(
            DLNA_CAST_LOG_TAG,
            "serve track to renderer: gen=$gen, mode=${snapshot.streamMode}, type=${snapshot.contentType}, bytes=${snapshot.totalBytes}, " +
                "sampleRate=${snapshot.sampleRateHz}, bitDepth=${snapshot.bitDepth}, localIp=$lanIp, renderer=${device.host}"
        )
        activeStreamPath = newStreamPath
        if (previousStreamPath != null && previousStreamPath != newStreamPath) {
            mediaServer.unregisterStream(previousStreamPath)
        }

        // 同步 OkHttp 调用无法被取消：串行化 Stop+SetURI，并在 Stop 返回后复查，防止旧代际覆盖新 URI
        val setRes = session.transportMutex.withLock {
            controlClient.stop(device)
            if (isStale()) return
            controlClient.setAvTransportUri(device, streamUrl, didl)
        }
        if (setRes.isFailure) {
            failCastGeneration(
                gen,
                expectedConnectionGen,
                device,
                localized(
                    CoreCommonR.string.dlna_err_set_uri_failed,
                    setRes.exceptionOrNull()?.message.orEmpty()
                )
            )
            return
        }
        if (isStale()) return

        val seekSeqAtUriLoaded: Long
        val effectiveStartPosMs: Long
        synchronized(session.sessionStateLock) {
            if (isStale()) return
            progress.markTrackUriLoaded(gen)
            seekSeqAtUriLoaded = seek.seekSequence
            effectiveStartPosMs = (
                seek.pendingTrackSeekFor(gen)?.also { seek.clearPendingTrackSeek() } ?: startPositionMs
            ).coerceAtLeast(0L)
            // Play 返回前轮询就可能读到上一首残留的位置，从装入 URI 起就要能识别
            progress.recordPlayCommandStart(effectiveStartPosMs)
            progress.recordPlayCommandTime(monotonicBootElapsedMs())

            session.updateCastState {
                it.copy(
                    currentSnapshot = snapshot,
                    qualityReport = outcome.qualityReport,
                    remoteDurationMs = snapshot.durationMs,
                    remotePositionMs = effectiveStartPosMs,
                    statusMessage = localized(
                        CoreCommonR.string.dlna_status_casting_to,
                        snapshot.title,
                        device.friendlyName
                    )
                )
            }
        }

        if (session.desiredRemotePlaying) {
            playLoadedTrack(
                device, host, gen, expectedConnectionGen, snapshot.durationMs,
                effectiveStartPosMs, seekSeqAtUriLoaded, isStale
            )
        } else {
            if (effectiveStartPosMs > 1_500L && seek.seekSequence == seekSeqAtUriLoaded) {
                val seekRes = controlClient.seekRelTime(device, effectiveStartPosMs)
                if (seekRes.isSuccess) {
                    seekGuard.completed(seekSeqAtUriLoaded, monotonicBootElapsedMs())
                } else if (seek.seekSequence == seekSeqAtUriLoaded) {
                    seekGuard.failed(seekSeqAtUriLoaded)
                    seek.deferPausedSeek(effectiveStartPosMs)
                }
            }
            synchronized(session.sessionStateLock) {
                if (!isStale()) {
                    session.markRendererMediaConfirmed(true)
                    session.saveHandoffSnapshot(null)
                    session.updateCastState {
                        it.copy(transportState = DlnaTransportState.PAUSED_PLAYBACK)
                    }
                }
            }
        }
    }

    private suspend fun playLoadedTrack(
        device: DlnaDevice,
        host: PlayerSyncHost,
        gen: Long,
        expectedConnectionGen: Long,
        durationMs: Long,
        effectiveStartPosMs: Long,
        seekSeqAtUriLoaded: Long,
        isStale: () -> Boolean
    ) {
        // 与队列结束的 Stop 串行，避免在途的 Play 晚于 Stop 到达渲染器
        val playRes = session.transportMutex.withLock {
            if (isStale()) return
            controlClient.play(device)
        }
        if (playRes.isFailure) {
            failCastGeneration(
                gen,
                expectedConnectionGen,
                device,
                localized(
                    CoreCommonR.string.dlna_err_play_failed,
                    playRes.exceptionOrNull()?.message.orEmpty()
                )
            )
            return
        }
        if (isStale()) return

        val postPlaySeekMs: Long
        val seekOccurredDuringPlay: Boolean
        val seekSeqBeforeDelay: Long
        synchronized(session.sessionStateLock) {
            seekSeqBeforeDelay = seek.seekSequence
            seekOccurredDuringPlay = seekSeqBeforeDelay != seekSeqAtUriLoaded
            val pendingAfterPlay = seek.pendingTrackSeekFor(gen)
            postPlaySeekMs = when {
                pendingAfterPlay != null -> {
                    seek.clearPendingTrackSeek()
                    pendingAfterPlay.coerceAtLeast(0L)
                }
                seekOccurredDuringPlay &&
                    seek.latestRequestedSeekGen == gen &&
                    seek.latestRequestedSeekMs != null -> {
                    seek.latestRequestedSeekMs!!.coerceAtLeast(0L)
                }
                else -> effectiveStartPosMs
            }
        }

        var publishedPosMs = postPlaySeekMs
        if (postPlaySeekMs > 1_500L || (seekOccurredDuringPlay && postPlaySeekMs >= 0L)) {
            awaitReadyForPostPlaySeek(device, controlClient, isStale) { session.desiredRemotePlaying }
            if (isStale()) return
            var targetToSendAfterDelay: Long? = null
            val seqBeforeSend: Long
            synchronized(session.sessionStateLock) {
                seqBeforeSend = seek.seekSequence
                val pendingAfterDelay = seek.pendingTrackSeekFor(gen)
                if (seqBeforeSend == seekSeqBeforeDelay) {
                    targetToSendAfterDelay = postPlaySeekMs
                } else if (pendingAfterDelay != null) {
                    val updatedTarget = pendingAfterDelay.coerceAtLeast(0L)
                    targetToSendAfterDelay = updatedTarget
                    seek.clearPendingTrackSeek()
                    publishedPosMs = updatedTarget
                } else if (seek.latestRequestedSeekGen == gen && seek.latestRequestedSeekMs != null) {
                    // A newer direct user seek already fired during the 250ms window; do not overwrite it.
                    publishedPosMs = seek.latestRequestedSeekMs!!.coerceAtLeast(0L)
                }
            }
            val targetAfterDelay = targetToSendAfterDelay
            if (targetAfterDelay != null && !isStale() && !sendStartSeek(device, targetAfterDelay, seqBeforeSend)) publishedPosMs = 0L
        }
        if (isStale()) return
        if (commands.reconcilePauseRequestedDuringPlay(device, isStale, publishedPosMs, durationMs)) {
            synchronized(session.sessionStateLock) {
                if (!isStale()) {
                    session.markRendererMediaConfirmed(true)
                    session.saveHandoffSnapshot(null)
                }
            }
            return
        }
        synchronized(session.sessionStateLock) {
            if (isStale()) return
            if (seek.latestRequestedSeekGen == gen && seek.latestRequestedSeekMs != null &&
                seek.seekSequence != seekSeqBeforeDelay
            ) {
                publishedPosMs = seek.latestRequestedSeekMs!!.coerceAtLeast(0L)
            }
            session.markRendererMediaConfirmed(true)
            session.saveHandoffSnapshot(null)
            progress.confirmPlayCommandGeneration(gen)
            progress.recordPlayCommandTime(monotonicBootElapsedMs())
            progress.recordPlayCommandStart(publishedPosMs)
            progress.resetStoppedPolls()
            session.updateCastState {
                it.copy(
                    transportState = DlnaTransportState.PLAYING,
                    remotePositionMs = publishedPosMs,
                    statusMessage = localized(CoreCommonR.string.dlna_status_playing_on, device.friendlyName)
                )
            }
        }
        withContext(Dispatchers.Main) {
            if (!isStale()) {
                host.onDlnaPlaybackStateChanged(
                    isPlaying = true,
                    positionMs = publishedPosMs,
                    durationMs = durationMs
                )
            }
        }
        if (!isStale()) {
            scheduleNextTrackPrequeue(device, expectedConnectionGen, gen)
            pollNudge.nudgePolling()
        }
    }

    /** 返回 false 表示起播位置被拒绝，渲染器仍从头播放，这个目标不能再当成已播位置发布 */
    private fun sendStartSeek(device: DlnaDevice, targetMs: Long, sequence: Long): Boolean {
        seekGuard.resend(sequence, targetMs, monotonicBootElapsedMs())
        if (controlClient.seekRelTime(device, targetMs).isSuccess) {
            seekGuard.completed(sequence, monotonicBootElapsedMs())
            return true
        }
        if (!seekGuard.failed(sequence)) return true
        seek.clearLatestRequest()
        return false
    }

    fun scheduleNextTrackPrequeue(device: DlnaDevice, connGen: Long, forTrackGen: Long) {
        val existing = queuedNext
        if (existing != null &&
            existing.forGenerationId == forTrackGen &&
            (existing.sentToRenderer || existing.rejectedByRenderer)
        ) {
            return
        }
        val targetQueueRev = queueRevisionCounter.get()
        val target = DlnaPrequeueGate.Target(connGen, forTrackGen, targetQueueRev)
        if (!prequeueGate.tryBegin(target, jobActive = nextPrequeueJob?.isActive == true)) return
        nextPrequeueJob?.cancel()
        val isCancelled = {
            connGen != session.connectionGeneration ||
                forTrackGen != session.trackGeneration ||
                targetQueueRev != queueRevisionCounter.get() ||
                session.userPausedOrStopped
        }
        // 预取只是 gapless 优化，失败不能把异常抛到 SupervisorJob 外导致进程崩溃
        val prequeueErrorHandler = CoroutineExceptionHandler { _, e -> NPLogger.w(DLNA_CAST_LOG_TAG, "Next-track prequeue failed", e) }
        nextPrequeueJob = session.scope.launch(prequeueErrorHandler) {
            val jobCancelled = { !isActive || isCancelled() }
            delay(1_200L)
            if (isCancelled()) return@launch
            val host = session.playerHost ?: return@launch
            val nextSong = withContext(Dispatchers.Main) { host.peekNextAutoTrack() } ?: return@launch
            if (isCancelled()) return@launch
            val urlResolution = host.resolveSongUrlForDlna(nextSong, forPrequeue = true)
            if (isCancelled() || urlResolution !is DlnaUrlResolution.Success) {
                NPLogger.d(DLNA_CAST_LOG_TAG, "next track not prepared: id=${nextSong.id}, cancelled=${isCancelled()}")
                return@launch
            }
            val options = session.castState.optionsFor(device.udn)
            val outcome = sourceResolver().prepareForCast(
                song = nextSong,
                generationId = forTrackGen,
                urlResult = urlResolution.result,
                requestedLosslessQuality = isRequestedLosslessForSong(nextSong, playerHost),
                device = device,
                options = options,
                isCancelled = jobCancelled,
                stagingTag = "${forTrackGen}_next"
            )
            if (isCancelled() || outcome !is LosslessSourceResolver.ResolutionOutcome.Ready) {
                if (outcome is LosslessSourceResolver.ResolutionOutcome.Ready) {
                    outcome.use { runCatching { it.streamContent.ephemeralFileToDeleteOnUnregister?.delete() } }
                }
                return@launch
            }
            outcome.use {
                if (!shouldSendGaplessNextUriToRenderer(device)) {
                    // 本地磁盘缓存已预热完毕；跳过发送 SetNextAVTransportURI，避免部分固件播放中途被重置或曲尾停在 00:00 暂停态
                    runCatching { outcome.streamContent.ephemeralFileToDeleteOnUnregister?.delete() }
                    nextUriMutex.withLock {
                        if (!isCancelled()) {
                            queuedNext = QueuedNextTrack.notSent(
                                connGen, forTrackGen, targetQueueRev, nextSong,
                                outcome.snapshot, outcome.qualityReport, urlResolution.result.audioInfo
                            )
                        }
                    }
                    return@launch
                }
                val lanIp = lanIpFor(device.host) ?: run {
                    runCatching { outcome.streamContent.ephemeralFileToDeleteOnUnregister?.delete() }
                    return@launch
                }
                val nextStreamPath = mediaServer.registerStream(
                    extension = outcome.streamExtension,
                    content = outcome.streamContent
                )
                var streamHandedOff = false
                try {
                    val nextCoverPath = outcome.coverBytes?.let(mediaServer::registerArtwork)
                    val nextSnapshot = outcome.snapshot.copy(
                        streamPath = nextStreamPath,
                        coverPath = nextCoverPath
                    )
                    val nextStreamUrl = mediaServer.buildUrl(lanIp, nextStreamPath)
                    val nextCoverUrl = nextCoverPath?.let { mediaServer.buildUrl(lanIp, it) }
                    val nextDidl = DidlLiteBuilder.buildDidlLite(nextSnapshot, nextStreamUrl, nextCoverUrl)
                    nextUriMutex.withLock nextLock@{
                        if (isCancelled()) return@nextLock
                        val sendRes = session.transportMutex.withLock {
                            if (isCancelled()) return@nextLock
                            controlClient.setNextAvTransportUri(device, nextStreamUrl, nextDidl)
                        }
                        if (isCancelled()) {
                            if (sendRes.isSuccess && connGen == session.connectionGeneration) {
                                session.transportMutex.withLock {
                                    if (connGen == session.connectionGeneration) {
                                        runCatching { controlClient.setNextAvTransportUri(device, "", "") }
                                    }
                                }
                            }
                            return@nextLock
                        }
                        if (sendRes.isSuccess) {
                            queuedNext = QueuedNextTrack.accepted(
                                connGen, forTrackGen, targetQueueRev, nextSong, nextSnapshot, outcome.qualityReport,
                                urlResolution.result.audioInfo, nextStreamUrl, nextStreamPath, nextCoverPath, nextDidl
                            )
                            streamHandedOff = true
                        } else {
                            queuedNext = QueuedNextTrack.notSent(
                                connGen, forTrackGen, targetQueueRev, nextSong, nextSnapshot, outcome.qualityReport,
                                urlResolution.result.audioInfo, nextStreamUrl, nextCoverPath, nextDidl
                            )
                        }
                    }
                } finally {
                    if (!streamHandedOff) {
                        mediaServer.unregisterStream(nextStreamPath)
                    }
                }
            }
        }.also { job ->
            job.invokeOnCompletion { cause ->
                if (cause !is CancellationException && !isCancelled()) prequeueGate.markFinished(target)
            }
        }
    }

    /** 渲染器已接受、且仍对应当前曲目和队列的下一首 */
    private fun readyQueuedNext(connectionGen: Long, forTrackGen: Long): QueuedNextTrack? = queuedNext?.takeIf {
        session.connectionGeneration == connectionGen &&
            session.trackGeneration == forTrackGen &&
            it.connectionGen == connectionGen &&
            it.forGenerationId == forTrackGen &&
            it.queueRevision == queueRevisionCounter.get() &&
            it.sentToRenderer
    }

    /** 预取的下一首就是正在播的这首（单曲循环、只有一首歌的列表） */
    fun isCurrentSongQueuedNext(): Boolean {
        val next = queuedNext ?: return false
        return session.playerHost?.currentSong()?.sameIdentityAs(next.song) == true
    }

    /**
     * 渲染器自己从头重播的正是队列里的下一首：只推进队列和统计，不发传输命令，否则会打断已经开始的重播。
     * 直接问播放队列而不看预取，刚切到单曲循环时预取还没准备好。返回 false 表示下一首是别的歌，由调用方切歌。
     */
    suspend fun adoptReplayAsNext(device: DlnaDevice, connectionGen: Long, forTrackGen: Long): Boolean = withContext(Dispatchers.Main) {
        val host = session.playerHost ?: return@withContext false
        val next = host.peekNextAutoTrack() ?: return@withContext false
        if (host.currentSong()?.sameIdentityAs(next) != true) return@withContext false
        synchronized(session.sessionStateLock) {
            if (!session.isCurrentSessionAndTrack(connectionGen, forTrackGen, device.udn) || session.userPausedOrStopped) return@withContext false
            progress.clearLastPlayingSample()
            progress.confirmPlayCommandGeneration(forTrackGen)
            progress.recordPlayCommandTime(monotonicBootElapsedMs())
            progress.recordPlayCommandStart(0L)
        }
        host.onDlnaGaplessTransitionedToNext(next, queuedNext?.takeIf { it.song.sameIdentityAs(next) }?.audioInfo)
        true
    }

    /**
     * 用已预取并注册的下一首直接切换渲染器，跳过重新解析 URL 和转码预处理，缩短旧歌从 00:00 重播的时长。
     */
    suspend fun cutOverToQueuedNext(device: DlnaDevice, connectionGen: Long, forTrackGen: Long, seekSequence: Long): DlnaCutoverResult {
        val next = session.transportMutex.withLock {
            val ready = readyQueuedNext(connectionGen, forTrackGen)
            if (ready == null || session.userPausedOrStopped || seek.seekSequence != seekSequence) return DlnaCutoverResult.NOT_READY
            if (controlClient.stop(device).isFailure) return DlnaCutoverResult.NOT_READY
            // SOAP 是阻塞调用，每条命令返回后都要复查，用户可能已经切歌、换设备、拖动进度或改了队列
            val interrupted = { readyQueuedNext(connectionGen, forTrackGen) !== ready || seek.seekSequence != seekSequence }
            if (interrupted()) return DlnaCutoverResult.INTERRUPTED
            if (controlClient.setAvTransportUri(device, ready.streamUrl, ready.didl).isFailure) return DlnaCutoverResult.INTERRUPTED
            if (interrupted()) return DlnaCutoverResult.INTERRUPTED
            if (session.desiredRemotePlaying && controlClient.play(device).isFailure) return DlnaCutoverResult.INTERRUPTED
            ready
        }
        NPLogger.i(DLNA_CAST_LOG_TAG, "cut over to prepared next track: id=${next.song.id}, fromGen=$forTrackGen")
        val durationMs = next.snapshot.durationMs
        val loaded = UpnpControlClient.PositionInfo(positionMs = 0L, durationMs = durationMs, trackUri = next.streamUrl)
        val newGen = promoteQueuedNext(device, connectionGen, next, loaded, vol = null, startConfirmed = false, seekSequence)
            ?: return DlnaCutoverResult.INTERRUPTED
        val isStale = { newGen != session.trackGeneration || connectionGen != session.connectionGeneration }
        commands.reconcilePauseRequestedDuringPlay(device, isStale, positionMs = 0L, durationMs = durationMs)
        return DlnaCutoverResult.SWITCHED
    }

    /**
     * 旧歌已被停下但没切成下一首，而用户刚按了暂停或拖动了进度：留在当前曲目，按用户的位置继续，不推进队列。
     * 渲染器里装的可能已经是下一首，所以必须重新装载；暂停时由恢复播放负责重装。
     */
    fun keepInterruptedTrack(connectionGen: Long, forTrackGen: Long, seekSequence: Long): Boolean {
        if (!session.userPausedOrStopped && seek.seekSequence == seekSequence) return false
        val song = session.playerHost?.currentSong() ?: return false
        synchronized(session.sessionStateLock) {
            if (session.connectionGeneration != connectionGen || session.trackGeneration != forTrackGen) return false
            progress.markTrackUriLoaded(-1L)
            // 重装前轮询不再同步状态，留着 PLAYING 会让播放按钮一直走暂停分支
            if (session.userPausedOrStopped) session.updateCastState { it.copy(transportState = DlnaTransportState.PAUSED_PLAYBACK) }
        }
        if (!session.userPausedOrStopped) castSong(song, session.castState.remotePositionMs)
        return true
    }

    suspend fun promoteGaplessNextTrack(
        device: DlnaDevice,
        connectionGen: Long,
        observedNext: QueuedNextTrack,
        posInfo: UpnpControlClient.PositionInfo,
        vol: Int?
    ) {
        promoteQueuedNext(device, connectionGen, observedNext, posInfo, vol, startConfirmed = true, seek.seekSequence)
    }

    /**
     * 把预取的下一首晋升为当前曲目，返回新的代际；预取已失效时返回 null。
     * [seekSequence] 变化说明界面还停在上一首时用户拖动了进度，此时不晋升。
     * [startConfirmed] 为 false 表示只是刚发出 Play，渲染器可能还会短暂上报 STOPPED/00:00，要保留起播宽限。
     */
    private suspend fun promoteQueuedNext(
        device: DlnaDevice,
        connectionGen: Long,
        observedNext: QueuedNextTrack,
        posInfo: UpnpControlClient.PositionInfo,
        vol: Int?,
        startConfirmed: Boolean,
        seekSequence: Long
    ): Long? {
        val durMs = posInfo.durationMs.takeIf { it > 0L } ?: observedNext.snapshot.durationMs
        val startPosMs = promotedStartPositionMs(posInfo.positionMs)
        val statusMessage = localized(CoreCommonR.string.dlna_status_playing_on, device.friendlyName)
        val oldPath: String?
        val newGen: Long
        nextUriMutex.withLock {
            // 与 castSong 用同一把锁一次提交，否则用户此刻切歌，新曲目的状态会被晋升的后半段覆盖
            synchronized(session.sessionStateLock) {
                val currentQueued = queuedNext
                if (session.connectionGeneration != connectionGen ||
                    currentQueued !== observedNext ||
                    currentQueued.queueRevision != queueRevisionCounter.get() ||
                    currentQueued.forGenerationId != session.trackGeneration ||
                    seek.seekSequence != seekSequence
                ) {
                    return null
                }
                newGen = session.nextTrackGeneration()
                progress.markTrackUriLoaded(newGen)
                oldPath = activeStreamPath
                activeStreamPath = observedNext.streamPath
                queuedNext = null
                resetProgressForPromotion(newGen, startPosMs, posInfo.trackUri, startConfirmed)
                session.updateCastState {
                    it.copy(
                        currentGenerationId = newGen,
                        currentSnapshot = observedNext.snapshot,
                        qualityReport = observedNext.qualityReport,
                        transportState = DlnaTransportState.PLAYING,
                        remotePositionMs = startPosMs,
                        remoteDurationMs = durMs,
                        remoteVolume = vol ?: it.remoteVolume,
                        statusMessage = statusMessage
                    )
                }
            }
        }
        if (oldPath != null && oldPath != observedNext.streamPath) mediaServer.unregisterStream(oldPath)
        NPLogger.i(DLNA_CAST_LOG_TAG, "renderer moved to queued track: id=${observedNext.song.id}, gen=$newGen")
        withContext(Dispatchers.Main) {
            if (session.isCurrentSessionAndTrack(connectionGen, newGen, device.udn)) {
                session.playerHost?.onDlnaGaplessTransitionedToNext(observedNext.song, observedNext.audioInfo)
                session.playerHost?.onDlnaPlaybackStateChanged(
                    isPlaying = true,
                    positionMs = startPosMs,
                    durationMs = durMs
                )
            }
        }
        scheduleNextTrackPrequeue(device, connectionGen, newGen)
        return newGen
    }

    /**
     * 新歌播放的时间不会比距上一首最后一次采样更久；更大的位置，或接着上一首往后走的位置，是 TrackURI 先更新、RelTime 还停在上一首的曲尾，
     * 发布或记成基线会让统计多算一次、让接下来的 00:00 被当成重播。
     * 这时返回 1 而不是 0：确定是刚开始播，随后短暂的 STOPPED/00:00 不会被当成播完。
     */
    private fun promotedStartPositionMs(reportedPositionMs: Long): Long {
        val previousPositionMs = progress.lastPlayingPositionMs
        if (previousPositionMs > 0L && reportedPositionMs >= previousPositionMs) return 1L
        val sinceLastSampleMs = elapsedSinceLastPlayingSampleMs(previousPositionMs, progress.lastPlayingSampleMonoMs)
        return reportedPositionMs.takeIf { it in 0L..sinceLastSampleMs + DLNA_TRACK_START_SETTLE_MS } ?: 1L
    }

    private fun resetProgressForPromotion(newGen: Long, startPosMs: Long, trackUri: String, startConfirmed: Boolean) {
        val nowMs = monotonicBootElapsedMs()
        seek.retirePendingSeek()
        progress.resetStoppedPolls()
        progress.resetEndPausedPolls()
        progress.clearLastPlayingSample()
        if (startConfirmed) {
            progress.recordLastPlayingSample(startPosMs, nowMs)
            progress.recordPlayingTrackUri(trackUri)
        } else {
            progress.observeTransportState(DlnaTransportState.TRANSITIONING)
        }
        progress.confirmPlayCommandGeneration(newGen)
        progress.recordPlayCommandTime(nowMs)
        progress.recordPlayCommandStart(startPosMs)
        progress.markStartedPlaying(startConfirmed)
        session.markRendererMediaConfirmed(true)
        session.saveHandoffSnapshot(null)
    }

    fun clearQueuedNext() {
        val old = queuedNext
        queuedNext = null
        val path = old?.streamPath?.takeIf { it.isNotBlank() }
        if (path != null && path != activeStreamPath) {
            mediaServer.unregisterStream(path)
        }
        // 部分渲染器在 Stop/SetURI 后仍保留 NextURI，不清掉会播放旧曲目或请求已注销的地址（410）
        val device = session.castState.activeDevice
        if (old?.sentToRenderer == true && device != null && old.connectionGen == session.connectionGeneration) {
            session.scope.launch {
                nextUriMutex.withLock {
                    if (old.connectionGen == session.connectionGeneration && queuedNext == null) {
                        session.transportMutex.withLock {
                            if (old.connectionGen == session.connectionGeneration && queuedNext == null) {
                                runCatching { controlClient.setNextAvTransportUri(device, "", "") }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun retireActiveTransportMedia(
        device: DlnaDevice?,
        expectedTrackGen: Long,
        expectedConnGen: Long
    ) {
        var prevPath: String? = null
        val shouldStopRenderer: Boolean
        synchronized(session.sessionStateLock) {
            shouldStopRenderer = session.trackGeneration == expectedTrackGen &&
                session.connectionGeneration == expectedConnGen
            if (shouldStopRenderer) {
                prevPath = activeStreamPath
                activeStreamPath = null
                clearQueuedNext()
                progress.markTrackUriLoaded(-1L)
                progress.clearPlayCommand()
                seek.deferPausedSeek(null)
                // 被拦截或失败后已无可播内容，保留播放意图会让保活一直续 WakeLock/WifiLock
                session.updateDesiredRemotePlaying(false)
                session.markUserPausedOrStopped(true)
            }
        }
        mediaServer.unregisterStream(prevPath)
        if (shouldStopRenderer) lockController().releaseCastLocks()
        if (shouldStopRenderer && device != null) {
            runCatching { controlClient.stop(device) }
        }
    }

    private suspend fun failCastGeneration(
        gen: Long,
        expectedConnectionGen: Long,
        device: DlnaDevice?,
        message: String
    ) {
        if (gen != session.trackGeneration ||
            expectedConnectionGen != session.connectionGeneration
        ) {
            return
        }
        NPLogger.w(DLNA_CAST_LOG_TAG, "cast stopped with error: device=${device?.friendlyName}, gen=$gen, message=$message")
        retireActiveTransportMedia(device, gen, expectedConnectionGen)
        synchronized(session.sessionStateLock) {
            if (gen != session.trackGeneration ||
                expectedConnectionGen != session.connectionGeneration
            ) {
                return
            }
            session.updateCastState {
                it.copy(
                    currentSnapshot = null,
                    transportState = DlnaTransportState.STOPPED,
                    remotePositionMs = 0L,
                    remoteDurationMs = 0L,
                    errorMessage = message,
                    statusMessage = null
                )
            }
        }
        withContext(Dispatchers.Main) {
            if (gen == session.trackGeneration &&
                expectedConnectionGen == session.connectionGeneration
            ) {
                session.playerHost?.onDlnaPlaybackStateChanged(isPlaying = false, positionMs = 0L, durationMs = 0L)
                session.playerHost?.onDlnaCastError(message)
            }
        }
    }
}
