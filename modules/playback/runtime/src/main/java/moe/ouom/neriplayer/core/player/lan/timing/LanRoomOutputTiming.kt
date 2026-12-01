package moe.ouom.neriplayer.core.player.lan.timing

import moe.ouom.neriplayer.core.player.lan.LanMedia3StartPlan
import kotlin.math.roundToLong

internal class LanRoomOutputTiming {
    val hardware = LanHardwareAudioClock()
    private var target: LanMedia3StartPlan? = null
    private var initialOffsetMs = 0.0
    private var offsetMs = 0.0
    private var initialNudgeMs = 0
    private var currentNudgeMs = 0
    private var clockUpdatedAtMs: Long? = null
    private var lastSampleMs = Long.MIN_VALUE
    private var routeId: Int? = null
    var errorMs: Double? = null
        private set

    fun arm(generation: Long, plan: LanMedia3StartPlan, clockOffsetMs: Double, nudgeMs: Int = 0, preserveOutput: Boolean = false) {
        target = plan
        initialOffsetMs = clockOffsetMs
        initialNudgeMs = nudgeMs
        currentNudgeMs = nudgeMs
        resetSamples()
        if (!preserveOutput) hardware.arm(generation, plan.deadlineMs)
    }

    fun upcomingPositionMs(nowMs: Long): Long? = target?.takeIf { nowMs < it.deadlineMs }?.positionMs

    fun updateClock(newOffsetMs: Double, elapsedMs: Long) {
        offsetMs = newOffsetMs
        clockUpdatedAtMs = elapsedMs
    }

    fun resetClock() {
        clockUpdatedAtMs = null
        resetSamples()
    }

    fun cancel() {
        target = null
        initialNudgeMs = 0
        currentNudgeMs = 0
        resetSamples()
        hardware.cancel()
    }

    fun discardSamples() {
        resetSamples()
        hardware.cleared(hardware.plan)
    }

    fun resumeOutput(generation: Long, nowMs: Long) {
        if (target != null && hardware.plan == null) hardware.arm(generation, nowMs)
    }

    fun positionForNudge(nowMs: Long, value: Int): Long? =
        target?.let { targetPositionMs(it, nowMs.toDouble(), value).roundToLong() }

    fun movedByNudge(value: Int) {
        currentNudgeMs = value
        resetSamples()
        hardware.cancel()
    }

    fun liveNudgeRequested(value: Int) {
        currentNudgeMs = value
        resetSamples()
    }

    fun observe(generation: Long, nowMs: Long) {
        val plan = target ?: return
        val lastClockMs = clockUpdatedAtMs
        val sample = hardware.observation(generation)
        if (sample == null || nowMs - sample.elapsedMs !in -20.0..500.0 ||
            lastClockMs == null || nowMs - lastClockMs !in 0..MAX_CLOCK_AGE_MS) {
            resetSamples()
            return
        }
        if (routeId != sample.routeId) resetSamples()
        routeId = sample.routeId
        val sampleMs = sample.elapsedMs.toLong()
        if (sampleMs == lastSampleMs) return
        lastSampleMs = sampleMs
        val targetMs = targetPositionMs(plan, sample.elapsedMs, currentNudgeMs)
        errorMs = targetMs - sample.mediaPositionMs
    }

    private fun targetPositionMs(plan: LanMedia3StartPlan, elapsedMs: Double, nudgeMs: Int): Double {
        val currentOffsetMs = if (clockUpdatedAtMs == null) initialOffsetMs else offsetMs
        return plan.positionMs + (elapsedMs - plan.deadlineMs) +
            (currentOffsetMs - initialOffsetMs) + (nudgeMs.toDouble() - initialNudgeMs)
    }

    private fun resetSamples() {
        routeId = null
        lastSampleMs = Long.MIN_VALUE
        errorMs = null
    }

    private companion object {
        // 稳态探针对间隔为 2.5 秒，连续错过四轮后等待新的房间时钟
        const val MAX_CLOCK_AGE_MS = 10_000L
    }
}
