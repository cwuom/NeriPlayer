package moe.ouom.neriplayer.lanltw.playback

import kotlinx.coroutines.*
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.lan.LanFileResource
import moe.ouom.neriplayer.data.model.lan.LanMessage
import moe.ouom.neriplayer.data.model.lan.LanSharedPresentation
import moe.ouom.neriplayer.data.model.lan.LanStreamResource
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack
import moe.ouom.neriplayer.lanltw.core.LAN_AUDIO_NOT_SEEKABLE
import moe.ouom.neriplayer.lanltw.core.LanClock
import moe.ouom.neriplayer.lanltw.core.LanSchedule

class LanPlaybackScheduler(
    private val scope: CoroutineScope, private val port: LanPlaybackPort, private val clock: LanClock,
    private val offset: () -> Double, private val nudge: () -> Int, private val synced: () -> Boolean,
    private val send: (LanMessage) -> Unit, private val error: (String) -> Unit, private val onReady: () -> Unit = {},
    private val resolvePresentation: suspend (LanFileResource) -> LanSharedPresentation? = { null },
    private val onUnseekableAction: () -> Unit = { error(LAN_AUDIO_NOT_SEEKABLE) },
    private val interrupted: () -> Boolean = { false }
) {
    private val scheduledAudio = port as? LanScheduledAudioPort
    private var action: Job? = null
    private var loading: Job? = null
    private var retry: Job? = null
    private var recoveryAttempts = 0
    private var presentationUpdate: Job? = null
    private var revision = -1L
    private var gainJob: Job? = null
    private var lastGain = -1f
    private var pending: LanMessage? = null
    private var armedRevision = -1L
    private var armedMediaId: String? = null
    private var barrierPlayback = false
    private var reprepareRevision = -1L
    var mediaId: String? = null
        private set
    val playbackRevision: Long get() = revision
    val playScheduled: Boolean get() {
        val plan = pending ?: return false
        return plan.scheduledAction?.type == "PLAY" &&
            (action?.isActive == true || (plan.serverTimeToExecute ?: 0.0) > clock.nowMs() + offset())
    }
    private var trackKey: String? = null
    private var requestedPresentation: LanFileResource? = null
    private var appliedPresentation: LanFileResource? = null
    private fun accept(m: LanMessage): Boolean {
        val incoming = m.revision ?: return false
        // 新准备到达前仍可能收到旧提交，不能让它把补偿请求变成装载失败
        if (incoming < revision || incoming <= reprepareRevision) return false
        if (incoming > revision) { recoveryAttempts = 0; reprepareRevision = -1L }
        revision = incoming
        return true
    }
    fun load(m: LanMessage) {
        val track = m.track ?: return
        val resource = m.streamResource?.takeIf(LanStreamResource::valid) ?: return error("SOURCE")
        if (m.revision == revision && loading?.isActive == true) return
        if (!accept(m)) return
        clearArm()
        barrierPlayback = false
        action?.cancel(); scheduledAudio?.cancelAudioSchedule(); pending = null; loading?.cancel(); retry?.cancel()
        bindStream(track, resource)
        refreshPresentation(track, m.presentationResource ?: resource.presentation)
        loading = scope.launch {
            val ready = port.prepare(track, m.trackTimeSeconds ?: 0.0)
            ensureActive()
            if (!ready) {
                NPLogger.w(TAG, "stage=prepare-failed generation=${m.loadGeneration} code=${port.preparationError} track=${track.stableKey}")
                // 中断还没恢复时，装载失败就是因为没有声音；带上修订号表示本机记着这次中断，恢复时会告诉房主
                val interrupted = interrupted()
                val code = if (interrupted) "AUDIO_SUSPENDED" else port.preparationError
                error(code)
                send(LanMessage("LAN_LOAD_FAILED", revision = m.revision.takeIf { interrupted },
                    loadGeneration = m.loadGeneration, mediaId = resource.mediaId, code = code))
                return@launch
            }
            if (!matchesStream(resource)) {
                send(LanMessage("LAN_LOAD_FAILED", loadGeneration = m.loadGeneration, mediaId = resource.mediaId, code = "AUDIO_CONTENT"))
                return@launch
            }
            withTimeoutOrNull(30_000) { while (!synced()) delay(25) }
            if (!synced()) { recover(); return@launch }
            NPLogger.d(TAG, "stage=source-ready generation=${m.loadGeneration}")
            send(LanMessage("AUDIO_SOURCE_READY", loadGeneration = m.loadGeneration, mediaId = resource.mediaId))
        }
    }
    fun schedule(m: LanMessage) {
        val command = m.scheduledAction ?: return
        val track = command.track ?: return
        val at = m.serverTimeToExecute ?: return
        val resource = m.streamResource?.takeIf(LanStreamResource::valid) ?: return error("SOURCE")
        if (!accept(m)) return
        NPLogger.d(TAG, "stage=schedule type=${command.type} revision=$revision generation=${m.loadGeneration} " +
            "position=${command.trackTimeSeconds} leadMs=${(at - clock.nowMs() - offset()).toLong()} synced=${synced()}")
        if (command.type == "PAUSE") barrierPlayback = false
        action?.cancel(); retry?.cancel(); pending = m
        bindStream(track, resource)
        refreshPresentation(track, m.presentationResource ?: resource.presentation)
        action = scope.launch {
            if (!synced()) {
                if (command.type == "PLAY" && m.loadGeneration != null) rejectBarrier(m, resource) else recover()
                return@launch
            }
            if (scheduledAudio != null) {
                try {
                    if (command.type == "PLAY" && m.loadGeneration != null) {
                        commitAudio(scheduledAudio, m, resource)
                        return@launch
                    }
                    scheduleAudio(scheduledAudio, m, track, resource)
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Exception) {
                    NPLogger.w(TAG, "stage=schedule-failed type=${command.type} revision=$revision", failure)
                    if (command.type == "PLAY" && m.loadGeneration != null) rejectBarrier(m, resource) else recover()
                }
                return@launch
            }
            if (command.type == "PLAY" && m.loadGeneration != null &&
                (armedRevision != m.revision || armedMediaId != resource.mediaId)) {
                rejectBarrier(m, resource)
                return@launch
            }
            if (command.type == "PAUSE") {
                loading?.cancel()
                if (!prepareAction(track, command.trackTimeSeconds)) { handleActionFailure(::recover); return@launch }
                if (!matchesStream(resource)) return@launch
                delay(LanSchedule.pauseDelay(clock.nowMs(), offset(), nudge(), port.schedulingLeadMs, at))
                ensureActive(); port.pause(); port.seek(command.trackTimeSeconds); pending = null; playbackReady()
                return@launch
            }
            loading?.join()
            if (!prepareAction(track, command.trackTimeSeconds)) { handleActionFailure(::recover); return@launch }
            if (!matchesStream(resource)) return@launch
            val plan = LanSchedule.play(clock.nowMs(), offset(), nudge(), port.schedulingLeadMs, at, command.trackTimeSeconds)
            val deadline = clock.nowMs() + plan.delayMs
            port.pause(); port.seek(plan.positionSeconds)
            while (!port.ready(track) && clock.nowMs() < deadline) { delay(10) }
            delay((deadline - clock.nowMs()).coerceAtLeast(0.0).toLong())
            ensureActive()
            if (!port.ready(track)) { recover(); return@launch }
            port.play(); clearArm(); pending = null; playbackReady()
        }
    }
    fun hold(m: LanMessage) {
        if (!accept(m)) return
        barrierPlayback = false
        action?.cancel(); loading?.cancel(); retry?.cancel(); pending = null
        clearArm()
        scheduledAudio?.cancelAudioSchedule()
        port.pause()
    }
    fun arm(m: LanMessage) {
        val command = m.scheduledAction ?: return
        val track = command.track ?: return
        val resource = m.streamResource?.takeIf(LanStreamResource::valid) ?: return error("SOURCE")
        if (command.type != "PLAY" || m.loadGeneration != m.revision || !accept(m)) return
        action?.cancel(); retry?.cancel(); clearArm(); pending = m
        bindStream(track, resource)
        refreshPresentation(track, m.presentationResource ?: resource.presentation)
        action = scope.launch {
            loading?.join()
            if (!synced() || !prepareAction(track, command.trackTimeSeconds) || !matchesStream(resource)) {
                rejectBarrier(m, resource)
                return@launch
            }
            val ready = try { scheduledAudio?.armAudio(m, offset(), nudge()) ?: false }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Exception) { NPLogger.w(TAG, "stage=arm-failed revision=${m.revision}", failure); false }
            ensureActive()
            if (!ready || !synced()) { rejectBarrier(m, resource); return@launch }
            armedRevision = checkNotNull(m.revision)
            armedMediaId = resource.mediaId
            pending = null
            send(LanMessage("LAN_OUTPUT_READY", revision = m.revision, loadGeneration = m.loadGeneration,
                mediaId = resource.mediaId, clientNudgeMs = nudge().toDouble(),
                clientCompensationMs = ((scheduledAudio?.outputLatencyMs ?: 0.0) + nudge()).coerceAtLeast(0.0)))
        }
    }
    private suspend fun commitAudio(audio: LanScheduledAudioPort, m: LanMessage, resource: LanStreamResource) {
        if (armedRevision != m.revision || armedMediaId != resource.mediaId || m.loadGeneration != m.revision) {
            rejectBarrier(m, resource)
            return
        }
        if (!audio.commitAudio(m, offset(), nudge())) { rejectBarrier(m, resource); return }
        currentCoroutineContext().ensureActive()
        clearArm()
        barrierPlayback = true
        pending = null
        playbackReady()
    }
    private fun clearArm() { armedRevision = -1L; armedMediaId = null }
    private fun rejectBarrier(m: LanMessage, resource: LanStreamResource) {
        NPLogger.w(TAG, "stage=start-rejected type=${m.type} revision=${m.revision} generation=${m.loadGeneration} " +
            "armed=$armedRevision synced=${synced()} sameMedia=${resource.mediaId == port.preparedMediaId} prepareError=${port.preparationError}")
        clearArm(); pending = null
        scheduledAudio?.cancelAudioSchedule()
        port.pause()
        error("LOAD_TIMEOUT")
        send(LanMessage("LAN_LOAD_FAILED", revision = m.revision, loadGeneration = m.loadGeneration,
            mediaId = resource.mediaId, code = "LOAD_TIMEOUT"))
    }
    private suspend fun scheduleAudio(audio: LanScheduledAudioPort, m: LanMessage, track: ListenTogetherTrack, resource: LanStreamResource) {
        val command = checkNotNull(m.scheduledAction)
        loading?.join()
        if (!prepareAction(track, command.trackTimeSeconds)) {
            handleActionFailure { error(port.preparationError) }
            return
        }
        if (!matchesStream(resource)) return
        if (audio.scheduleAudio(m, offset(), nudge())) {
            pending = null
            playbackReady()
        } else handleActionFailure(::recover)
    }
    private suspend fun prepareAction(track: ListenTogetherTrack, position: Double): Boolean {
        if (port.ready(track)) return true
        error("LOADING")
        return port.prepare(track, position)
    }
    fun paused(m: LanMessage) {
        val track = m.track ?: return
        val resource = m.streamResource?.takeIf(LanStreamResource::valid) ?: return error("SOURCE")
        if (!accept(m)) return
        clearArm()
        barrierPlayback = false
        scheduledAudio?.cancelAudioSchedule()
        action?.cancel(); loading?.cancel(); retry?.cancel(); pending = null
        bindStream(track, resource)
        refreshPresentation(track, m.presentationResource ?: resource.presentation)
        action = scope.launch {
            if (!port.prepare(track, m.trackTimeSeconds ?: 0.0)) {
                handleActionFailure { error(port.preparationError) }
                return@launch
            }
            if (matchesStream(resource)) { port.pause(); playbackReady() }
        }
    }
    private fun handleActionFailure(fallback: () -> Unit) {
        if (port.preparationError == LAN_AUDIO_NOT_SEEKABLE) {
            pending = null
            onUnseekableAction()
        } else fallback()
    }
    fun presentation(m: LanMessage) {
        if (m.mediaId == null || m.mediaId != mediaId) return
        val track = m.track ?: return
        if (track.stableKey != trackKey) return
        refreshPresentation(track, m.presentationResource)
    }
    private fun bindStream(track: ListenTogetherTrack, resource: LanStreamResource) {
        if (mediaId != resource.mediaId || trackKey != track.stableKey) {
            resetPresentation()
        }
        mediaId = resource.mediaId
        trackKey = track.stableKey
        port.sharedStreamResource(track, resource)
    }
    private fun resetPresentation() {
        presentationUpdate?.cancel()
        requestedPresentation = null
        appliedPresentation = null
    }
    private fun refreshPresentation(track: ListenTogetherTrack, resource: LanFileResource?) {
        if (resource == null || resource == appliedPresentation) return
        if (resource == requestedPresentation && presentationUpdate?.isActive == true) return
        requestedPresentation = resource
        presentationUpdate?.cancel()
        presentationUpdate = scope.launch {
            val presentation = fetchPresentation(resource) ?: return@launch
            ensureActive()
            appliedPresentation = resource
            port.sharedPresentation(track, presentation)
        }
    }
    private suspend fun fetchPresentation(resource: LanFileResource): LanSharedPresentation? {
        // a busy metadata transfer should not permanently hide a late cover
        repeat(2) {
            resolvePresentation(resource)?.let { return it }
            delay(1000)
        }
        return resolvePresentation(resource)
    }
    private fun matchesStream(resource: LanStreamResource): Boolean {
        if (resource.mediaId == port.preparedMediaId) return true
        pending = null
        NPLogger.w(TAG, "stage=media-mismatch revision=$revision expected=${resource.mediaId.take(8)} prepared=${port.preparedMediaId?.take(8)}")
        port.pause()
        error("AUDIO_CONTENT")
        return false
    }
    fun nudgeChanged(delta: Int) {
        if (delta == 0) return
        if (barrierPlayback && armedRevision < 0 && action?.isActive != true && port.isPlaying() &&
            scheduledAudio?.liveNudgeSupported == true) {
            scheduledAudio.changeAudioNudge(nudge(), delta)
            return
        }
        if (reprepareRevision >= 0 || barrierPlayback || armedRevision >= 0 || pending?.type == "LAN_ARM_PLAYBACK" || pending?.loadGeneration != null) {
            reprepareRevision = revision
            action?.cancel(); clearArm(); barrierPlayback = false; pending = null; scheduledAudio?.cancelAudioSchedule()
            error("LOADING")
            retry?.cancel()
            retry = scope.launch { delay(150); send(LanMessage("SYNC", intent = "REPREPARE")) }
            return
        }
        if (action?.isActive != true) pending = null
        val next = pending
        // a replayed audio plan may predate the most recent cover update
        if (next != null) { schedule(next.copy(presentationResource = requestedPresentation)); return }
        if (scheduledAudio != null) { scheduledAudio.changeAudioNudge(nudge(), delta); return }
        if (port.isPlaying()) port.seek((port.positionSeconds() + delta / 1000.0).coerceAtLeast(0.0))
    }
    fun gain(value: Float) {
        if (value == lastGain) return
        lastGain = value; gainJob?.cancel(); gainJob = scope.launch { port.setMediaVolume(value) }
    }
    private fun playbackReady() {
        recoveryAttempts = 0
        onReady()
    }
    private fun recover() {
        if (retry?.isActive == true) return
        NPLogger.w(TAG, "stage=recover attempt=${recoveryAttempts + 1}/3 revision=$revision synced=${synced()} prepareError=${port.preparationError}")
        port.pause()
        if (++recoveryAttempts > 3) { error("LOAD_TIMEOUT"); return }
        error("LOADING")
        retry = scope.launch { delay(1000); send(LanMessage("SYNC")) }
    }
    fun resetRecovery() { recoveryAttempts = 0 }
    fun interruptPlayback() {
        action?.cancel()
        retry?.cancel()
        pending = null
        clearArm()
        barrierPlayback = false
        reprepareRevision = -1L
        // 装载中的播放器已经暂停，保留这次读取以便房间收到就绪确认
        if (loading?.isActive != true || port.isPlaying()) {
            scheduledAudio?.cancelAudioSchedule()
            port.pause()
        }
    }
    fun close() {
        action?.cancel(); loading?.cancel(); retry?.cancel(); gainJob?.cancel(); resetPresentation()
        pending = null; clearArm(); barrierPlayback = false; reprepareRevision = -1L; resetRecovery(); scheduledAudio?.cancelAudioSchedule(); port.pause()
    }

    private companion object { const val TAG = "LAN-Playback" }
}
