package moe.ouom.neriplayer.core.player.karaoke.engine

import androidx.media3.common.C
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.roundToInt

class KaraokeStreamTest {
    private val format = checkNotNull(KaraokePcmFormat.of(44_100, 2, C.ENCODING_PCM_16BIT))
    private val window = 16_384
    private val hop = 8_192
    private val dry = KaraokeMixTarget(wet = false, gains = MixGains.Unity, holdTimeoutMs = 1_000L)
    private val accompanimentOnly = KaraokeMixTarget(wet = true, gains = MixGains(0f, 1f), holdTimeoutMs = 1_000L)
    private var wakeUps = 0
    private val stream = KaraokeStream(format, window, lookaheadFrames = 0) { wakeUps++ }

    @Test
    fun `a seek during window allocation discards the old work and signals new input`() {
        stream.setSeparating(true)
        stream.offer(ByteBuffer.allocate(stream.windowBytes), 0L)
        assertTrue(stream.prepareWork(hop))

        stream.flush(holdForVocals = true)
        val scratch = ByteArray(stream.windowBytes)
        assertNull(stream.takeWork(scratch, hop))
        val signals = wakeUps
        stream.offer(ByteBuffer.wrap(ByteArray(stream.windowBytes) { 1 }), 0L)
        assertTrue(wakeUps > signals)
        assertTrue(stream.prepareWork(hop))
        assertTrue(stream.takeWork(scratch, hop) != null)
        assertTrue(scratch.all { it == 1.toByte() })
    }

    @Test
    fun `audio still fits after a larger model ran out of memory`() {
        assertThrows(OutOfMemoryError::class.java) { stream.useModel("huge", 500_000_000) }

        val pcm = ByteBuffer.allocate(40 * window * format.frameBytes)
        while (stream.offer(pcm, 0L)) Unit

        assertTrue(pcm.hasRemaining())
        assertTrue(stream.hasBufferedInput)
    }

    @Test
    fun `common gain is immediate after a seek whether or not vocals arrived`() {
        for (level in listOf(0f, 0.5f, 1.5f)) {
            for (ready in listOf(false, true)) {
                stream.flush(holdForVocals = true)
                stream.setSeparating(true)
                val pcm = ByteBuffer.allocate(window * 4).order(ByteOrder.LITTLE_ENDIAN)
                repeat(window * 2) { pcm.putShort(8192) }
                stream.offer(pcm.apply { flip() }, 5_000_000L)
                if (ready) separateEverything()
                val target = accompanimentOnly.copy(gains = MixGains(level, level))
                val output = checkNotNull(stream.nextOutput(target, 0L))
                while (output.hasRemaining()) assertEquals((8192 * level).toInt(), output.short.toInt())
                assertFalse(stream.progress().starved)
                assertFalse(stream.progress().holding)
                stream.commitOutput()
            }
        }
    }

    @Test
    fun `an attenuated mix keeps the quieter stem protected until separate audio is ready`() {
        stream.flush(holdForVocals = true)
        val attenuated = accompanimentOnly.copy(gains = MixGains(0.5f, 0.5f))
        stream.offer(pcm(6 * window), 0L)
        checkNotNull(stream.nextOutput(attenuated, 0L))
        stream.commitOutput()
        val vocalsOnly = accompanimentOnly.copy(gains = MixGains(1f, 0.5f))
        repeat(8) {
            val chunk = checkNotNull(stream.nextOutput(vocalsOnly, 20L * it))
            assertTrue(peak(chunk.toBytes()) <= 5_000)
            stream.commitOutput()
        }
        stream.setSeparating(true)
        separateEverything()
        repeat(6) {
            val chunk = checkNotNull(stream.nextOutput(vocalsOnly, 200L + 20L * it))
            if (it == 5) assertTrue(peak(chunk.toBytes()) > 9_500)
            stream.commitOutput()
        }
        assertFalse(stream.progress().starved)
    }

    @Test
    fun `muting as separated frames run out never jumps back to the original level`() {
        val short = KaraokeStream(format, 2_048, lookaheadFrames = 0)
        short.flush(holdForVocals = true)
        short.setSeparating(true)
        assertTrue(short.offer(pcm(8_192), 0L))
        val scratch = ByteArray(short.windowBytes)
        val work = checkNotNull(short.takeWork(scratch, 1_024))
        val samples = FloatArray(2_048 * MODEL_CHANNELS)
        short.decodeWindow(ByteBuffer.wrap(scratch).order(ByteOrder.LITTLE_ENDIAN), work, samples)
        assertTrue(short.publish(work, samples))
        val last = checkNotNull(short.nextOutput(accompanimentOnly, 0L))
        assertTrue(peak(last.toBytes()) < 2_000)
        short.commitOutput()
        short.setSeparating(false)
        val mute = accompanimentOnly.copy(gains = MixGains(0f, 0f))
        val next = checkNotNull(short.nextOutput(mute, 24L))
        assertArrayEquals(ByteArray(1_024 * 4), next.toBytes())
    }

    @Test
    fun `uniform attenuation preserves the low bits of 32 bit PCM`() {
        val high = checkNotNull(KaraokePcmFormat.of(192_000, 1, C.ENCODING_PCM_32BIT))
        val source = KaraokeStream(high, window, lookaheadFrames = 0)
        source.flush(holdForVocals = true)
        val pcm = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
        pcm.putInt(1_000_000_006).putInt(-1_000_000_006)
        source.offer(pcm.apply { flip() }, 0L)
        val half = accompanimentOnly.copy(gains = MixGains(0.5f, 0.5f), holdTimeoutMs = 0L)
        val output = checkNotNull(source.nextOutput(half, 0L))
        assertEquals(500_000_003, output.int)
        assertEquals(-500_000_003, output.int)
    }

    @Test
    fun `audio passes through untouched while nothing is separated`() {
        val input = pcm(frames = 3_000)
        val expected = input.toBytes()

        assertTrue(stream.offer(input, 5_000_000L))
        assertFalse(input.hasRemaining())
        val output = drain(dry)

        assertArrayEquals(expected, output.bytes)
        assertEquals(listOf(1_024, 1_024, 952), output.chunkFrames)
        assertEquals(5_000_000L, output.times.first())
        assertEquals(5_000_000L + 1_024L * 1_000_000L / 44_100L, output.times[1])
        assertEquals(0, wakeUps)
    }

    @Test
    fun `the worker is woken only when a full window has been buffered`() {
        stream.setSeparating(true)
        val before = wakeUps

        stream.offer(pcm(frames = window - 1), 0L)
        assertEquals(before, wakeUps)
        stream.offer(pcm(frames = 1), 0L)
        stream.offer(pcm(frames = 256), 0L)

        assertEquals(before + 1, wakeUps)
    }

    @Test
    fun `input beyond the lookahead is left in the buffer for a later call`() {
        val capacity = window + 2 * 44_100
        val input = pcm(frames = capacity + 500)

        assertTrue(stream.offer(input, 0L))
        assertEquals(500 * format.frameBytes, input.remaining())
        assertFalse(stream.offer(input, 0L))

        stream.nextOutput(dry, 0L)
        stream.commitOutput()
        assertTrue(stream.offer(input, 0L))
        assertFalse(input.hasRemaining())
    }

    @Test
    fun `a trailing partial frame is discarded instead of blocking the stream`() {
        val input = ByteBuffer.allocate(4 * format.frameBytes + 3).order(ByteOrder.LITTLE_ENDIAN)

        assertTrue(stream.offer(input, 0L))

        assertFalse(input.hasRemaining())
        assertEquals(4 * format.frameBytes, checkNotNull(stream.nextOutput(dry, 0L)).remaining())
    }

    @Test
    fun `a seek waits for the first separated window and then starts at the requested levels`() {
        stream.flush(holdForVocals = true)
        stream.setSeparating(true)
        stream.offer(pcm(frames = 3 * window), 0L)
        stream.markEnded()

        assertNull(stream.nextOutput(accompanimentOnly, 0L))
        assertTrue(stream.progress().holding)
        separateEverything()
        val output = drain(accompanimentOnly)

        // 假的分离器把原曲整个当作人声，所以只留伴奏时应当是静音
        assertEquals(3 * window * format.frameBytes, output.bytes.size)
        assertTrue(output.bytes.all { it.toInt() == 0 })
        assertTrue(stream.isDrained)
    }

    @Test
    fun `the hold gives up after the timeout and plays the original`() {
        stream.flush(holdForVocals = true)
        val input = pcm(frames = 2_000)
        val expected = input.toBytes()
        stream.offer(input, 0L)

        assertNull(stream.nextOutput(accompanimentOnly, 100L))
        assertNull(stream.nextOutput(accompanimentOnly, 1_099L))
        val output = drain(accompanimentOnly, nowMs = 1_100L)

        assertArrayEquals(expected, output.bytes)
        assertTrue(stream.progress().starved)
    }

    @Test
    fun `equal levels scale the song at once without any vocals`() {
        for (level in listOf(0f, 0.5f, 1.5f)) {
            stream.flush(holdForVocals = true)
            val input = pcm(frames = 2_000)
            val expected = scaled(input, level)
            stream.offer(input, 0L)

            val output = drain(KaraokeMixTarget(wet = true, gains = MixGains(level, level), holdTimeoutMs = 1_000L))

            assertArrayEquals("level $level", expected, output.samples())
            assertFalse(stream.progress().starved)
        }
    }

    @Test
    fun `without vocals the song never gets louder than the louder of the two levels`() {
        stream.flush(holdForVocals = true)
        val input = pcm(frames = 2_000)
        val expected = scaled(input, 0.75f)
        stream.offer(input, 0L)

        val output = drain(KaraokeMixTarget(wet = true, gains = MixGains(0.5f, 0.75f), holdTimeoutMs = 0L))

        assertArrayEquals(expected, output.samples())
        assertTrue(stream.progress().starved)
    }

    @Test
    fun `running out of vocals never jumps above the louder of the two levels`() {
        val quiet = KaraokeMixTarget(wet = true, gains = MixGains(0.25f, 0.5f), holdTimeoutMs = 0L)
        stream.flush(holdForVocals = true)
        stream.setSeparating(true)
        stream.offer(pcm(frames = window + 4 * 44_100), 0L)
        separateEverything()
        stream.setSeparating(false)
        val covered = stream.progress().bufferedVocalFrames.toInt()
        val original = pcm(frames = window + 4 * 44_100).toShorts()

        val output = drain(quiet).samples()

        // 人声用完之后也不能比较响的那一路更响
        assertTrue(covered in 1 until output.size / MODEL_CHANNELS)
        for (index in output.indices) {
            assertTrue("sample $index", abs(output[index].toInt()) <= abs(original[index].toInt()) / 2 + 1)
        }
    }

    @Test
    fun `levels morph from the original once enough vocals are ready`() {
        stream.setSeparating(true)
        val frames = 6 * window
        stream.offer(pcm(frames), 0L)
        val first = checkNotNull(stream.nextOutput(accompanimentOnly, 0L)).toBytes()
        stream.commitOutput()
        assertArrayEquals(pcm(frames).toBytes().copyOf(first.size), first)

        separateEverything()
        val output = drain(accompanimentOnly)

        // 0.12 秒的过渡按整块推进，第 6 块结束时到位
        val rampBytes = 6 * KARAOKE_CHUNK_FRAMES * format.frameBytes
        assertTrue(output.bytes.take(rampBytes).any { it.toInt() != 0 })
        // 流还没结束，最后不足一个窗口的部分没有人声，要留出淡回原声的余量
        val settled = output.bytes.copyOfRange(rampBytes, 4 * window * format.frameBytes)
        assertTrue(settled.all { it.toInt() == 0 })
        assertTrue(stream.progress().starved)
    }

    @Test
    fun `turning separation off fades back to the original using the vocals already computed`() {
        stream.flush(holdForVocals = true)
        stream.setSeparating(true)
        stream.offer(pcm(frames = 4 * window), 0L)
        separateEverything()
        stream.nextOutput(accompanimentOnly, 0L)
        stream.commitOutput()
        assertTrue(stream.progress().wet)

        stream.setSeparating(false)
        assertNull(stream.takeWork(ByteArray(window * format.frameBytes), hop))
        val fading = checkNotNull(stream.nextOutput(dry, 0L)).toBytes()
        stream.commitOutput()
        // 这一块里人声从 0 升到约两成，既不是静音也没有直接跳回原声
        val untouched = pcm(frames = 2 * KARAOKE_CHUNK_FRAMES).toBytes().copyOfRange(fading.size, 2 * fading.size)
        val ratio = peak(fading).toFloat() / peak(untouched)
        assertTrue("first chunk reached $ratio of the original", ratio in 0.1f..0.3f)
        assertTrue(stream.progress().wet)
        val output = drain(dry)

        assertFalse(stream.progress().wet)
        val tail = output.bytes.copyOfRange(output.bytes.size - 1_000, output.bytes.size)
        val original = pcm(frames = 4 * window).toBytes()
        assertArrayEquals(original.copyOfRange(original.size - 1_000, original.size), tail)
    }

    @Test
    fun `full lookahead amortizes compaction without changing PCM or accepting extra frames`() {
        checkFullLookahead(48_000, C.ENCODING_PCM_16BIT, 1_024)
        checkFullLookahead(192_000, C.ENCODING_PCM_FLOAT, 4_096)
    }

    private fun checkFullLookahead(rate: Int, encoding: Int, blockFrames: Int) {
        val frameBytes = checkNotNull(KaraokePcmFormat.of(rate, 2, encoding)).frameBytes
        val buffered = 15 * rate * frameBytes
        val block = blockFrames * frameBytes
        val capacity = buffered + KARAOKE_CHUNK_FRAMES * frameBytes
        val input = SlidingBytes(capacity)
        val source = ByteBuffer.wrap(ByteArray(buffered + 100 * block) { (it * 31 + it / 251).toByte() })
        val expected = source.duplicate()
        input.append(source, buffered)
        val output = ByteBuffer.allocate(block)
        var moved = 0L
        repeat(100) {
            output.clear()
            input.copyTo(0, output, block)
            output.flip()
            expected.limit(expected.position() + block)
            assertEquals(expected, output)
            expected.position(expected.limit())
            input.drop(block)
            input.append(source, block)
            if (input.offsetOf(0) == 0) moved += buffered - block
        }
        assertTrue("moved $moved bytes at $rate Hz", moved in 1L..(4L * buffered))
        assertTrue(input.view.capacity() <= capacity + (1 shl 20))
        assertEquals(capacity - buffered, input.free)
        expected.limit(expected.capacity())
        val remaining = input.view.duplicate()
        remaining.position(input.offsetOf(0))
        remaining.limit(input.offsetOf(input.size))
        assertEquals(expected, remaining)

        input.drop(buffered - frameBytes)
        input.resize(block)
        assertEquals(block - frameBytes, input.free)
        assertEquals(expected.get(expected.limit() - frameBytes), input.view.get(input.offsetOf(0)))
        input.clear()
        assertEquals(block, input.free)
        assertEquals(0, input.offsetOf(0))
    }

    @Test
    fun `changing the lookahead keeps the buffered audio and its vocals`() {
        val longer = 8 * 44_100
        stream.flush(holdForVocals = true)
        stream.setSeparating(true)
        stream.setLookahead(longer)
        val input = pcm(frames = longer + 100)
        stream.offer(input, 0L)
        assertEquals(100 * format.frameBytes, input.remaining())

        // 调短之后，已经缓冲的 8 秒仍然要全部分离并播完
        stream.setLookahead(0)
        assertFalse(stream.offer(input, 0L))
        stream.markEnded()
        separateEverything()
        assertEquals(longer.toLong(), stream.progress().bufferedVocalFrames)
        val output = drain(accompanimentOnly)

        assertEquals(longer * format.frameBytes, output.bytes.size)
        assertTrue(output.bytes.all { it.toInt() == 0 })
        assertTrue(stream.isDrained)
    }

    @Test
    fun `a newly chosen model takes over from the playback position without a jump`() {
        playWithOldModel()

        stream.useModel("new", LONG_WINDOW / 2)
        val scratch = ByteArray(stream.windowBytes)
        val work = checkNotNull(stream.takeWork(scratch, LONG_WINDOW / 4))
        assertEquals(4L * KARAOKE_CHUNK_FRAMES, work.step.start)
        // 新模型计算期间仍然播放旧模型的人声
        assertTrue(play(chunks = 1).all { it == level(OLD_VOCAL) })
        assertTrue(stream.publish(work, FloatArray(LONG_WINDOW * MODEL_CHANNELS / 2) { NEW_VOCAL }))

        assertEquals(LONG_WINDOW / 4L - KARAOKE_CHUNK_FRAMES, stream.progress().bufferedVocalFrames)
        val after = play(chunks = 3).map { it.toInt() }
        assertTrue(after.zipWithNext().all { (before, next) -> before - next in 0..8 })
        assertEquals(level(NEW_VOCAL).toInt(), after.last())
        assertFalse(stream.progress().starved)
    }

    @Test
    fun `audio already mixed is not touched by a model that takes over`() {
        playWithOldModel()
        stream.useModel("new", LONG_WINDOW / 2)
        val work = checkNotNull(stream.takeWork(ByteArray(stream.windowBytes), LONG_WINDOW / 4))
        val pending = checkNotNull(stream.nextOutput(accompanimentOnly, 0L))

        assertTrue(stream.publish(work, FloatArray(LONG_WINDOW * MODEL_CHANNELS / 2) { NEW_VOCAL }))

        assertTrue(pending.toShorts().all { it == level(OLD_VOCAL) })
        stream.commitOutput()
        assertTrue(abs(play(chunks = 1).first() - level(OLD_VOCAL)) <= 8)
    }

    @Test
    fun `a model too slow to take over continues after the finished vocals`() {
        playWithOldModel()
        val end = stream.progress().bufferedVocalFrames + 4L * KARAOKE_CHUNK_FRAMES
        stream.useModel("new", LONG_WINDOW / 2)
        val scratch = ByteArray(stream.windowBytes)
        val work = checkNotNull(stream.takeWork(scratch, LONG_WINDOW / 4))
        // 算一段的时间里播放走了大半段，接管后撑不到下一段算好
        play(chunks = 12)

        assertFalse(stream.publish(work, FloatArray(LONG_WINDOW * MODEL_CHANNELS / 2) { NEW_VOCAL }))

        assertTrue(play(chunks = 1).all { it == level(OLD_VOCAL) })
        assertEquals(end, checkNotNull(stream.takeWork(scratch, LONG_WINDOW / 4)).step.start)
    }

    @Test
    fun `a model that must rest after each window needs vocals for the rest before it takes over`() {
        // 算第一段时播放走了 8 块：不受限时剩下的人声够撑到下一段算好
        assertTrue(takesOverAfter(chunks = 8, budgetPercent = 100))
        // 占用上限 50% 时算完还要歇同样久，剩下的就不够了，继续放旧人声
        assertFalse(takesOverAfter(chunks = 8, budgetPercent = 50))
    }

    @Test
    fun `a model replaced during its first window leaves the old vocals for the next one`() {
        playWithOldModel()
        val ready = stream.progress().bufferedVocalFrames
        stream.useModel("new", LONG_WINDOW / 2)
        val scratch = ByteArray(stream.windowBytes)
        val first = checkNotNull(stream.takeWork(scratch, LONG_WINDOW / 4))

        assertFalse(stream.publish(first, FloatArray(LONG_WINDOW * MODEL_CHANNELS / 2) { NEW_VOCAL }, chosen = false))

        assertEquals(ready, stream.progress().bufferedVocalFrames)
        assertTrue(play(chunks = 1).all { it == level(OLD_VOCAL) })
        // 接管还没完成，下一个模型照样从播放位置开始
        val next = checkNotNull(stream.takeWork(scratch, LONG_WINDOW / 4))
        assertEquals(first.step.start + KARAOKE_CHUNK_FRAMES, next.step.start)
        assertTrue(stream.publish(next, FloatArray(LONG_WINDOW * MODEL_CHANNELS / 2) { NEW_VOCAL }))
    }

    @Test
    fun `work of the previous model is dropped and the same model keeps its work`() {
        playWithOldModel()
        val scratch = ByteArray(stream.windowBytes)
        val stale = checkNotNull(stream.takeWork(scratch, LONG_WINDOW / 2))
        stream.useModel("new", LONG_WINDOW)
        assertFalse(stream.publish(stale, FloatArray(LONG_WINDOW * MODEL_CHANNELS)))

        val work = checkNotNull(stream.takeWork(scratch, LONG_WINDOW / 2))
        stream.useModel("new", LONG_WINDOW)

        assertTrue(stream.publish(work, FloatArray(LONG_WINDOW * MODEL_CHANNELS) { NEW_VOCAL }))
    }

    @Test
    fun `a model chosen near the end of a song takes over the rest`() {
        playWithOldModel(frames = LONG_WINDOW)
        stream.markEnded()
        // 旧模型已经分离到结尾，只剩留下的尾部
        assertNull(stream.takeWork(ByteArray(stream.windowBytes), LONG_WINDOW / 2))
        stream.useModel("new", LONG_WINDOW)

        separate(NEW_VOCAL)

        assertEquals(LONG_WINDOW - 4L * KARAOKE_CHUNK_FRAMES, stream.progress().bufferedVocalFrames)
        assertEquals(level(NEW_VOCAL), play(chunks = LONG_WINDOW / KARAOKE_CHUNK_FRAMES - 4).last())
        assertTrue(stream.isDrained)
    }

    @Test
    fun `a model takes over at twice its sample rate`() {
        val fast = KaraokeStream(checkNotNull(KaraokePcmFormat.of(88_200, 2, C.ENCODING_PCM_16BIT)), LONG_WINDOW, lookaheadFrames = 0)
        playWithOldModel(frames = 4 * LONG_WINDOW, target = fast)

        fast.useModel("new", LONG_WINDOW / 2)
        separate(NEW_VOCAL, LONG_WINDOW / 4, fast)

        val after = play(chunks = 8, target = fast).map { it.toInt() }
        assertTrue(after.zipWithNext().all { (before, next) -> before - next in -8..8 })
        assertTrue(abs(after.last() - level(NEW_VOCAL)) <= 1)
    }

    @Test
    fun `results computed for a flushed stream are dropped`() {
        stream.setSeparating(true)
        stream.offer(pcm(frames = 2 * window), 0L)
        val scratch = ByteArray(window * format.frameBytes)
        val work = checkNotNull(stream.takeWork(scratch, hop))

        stream.flush(holdForVocals = false)

        assertFalse(stream.publish(work, FloatArray(window * MODEL_CHANNELS)))
        assertEquals(0L, stream.progress().bufferedVocalFrames)
    }

    @Test
    fun `playback overtaking the separation restarts it at the playback position`() {
        stream.setSeparating(true)
        stream.offer(pcm(frames = 3 * window), 0L)
        val scratch = ByteArray(window * format.frameBytes)
        val stale = checkNotNull(stream.takeWork(scratch, hop))
        repeat(12) {
            stream.nextOutput(accompanimentOnly, 0L)
            stream.commitOutput()
        }
        assertTrue(stream.publish(stale, FloatArray(window * MODEL_CHANNELS)))
        assertEquals(0L, stream.progress().bufferedVocalFrames)

        val restarted = checkNotNull(stream.takeWork(scratch, hop))

        assertEquals(12L * KARAOKE_CHUNK_FRAMES, restarted.step.start)
    }

    @Test
    fun `a timestamp jump splits the output and restarts the clock`() {
        stream.offer(pcm(frames = 100), 1_000_000L)
        stream.offer(pcm(frames = 100), 9_000_000L)

        val output = drain(dry)

        assertEquals(listOf(100, 100), output.chunkFrames)
        assertEquals(listOf(1_000_000L, 9_000_000L), output.times)
    }

    @Test
    fun `the last short window is padded with silence for the model`() {
        stream.setSeparating(true)
        stream.offer(pcm(frames = 10), 0L)
        stream.markEnded()
        val scratch = ByteArray(window * format.frameBytes)
        val work = checkNotNull(stream.takeWork(scratch, hop))
        val decoded = FloatArray(window * MODEL_CHANNELS) { 9f }

        stream.decodeWindow(ByteBuffer.wrap(scratch).order(ByteOrder.LITTLE_ENDIAN), work, decoded)

        assertEquals(10, work.step.validFrames)
        assertTrue(work.step.last)
        assertEquals(sample(0) / 32768f, decoded[0], 1e-6f)
        assertTrue(decoded.drop(10 * MODEL_CHANNELS).all { it == 0f })
        assertTrue(stream.publish(work, decoded))
        assertEquals(10L, stream.progress().bufferedVocalFrames)
        assertNull(stream.takeWork(scratch, hop))
    }

    private class Drained(val bytes: ByteArray, val chunkFrames: List<Int>, val times: List<Long>) {
        fun samples(): ShortArray {
            val view = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            return ShortArray(view.remaining(), view::get)
        }
    }

    private fun ByteBuffer.toShorts(): ShortArray {
        val view = duplicate().order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        return ShortArray(view.remaining(), view::get)
    }

    private fun scaled(input: ByteBuffer, level: Float): ShortArray =
        input.toShorts().let { samples -> ShortArray(samples.size) { (samples[it] * level).roundToInt().toShort() } }

    private fun drain(target: KaraokeMixTarget, nowMs: Long = 0L): Drained {
        val bytes = ArrayList<Byte>()
        val frames = ArrayList<Int>()
        val times = ArrayList<Long>()
        while (true) {
            val chunk = stream.nextOutput(target, nowMs) ?: break
            frames += chunk.remaining() / format.frameBytes
            times += stream.outputTimeUs
            chunk.toBytes().forEach(bytes::add)
            stream.commitOutput()
        }
        return Drained(bytes.toByteArray(), frames, times)
    }

    /** 用“输出等于输入”的假分离器处理完所有可以处理的窗口 */
    /** 静音的歌，旧模型先分离好一段，再播放 4 块 */
    private fun playWithOldModel(frames: Int = 3 * LONG_WINDOW, target: KaraokeStream = stream) {
        target.flush(holdForVocals = true)
        target.useModel("old", LONG_WINDOW)
        target.setSeparating(true)
        val silence = ByteBuffer.allocate(frames * format.frameBytes).order(ByteOrder.LITTLE_ENDIAN)
        assertTrue(target.offer(silence, 0L))
        separate(OLD_VOCAL, target = target)
        assertTrue(play(chunks = 4, target = target).takeLast(1).all { abs(it - level(OLD_VOCAL)) <= 1 })
    }

    private fun takesOverAfter(chunks: Int, budgetPercent: Int): Boolean {
        val target = KaraokeStream(format, window, lookaheadFrames = 0)
        playWithOldModel(target = target)
        target.useModel("new", LONG_WINDOW / 2)
        val work = checkNotNull(target.takeWork(ByteArray(target.windowBytes), LONG_WINDOW / 4))
        play(chunks, target)
        val output = FloatArray(LONG_WINDOW * MODEL_CHANNELS / 2) { NEW_VOCAL }
        val taken = target.publish(work, output, budgetPercent = budgetPercent)
        val next = play(chunks = 1, target = target)
        if (!taken) assertTrue(next.all { it == level(OLD_VOCAL) })
        return taken
    }

    private fun separate(vocal: Float, hopFrames: Int = LONG_WINDOW / 2, target: KaraokeStream = stream) {
        val work = checkNotNull(target.takeWork(ByteArray(target.windowBytes), hopFrames))
        assertTrue(target.publish(work, FloatArray(target.windowFrames * MODEL_CHANNELS) { vocal }))
    }

    private fun play(chunks: Int, target: KaraokeStream = stream): List<Short> = (0 until chunks).flatMap {
        checkNotNull(target.nextOutput(accompanimentOnly, 0L)).toShorts().toList().also { target.commitOutput() }
    }

    /** 静音的歌减去人声后的采样值 */
    private fun level(vocal: Float): Short = (-vocal * 32_768f).roundToInt().toShort()

    private fun separateEverything() {
        val scratch = ByteArray(window * format.frameBytes)
        val view = ByteBuffer.wrap(scratch).order(ByteOrder.LITTLE_ENDIAN)
        val samples = FloatArray(window * MODEL_CHANNELS)
        while (true) {
            val work = stream.takeWork(scratch, hop) ?: return
            stream.decodeWindow(view, work, samples)
            assertTrue(stream.publish(work, samples))
        }
    }

    private fun peak(bytes: ByteArray): Int {
        val samples = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        return (0 until samples.remaining()).maxOf { abs(samples.get(it).toInt()) }
    }

    private fun sample(index: Int): Short = ((index * 7_919 + 13) % 20_001 - 10_000).toShort()

    private fun pcm(frames: Int): ByteBuffer {
        val buffer = ByteBuffer.allocate(frames * format.frameBytes).order(ByteOrder.LITTLE_ENDIAN)
        repeat(frames * 2) { buffer.putShort(sample(it)) }
        buffer.flip()
        return buffer
    }

    private fun ByteBuffer.toBytes(): ByteArray = ByteArray(remaining()).also { duplicate().get(it) }

    private companion object {
        /** 约 3 秒，和真实模型的窗口同一量级，播放的余量判断才会起作用 */
        const val LONG_WINDOW = 131_072
        const val OLD_VOCAL = 0.125f
        const val NEW_VOCAL = 0.25f
    }
}
