@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.engine.ape

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.ParserException
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import java.io.EOFException
import java.io.IOException
import moe.ouom.neriplayer.core.player.engine.PlaybackExtractorsFactory
import moe.ouom.neriplayer.core.player.engine.ape.ApeTestFile.Companion.little
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ApeExtractorTest {
    // 帧长故意不是 4 的倍数，交界处的 4 字节属于两帧
    private val song = ApeTestFile(listOf(4_001, 3_002, 5_003, 2_001))
    private val songBlocks = 0 until 35_000

    @Test
    fun framesAreReadInOrderWithoutReopeningTheFile() {
        val playback = Playback(song)
        playback.finish()

        assertEquals(songBlocks.toList(), playback.output.blocks())
        assertEquals("往回读会让网络播放每一帧都重新连接", 0, playback.reopened)
        playback.decoder.frames.forEachIndexed { index, frame ->
            assertEquals(0, frame.size % 4)
            val expected = song.frame(index)
            assertArrayEquals(expected, frame.data.copyOfRange(frame.skip, frame.skip + expected.size))
        }
        assertEquals(listOf(10_000, 10_000, 10_000, 5_000), playback.decoder.frames.map { it.blocks })
    }

    @Test
    fun formatAndDurationComeFromTheHeader() {
        val output = Playback(song).apply { finish() }.output
        val format = output.format!!
        assertEquals(MimeTypes.AUDIO_RAW, format.sampleMimeType)
        assertEquals("audio/x-ape", format.containerMimeType)
        assertEquals(C.ENCODING_PCM_16BIT, format.pcmEncoding)
        assertEquals(ApeTestFile.SAMPLE_RATE, format.sampleRate)
        assertEquals(1, format.channelCount)
        assertEquals(14_007 * 8 * 10 / 35, format.averageBitrate)
        assertEquals(3_500_000L, output.seekMap!!.durationUs)
        assertTrue(output.seekMap!!.isSeekable)
    }

    @Test
    fun seekingStartsExactlyAtTheRequestedTime() {
        val playback = Playback(song)
        playback.step()
        for (timeUs in listOf(2_345_600L, 100L, 1_000_000L, 1_500_000L, 3_499_900L, 0L)) {
            playback.output.samples.clear()
            playback.seek(timeUs)
            playback.finish()
            val first = (timeUs / 100).toInt()
            assertEquals("$timeUs", (first until 35_000).toList(), playback.output.blocks())
            assertEquals(timeUs, playback.output.samples.first().timeUs)
        }
    }

    @Test
    fun seekingBackWhileAFrameIsBeingDecodedDropsTheRest() {
        val playback = Playback(song)
        while (playback.output.samples.size < 4) playback.step()
        playback.output.samples.clear()
        playback.seek(0L)
        playback.finish()
        assertEquals(songBlocks.toList(), playback.output.blocks())
    }

    @Test
    fun tagsInFrontOfTheFileAreSkipped() {
        val tag = ByteArray(10 + 300).also { byteArrayOf(0x49, 0x44, 0x33, 3, 0, 0, 0, 0, 2, 44).copyInto(it) }
        val playback = Playback(tag + tag + song.bytes())
        playback.finish()
        assertEquals(songBlocks.toList(), playback.output.blocks())
        assertTrue(ApeExtractor().sniff(input(tag + song.bytes())))
    }

    @Test
    fun olderLayoutsAreRead() {
        for ((version, blocksPerFrame) in listOf(3970 to 294_912, 3950 to 294_912, 3920 to 73_728, 3850 to 9_216)) {
            for (flags in listOf(0, 4 or 16, 32, 4 or 16 or 32)) {
                val file = ApeTestFile(listOf(999, 1_234, 77), version, blocksPerFrame, legacyFlags = flags)
                val playback = Playback(file)
                playback.finish()
                assertEquals("$version/$flags", 2 * blocksPerFrame + 5_000, playback.output.blocks().size)
                val last = playback.decoder.frames.last()
                assertArrayEquals(file.frame(2), last.data.copyOfRange(last.skip, last.skip + 77))
            }
        }
    }

    @Test
    fun oldFilesDeclareTheirBitDepthThroughFlags() {
        fun encoding(flags: Int): Int {
            val playback = Playback(ApeTestFile(listOf(99), version = 3970, legacyFlags = flags))
            playback.step()
            return playback.output.format!!.pcmEncoding
        }
        assertEquals(C.ENCODING_PCM_8BIT, encoding(1))
        assertEquals(C.ENCODING_PCM_24BIT, encoding(8))
        assertEquals(C.ENCODING_PCM_16BIT, encoding(0))
    }

    @Test
    fun anOldFileOfUnknownLengthIsReadToItsEnd() {
        val file = ApeTestFile(listOf(999, 77), version = 3970, blocksPerFrame = 294_912, tail = 0)
        val playback = Playback(file.bytes(), length = C.LENGTH_UNSET.toLong())
        playback.finish()
        assertEquals(299_912, playback.output.blocks().size)
        assertEquals(Format.NO_VALUE, playback.output.format!!.averageBitrate)
    }

    @Test
    fun aDamagedFrameBecomesSilenceAndTheRestKeepsItsTime() {
        val playback = Playback(song, FakeDecoder(damaged = mapOf(1 to 4_608, 2 to 0)))
        playback.finish()
        val expected = songBlocks.map { if (it in 14_608 until 30_000) 0 else it }
        assertEquals(expected, playback.output.blocks())
        assertEquals(3_000_000L, playback.output.samples.first { it.blocks.first() == 30_000 }.timeUs)
    }

    @Test
    fun silenceInEightBitFilesIsTheMiddleValue() {
        val decoder = FakeDecoder(bytesPerSample = 1, damaged = mapOf(1 to 0))
        val playback = Playback(ApeTestFile(listOf(100, 100, 100), bits = 8), decoder)
        playback.finish()
        val pcm = playback.output.pcm()
        assertEquals(25_000, pcm.size)
        assertTrue((10_000 until 20_000).all { pcm[it] == 0x80.toByte() })
    }

    @Test
    fun aFileThatCannotBeDecodedAtAllIsReported() {
        val playback = Playback(song, FakeDecoder(damaged = (0..3).associateWith { 0 }))
        assertThrows(ParserException::class.java) { playback.finish() }
        assertTrue(playback.output.samples.isEmpty())
    }

    @Test
    fun aDamagedStartIsSilentWhenALaterFrameCanBePlayed() {
        for (first in listOf(0, 5_000, 12_345)) {
            val playback = Playback(song, FakeDecoder(damaged = mapOf(0 to 0, 1 to 0)))
            playback.step()
            playback.seek(first * 100L)
            playback.finish()
            val expected = (first until 35_000).map { if (it < 20_000) 0 else it }
            assertEquals("$first", expected, playback.output.blocks())
            assertEquals(first * 100L, playback.output.samples.first().timeUs)
        }
    }

    @Test
    fun startingInADamagedEndIsSilentWhenAnEarlierFrameCanBePlayed() {
        val playback = Playback(song, FakeDecoder(damaged = mapOf(2 to 0, 3 to 0)))
        playback.step()
        playback.seek(2_500_000L)
        playback.finish()
        assertEquals(List(10_000) { 0 }, playback.output.blocks())
        assertEquals(2_500_000L, playback.output.samples.first().timeUs)
    }

    @Test
    fun startingLateInAFileThatCannotBeDecodedIsReportedToo() {
        val playback = Playback(song, FakeDecoder(damaged = (0..3).associateWith { 0 }))
        playback.step()
        playback.seek(2_500_000L)
        assertThrows(ParserException::class.java) { playback.finish() }
        assertTrue(playback.output.samples.isEmpty())
    }

    @Test
    fun aFileThatWasCutOffPlaysUpToTheCut() {
        val bytes = song.bytes()
        val playback = Playback(bytes.copyOf(76 + 16 + 44 + 4_001 + 1_500), FakeDecoder(damaged = mapOf(1 to 4_608)))
        playback.finish()
        assertEquals((0 until 14_608).toList(), playback.output.blocks())
    }

    @Test
    fun aLostConnectionContinuesWhereItStopped() {
        val whole = song.bytes()
        for (lostAt in listOf(30L, 100L, 130L, 2_000L, 4_139L, 9_000L)) {
            val playback = Playback(whole, failOnceAt = lostAt)
            playback.finish()
            assertEquals("$lostAt", songBlocks.toList(), playback.output.blocks())
            assertEquals(1, playback.failures)
            assertEquals(4, playback.decoder.frames.size)
        }
    }

    @Test
    fun framePositionsBeyondFourGigabytesAreCompleted() {
        val file = ApeTestFile(listOf(4_001, 3_002, 5_003, 2_001)).bytes()
        // 第三帧和第四帧在表里绕回到比前面小的数
        little(8) { putInt(50); putInt(6_000) }.copyInto(file, 76 + 8)
        val playback = Playback(file)
        playback.step()
        val positions = (0..3).map { playback.output.seekMap!!.getSeekPoints(it * 1_000_000L).first.position }
        assertEquals(listOf(136L, 136L + 4_000, (1L shl 32) + 48, (1L shl 32) + 6_000), positions)
    }

    @Test
    fun unusableHeadersAreRejected() {
        val broken = mapOf(
            "太旧的版本" to song.bytes().also { it[4] = (3800 and 0xFF).toByte(); it[5] = (3800 shr 8).toByte() },
            "声道" to ApeTestFile(listOf(100), channels = 6).bytes(),
            "位深" to ApeTestFile(listOf(100), bits = 32).bytes(),
            "最后一帧是空的" to ApeTestFile(listOf(100), finalFrameBlocks = 0).bytes(),
            "没有采样率" to song.bytes().also { it.fill(0, 72, 76) },
            "帧数比表长" to song.bytes().also { it[64] = 100 },
            "没有帧" to song.bytes().also { it[64] = 0 },
            "表的位置越界" to song.bytes().also { it[15] = 0x7F },
            "第一帧排在别的帧后面" to song.bytes().also { it.fill(-1, 16, 24) },
            // 每一项都要补高位，逐项从头补会算上几千亿次
            "一百万个相同的位置" to ApeTestFile(List(1_000_000) { 0 }).bytes(),
            "不是 APE" to ByteArray(200)
        )
        for ((what, bytes) in broken) {
            assertThrows(what, ParserException::class.java) { Playback(bytes).finish() }
        }
    }

    @Test
    fun anImpossibleFrameSizeIsRejected() {
        val file = song.bytes().also { little(4) { putInt(200 shl 20) }.copyInto(it, 76 + 4) }
        assertThrows(ParserException::class.java) { Playback(file).finish() }
    }

    @Test
    fun onlyApeFilesAreRecognized() {
        assertTrue(ApeExtractor().sniff(input(song.bytes())))
        assertFalse(ApeExtractor().sniff(input("RIFF0000WAVEfmt ".toByteArray())))
        assertThrows(EOFException::class.java) { ApeExtractor().sniff(input("MAC".toByteArray())) }
    }

    @Test
    fun anAbsurdlyLargeTagIsNotReadIntoMemory() {
        val tag = byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 4, 0, 0, 0x7F, 0x7F, 0x7F, 0x7F)
        val input = input(tag, length = 1L shl 30)
        assertFalse(ApeExtractor().sniff(input))
        assertEquals(tag.size.toLong(), input.peekPosition)
    }

    @Test
    fun thePlayerPicksThisExtractorForApeFiles() {
        fun accepting(extractors: Array<Extractor>) = extractors.filter {
            try {
                it.sniff(input(song.bytes()))
            } catch (_: EOFException) {
                false
            }
        }.map { it::class }
        assertEquals(listOf(ApeExtractor::class), accepting(PlaybackExtractorsFactory().createExtractors()))
        assertEquals(
            listOf(ApeExtractor::class),
            accepting(PlaybackExtractorsFactory().createExtractors(Uri.parse("file:///a.ape"), emptyMap()))
        )
    }

    private fun input(bytes: ByteArray, from: Long = 0L, length: Long = bytes.size.toLong(), reader: DataReader = Bytes(bytes, from)): ExtractorInput =
        DefaultExtractorInput(reader, from, length)

    /** 每次只给一小段，和网络一样 */
    private class Bytes(private val bytes: ByteArray, from: Long, private val failAt: Long? = null) : DataReader {
        private var position = from.toInt()

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (failAt != null && position >= failAt) throw IOException("connection lost")
            if (position >= bytes.size) return C.RESULT_END_OF_INPUT
            val count = minOf(length, 700, bytes.size - position)
            bytes.copyInto(buffer, offset, position, position + count)
            position += count
            return count
        }
    }

    /** 像播放器那样驱动：按要求换位置，断线后从停下的地方接着读 */
    private inner class Playback(
        private val bytes: ByteArray,
        val decoder: FakeDecoder = FakeDecoder(),
        private val length: Long = bytes.size.toLong(),
        failOnceAt: Long? = null
    ) {
        constructor(file: ApeTestFile, decoder: FakeDecoder = FakeDecoder()) : this(file.bytes(), decoder)

        val output = RecordingOutput()
        private val extractor = ApeExtractor { decoder }.also { it.init(output) }
        private val holder = PositionHolder()
        private var input = input(bytes, 0L, length, Bytes(bytes, 0L, failOnceAt))
        var reopened = 0
        var failures = 0

        fun step(): Int {
            val result = try {
                extractor.read(input, holder)
            } catch (error: ParserException) {
                throw error
            } catch (error: EOFException) {
                throw error
            } catch (_: IOException) {
                failures++
                input = input(bytes, input.position, length)
                return Extractor.RESULT_CONTINUE
            }
            if (result == Extractor.RESULT_SEEK) {
                reopened++
                input = input(bytes, holder.position, length)
            }
            return result
        }

        fun finish() {
            while (step() != Extractor.RESULT_END_OF_INPUT) Unit
        }

        fun seek(timeUs: Long) {
            val position = output.seekMap!!.getSeekPoints(timeUs).first.position
            input = input(bytes, position, length)
            extractor.seek(position, timeUs)
        }
    }

    /** 第 n 个 block 的值就是 n；[damaged] 里的帧解到指定长度就报错 */
    private class FakeDecoder(private val bytesPerSample: Int = 2, private val damaged: Map<Int, Int> = emptyMap()) : ApeDecoder {
        class Frame(val data: ByteArray, val size: Int, val skip: Int, val blocks: Int)

        val frames = mutableListOf<Frame>()
        private var index = 0
        private var decoded = 0

        override fun begin(data: ByteArray, size: Int, skip: Int, blocks: Int): Boolean {
            frames += Frame(data.copyOf(size), size, skip, blocks)
            index = data[skip] - 1
            decoded = 0
            return true
        }

        override fun decode(output: ByteArray): Int {
            val frame = frames.last()
            val count = minOf(ApeDecoder.MAX_BLOCKS, frame.blocks - decoded)
            if (decoded >= (damaged[index] ?: Int.MAX_VALUE)) return -1
            for (i in 0 until count) {
                val value = index * frames.maxOf { it.blocks } + decoded + i
                for (byte in 0 until bytesPerSample) output[i * bytesPerSample + byte] = (value shr (8 * byte)).toByte()
            }
            decoded += count
            return count * bytesPerSample
        }

        override fun close() = Unit
    }

    private class Sample(val timeUs: Long, val pcm: ByteArray) {
        val blocks: List<Int> get() = (pcm.indices step 2).map { (pcm[it].toInt() and 0xFF) or ((pcm[it + 1].toInt() and 0xFF) shl 8) }
    }

    private class RecordingOutput : ExtractorOutput, TrackOutput {
        val samples = mutableListOf<Sample>()
        var format: Format? = null
        var seekMap: SeekMap? = null
        private var pending = ByteArray(0)

        fun pcm(): ByteArray = ByteArray(samples.sumOf { it.pcm.size }).also { all ->
            samples.fold(0) { at, sample -> sample.pcm.copyInto(all, at); at + sample.pcm.size }
        }

        fun blocks(): List<Int> = samples.flatMap { it.blocks }

        override fun track(id: Int, type: Int): TrackOutput = this
        override fun endTracks() = Unit
        override fun seekMap(seekMap: SeekMap) {
            this.seekMap = seekMap
        }

        override fun format(format: Format) {
            this.format = format
        }

        override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int = error("not used")

        override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) {
            pending = ByteArray(length).also { data.readBytes(it, 0, length) }
        }

        override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
            assertEquals(pending.size, size)
            samples += Sample(timeUs, pending)
        }
    }
}
