package moe.ouom.neriplayer.kmp.lan

import kotlin.coroutines.resume
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.engine.lan.StartPlan
import moe.ouom.neriplayer.engine.lan.StartTiming

/**
 * 按房间的时钟出声：先停在约好的位置预备好，到点一起响，之后盯着进度，慢慢偏了就稍微放快放慢追回来。
 *
 * 每个动作都领一个新号，等待途中号变了就说明有了更新的安排，手上这个作废。只在主线程用
 */
internal class LanAudio(
    platform: LanPlatform,
    private val scope: CoroutineScope,
    private val now: () -> Long,
    private val events: Events
) : LanOutputListener {
    interface Events {
        fun onAudioChanged()
        fun onAudioEnded()
        fun onAudioFailed()

        /** 声音断了，已经先停下，等房间重新安排大家一起开始 */
        fun onAudioStalled(mediaId: String)
    }

    /** 房间时钟走到 [deadlineMs] 时应该正好放到 [positionMs] */
    private data class Anchor(val deadlineMs: Double, val positionMs: Double, val nudgeMs: Int, val startsAtMs: Long)

    private val output = platform.createOutput(this)
    private var ticket = 0L
    private var sound: LanSound? = null
    private var isReady = false

    /** 装好过，通话中没能停到该停的位置 */
    private var isHeldBack = false
    private var armedMs: Long? = null
    private var anchor: Anchor? = null
    private var nudging: Job? = null
    private var catching: Job? = null
    private var offsetMs = 0.0
    private val drifts = ArrayDeque<Double>()
    private var gain = 1f
    private var isMuted = false

    val mediaId: String? get() = sound?.mediaId?.takeIf { isReady }

    /** 手上装过的是哪一首，通话中没停好的也算，之后不用再取一遍 */
    val heldMediaId: String? get() = sound?.mediaId?.takeIf { isReady || isHeldBack }

    /** 通话中没停好的那份是成员自己找来的 */
    val isOwnCopyHeldBack: Boolean get() = isHeldBack && sound?.file != null
    val durationMs: Long get() = output.durationMs()
    val bufferedMs: Long get() = output.bufferedMs()
    val isPlaying: Boolean get() = anchor?.let { now() >= it.startsAtMs } == true && output.isPlaying()

    fun positionMs(): Long {
        val plan = anchor
        return if (plan != null && now() < plan.startsAtMs) plan.positionMs.toLong() else clamp(output.exactPositionMs().toLong())
    }

    private fun clamp(positionMs: Long): Long = StartTiming.clamp(positionMs, durationMs.takeIf { it > 0 })

    // region 准备

    /** 返回空表示能放了，否则是房间认得的原因 */
    suspend fun prepare(next: LanSound, positionMs: Long): String? {
        val mine = halt()
        val held = sound?.takeIf { heldMediaId == next.mediaId }
        val result = withTimeoutOrNull(PREPARE_MS) {
            if (isReady && held != null) return@withTimeoutOrNull cue(clamp(positionMs))
            isReady = false
            if (held == null) isHeldBack = false
            // 自己找来的那份接着用，不换成 next：那是这台放不了的格式。播放器会看手上的还能不能用，不能用了就重新打开
            val wanted = held?.takeIf { it.file != null } ?: next
            sound = wanted
            load(wanted, positionMs)
        } ?: "LOAD_TIMEOUT"
        if (mine != ticket) return "SOURCE_CHANGED"
        isReady = result == READY
        isHeldBack = held != null && result == "AUDIO_SUSPENDED"
        if (!isReady) return result
        // 上次停在结尾之后的位置时，知道了时长才能挪回来
        val fits = clamp(positionMs)
        return if (fits == positionMs) null else cue(fits).takeIf { it != READY }
    }

    private suspend fun load(next: LanSound, positionMs: Long): String = answer { output.load(next, positionMs, it) }

    private suspend fun cue(positionMs: Long): String = answer { output.cue(positionMs, it) }

    /** 播放器说好了时是 [READY]，否则是它给的原因 */
    private suspend fun answer(ask: ((String?) -> Unit) -> Unit): String =
        suspendCancellableCoroutine { waiting -> ask { problem -> if (waiting.isActive) waiting.resume(problem ?: READY) } }

    /** 停在 [positionSeconds] 预备好，只等发令 */
    suspend fun arm(positionSeconds: Double): Boolean {
        if (!isReady || !positionSeconds.isFinite()) return false
        val mine = halt()
        val positionMs = clamp((positionSeconds * 1000).toLong())
        val isDone = withTimeoutOrNull(PREPARE_MS) { cue(positionMs) } == READY && mine == ticket
        armedMs = positionMs.takeIf { isDone }
        return isDone
    }

    // endregion

    // region 出声

    /** 大家都预备好了，到 [deadlineMs]（房间时钟）一起响；真的响了才返回 true。时刻已经过了就不出声，由房间重新安排 */
    suspend fun commit(positionSeconds: Double, deadlineMs: Double, offsetMs: Double, nudgeMs: Int): Boolean {
        val armed = armedMs ?: return false
        armedMs = null
        if (!isReady || !positionSeconds.isFinite() || abs(clamp((positionSeconds * 1000).toLong()) - armed) > 1) return false
        val plan = StartTiming.agreed(now(), deadlineMs, offsetMs, nudgeMs, positionSeconds, durationMs.takeIf { it > 0 }) ?: return false
        return begin(ticket, plan, positionSeconds, deadlineMs, offsetMs, nudgeMs)
    }

    /** 房间已经在放，自己中途跟上 */
    suspend fun play(positionSeconds: Double, deadlineMs: Double, offsetMs: Double, nudgeMs: Int): Boolean {
        if (!isReady || !positionSeconds.isFinite()) return false
        val mine = halt()
        val limit = now() + PREPARE_MS
        while (mine == ticket && now() < limit) {
            val plan = plan(positionSeconds, deadlineMs, offsetMs, nudgeMs) ?: return missedTail()
            // 定位要花时间，赶不上这个时刻就往后挪一点再来
            if (withTimeoutOrNull(limit - now()) { cue(plan.positionMs) } != READY || mine != ticket) return false
            if (now() <= plan.atMs) return begin(mine, plan, positionSeconds, deadlineMs, offsetMs, nudgeMs)
        }
        return false
    }

    private fun plan(positionSeconds: Double, deadlineMs: Double, offsetMs: Double, nudgeMs: Int): StartPlan? =
        StartTiming.plan(now(), deadlineMs, offsetMs, nudgeMs, positionSeconds, durationMs.takeIf { it > 0 })

    private suspend fun begin(mine: Long, plan: StartPlan, positionSeconds: Double, deadlineMs: Double, offsetMs: Double, nudgeMs: Int): Boolean {
        this.offsetMs = offsetMs
        anchor = Anchor(deadlineMs, positionSeconds * 1000, nudgeMs, plan.atMs)
        resetPace()
        output.start(plan.positionMs, (plan.atMs - now()).coerceAtLeast(0))
        delay((plan.atMs - now()).coerceAtLeast(0))
        // 播放器有时晚几毫秒才说自己在放。这里说没出声，整个房间都会停下来
        val isSounding = withTimeoutOrNull(START_GRACE_MS) { while (mine == ticket && !output.isPlaying()) delay(START_POLL_MS) } != null
        if (mine != ticket) return false
        if (!isSounding) halt()
        events.onAudioChanged()
        return isSounding
    }

    /** 轮到自己时整首都过去了，当作听完 */
    private fun missedTail(): Boolean {
        halt()
        events.onAudioEnded()
        return true
    }

    /** 到 [deadlineMs]（房间时钟）停在 [positionSeconds] */
    suspend fun pause(positionSeconds: Double, deadlineMs: Double, offsetMs: Double, nudgeMs: Int): Boolean {
        val mine = ++ticket
        armedMs = null
        nudging?.cancel()
        delay((deadlineMs - offsetMs - nudgeMs - now()).toLong().coerceAtLeast(0))
        if (mine != ticket || !isReady) return false
        halt()
        cue(clamp((positionSeconds * 1000).toLong()))
        events.onAudioChanged()
        return true
    }

    fun seek(positionSeconds: Double) {
        if (!isReady) return
        halt()
        output.cue(clamp((positionSeconds * 1000).toLong())) { events.onAudioChanged() }
    }

    /** 手上的安排都作废，声音停下，返回新的号 */
    fun halt(): Long {
        nudging?.cancel()
        armedMs = null
        if (anchor != null || output.isPlaying()) output.pause()
        anchor = null
        resetPace()
        return ++ticket
    }

    // endregion

    // region 对齐

    private fun Anchor.expectedMs(at: Long): Double = positionMs + at + offsetMs + nudgeMs - deadlineMs

    /** 对时的结果有几毫秒的抖动，慢慢跟过去 */
    fun updateClock(offsetMs: Double) {
        this.offsetMs = if (anchor == null) offsetMs else this.offsetMs + (offsetMs - this.offsetMs) * CLOCK_WEIGHT
    }

    /** 播放时每半秒来看一次 */
    fun keepPace() {
        val plan = anchor ?: return
        if (nudging?.isActive == true || catching?.isActive == true || !isPlaying || now() < plan.startsAtMs + SETTLE_MS) return
        drifts.addLast(output.exactPositionMs() - plan.expectedMs(now()))
        if (drifts.size < DRIFT_SAMPLES) return
        val drift = drifts.sorted()[DRIFT_SAMPLES / 2]
        drifts.removeFirst()
        if (abs(drift) > JUMP_MS) realign(JUMP_LEAD_MS) else if (abs(drift) > DRIFT_MS) catchUp(drift)
    }

    /** 差得不多就放快或放慢百分之一，刚好追平为止，音高的变化听不出来 */
    private fun catchUp(driftMs: Double) {
        drifts.clear()
        catching = scope.launch {
            output.setRate(if (driftMs > 0) 1 - CATCH_UP else 1 + CATCH_UP)
            delay((abs(driftMs) / CATCH_UP).toLong())
            catching = null
            output.setRate(1f)
        }
    }

    /** 连着点好几下偏移时，停手以后才挪一次 */
    fun changeNudge(nudgeMs: Int) {
        anchor = (anchor ?: return).copy(nudgeMs = nudgeMs)
        nudging?.cancel()
        nudging = scope.launch {
            delay(NUDGE_SETTLE_MS)
            nudging = null
            realign(NUDGE_LEAD_MS)
        }
    }

    private fun realign(leadMs: Long) {
        val plan = anchor ?: return
        resetPace()
        output.start(clamp(plan.expectedMs(now() + leadMs).toLong().coerceAtLeast(0)), leadMs)
    }

    /** 重新出声时速度也回到原速 */
    private fun resetPace() {
        catching?.cancel()
        catching = null
        drifts.clear()
    }

    // endregion

    fun setGain(value: Float) {
        gain = value
        output.setGain(if (isMuted) 0f else gain)
    }

    /** 定时到点：自己这台不出声，但照常陪着房间往下走 */
    fun setMuted(muted: Boolean) {
        isMuted = muted
        setGain(gain)
    }

    fun clear() {
        halt()
        sound = null
        isReady = false
        output.clear()
    }

    fun close() {
        halt()
        output.close()
    }

    // region 播放器的消息

    override fun onOutputChanged() = events.onAudioChanged()

    override fun onOutputStalled() {
        val id = mediaId ?: return
        if (anchor == null) return
        halt()
        events.onAudioChanged()
        events.onAudioStalled(id)
    }

    override fun onOutputEnded() {
        if (anchor == null) return
        halt()
        events.onAudioChanged()
        events.onAudioEnded()
    }

    override fun onOutputFailed() {
        if (!isReady) return
        halt()
        isReady = false
        events.onAudioChanged()
        events.onAudioFailed()
    }

    // endregion

    private companion object {
        const val READY = "READY"
        const val PREPARE_MS = 20_000L
        const val START_GRACE_MS = 400L
        const val START_POLL_MS = 10L
        const val NUDGE_SETTLE_MS = 150L
        const val NUDGE_LEAD_MS = 100L
        const val SETTLE_MS = 1_000L
        const val CLOCK_WEIGHT = 0.25
        const val DRIFT_SAMPLES = 5

        /** 两台设备各差这么多，加起来也听不出回声 */
        const val DRIFT_MS = 5.0
        const val JUMP_MS = 120.0
        const val JUMP_LEAD_MS = 200L
        const val CATCH_UP = 0.01f
    }
}
