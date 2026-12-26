package moe.ouom.neriplayer.core.player.policy.audio

// 后面的歌没剩这么多时，断音可能只是网络慢
private const val MIN_BUFFERED_MEDIA_MS = 5_000L
private const val GAP_WINDOW_MS = 5_000L
private const val STARVED_GAPS = 3
// 一次断音常常连着报告好几次欠载
private const val SAME_GAP_MS = 300L
private const val MIN_STARVED_SPAN_MS = 1_000L
private const val STARVED_PROGRESS = 0.85f
// 刚开始播放、拖动进度或换耳机后声音要重新接上，这段时间里的断音不算
private const val SETTLE_MS = 3_000L

/**
 * 歌早就缓冲好了，声音却一直断、进度也走得比应有的慢，说明解码和处理跟不上播放
 *
 * 只数断音次数会把换设备或主线程忙时集中送来的几次也算进去，所以还要看进度
 */
class DecoderStarvationDetector {
    private class Gap(val atMs: Long, val positionMs: Long)

    private val recent = ArrayDeque<Gap>()
    private var settledAtMs = Long.MIN_VALUE

    /** 返回 false 表示和解码无关：媒体本身不够，或者刚开始播放、刚拖动、刚换设备 */
    fun onGap(nowMs: Long, positionMs: Long, bufferedMediaMs: Long): Boolean {
        if (nowMs < settledAtMs) return false
        if (bufferedMediaMs < MIN_BUFFERED_MEDIA_MS) {
            reset()
            return false
        }
        val last = recent.lastOrNull()
        if (last == null || nowMs - last.atMs >= SAME_GAP_MS) recent.addLast(Gap(nowMs, positionMs))
        return true
    }

    /** 只能在声音正在走的时候问，缓冲中的位置可能是更早的 */
    fun isStarved(nowMs: Long, positionMs: Long, speed: Float): Boolean {
        while (recent.isNotEmpty() && nowMs - recent.first().atMs > GAP_WINDOW_MS) recent.removeFirst()
        if (recent.size < STARVED_GAPS) return false
        val spanMs = nowMs - recent.first().atMs
        val playedMs = positionMs - recent.first().positionMs
        return spanMs >= MIN_STARVED_SPAN_MS && playedMs < spanMs * speed * STARVED_PROGRESS
    }

    fun reset() = recent.clear()

    fun settle(nowMs: Long) {
        reset()
        settledAtMs = nowMs + SETTLE_MS
    }
}
