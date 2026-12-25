@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.engine.ape

import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** 用应用自带的解码库解真的 APE 文件；标准答案由电脑上的 FFmpeg 解同一个文件得到 */
@RunWith(AndroidJUnit4::class)
class ApeExtractorInstrumentedTest {

    @Test
    fun decodedAudioMatchesDesktopFfmpeg() {
        val expected = mapOf(
            "ape-mono.ape" to "6f3e62bad2f93911cf821e87a1686a3a",
            "ape-8bit-mono.ape" to "5f7c6dfe2aaef96757e8e51a15e18963",
            "ape-24bit.ape" to "8c81ab5ab71b0da2cdf37868f9c3181c",
            "ape-insane.ape" to "438e0420647091b5055d2dc6a9e35ec7",
            "ape-3970.ape" to "e5c626cc9c6b87be03a50f25b76f4110",
            // 3.93 以前的文件 FFmpeg 一次解出整帧，比播放器一次取的多
            "ape-3920.ape" to "039b7074e4c7da5af9416979340fc243",
            "ape-3880.ape" to "5d3a6c8ccc9a10bad06cde6e7c70239b"
        )
        assertEquals(expected, expected.mapValues { (asset, _) -> md5(Playback(asset).use { it.play() }) })
    }

    @Test
    fun seekingGivesTheSameAudioAsPlayingThrough() {
        Playback("ape-mono.ape").use { playback ->
            val whole = playback.play()
            for (block in listOf(90_000, 5, 40_000, 39_999, 60_123)) {
                assertArrayEquals("$block", whole.copyOfRange(block * 2, whole.size), playback.playFrom(block))
            }
        }
    }

    private fun md5(bytes: ByteArray) = MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { "%02x".format(it) }

    private class Playback(asset: String) : ExtractorOutput, TrackOutput, AutoCloseable {
        private val file = InstrumentationRegistry.getInstrumentation().context.assets.open(asset).use { it.readBytes() }
        private val extractor = ApeExtractor().also { it.init(this) }
        private val pcm = ByteArrayOutputStream()
        private var seekMap: SeekMap? = null
        private var input = open(0L)

        fun play(): ByteArray {
            pcm.reset()
            val position = PositionHolder()
            while (true) {
                when (extractor.read(input, position)) {
                    Extractor.RESULT_END_OF_INPUT -> return pcm.toByteArray()
                    Extractor.RESULT_SEEK -> input = open(position.position)
                }
            }
        }

        fun playFrom(block: Int): ByteArray {
            val timeUs = block * C.MICROS_PER_SECOND / 44_100
            val position = seekMap!!.getSeekPoints(timeUs).first.position
            input = open(position)
            extractor.seek(position, timeUs)
            return play()
        }

        private fun open(from: Long): ExtractorInput {
            val stream = file.inputStream().apply { skip(from) }
            return DefaultExtractorInput({ buffer, offset, length -> stream.read(buffer, offset, length) }, from, file.size.toLong())
        }

        override fun close() = extractor.release()
        override fun track(id: Int, type: Int): TrackOutput = this
        override fun endTracks() = Unit
        override fun format(format: Format) = Unit
        override fun seekMap(seekMap: SeekMap) {
            this.seekMap = seekMap
        }

        override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int = error("not used")

        override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) = pcm.write(data.data, data.position, length)

        override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) = Unit
    }
}
