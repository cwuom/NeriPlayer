package moe.ouom.neriplayer.core.player.lyrics.floating

internal data class LyricClock(
    val reportedMs: Long = 0L,
    val anchorMs: Long = 0L,
    val anchorElapsedMs: Long = 0L,
    val speed: Float = 1f,
    val playing: Boolean = false
) {
    fun positionAt(elapsedMs: Long): Long {
        if (!playing) return anchorMs
        return anchorMs + ((elapsedMs - anchorElapsedMs).coerceAtLeast(0L) * speed).toLong()
    }

    /** 暂停和继续时上报的位置可能还是旧的，这时从推算到的地方接着走，字不会倒退 */
    fun next(reportedMs: Long, playing: Boolean, speed: Float, elapsedMs: Long): LyricClock {
        val stale = reportedMs == this.reportedMs && anchorElapsedMs != 0L
        return LyricClock(
            reportedMs = reportedMs,
            anchorMs = if (stale) positionAt(elapsedMs) else reportedMs,
            anchorElapsedMs = elapsedMs,
            speed = speed.takeIf { it.isFinite() && it > 0f } ?: 1f,
            playing = playing
        )
    }

    /** 跳回上次上报的位置时数值没有变化，next 会当成旧的上报，所以跳转要直接重设 */
    fun seekTo(positionMs: Long, elapsedMs: Long): LyricClock =
        copy(reportedMs = positionMs, anchorMs = positionMs, anchorElapsedMs = elapsedMs)
}
