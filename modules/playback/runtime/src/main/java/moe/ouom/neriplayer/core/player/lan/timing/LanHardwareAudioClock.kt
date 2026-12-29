package moe.ouom.neriplayer.core.player.lan.timing

internal data class LanHardwareObservation(val elapsedMs: Double, val mediaPositionMs: Double, val routeId: Int)

internal data class LanHardwarePlan(
    val generation: Long, val deadlineElapsedMs: Long, val preroll: Boolean = false, val outputId: Long = 0
)

internal data class LanPrerollStamp(val frame: Long, val elapsedMs: Double, val routeId: Int, val sampleRate: Int)

internal data class LanPrerollOutputDiagnostics(
    val pollNowMs: Double, val rawHead: Long, val queuedFrames: Long, val underruns: Int,
    val pumpGapMs: Double, val maxPumpGapMs: Double
)

internal data class LanHeldPcmDiagnostics(
    val outputId: Long, val sinkPresentationTimeUs: Long?, val streamOffsetUs: Long?, val mediaPositionUs: Long?,
    val sinkBufferPositionBytes: Int?, val sinkBufferRemainingBytes: Int?,
    val outputPresentationTimeUs: Long, val outputBufferPositionBytes: Int, val outputBufferRemainingBytes: Int,
    val frameBytes: Int, val sampleRate: Int
)

internal data class LanLiveNudgeRequest(val serial: Long, val initialNudgeMs: Int, val value: Int)
internal data class LanLiveNudgeProgress(
    val target: Int, val netFrames: Long, val targetFrames: Long, val editEndFrame: Long, val rawHead: Long, val knots: Int
)

internal class LanHardwareAudioClock {
    @Volatile var status = "idle"
        private set
    @Volatile var plan: LanHardwarePlan? = null
        private set
    private var latest: LanHardwareObservation? = null
    private var outputId = 0L
    private var outputSerial = 0L
    private var heldPcm: LanHeldPcmDiagnostics? = null
    private var silentSinkMediaUs: Long? = null
    private var silentSinkOffsetUs: Long? = null
    private var anchorOffsetUs: Long? = null
    private var mediaAnchor: LanPrerollMediaAnchor? = null
    private var prerollStamp: LanPrerollStamp? = null
    private var firstPrerollMs = 0.0
    private var prerollSamples = 0
    private var queuedPrerollFrames = 0L
    private var prerollFailed = false
    private var prerollUnderrun = false
    private var prerollPausedByPlayer = false
    private var commitDeadlineMs: Double? = null
    private var firstMusicDeadlineMs: Double? = null
    private var commitApplied = false
    private var musicWritten = false
    private var musicBytes = 0L
    private var firstMusicFrame: Long? = null
    private var prerollFailureReason: String? = null
    private var commitAttemptMs: Double? = null
    private var prerollOutputDiagnostics: LanPrerollOutputDiagnostics? = null
    private var prerollWindow: LanPrerollTimestampWindow? = null
    private var commitReference: LanPrerollStamp? = null
    private var firstMusicPresented = false
    private var outputWasReady = false
    private var headProgressAtMs: Double? = null
    private var lastHeadFrame = 0L
    private var distinctStampAtMs: Double? = null
    private var stableStampAtMs: Double? = null
    private var stableStampFrame: Long? = null
    private var livePcmOutputId = 0L
    private var liveStopped = false
    private var liveInitialNudgeMs: Int? = null
    private var liveRequest: LanLiveNudgeRequest? = null
    private var liveSerial = 0L
    private var liveProgress: LanLiveNudgeProgress? = null
    internal val history = LanStartLatency()

    @Synchronized fun arm(generation: Long, deadlineElapsedMs: Long) {
        latest = null
        status = "armed"
        plan = LanHardwarePlan(generation, deadlineElapsedMs)
    }

    @Synchronized fun cancel() {
        plan = null
        latest = null
        commitReference = null
        firstMusicPresented = false
        clearLiveNudge()
        status = "idle"
    }

    @Synchronized internal fun bindOutput(): Long {
        if (plan?.preroll == true) failPreroll(checkNotNull(plan), "output-replaced")
        outputId = ++outputSerial
        heldPcm = null
        silentSinkMediaUs = null
        silentSinkOffsetUs = null
        anchorOffsetUs = null
        mediaAnchor = null
        livePcmOutputId = 0
        clearLiveNudge()
        return outputId
    }

    @Synchronized internal fun heldPcm(diagnostics: LanHeldPcmDiagnostics) {
        if (diagnostics.outputId == outputId && heldPcm == null) heldPcm = diagnostics
    }

    @Synchronized internal fun clearHeldPcm(id: Long) {
        if (id == outputId) {
            heldPcm = null
            silentSinkMediaUs = null
            silentSinkOffsetUs = null
            anchorOffsetUs = null
            mediaAnchor = null
            livePcmOutputId = 0
            clearLiveNudge()
        }
    }

    @Synchronized internal fun observedSilentMediaPosition(id: Long, mediaUs: Long, musicOutputUs: Long, streamOffsetUs: Long?) {
        val ticket = plan ?: return
        if (id != outputId || ticket.outputId != id || !ticket.preroll || prerollFailed || musicBytes != 0L || musicOutputUs != 0L) return
        if (mediaAnchor != null && streamOffsetUs != anchorOffsetUs) {
            failPreroll(ticket, "media-anchor-stream-changed")
            return
        }
        val frozenMediaUs = mediaAnchor?.firstPcmUs
        if (frozenMediaUs != null && mediaUs != frozenMediaUs) {
            failPreroll(ticket, "media-anchor-position-changed previous=$frozenMediaUs current=$mediaUs")
            return
        }
        silentSinkMediaUs = mediaUs
        silentSinkOffsetUs = streamOffsetUs
    }

    @Synchronized fun freezePrerollMediaAnchor(generation: Long, requestedMs: Long): LanPrerollMediaAnchor? {
        if (!prerollValid(generation) || plan?.outputId != outputId || silentSinkOffsetUs == null ||
            requestedMs !in 0..Long.MAX_VALUE / 1000) return null
        val requestedUs = requestedMs * 1000
        mediaAnchor?.let { return it.takeIf { anchor -> anchor.requestedUs == requestedUs } }
        return LanPrerollMediaAnchor.create(requestedUs, silentSinkMediaUs)?.also {
            mediaAnchor = it
            anchorOffsetUs = silentSinkOffsetUs
        }
    }

    @Synchronized internal fun releasedOutput(id: Long) {
        if (outputId != id) return
        plan?.takeIf { it.preroll && it.outputId == id }?.let { failPreroll(it, "output-released") }
        outputId = 0
        livePcmOutputId = 0
        clearLiveNudge()
    }

    @Synchronized fun armPreroll(generation: Long): Boolean {
        if (outputId == 0L) return false
        clearLiveNudge()
        latest = null
        prerollStamp = null
        prerollSamples = 0
        prerollFailed = false
        prerollUnderrun = false
        prerollPausedByPlayer = false
        commitDeadlineMs = null
        firstMusicDeadlineMs = null
        commitApplied = false
        musicWritten = false
        musicBytes = 0
        firstMusicFrame = null
        prerollFailureReason = null
        commitAttemptMs = null
        prerollOutputDiagnostics = null
        silentSinkMediaUs = null
        silentSinkOffsetUs = null
        anchorOffsetUs = null
        mediaAnchor = null
        prerollWindow = null
        commitReference = null
        firstMusicPresented = false
        outputWasReady = false
        headProgressAtMs = null
        distinctStampAtMs = null
        stableStampAtMs = null
        stableStampFrame = null
        status = "preroll-warming"
        plan = LanHardwarePlan(generation, 0, preroll = true, outputId = outputId)
        return true
    }

    @Synchronized internal fun openedLivePcmOutput(id: Long) {
        if (id == outputId) livePcmOutputId = id
    }

    @Synchronized internal fun stoppedLivePcmOutput(id: Long) {
        if (id != outputId) return
        liveStopped = true
        liveRequest = null
    }

    @Synchronized fun enableLiveNudge(generation: Long, initialNudgeMs: Int) {
        if (prerollValid(generation) && initialNudgeMs in -2_000..2_000 && liveInitialNudgeMs == null) liveInitialNudgeMs = initialNudgeMs
    }

    @Synchronized fun liveNudgeSupported(generation: Long, nowMs: Double): Boolean =
        prerollAudible(generation, nowMs.toLong()) && outputId == livePcmOutputId && !liveStopped && liveInitialNudgeMs != null &&
            observationsFresh(nowMs) && prerollWindow?.reference(nowMs) != null

    @Synchronized fun requestLiveNudge(generation: Long, value: Int, nowMs: Double): Boolean {
        if (value !in -2_000..2_000 || !liveNudgeSupported(generation, nowMs)) return false
        liveRequest = LanLiveNudgeRequest(++liveSerial, checkNotNull(liveInitialNudgeMs), value)
        return true
    }

    @Synchronized internal fun liveNudgeRequest(ticket: LanHardwarePlan): LanLiveNudgeRequest? =
        liveRequest.takeIf { plan === ticket && !prerollFailed && !liveStopped }

    @Synchronized internal fun canWriteLiveNudge(ticket: LanHardwarePlan, nowMs: Double): Boolean {
        if (plan !== ticket || !liveNudgeSupported(ticket.generation, nowMs)) return false
        val output = prerollOutputDiagnostics ?: return false
        val rate = prerollStamp?.sampleRate ?: return false
        val ageMs = nowMs - output.pollNowMs
        return ageMs in -20.0..100.0 && (output.queuedFrames - output.rawHead) * 1000.0 / rate - ageMs.coerceAtLeast(0.0) >= 100
    }

    @Synchronized internal fun progressedLiveNudge(ticket: LanHardwarePlan, progress: LanLiveNudgeProgress) {
        if (plan === ticket && !prerollFailed) liveProgress = progress
    }

    private fun clearLiveNudge() {
        liveInitialNudgeMs = null
        liveRequest = null
        liveProgress = null
        liveStopped = false
    }

    @Synchronized internal fun sampledPreroll(ticket: LanHardwarePlan, sample: LanPrerollStamp, queuedFrames: Long) {
        if (plan !== ticket || prerollFailed) return
        if (!sample.elapsedMs.isFinite() || sample.sampleRate <= 0 || sample.frame !in 0..queuedFrames) {
            failPreroll(ticket, "timestamp-bounds frame=${sample.frame} queued=$queuedFrames rate=${sample.sampleRate} elapsed=${sample.elapsedMs}")
            return
        }
        val previous = prerollStamp
        if (previous != null && (previous.routeId != sample.routeId || previous.sampleRate != sample.sampleRate)) {
            failPreroll(ticket, "route-changed ${previous.routeId}->${sample.routeId}")
            return
        }
        if (previous != null && sample.frame == previous.frame) return
        val window = prerollWindow ?: LanPrerollTimestampWindow(sample.sampleRate).also {
            prerollWindow = it
            firstPrerollMs = sample.elapsedMs
        }
        window.add(sample)
        prerollSamples++
        prerollStamp = sample
        queuedPrerollFrames = queuedFrames
        val nowMs = prerollOutputDiagnostics?.pollNowMs ?: sample.elapsedMs
        distinctStampAtMs = nowMs
        val reference = window.reference(nowMs)
        if (reference != null && reference.frame != stableStampFrame) {
            stableStampFrame = reference.frame
            stableStampAtMs = nowMs
        }
        val committed = commitReference
        if (committed != null && !firstMusicPresented) {
            if (reference == null) {
                failPreroll(ticket, "timestamp-window-unstable missing-reference current=$sample")
                return
            }
            val phaseDifferenceMs = (reference.elapsedMs - reference.frame * 1000.0 / reference.sampleRate) -
                (committed.elapsedMs - committed.frame * 1000.0 / committed.sampleRate)
            if (kotlin.math.abs(phaseDifferenceMs) > 5.0) {
                failPreroll(ticket, "timestamp-window-unstable phaseDifferenceMs=$phaseDifferenceMs current=$sample")
                return
            }
            val boundary = firstMusicFrame
            if (musicWritten && boundary != null && reference.frame >= boundary &&
                nowMs >= reference.elapsedMs - (reference.frame - boundary) * 1000.0 / reference.sampleRate) {
                // 首帧已到达输出时间，后续用实时窗口跟踪硬件时钟
                firstMusicPresented = true
            }
        }
        if (commitDeadlineMs == null && prerollReady(ticket.generation, nowMs)) status = "preroll-ready"
    }

    @Synchronized fun prerollReady(generation: Long, nowMs: Double): Boolean {
        val ticket = plan ?: return false
        val sample = prerollWindow?.reference(nowMs) ?: return false
        val ready = ticket.preroll && ticket.generation == generation && !prerollFailed && observationsFresh(nowMs) &&
            queuedPrerollFrames - sample.frame <= sample.sampleRate * .35
        if (ready) outputWasReady = true
        return ready
    }

    @Synchronized fun requestPrerollCommit(generation: Long, deadlineMs: Double, nowMs: Double): Boolean {
        commitAttemptMs = nowMs
        val start = mediaAnchor?.atOrigin(deadlineMs, nowMs)
        val rejection = when {
            !deadlineMs.isFinite() -> "commit-deadline-nonfinite"
            !nowMs.isFinite() -> "commit-now-nonfinite"
            deadlineMs - nowMs < 100 -> "commit-lead=${deadlineMs - nowMs}"
            commitDeadlineMs != null -> "commit-duplicate"
            start == null -> "commit-media-anchor-unavailable"
            !prerollReady(generation, nowMs) -> "commit-not-ready generation=$generation plan=${plan?.generation} failed=$prerollFailed " +
                "samples=$prerollSamples span=${prerollStamp?.let { it.elapsedMs - firstPrerollMs }} " +
                "age=${prerollStamp?.let { nowMs - it.elapsedMs }} ahead=${prerollStamp?.let { queuedPrerollFrames - it.frame }}"
            else -> null
        }
        if (rejection != null) { notePrerollRejection(rejection); return false }
        prerollFailureReason = null
        commitDeadlineMs = deadlineMs
        firstMusicDeadlineMs = checkNotNull(start).firstMusicMs
        commitReference = prerollWindow?.reference(nowMs)
        firstMusicPresented = false
        status = "preroll-committing"
        return true
    }

    @Synchronized internal fun requestedCommit(ticket: LanHardwarePlan): Double? =
        firstMusicDeadlineMs.takeIf { plan === ticket && !prerollFailed }

    @Synchronized internal fun latestPrerollStamp(ticket: LanHardwarePlan): LanPrerollStamp? =
        if (plan === ticket && !prerollFailed) prerollWindow?.reference(
            prerollOutputDiagnostics?.pollNowMs ?: prerollStamp?.elapsedMs ?: 0.0) else null

    @Synchronized internal fun committedPrerollStamp(ticket: LanHardwarePlan): LanPrerollStamp? =
        commitReference.takeIf { plan === ticket && !prerollFailed }

    @Synchronized internal fun diagnosedPreroll(ticket: LanHardwarePlan, diagnostics: LanPrerollOutputDiagnostics) {
        if (plan !== ticket || prerollFailed) return
        val previous = prerollOutputDiagnostics
        prerollOutputDiagnostics = diagnostics
        if (outputWasReady && !observationsFresh(diagnostics.pollNowMs)) {
            failPreroll(ticket, "timestamp-observation-stale distinctAt=$distinctStampAtMs stableAt=$stableStampAtMs now=${diagnostics.pollNowMs}")
            return
        }
        if (previous != null && diagnostics.underruns > previous.underruns) {
            prerollUnderrun = true
            failPreroll(ticket, "audio-underrun previous=${previous.underruns} current=${diagnostics.underruns}")
            return
        }
        if (headProgressAtMs == null || diagnostics.rawHead != lastHeadFrame) {
            headProgressAtMs = diagnostics.pollNowMs
            lastHeadFrame = diagnostics.rawHead
        } else if (outputWasReady && diagnostics.queuedFrames > diagnostics.rawHead &&
            diagnostics.pollNowMs - checkNotNull(headProgressAtMs) >= 250) {
            failPreroll(ticket, "audio-head-stalled frame=${diagnostics.rawHead}")
        }
    }

    @Synchronized internal fun appliedPrerollCommit(ticket: LanHardwarePlan, boundaryFrame: Long) {
        if (plan !== ticket || prerollFailed) return
        commitApplied = true
        firstMusicFrame = boundaryFrame
        status = "preroll-committed"
    }

    @Synchronized internal fun wroteMusic(ticket: LanHardwarePlan, bytes: Int) {
        if (plan !== ticket || prerollFailed) return
        musicWritten = true
        musicBytes += bytes
        status = "preroll-playing"
    }

    @Synchronized internal fun failPreroll(ticket: LanHardwarePlan, reason: String = "unspecified") {
        if (plan !== ticket) return
        notePrerollRejection(reason)
        prerollFailed = true
        latest = null
        status = "preroll-failed"
    }

    /** 播放器自己暂停了输出，原因（失去焦点、缓冲）随后才通知到主线程 */
    @Synchronized internal fun pausedPreroll(ticket: LanHardwarePlan) {
        if (plan !== ticket || prerollFailed) return
        prerollPausedByPlayer = true
        failPreroll(ticket, "audio-output-paused")
    }

    @Synchronized fun prerollPausedByPlayer(generation: Long): Boolean =
        plan?.let { it.preroll && it.generation == generation && prerollPausedByPlayer } == true

    @Synchronized fun prerollValid(generation: Long): Boolean =
        plan?.let { it.preroll && it.generation == generation && !prerollFailed } == true

    @Synchronized fun prerollStarved(generation: Long): Boolean =
        plan?.let { it.preroll && it.generation == generation && prerollFailed && prerollUnderrun } == true

    @Synchronized fun prerollAudible(generation: Long, nowMs: Long): Boolean =
        prerollValid(generation) && commitApplied && musicWritten &&
            firstMusicDeadlineMs?.let { nowMs >= it } == true

    @Synchronized fun holdingMusic(generation: Long, nowMs: Long): Boolean =
        plan?.let { it.preroll && it.generation == generation && !prerollAudible(generation, nowMs) } == true

    @Synchronized fun notePrerollRejection(reason: String) {
        if (prerollFailureReason == null) prerollFailureReason = reason
    }

    private fun observationsFresh(nowMs: Double): Boolean =
        distinctStampAtMs?.let { nowMs - it in -20.0..250.0 } == true &&
            stableStampAtMs?.let { nowMs - it in -20.0..250.0 } == true

    @Synchronized fun prerollDiagnostics(): String =
        "outputId=$outputId outputSerial=$outputSerial heldPcm=$heldPcm silentSinkMediaUs=$silentSinkMediaUs " +
            "prefixFrames=$firstMusicFrame musicBytes=$musicBytes route=${prerollStamp?.routeId} " +
            "anchorRequestedUs=${mediaAnchor?.requestedUs} anchorFirstPcmUs=${mediaAnchor?.firstPcmUs} " +
            "prerollFailure=$prerollFailureReason commitAt=$commitAttemptMs deadline=$commitDeadlineMs firstMusicDeadline=$firstMusicDeadlineMs " +
            "stampFrame=${prerollStamp?.frame} stampMs=${prerollStamp?.elapsedMs} samples=$prerollSamples queued=$queuedPrerollFrames " +
            "distinctAt=$distinctStampAtMs stableAt=$stableStampAtMs " +
            "liveNudge=$liveProgress output=$prerollOutputDiagnostics"

    @Synchronized fun observation(generation: Long): LanHardwareObservation? =
        latest.takeIf { plan?.generation == generation }

    @Synchronized internal fun cleared(ticket: LanHardwarePlan?) {
        if (ticket != null && ticket === plan) latest = null
    }

    @Synchronized internal fun start(ticket: LanHardwarePlan, mode: String, play: () -> Unit): Boolean {
        if (plan !== ticket) return false
        play()
        status = mode
        return true
    }

    @Synchronized internal fun observed(ticket: LanHardwarePlan, sample: LanHardwareObservation) {
        if (plan !== ticket) return
        latest = sample
        if (!status.startsWith("tracking")) status = "tracking-$status"
    }
}
