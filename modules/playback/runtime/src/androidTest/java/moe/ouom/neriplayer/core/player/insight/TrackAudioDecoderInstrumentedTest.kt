package moe.ouom.neriplayer.core.player.insight

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import moe.ouom.neriplayer.core.player.audio.analysis.TrackFeatures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TrackAudioDecoderInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    private fun decode(asset: String, mayContinue: () -> Boolean = { true }): TrackFeatures? =
        File.createTempFile("insight", ".audio", context.cacheDir).run {
            try {
                instrumentation.context.assets.open(asset).use { input -> outputStream().use(input::copyTo) }
                TrackAudioDecoder(context).decodeFeatures(TrackAudio.Local(path), mayContinue)
            } finally {
                delete()
            }
        }

    /** MP4 的采样率字段装不下 96 kHz，写成了 0；系统的解封装器因此读不了这类高解析度下载。 */
    @Test
    fun highResolutionFlacInsideMp4IsDecoded() {
        val features = requireNotNull(decode("insight-flac-96k.m4a"))
        assertEquals(4f, features.durationSeconds, 0.4f)
        assertEquals("采样率应取自 FLAC 自己的头部", 8_192f / 24_000f, features.cellSeconds, 1e-4f)
        assertTrue(features.loudness.all { it > -60f })
    }

    /** 裸 FLAC 没有帧索引，读到末尾必须停下，不能反复交出最后一帧。 */
    @Test(timeout = 30_000L)
    fun rawFlacStopsAtItsEnd() {
        val features = requireNotNull(decode("lan-burst-96k.flac"))
        assertTrue("${features.durationSeconds}", features.durationSeconds in 0.5f..60f)
    }

    @Test
    fun decodingStopsAsSoonAsItIsNoLongerAllowed() {
        var packets = 0
        assertNull(decode("insight-flac-96k.m4a") { ++packets < 5 })
        assertEquals(5, packets)
    }

    @Test
    fun fileThatIsNotAudioIsReported() {
        assertThrows(IOException::class.java) { decode("range-proxy-96k.flac.gzip") }
    }
}
