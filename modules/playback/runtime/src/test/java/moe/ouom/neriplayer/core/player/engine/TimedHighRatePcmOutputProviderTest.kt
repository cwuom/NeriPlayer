@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.engine

import android.media.AudioFormat
import android.media.AudioTrack
import androidx.media3.common.C
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioOutputProvider.InitializationException
import androidx.media3.exoplayer.audio.AudioOutputProvider.OutputConfig
import androidx.media3.exoplayer.audio.AudioTrackAudioOutput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.any
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class TimedHighRatePcmOutputProviderTest {
    private val tried = mutableListOf<Int>()
    private val failures = mutableListOf<InitializationException>()

    @Test
    fun `one second of high rate audio is halved when the system cannot give that much`() {
        provider(largestPossible = 800_000).getAudioOutput(config(192_000, C.ENCODING_PCM_FLOAT, 1_536_000))

        assertEquals(listOf(1_536_000, 768_000), tried)
    }

    /** Media3 1.11 只会试到 768 000 */
    @Test
    fun `a buffer longer than a second is halved right away`() {
        provider(largestPossible = 600_000).getAudioOutput(config(96_000, C.ENCODING_PCM_FLOAT, 1_152_000))

        assertEquals(listOf(1_152_000, 576_000), tried)
    }

    @Test
    fun `halved buffers hold whole frames`() {
        val config = config(192_000, C.ENCODING_PCM_24BIT, 1_000_026, AudioFormat.CHANNEL_OUT_5POINT1)

        provider(largestPossible = 600_000).getAudioOutput(config)

        assertEquals(listOf(1_000_026, 500_022), tried)
    }

    @Test
    fun `the first failure is reported when nothing fits`() {
        val failure = assertThrows(InitializationException::class.java) {
            provider(largestPossible = 0).getAudioOutput(config(192_000, C.ENCODING_PCM_FLOAT, 1_536_000))
        }

        assertEquals(listOf(1_536_000, 768_000), tried)
        assertSame(failures.first(), failure)
        assertEquals(listOf(failures.last()), failure.suppressed.toList())
    }

    @Test
    fun `small and encoded buffers are not tried again`() {
        for (config in listOf(
            config(48_000, C.ENCODING_PCM_FLOAT, 384_000),
            config(48_000, C.ENCODING_AAC_LC, 40_000_000),
        )) {
            assertThrows(InitializationException::class.java) { provider(largestPossible = 0).getAudioOutput(config) }
        }

        assertEquals(listOf(384_000, 40_000_000), tried)
    }

    @Test
    fun `listeners let go of a track before it is released`() {
        val track = mock(AudioTrack::class.java)
        val output = mock(AudioTrackAudioOutput::class.java)
        `when`(output.audioTrack).thenReturn(track)
        val events = mutableListOf<String>()
        doAnswer { events += "play" }.`when`(output).play()
        doAnswer { events += "release" }.`when`(output).release()
        val system = mock(AudioOutputProvider::class.java)
        `when`(system.getAudioOutput(any())).thenReturn(output)
        val routed = TimedHighRatePcmOutputProvider(system) { reported, playing ->
            assertSame(track, reported)
            events += if (playing) "attach" else "detach"
        }.getAudioOutput(config(48_000, C.ENCODING_PCM_FLOAT, 384_000))

        routed.play()
        routed.release()

        assertEquals(listOf("play", "attach", "detach", "release"), events)
    }

    private fun provider(largestPossible: Int): TimedHighRatePcmOutputProvider {
        val system = mock(AudioOutputProvider::class.java)
        doAnswer { call ->
            val size = call.getArgument<OutputConfig>(0).bufferSize
            tried += size
            if (size > largestPossible) throw InitializationException().also(failures::add)
            mock(AudioOutput::class.java)
        }.`when`(system).getAudioOutput(any())
        return TimedHighRatePcmOutputProvider(system)
    }

    private fun config(sampleRate: Int, encoding: Int, bufferSize: Int, channels: Int = AudioFormat.CHANNEL_OUT_STEREO) =
        OutputConfig.Builder().setSampleRate(sampleRate).setEncoding(encoding).setChannelMask(channels).setBufferSize(bufferSize).build()
}
