@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.audio

import androidx.media3.common.C
import androidx.media3.exoplayer.audio.DefaultAudioSink
import org.junit.Assert.assertEquals
import org.junit.Test

class SystemAudioTrackBufferSizeProviderTest {
    @Test
    fun `high rate pcm keeps enough output data for a short feed gap`() {
        for (sampleRate in listOf(176_400, 192_000)) {
            for (frameSize in listOf(4, 8)) {
                val platformMinimum = sampleRate * frameSize * 80 / 1_000
                val bufferBytes = SystemAudioTrackBufferSizeProvider.getBufferSizeInBytes(
                    platformMinimum,
                    if (frameSize == 4) C.ENCODING_PCM_16BIT else C.ENCODING_PCM_FLOAT,
                    DefaultAudioSink.OUTPUT_MODE_PCM,
                    frameSize,
                    sampleRate,
                    C.RATE_UNSET_INT,
                    1.0
                )

                assertEquals(sampleRate * frameSize * 2, bufferBytes)
            }
        }
    }

    @Test
    fun `large pcm frames stay within the additional buffer budget and retain whole frames`() {
        val frameSize = 24
        val bufferBytes = SystemAudioTrackBufferSizeProvider.getBufferSizeInBytes(
            32_768, C.ENCODING_PCM_FLOAT, DefaultAudioSink.OUTPUT_MODE_PCM,
            frameSize, 384_000, C.RATE_UNSET_INT, 1.0
        )

        assertEquals(4_194_288, bufferBytes)
        assertEquals(0, bufferBytes % frameSize)
    }

    @Test
    fun `device minimum is honored when larger than the additional buffer budget`() {
        val bufferBytes = SystemAudioTrackBufferSizeProvider.getBufferSizeInBytes(
            4_500_000, C.ENCODING_PCM_FLOAT, DefaultAudioSink.OUTPUT_MODE_PCM,
            8, 192_000, C.RATE_UNSET_INT, 1.0
        )

        assertEquals(4_500_000, bufferBytes)
    }

    @Test
    fun `common stereo pcm formats cover two of the recorded feed gaps`() {
        // 两种常见的输出格式都可能产生现场记录的每秒 384000 字节
        for ((sampleRate, frameSize) in listOf(96_000 to 4, 48_000 to 8)) {
            assertEquals(
                384_000,
                SystemAudioTrackBufferSizeProvider.getBufferSizeInBytes(
                    46_128, if (frameSize == 4) C.ENCODING_PCM_16BIT else C.ENCODING_PCM_FLOAT,
                    DefaultAudioSink.OUTPUT_MODE_PCM, frameSize, sampleRate, C.RATE_UNSET_INT, 1.0
                )
            )
        }
    }

    @Test
    fun `larger device minimum gives ordinary pcm more headroom`() {
        val bufferBytes = SystemAudioTrackBufferSizeProvider.getBufferSizeInBytes(
            32_768, C.ENCODING_PCM_16BIT, DefaultAudioSink.OUTPUT_MODE_PCM,
            4, 44_100, C.RATE_UNSET_INT, 1.0
        )

        assertEquals(262_144, bufferBytes)
    }

    @Test
    fun `sizes stay the same as before media3 stopped looking at the device minimum`() {
        // 期望值按 Media3 1.10.1 的公式算出
        fun size(minimum: Int, frameSize: Int, sampleRate: Int) = SystemAudioTrackBufferSizeProvider.getBufferSizeInBytes(
            minimum, C.ENCODING_PCM_16BIT, DefaultAudioSink.OUTPUT_MODE_PCM, frameSize, sampleRate, C.RATE_UNSET_INT, 1.0
        )

        assertEquals("above the budget", 4_608_000, size(1_152_000, 32, 192_000))
        assertEquals("three quarters of a second is not a whole frame", 132_300, size(17_640, 4, 22_050))
        assertEquals("small minimum", 176_400, size(3_528, 4, 44_100))
    }

    @Test
    fun `playing together keeps four times the device minimum between a quarter and three quarters of a second`() {
        val sizes = listOf(8_192, 30_000, 60_000).map { minimum ->
            bufferFollowingTheDevice.build().getBufferSizeInBytes(
                minimum, C.ENCODING_PCM_16BIT, DefaultAudioSink.OUTPUT_MODE_PCM, 4, 48_000, C.RATE_UNSET_INT, 1.0
            )
        }

        assertEquals(listOf(48_000, 120_000, 144_000), sizes)
    }

    @Test
    fun `encoded output retains default sizing`() {
        val defaultProvider = DefaultAudioSink.AudioTrackBufferSizeProvider.DEFAULT
        assertEquals(
            defaultProvider.getBufferSizeInBytes(
                14_144, C.ENCODING_AC3, DefaultAudioSink.OUTPUT_MODE_PASSTHROUGH,
                1, 192_000, C.RATE_UNSET_INT, 1.0
            ),
            SystemAudioTrackBufferSizeProvider.getBufferSizeInBytes(
                14_144, C.ENCODING_AC3, DefaultAudioSink.OUTPUT_MODE_PASSTHROUGH,
                1, 192_000, C.RATE_UNSET_INT, 1.0
            )
        )
    }
}
