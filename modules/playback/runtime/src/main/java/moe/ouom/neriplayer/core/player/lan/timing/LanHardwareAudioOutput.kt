@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.lan.timing

import androidx.annotation.VisibleForTesting
import android.media.AudioManager
import android.media.AudioTimestamp
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.util.Util
import androidx.media3.common.C
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioTrackAudioOutput
import androidx.media3.exoplayer.audio.ForwardingAudioOutput
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal class LanPcmInputContext {
    var presentationTimeUs = C.TIME_UNSET
    var streamOffsetUs = C.TIME_UNSET
    var bufferPositionBytes = 0
    var bufferRemainingBytes = 0
}

internal class LanHardwareAudioOutput(
    delegate: AudioTrackAudioOutput,
    private val config: AudioOutputProvider.OutputConfig,
    private val routes: AudioManager,
    private val clock: LanHardwareAudioClock,
    private val inputContext: LanPcmInputContext? = null
) : ForwardingAudioOutput(delegate) {
    private val track = delegate.audioTrack
    private val outputId = clock.bindOutput()
    private val rate = config.sampleRate
    private val frameBytes = if (!config.isOffload && !config.isTunneling &&
        config.encoding != C.ENCODING_PCM_8BIT && Util.isEncodingLinearPcm(config.encoding)) {
        Util.getPcmFrameSize(config.encoding, Integer.bitCount(config.channelMask))
    } else 0
    private val handler = Handler(checkNotNull(Looper.myLooper()))
    private val startWhenDue = Runnable { startWhenDue() }
    private val timestamp = AudioTimestamp()
    private var queuedBytes = 0L
    private var outputUs = 0L
    private var rawOutputUs = 0L
    private var pending: LanHardwarePlan? = null
    private var started: LanHardwarePlan? = null
    private var adopting: LanHardwarePlan? = null
    private var route: LanPcmRoute? = null
    private var lastStamp: LanPcmStamp? = null
    private var lastPollNanos = 0L
    private var playNanos = 0L
    private var startFrame = 0L
    private var learning = false
    private var running = false
    private var stopAfterStart = false
    private var heldMusic = false
    private var reportedHeldPcm = false
    private var prerollTicket: LanHardwarePlan? = null
    private var preroll: LanPrerollFramePlan? = null

    @VisibleForTesting
    internal val queuedBytesForTest: Long get() = queuedBytes

    /** 直接装入一段已提交的 preroll，跳过真实 AudioTrack 写入 */
    @VisibleForTesting
    internal fun primePrerollForTest(ticket: LanHardwarePlan, frames: LanPrerollFramePlan, queuedBytes: Long) {
        prerollTicket = ticket
        preroll = frames
        this.queuedBytes = queuedBytes
    }

    private var silence: ByteBuffer? = null
    private val pump = Runnable { pumpPreroll() }
    private var lastPumpNanos = 0L
    private var maxPumpGapMs = 0.0
    private var liveNudge: LanPcmNudgeFrameMap? = null
    private var liveNudgeSerial = 0L
    private var liveSilence: ByteBuffer? = null
    private var musicBuffer: ByteBuffer? = null
    private var musicBufferStart = 0

    fun hasHeldMusic(): Boolean = heldMusic && (clock.plan == null || clock.plan?.preroll == true)

    override fun play() {
        val ticket = clock.plan ?: return
        if (ticket.preroll) { startPreroll(ticket); return }
        if (running && started === ticket || pending === ticket) return
        clearPending()
        pending = ticket
        startWhenDue()
    }

    private fun startWhenDue() {
        val ticket = pending ?: return
        if (ticket !== clock.plan) {
            clearPending()
            return
        }
        val remaining = ticket.deadlineElapsedMs - SystemClock.elapsedRealtime()
        // 等待期间允许 Media3 继续向暂停的 AudioTrack 预填数据
        if (remaining > 250) {
            handler.postDelayed(startWhenDue, remaining - 250)
            return
        }
        val head = track.playbackHeadPosition.toLong() and 0xffffffffL
        val device = predictedRoute()
        val key = device?.let { routeKey(it, head) }
        val enoughPcm = hasPreroll(head)
        val wait = clock.history.waitMs(remaining, enoughPcm, key)
        if (wait > 0) {
            handler.postDelayed(startWhenDue, wait.coerceAtMost(25L))
            return
        }
        pending = null
        val mode = if (remaining > 0) "calibrated" else "cold"
        val didStart = clock.start(ticket, mode) {
            playNanos = System.nanoTime()
            super.play()
        }
        if (!didStart) return
        running = true
        started = ticket
        startFrame = head
        route = key
        lastStamp = null
        learning = enoughPcm
        if (stopAfterStart) {
            stopAfterStart = false
            stop()
        }
    }

    private fun predictedRoute(): Int? {
        if (frameBytes == 0) return null
        actualRoute()?.let { return it }
        if (Build.VERSION.SDK_INT < 33) return null
        return try {
            routes.getAudioDevicesForAttributes(track.audioAttributes).singleOrNull()?.id
        } catch (_: SecurityException) {
            null
        }
    }

    private fun routeKey(device: Int, head: Long) =
        LanPcmRoute(device, rate, bufferSizeInFrames, config.encoding, config.channelMask, head != 0L)

    private fun actualRoute(): Int? =
        if (Build.VERSION.SDK_INT >= 36) track.routedDevices.singleOrNull()?.id else track.routedDevice?.id

    private fun hasPreroll(head: Long): Boolean {
        if (frameBytes <= 0) return false
        val threshold = if (Build.VERSION.SDK_INT >= 31) track.startThresholdInFrames.toLong() else bufferSizeInFrames
        return queuedBytes / frameBytes - head >= threshold.coerceAtLeast(1)
    }

    override fun write(buffer: ByteBuffer, encodedAccessUnitCount: Int, presentationTimeUs: Long): Boolean {
        if (musicBuffer !== buffer) { musicBuffer = buffer; musicBufferStart = buffer.position() }
        val ticket = clock.plan
        if (ticket == null) { recordHeldPcm(buffer, presentationTimeUs); heldMusic = buffer.hasRemaining(); return false }
        if (ticket.preroll) {
            recordHeldPcm(buffer, presentationTimeUs)
            heldMusic = buffer.hasRemaining()
            startPreroll(ticket)
            val frames = preroll ?: return false
            if (!clock.prerollValid(ticket.generation) || frames.firstMusicFrame == null ||
                frames.writtenSilenceFrames != frames.firstMusicFrame) return false
            if (queuedBytes / frameBytes == frames.firstMusicFrame &&
                clock.requestedCommit(ticket)?.let { it - SystemClock.elapsedRealtime() < 10 } != false) {
                abortPreroll(ticket, "first-music-write-late remaining=${clock.requestedCommit(ticket)?.minus(SystemClock.elapsedRealtime())}")
                return false
            }
            writeLiveNudge(buffer, ticket)?.let {
                if (it) { musicBuffer = null; heldMusic = false }
                return it
            }
        }
        val before = buffer.remaining()
        val handled = super.write(buffer, encodedAccessUnitCount, presentationTimeUs)
        queuedBytes += before - buffer.remaining()
        if (before != buffer.remaining()) {
            heldMusic = false
            if (ticket.preroll) clock.wroteMusic(ticket, before - buffer.remaining())
        }
        if (handled) musicBuffer = null
        return handled
    }

    private fun writeLiveNudge(buffer: ByteBuffer, ticket: LanHardwarePlan): Boolean? {
        val request = clock.liveNudgeRequest(ticket) ?: return null
        val map = liveNudge ?: LanPcmNudgeFrameMap(rate, preroll?.firstMusicFrame ?: return null, request.initialNudgeMs)
            .also { liveNudge = it }
        if (liveNudgeSerial != request.serial) {
            map.request(request.value)
            liveNudgeSerial = request.serial
        }
        val aligned = queuedBytes % frameBytes == 0L && (buffer.position() - musicBufferStart) % frameBytes == 0
        val safe = aligned && canWriteLiveNudge(ticket)
        if (liveSilence?.hasRemaining() != true && !safe) return null
        val chunkFrames = (rate / 50).coerceAtLeast(1)
        val zeros = liveSilence ?: ByteBuffer.allocateDirect(chunkFrames * frameBytes)
            .order(ByteOrder.nativeOrder()).apply { limit(0) }.also { liveSilence = it }
        while (zeros.hasRemaining() || map.framesToInsert(chunkFrames) > 0) {
            if (!zeros.hasRemaining()) {
                if (!canWriteLiveNudge(ticket)) return null
                zeros.clear()
                zeros.limit(map.framesToInsert(chunkFrames) * frameBytes)
            }
            val rawFrame = queuedBytes / frameBytes
            val before = zeros.remaining()
            super.write(zeros, 1, 0)
            queuedBytes += before - zeros.remaining()
            map.recordInsertion(rawFrame, (queuedBytes / frameBytes - rawFrame).toInt())
            reportLiveNudge(ticket, map)
            if (zeros.hasRemaining()) return false
        }
        if (queuedBytes % frameBytes != 0L || (buffer.position() - musicBufferStart) % frameBytes != 0) return null
        if (!canWriteLiveNudge(ticket)) return null
        val drop = map.framesToDrop(buffer.remaining() / frameBytes)
        if (drop > 0) {
            map.recordDrop(queuedBytes / frameBytes, drop)
            buffer.position(buffer.position() + drop * frameBytes)
            reportLiveNudge(ticket, map)
        }
        return true.takeIf { !buffer.hasRemaining() }
    }

    private fun canWriteLiveNudge(ticket: LanHardwarePlan): Boolean {
        val head = track.playbackHeadPosition.toLong() and 0xffffffffL
        return (queuedBytes / frameBytes - head) * 1000.0 / rate >= 100 &&
            clock.canWriteLiveNudge(ticket, SystemClock.elapsedRealtime().toDouble())
    }

    private fun reportLiveNudge(ticket: LanHardwarePlan, map: LanPcmNudgeFrameMap) {
        val head = track.playbackHeadPosition.toLong() and 0xffffffffL
        map.prune(head)
        clock.progressedLiveNudge(ticket, LanLiveNudgeProgress(map.targetNudgeMs, map.netFrames, map.targetFrames,
            map.lastEditEndFrame, head, map.retainedKnots))
    }

    private fun recordHeldPcm(buffer: ByteBuffer, presentationTimeUs: Long) {
        if (reportedHeldPcm || !buffer.hasRemaining()) return
        reportedHeldPcm = true
        val sinkPresentationUs = inputContext?.presentationTimeUs?.takeUnless { it == C.TIME_UNSET || it == C.TIME_END_OF_SOURCE }
        val offsetUs = inputContext?.streamOffsetUs?.takeUnless { it == C.TIME_UNSET }
        clock.heldPcm(LanHeldPcmDiagnostics(outputId, sinkPresentationUs, offsetUs,
            if (sinkPresentationUs != null && offsetUs != null) sinkPresentationUs - offsetUs else null,
            inputContext?.bufferPositionBytes, inputContext?.bufferRemainingBytes,
            presentationTimeUs, buffer.position(), buffer.remaining(), frameBytes, rate))
    }

    override fun getPositionUs(): Long {
        val rawUs = super.getPositionUs()
        rawOutputUs = rawUs
        return (liveNudge?.musicPositionUs(rawUs) ?: preroll?.musicPositionUs(rawUs) ?: rawUs).also { outputUs = it }
    }

    private fun startPreroll(ticket: LanHardwarePlan) {
        if (prerollTicket === ticket || !clock.prerollValid(ticket.generation)) return
        if (ticket.outputId != outputId || frameBytes <= 0 || config.encoding == C.ENCODING_PCM_8BIT || queuedBytes != 0L) {
            clock.failPreroll(ticket, "output-not-pristine id=$outputId expected=${ticket.outputId} frameBytes=$frameBytes encoding=${config.encoding} queued=$queuedBytes")
            return
        }
        clearPending()
        prerollTicket = ticket
        preroll = LanPrerollFramePlan(rate)
        clock.openedLivePcmOutput(outputId)
        lastPumpNanos = 0
        maxPumpGapMs = 0.0
        started = ticket
        running = true
        learning = false
        clock.start(ticket, "preroll-warming") { super.play() }
        pumpPreroll()
    }

    private fun pumpPreroll() {
        val ticket = prerollTicket ?: return
        if (!running) return
        if (clock.plan !== ticket || !clock.prerollValid(ticket.generation)) {
            abortPreroll(ticket, "pump-plan-invalid")
            return
        }
        try {
            val frames = checkNotNull(preroll)
            val pollNanos = SystemClock.elapsedRealtimeNanos()
            val pumpGapMs = if (lastPumpNanos == 0L) 0.0 else (pollNanos - lastPumpNanos) / 1e6
            lastPumpNanos = pollNanos
            maxPumpGapMs = maxOf(maxPumpGapMs, pumpGapMs)
            clock.diagnosedPreroll(ticket, LanPrerollOutputDiagnostics(pollNanos / 1e6,
                track.playbackHeadPosition.toLong() and 0xffffffffL, queuedBytes / frameBytes,
                track.underrunCount, pumpGapMs, maxPumpGapMs))
            pollPrerollStamp(ticket)
            if (!clock.prerollValid(ticket.generation)) { abortPreroll(ticket, "pump-timestamp-invalid"); return }
            val sample = clock.latestPrerollStamp(ticket)
            val nowMs = SystemClock.elapsedRealtime().toDouble()
            if (sample != null && nowMs - sample.elapsedMs > 250) {
                abortPreroll(ticket, "timestamp-stale age=${nowMs - sample.elapsedMs}")
                return
            }
            val deadline = clock.requestedCommit(ticket)
            if (deadline != null && frames.firstMusicFrame == null) {
                val reference = clock.committedPrerollStamp(ticket)
                if (reference == null || !frames.commit(reference.frame, reference.elapsedMs, deadline, nowMs)) {
                    abortPreroll(ticket, "frame-plan-rejected stamp=$reference deadline=$deadline now=$nowMs written=${frames.writtenSilenceFrames}")
                    return
                }
                clock.appliedPrerollCommit(ticket, checkNotNull(frames.firstMusicFrame))
            }
            val head = track.playbackHeadPosition.toLong() and 0xffffffffL
            liveNudge?.let { reportLiveNudge(ticket, it) }
            val threshold = if (Build.VERSION.SDK_INT >= 31) track.startThresholdInFrames.toLong() else bufferSizeInFrames
            val desiredAhead = if (head == 0L) maxOf(threshold, bufferSizeInFrames) else rate / 5L
            var available = (head + desiredAhead - frames.writtenSilenceFrames).coerceAtLeast(0)
            while (available > 0) {
                val allowed = frames.silenceFramesToWrite(minOf(available, rate / 50L).toInt())
                if (allowed == 0) break
                val zeros = silence ?: ByteBuffer.allocateDirect(rate / 50 * frameBytes)
                    .order(ByteOrder.nativeOrder()).apply { limit(0) }.also { silence = it }
                if (!zeros.hasRemaining()) {
                    zeros.clear()
                    zeros.limit(allowed * frameBytes)
                }
                val remainingFrames = zeros.remaining() / frameBytes
                val writeFrames = minOf(remainingFrames, frames.silenceFramesToWrite(remainingFrames))
                zeros.limit(zeros.position() + writeFrames * frameBytes)
                val before = zeros.remaining()
                super.write(zeros, 1, 0)
                val written = before - zeros.remaining()
                queuedBytes += written
                frames.recordSilence((written / frameBytes).toLong())
                available -= written / frameBytes
                if (written == 0 || zeros.hasRemaining()) break
            }
            handler.removeCallbacks(pump)
            handler.postDelayed(pump, 10)
        } catch (error: Exception) {
            abortPreroll(ticket, "pump-exception=${error.javaClass.simpleName}")
        }
    }

    private fun pollPrerollStamp(ticket: LanHardwarePlan) {
        val device = actualRoute() ?: return
        if (!track.getTimestamp(timestamp)) return
        val before = SystemClock.elapsedRealtimeNanos()
        val monotonic = System.nanoTime()
        val after = SystemClock.elapsedRealtimeNanos()
        if (after - before > 2_000_000L) return
        val elapsed = (before + (after - before) / 2 + timestamp.nanoTime - monotonic) / 1e6
        if (!elapsed.isFinite() || SystemClock.elapsedRealtime() - elapsed > 250.0) return
        clock.sampledPreroll(ticket, LanPrerollStamp(timestamp.framePosition, elapsed, device, rate), queuedBytes / frameBytes)
    }

    private fun abortPreroll(ticket: LanHardwarePlan, reason: String) {
        clock.failPreroll(ticket, reason)
        handler.removeCallbacks(pump)
        super.setVolume(0f)
        super.pause()
        running = false
    }

    fun observeMediaPosition(mediaUs: Long) {
        if (!running || frameBytes <= 0) return
        val ticket = clock.plan ?: return
        clock.observedSilentMediaPosition(outputId, mediaUs, outputUs,
            inputContext?.streamOffsetUs?.takeUnless { it == C.TIME_UNSET })
        val pollNanos = System.nanoTime()
        if (pollNanos - lastPollNanos < 25_000_000L) return
        lastPollNanos = pollNanos
        if (started !== ticket) {
            if (ticket.deadlineElapsedMs > SystemClock.elapsedRealtime()) return
            adoptAfterPendingSeek(ticket)
            return
        }
        val device = actualRoute() ?: return
        if (route?.id != device) {
            if (route != null) learning = false
            route = routeKey(device, startFrame)
            lastStamp = null
            clock.cleared(ticket)
        }
        if (!track.getTimestamp(timestamp)) return
        val stamp = LanPcmStamp(timestamp.framePosition, timestamp.nanoTime)
        val previous = lastStamp
        if (stamp == previous) return
        lastStamp = stamp
        val submittedFrames = queuedBytes / frameBytes
        if (stamp.frame !in startFrame..submittedFrames || previous == null || !stamp.follows(previous, rate)) return
        // 先在输出时间轴对齐媒体位置和硬件帧，再转换到房间使用的时基
        val boundedUs = rawOutputUs.coerceAtMost(submittedFrames * 1_000_000 / rate)
        val before = SystemClock.elapsedRealtimeNanos()
        val monotonic = System.nanoTime()
        val after = SystemClock.elapsedRealtimeNanos()
        if (after - before > 2_000_000L) return
        val elapsed = stamp.elapsedAtOutputUs(boundedUs, rate, monotonic, before + (after - before) / 2) ?: return
        if (learning) {
            stamp.startupLatencyMs(startFrame, rate, playNanos)?.let { clock.history.record(checkNotNull(route), it) }
            learning = false
        }
        clock.observed(ticket, LanHardwareObservation(elapsed, mediaUs / 1000.0, device))
    }

    private fun adoptAfterPendingSeek(ticket: LanHardwarePlan) {
        if (adopting === ticket) return
        adopting = ticket
        // 小幅调整可能继续使用原输出，等待已入队的 seek 先清空旧帧
        handler.post {
            if (adopting === ticket && running && clock.plan === ticket) {
                started = ticket
                learning = false
                lastStamp = null
            }
            if (adopting === ticket) adopting = null
        }
    }

    private fun clearPending() {
        handler.removeCallbacks(startWhenDue)
        pending = null
    }

    private fun clearRunning() {
        handler.removeCallbacks(pump)
        clearPending()
        clock.cleared(started)
        running = false
        started = null
        adopting = null
        lastStamp = null
    }

    override fun pause() {
        // 曲末 Media3 先 stop 再 pause，stop 时整首都已交给硬件，之后的暂停是正常收尾，不是输出丢失
        if (running) prerollTicket?.takeIf { clock.plan === it }?.let { clock.failPreroll(it, "audio-output-paused") }
        clearRunning()
        super.pause()
    }

    override fun flush() {
        clock.plan?.takeIf { it.preroll }?.let { clock.failPreroll(it, "audio-output-flushed") }
        clearRunning()
        queuedBytes = 0
        outputUs = 0
        rawOutputUs = 0
        stopAfterStart = false
        heldMusic = false
        reportedHeldPcm = false
        clock.clearHeldPcm(outputId)
        prerollTicket = null
        preroll = null
        silence = null
        liveNudge = null
        liveNudgeSerial = 0
        liveSilence = null
        musicBuffer = null
        super.flush()
    }

    override fun stop() {
        clock.stoppedLivePcmOutput(outputId)
        if (pending != null || (!running && queuedBytes > 0)) {
            // 短音频可能在首声前就已写完，等输出开始后再排空
            stopAfterStart = true
            return
        }
        clearRunning()
        super.stop()
    }

    override fun release() {
        heldMusic = false
        clearRunning()
        clock.releasedOutput(outputId)
        liveNudge = null
        liveSilence = null
        musicBuffer = null
        super.release()
    }
}
