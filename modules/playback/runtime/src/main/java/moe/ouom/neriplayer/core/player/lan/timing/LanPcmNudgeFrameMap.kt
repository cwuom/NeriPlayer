package moe.ouom.neriplayer.core.player.lan.timing

import kotlin.math.roundToLong

internal class LanPcmNudgeFrameMap(
    val sampleRate: Int, private val firstMusicFrame: Long, val initialNudgeMs: Int
) {
    private data class Knot(val raw: Long, val music: Long, val moving: Boolean)
    private val knots = ArrayDeque<Knot>().apply {
        if (firstMusicFrame > 0) addLast(Knot(0, 0, false))
        addLast(Knot(firstMusicFrame, 0, true))
    }
    var targetNudgeMs = initialNudgeMs
        private set
    var netFrames = 0L
        private set
    val targetFrames: Long get() = nudgeFrames(targetNudgeMs) - nudgeFrames(initialNudgeMs)
    val retainedKnots: Int get() = knots.size
    var lastEditEndFrame = firstMusicFrame
        private set

    init {
        require(sampleRate > 0 && firstMusicFrame >= 0 && initialNudgeMs in -2_000..2_000)
    }

    fun request(value: Int): Boolean {
        if (value !in -2_000..2_000) return false
        targetNudgeMs = value
        return true
    }

    fun framesToDrop(available: Int): Int {
        require(available >= 0)
        return minOf(available.toLong(), (targetFrames - netFrames).coerceAtLeast(0)).toInt()
    }

    fun framesToInsert(maximum: Int): Int {
        require(maximum >= 0)
        return minOf(maximum.toLong(), (netFrames - targetFrames).coerceAtLeast(0)).toInt()
    }

    fun recordDrop(rawFrame: Long, frames: Int) {
        require(rawFrame >= knots.last().raw && frames >= 0 && frames <= framesToDrop(frames))
        if (frames == 0) return
        val music = musicFrameAt(rawFrame)
        require(music <= Long.MAX_VALUE - frames)
        append(Knot(rawFrame, music + frames, true))
        netFrames += frames
        lastEditEndFrame = rawFrame
    }

    fun recordInsertion(rawFrame: Long, frames: Int) {
        require(rawFrame >= knots.last().raw && frames >= 0 && rawFrame <= Long.MAX_VALUE - frames)
        require(netFrames - frames >= nudgeFrames(-2_000) - nudgeFrames(initialNudgeMs))
        if (frames == 0) return
        val music = musicFrameAt(rawFrame)
        append(Knot(rawFrame, music, false))
        append(Knot(rawFrame + frames, music, true))
        netFrames -= frames
        lastEditEndFrame = rawFrame + frames
    }

    fun musicPositionUs(rawUs: Long): Long {
        if (rawUs <= 0) return 0
        val knot = knots.lastOrNull { framesUs(it.raw) <= rawUs } ?: return 0
        if (!knot.moving) return framesUs(knot.music)
        val frame = usFramesCeil(rawUs)
        val music = knot.music + (frame - knot.raw)
        // 先回到整数帧再保留帧内余量，避免两次微秒取整使 EOF 少算或多算一帧
        return (framesUs(music) + rawUs - framesUs(frame)).coerceAtLeast(0)
    }

    fun prune(rawPlaybackHead: Long) {
        require(rawPlaybackHead >= 0)
        val oldest = (rawPlaybackHead - sampleRate).coerceAtLeast(0)
        while (knots.size > 1 && knots.elementAt(1).raw <= oldest) knots.removeFirst()
    }

    private fun musicFrameAt(raw: Long): Long = knots.last().let { if (it.moving) it.music + raw - it.raw else it.music }

    private fun append(knot: Knot) {
        if (knots.last().raw == knot.raw) knots.removeLast()
        knots.addLast(knot)
    }

    private fun nudgeFrames(value: Int): Long = (value.toDouble() * sampleRate / 1000.0).roundToLong()
    private fun framesUs(frames: Long): Long = frames / sampleRate * 1_000_000 + frames % sampleRate * 1_000_000 / sampleRate
    private fun usFramesCeil(us: Long): Long = us / 1_000_000 * sampleRate +
        (us % 1_000_000 * sampleRate + 999_999) / 1_000_000
}
