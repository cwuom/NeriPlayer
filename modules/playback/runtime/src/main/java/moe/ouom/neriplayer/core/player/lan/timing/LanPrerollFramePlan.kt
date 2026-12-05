package moe.ouom.neriplayer.core.player.lan.timing

import kotlin.math.ceil

internal class LanPrerollFramePlan(val sampleRate: Int) {
    var writtenSilenceFrames = 0L
        private set
    var firstMusicFrame: Long? = null
        private set

    init {
        require(sampleRate > 0)
    }

    fun recordSilence(frames: Long) {
        require(frames >= 0 && frames <= Long.MAX_VALUE - writtenSilenceFrames)
        require(firstMusicFrame?.let { frames <= it - writtenSilenceFrames } != false)
        writtenSilenceFrames += frames
    }

    fun silenceFramesToWrite(maxFrames: Int): Int {
        require(maxFrames >= 0)
        val boundary = firstMusicFrame ?: return maxFrames
        return minOf(maxFrames.toLong(), boundary - writtenSilenceFrames).toInt()
    }

    fun commit(stampFrame: Long, stampElapsedMs: Double, deadlineElapsedMs: Double, nowMs: Double): Boolean {
        if (firstMusicFrame != null || stampFrame < 0 || !stampElapsedMs.isFinite() ||
            !deadlineElapsedMs.isFinite() || !nowMs.isFinite() || deadlineElapsedMs <= nowMs ||
            nowMs - stampElapsedMs > 250.0 ||
            (stampElapsedMs > nowMs && stampFrame > writtenSilenceFrames)) return false
        val boundary = ceil(stampFrame + (deadlineElapsedMs - stampElapsedMs) * sampleRate / 1000.0)
        if (!boundary.isFinite() || boundary < 0 || boundary >= Long.MAX_VALUE.toDouble()) return false
        val first = boundary.toLong()
        if (first < writtenSilenceFrames) return false
        firstMusicFrame = first
        return true
    }

    fun musicPositionUs(rawUs: Long): Long {
        val first = firstMusicFrame ?: return 0
        val seconds = first / sampleRate
        val remainderUs = first % sampleRate * 1_000_000L / sampleRate
        val prefixUs = if (seconds > (Long.MAX_VALUE - remainderUs) / 1_000_000L) Long.MAX_VALUE
            else seconds * 1_000_000L + remainderUs
        return if (rawUs <= prefixUs) 0 else rawUs - prefixUs
    }
}
