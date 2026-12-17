package moe.ouom.neriplayer.core.player.karaoke.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class VocalStreamAssemblerTest {
    private val window = 16

    @Test
    fun `an identity separator reproduces the input for any stream length`() {
        for (hop in intArrayOf(8, 11, 16)) {
            for (length in intArrayOf(1, 7, 16, 17, 24, 27, 32, 40, 53, 96)) {
                val input = signal(length)
                val output = run(input, hop) { _, samples -> samples }

                assertEquals("hop=$hop length=$length", length * MODEL_CHANNELS, output.size)
                input.indices.forEach { assertEquals("hop=$hop length=$length i=$it", input[it], output[it], 1e-6f) }
            }
        }
    }

    @Test
    fun `windows on the regular grid are blended like the offline reference`() {
        val hop = 10
        val length = window + 3 * hop
        val input = signal(length)
        // 每个窗口的输出带上各自的系数，这样重叠区的权重错了就能看出来
        val separator: (Long, FloatArray) -> FloatArray = { start, samples ->
            FloatArray(samples.size) { samples[it] * (1f + 0.25f * (start / hop)) }
        }

        val output = run(input, hop, separator)
        val expected = reference(input, hop, separator)

        expected.indices.forEach { assertEquals("i=$it", expected[it], output[it], 1e-5f) }
    }

    @Test
    fun `the stream waits for a full window until the end is known`() {
        val assembler = VocalStreamAssembler(window, 8, origin = 100L)

        assertEquals(VocalStreamAssembler.Step.Wait, assembler.next(availableEnd = 115L, ended = false))
        assertEquals(
            VocalStreamAssembler.Step.Run(start = 100L, validFrames = 15, last = true),
            assembler.next(availableEnd = 115L, ended = true)
        )
    }

    @Test
    fun `a stream ending exactly at the previous window reuses its tail`() {
        val assembler = VocalStreamAssembler(window, 8, origin = 0L)
        val first = assembler.next(16L, ended = false) as VocalStreamAssembler.Step.Run
        assembler.stitch(FloatArray(window * MODEL_CHANNELS) { it.toFloat() }, first) { _, _, _ -> }
        val emitted = ArrayList<Float>()

        assertEquals(VocalStreamAssembler.Step.FlushTail, assembler.next(16L, ended = true))
        assembler.flushTail { data, offset, frames ->
            for (index in offset * MODEL_CHANNELS until (offset + frames) * MODEL_CHANNELS) emitted += data[index]
        }

        assertEquals((16 until 32).map { it.toFloat() }, emitted)
        assertEquals(16L, assembler.frontier)
        assertEquals(VocalStreamAssembler.Step.Done, assembler.next(16L, ended = true))
    }

    @Test
    fun `an empty stream finishes without work`() {
        val assembler = VocalStreamAssembler(window, 8, origin = 5L)

        assertEquals(VocalStreamAssembler.Step.Done, assembler.next(5L, ended = true))
        assertTrue(assembler.finished)
    }

    @Test
    fun `another window length takes over with a crossfade`() {
        val output = ArrayList<Float>()
        val emit: (FloatArray, Int, Int) -> Unit = { data, offset, frames ->
            for (frame in offset until offset + frames) output += data[frame * MODEL_CHANNELS]
        }
        fun VocalStreamAssembler.feed(value: Float) {
            val step = next(availableEnd = 200L, ended = false) as VocalStreamAssembler.Step.Run
            stitch(FloatArray(windowFrames * MODEL_CHANNELS) { value }, step, emit)
        }
        val old = VocalStreamAssembler(windowFrames = 16, hopFrames = 8, origin = 0L)
        old.feed(0f)

        // 新窗口较短，前一个留下的 8 帧尾部只能用上前 6 帧
        val next = VocalStreamAssembler(windowFrames = 8, hopFrames = 6, origin = old.frontier)
        next.continueFrom(old)
        next.feed(7f)
        next.feed(7f)

        assertEquals(List(8) { 0f } + listOf(1f, 2f, 3f, 4f, 5f, 6f) + List(6) { 7f }, output)
    }

    @Test
    fun `the tail left by the last assembler is enough to finish the stream`() {
        val old = VocalStreamAssembler(windowFrames = 16, hopFrames = 8, origin = 0L)
        val step = old.next(16L, ended = false) as VocalStreamAssembler.Step.Run
        old.stitch(FloatArray(16 * MODEL_CHANNELS) { 1f }, step) { _, _, _ -> }
        val next = VocalStreamAssembler(windowFrames = 32, hopFrames = 24, origin = old.frontier)
        next.continueFrom(old)
        var emitted = 0

        assertEquals(VocalStreamAssembler.Step.FlushTail, next.next(16L, ended = true))
        next.flushTail { _, _, frames -> emitted += frames }

        assertEquals(8, emitted)
        assertEquals(16L, next.frontier)
        assertTrue(next.finished)
    }

    @Test
    fun `a hop shorter than half a window is rejected`() {
        assertThrows(IllegalArgumentException::class.java) { VocalStreamAssembler(window, 7, origin = 0L) }
    }

    @Test
    fun `a window that does not continue the stream is rejected`() {
        val assembler = VocalStreamAssembler(window, 8, origin = 0L)
        val stale = VocalStreamAssembler.Step.Run(start = 8L, validFrames = window, last = false)

        assertThrows(IllegalStateException::class.java) {
            assembler.stitch(FloatArray(window * MODEL_CHANNELS), stale) { _, _, _ -> }
        }
    }

    private fun signal(frames: Int): FloatArray =
        FloatArray(frames * MODEL_CHANNELS) { ((it * 37 + 11) % 101 - 50) / 50f }

    private fun run(input: FloatArray, hop: Int, separator: (Long, FloatArray) -> FloatArray): FloatArray {
        val frames = input.size / MODEL_CHANNELS
        val assembler = VocalStreamAssembler(window, hop, origin = 0L)
        val output = ArrayList<Float>()
        val emit: (FloatArray, Int, Int) -> Unit = { data, offset, count ->
            for (index in offset * MODEL_CHANNELS until (offset + count) * MODEL_CHANNELS) output += data[index]
        }
        while (true) {
            when (val step = assembler.next(frames.toLong(), ended = true)) {
                VocalStreamAssembler.Step.Done -> return output.toFloatArray()
                VocalStreamAssembler.Step.FlushTail -> assembler.flushTail(emit)
                is VocalStreamAssembler.Step.Run -> assembler.stitch(separator(step.start, windowAt(input, step.start)), step, emit)
                VocalStreamAssembler.Step.Wait -> error("an ended stream never waits")
            }
        }
    }

    private fun windowAt(input: FloatArray, start: Long): FloatArray {
        val samples = FloatArray(window * MODEL_CHANNELS)
        val from = start.toInt() * MODEL_CHANNELS
        input.copyInto(samples, 0, from, minOf(input.size, from + samples.size))
        return samples
    }

    /** 训练侧整曲推理的拼法：加权叠加后除以权重和，只覆盖规则网格上的窗口 */
    private fun reference(input: FloatArray, hop: Int, separator: (Long, FloatArray) -> FloatArray): FloatArray {
        val frames = input.size / MODEL_CHANNELS
        val fade = window - hop
        val sum = FloatArray(input.size)
        val weight = FloatArray(frames)
        var start = 0
        while (start + window <= frames) {
            val separated = separator(start.toLong(), windowAt(input, start.toLong()))
            for (frame in 0 until window) {
                var w = 1f
                if (start > 0 && frame < fade) w = (frame + 1f) / (fade + 1f)
                if (start + window < frames && frame >= window - fade) w = (window - frame).toFloat() / (fade + 1f)
                sum[(start + frame) * 2] += separated[frame * 2] * w
                sum[(start + frame) * 2 + 1] += separated[frame * 2 + 1] * w
                weight[start + frame] += w
            }
            start += hop
        }
        return FloatArray(input.size) { sum[it] / weight[it / 2] }
    }
}
