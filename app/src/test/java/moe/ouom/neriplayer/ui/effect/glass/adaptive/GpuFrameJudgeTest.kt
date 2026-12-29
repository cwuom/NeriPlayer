package moe.ouom.neriplayer.ui.effect.glass.adaptive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GpuFrameJudgeTest {
    private val screen = SimulatedScreen()

    @Test
    fun `scrolling that the GPU cannot keep up with is recognized at every refresh rate`() {
        listOf(60f, 90f, 120f, 144f).forEach { hz ->
            // 从刚好画不完，到差出好几倍、每帧都隔着几个刷新周期
            listOf(1.15f, 1.5f, 1.9f, 2.4f, 3.3f).forEach { overload ->
                val screen = SimulatedScreen()
                val verdict = GpuFrameJudge().watch(screen.scroll(hz, seconds = 20f, gpuMs = 1000f / hz * overload))

                assertEquals("$hz Hz, the GPU needs $overload times the frame", GpuVerdict.TooSlow, verdict?.verdict)
            }
        }
    }

    @Test
    fun `a phone that keeps up is confirmed after a few seconds of scrolling`() {
        listOf(60f, 90f, 120f).forEach { hz ->
            val verdict = GpuFrameJudge().watch(SimulatedScreen().scroll(hz, seconds = 20f, gpuMs = 1000f / hz * 0.7f))

            assertEquals(GpuVerdict.FastEnough(hz), verdict?.verdict)
            assertTrue("measuring must end soon, took ${verdict?.afterSeconds} s", checkNotNull(verdict).afterSeconds < 13f)
        }
    }

    @Test
    fun `now and then a dropped frame or a slow page does not make a good phone slow`() {
        val judge = GpuFrameJudge()
        // 每两秒一次 200 毫秒的大卡顿，中间还打开了一个连着慢一秒多的页面
        val hitches = screen.scroll(120f, seconds = 3f) { frame -> if (frame % 240 == 120) 200f else 5f }
        val slowPage = screen.scroll(120f, seconds = 1.3f, gpuMs = 12f)
        val later = screen.scroll(120f, seconds = 12f) { frame -> if (frame % 240 == 120) 200f else 5f }

        assertEquals(GpuVerdict.FastEnough(120f), judge.watch(hitches + slowPage + later)?.verdict)
    }

    @Test
    fun `a slow main thread never blames the blur`() {
        // 主线程每帧 30 毫秒，GPU 一下就画完
        assertNotSlow(screen.scroll(120f, seconds = 60f, gpuMs = 4f, mainMs = 30f))
        // GPU 空闲多，降了频慢慢画，看起来超过一个刷新周期
        assertNotSlow(SimulatedScreen().scroll(120f, seconds = 60f, gpuMs = 14f, mainMs = 30f))
    }

    @Test
    fun `an animation that only wants 60 frames on a 120 Hz screen says nothing about the GPU`() {
        val verdict = GpuFrameJudge().watch(screen.scroll(120f, seconds = 60f, gpuMs = 11f, everyNthRefresh = 2))

        assertEquals(GpuVerdict.Unknown, verdict?.verdict)
    }

    /** 播放条画着，GPU 降了频慢慢画，十帧里有一帧拖到快赶不上；其实每帧都按时画完 */
    @Test
    fun `an hour of music with an animation of 60 frames does not make a 120 Hz phone slow`() {
        assertNotSlow(throttled(seconds = 3600f) { frame -> if (frame % 10 == 0) 16f else 11f })
        assertNotSlow(throttled(seconds = 3600f) { frame -> if (frame % 2 == 0) 16.5f else 14f })
        assertNotSlow(throttled(seconds = 3600f) { 16f })
    }

    /** 真的有几帧没赶上，可其余时间 GPU 都闲着 */
    @Test
    fun `a second of trouble every minute does not make a phone slow while music plays`() {
        assertNotSlow(throttled(seconds = 3600f) { frame -> if (frame % 3600 in 100 until 130) 25f else 9f })
        assertNotSlow(throttled(seconds = 3600f) { frame -> if (frame % 10 == 0) 20f else 9f })
    }

    @Test
    fun `a phone that cannot even draw 60 frames on its 120 Hz screen is slow`() {
        assertEquals(GpuVerdict.TooSlow, GpuFrameJudge().watch(throttled(seconds = 20f) { 18.5f })?.verdict)
    }

    /** 自己只画 60 帧的动画 */
    private fun throttled(seconds: Float, gpuMs: (Int) -> Float) =
        SimulatedScreen().scroll(120f, seconds, everyNthRefresh = 2, gpuMs = gpuMs)

    @Test
    fun `phones that do not report GPU time stay as they are`() {
        listOf(0L, -1L).forEach { unreported ->
            val frames = SimulatedScreen().scroll(120f, seconds = 60f, gpuMs = 20f).map { it.copy(gpuNanos = unreported) }

            assertEquals(GpuVerdict.NotReported, GpuFrameJudge().watch(frames)?.verdict)
        }
    }

    @Test
    fun `the first frames after coming back or after a pause do not count`() {
        // 点一下动一下：每段动画只有开头几帧，那时 GPU 还没升频
        val taps = (1..80).flatMap {
            screen.pause(seconds = 1f)
            screen.scroll(120f, seconds = 0.05f, gpuMs = 15f)
        }

        assertNull(GpuFrameJudge().watch(taps))
    }

    @Test
    fun `short scrolls add up across pauses`() {
        val judge = GpuFrameJudge()
        val shortScrolls = (1..12).flatMap {
            screen.pause(seconds = 5f)
            screen.scroll(120f, seconds = 0.8f, gpuMs = 13f)
        }

        assertEquals(GpuVerdict.TooSlow, judge.watch(shortScrolls)?.verdict)
    }

    @Test
    fun `a phone that stutters half of the time still gets an answer`() {
        val judge = GpuFrameJudge()
        val mixed = (1..40).flatMap {
            screen.scroll(120f, seconds = 0.6f, gpuMs = 14f) + screen.scroll(120f, seconds = 0.6f, gpuMs = 5f)
        }

        assertEquals(GpuVerdict.TooSlow, judge.watch(mixed)?.verdict)
    }

    /** 列表滑到带封面的那几行时画不完，一秒只剩 75 帧左右。每次慢下来以后，画面要隔一会儿才回到满刷新率 */
    @Test
    fun `a phone that drops frames in a part of every scroll is slow`() {
        val scroll = screen.scroll(120f, seconds = 20f) { frame -> if (frame % 10 < 3) 25f else 7f }

        assertEquals(GpuVerdict.TooSlow, GpuFrameJudge().watch(scroll)?.verdict)
    }

    @Test
    fun `a phone that drops fewer frames is not remembered as one that keeps up`() {
        val scroll = screen.scroll(120f, seconds = 60f) { frame -> if (frame % 10 < 2) 25f else 7f }

        assertNull(GpuFrameJudge().watch(scroll))
    }

    @Test
    fun `being fast at 60 Hz does not hide being slow at 120 Hz`() {
        // 放着歌不动时屏幕降到 60 Hz，同样的画面轻松画完；手一滑回到 120 Hz 就跟不上
        val idle = screen.scroll(60f, seconds = 14f, gpuMs = 12f)
        assertEquals(GpuVerdict.FastEnough(60f), GpuFrameJudge().watch(idle)?.verdict)

        val judge = GpuFrameJudge(provenHz = 60f)
        assertNull("60 Hz is already settled", judge.watch(screen.scroll(60f, seconds = 9f, gpuMs = 12f)))
        assertEquals(GpuVerdict.TooSlow, judge.watch(screen.scroll(120f, seconds = 9f, gpuMs = 12f))?.verdict)
    }

    @Test
    fun `a mix of refresh rates only confirms the lowest one`() {
        val mixed = screen.scroll(60f, seconds = 5f, gpuMs = 5f) + screen.scroll(120f, seconds = 9f, gpuMs = 5f)

        assertEquals(GpuVerdict.FastEnough(60f), GpuFrameJudge().watch(mixed)?.verdict)
    }

    private fun assertNotSlow(frames: List<Frame>) {
        val judge = GpuFrameJudge()
        assertTrue(frames.none { judge.onFrame(it.vsyncNanos, it.gpuNanos, it.refreshRateHz) == GpuVerdict.TooSlow })
    }

    private fun GpuFrameJudge.watch(frames: List<Frame>): Answer? = frames.firstNotNullOfOrNull { frame ->
        onFrame(frame.vsyncNanos, frame.gpuNanos, frame.refreshRateHz)
            ?.let { Answer(it, (frame.vsyncNanos - frames.first().vsyncNanos) / 1e9f) }
    }

    private data class Answer(val verdict: GpuVerdict, val afterSeconds: Float)
}
