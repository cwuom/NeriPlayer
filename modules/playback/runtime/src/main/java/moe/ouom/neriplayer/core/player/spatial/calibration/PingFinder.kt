package moe.ouom.neriplayer.core.player.spatial.calibration

import kotlinx.coroutines.flow.first

/** 从录音里听探路音，算出耳机晚多少 */
internal class PingFinder(ping: FloatArray) {
    private val ears = TryOutEars(ping, ping)
    private val heard = mutableListOf<Heard>()

    /** 周围太吵，所以听不出来 */
    val noisy: Boolean get() = ears.noisy

    /** 放音的第 0 帧录在第几帧；一直没听到是空 */
    suspend fun find(live: LiveRecording): Int? {
        live.recorded.first { live.start >= 0 && it >= live.start }
        ears.listenToNoise(live.samples, live.start)
        var from = live.start
        var found: Int? = null
        while (found == null && from < live.start + SEARCH) {
            val until = from + STRETCH
            live.recorded.first { it >= until + TryOutEars.AFTER }
            found = listen(live, from)
            from = until
        }
        return found
    }

    /** 听 [from] 开始的一截；凑够接连的两声就知道第 0 帧在哪里 */
    private fun listen(live: LiveRecording, from: Int): Int? {
        val (place, clear) = ears.find(live.samples, from, STRETCH)
        if (clear < HEARD) return null
        add(Heard(place, clear))
        return origin()?.takeIf { it >= live.start }
    }

    private class Heard(val place: Int, val clear: Double)

    /** 一声正好落在两截交界时两边都听得到，留清楚的那个 */
    private fun add(found: Heard) {
        val same = heard.lastOrNull()?.takeIf { found.place - it.place < SAME }
        if (same != null && same.clear >= found.clear) return
        if (same != null) heard.removeAt(heard.lastIndex)
        heard += found
    }

    /** 刚听到的这一声和前面哪一声是接连的两声，由此往回数。比最清楚的小得多的是回声 */
    private fun origin(): Int? {
        val least = heard.maxOf { it.clear } - ECHO
        val clear = heard.filter { it.clear > least }
        val last = clear.last().place
        return clear.dropLast(1).firstNotNullOfOrNull { before ->
            CalibrationPings.indexOf(last - before.place)?.let { before.place - CalibrationPings.placeOf(it) }
        }
    }

    companion object {
        /** 一截里最多只有一声 */
        private const val STRETCH = CalibrationSweep.RATE / 4
        private const val SAME = CalibrationSweep.RATE / 10
        private const val ECHO = 15.0

        /** 比试音时低：要接连两声、隔得也对才算，不怕碰巧响了一下 */
        private const val HEARD = 8.0

        /** 最后一声放完，再等最慢的耳机几秒 */
        val SEARCH = CalibrationPings.placeOf(CalibrationPings.COUNT) + CalibrationSweep.RATE * 2
    }
}
