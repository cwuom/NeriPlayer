@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.audio.output

import android.media.AudioDeviceInfo
import android.media.AudioTrack
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.exoplayer.audio.AudioOffloadSupport
import androidx.media3.exoplayer.audio.AudioSink
import moe.ouom.neriplayer.core.player.testing.FakeExoPlayer
import moe.ouom.neriplayer.data.model.playback.effects.AudioOutputRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`

class SystemAudioOffloadTest {
    private val aac = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AAC).setChannelCount(2).setSampleRate(44_100).build()
    private val mp3 = aac.buildUpon().setSampleMimeType(MimeTypes.AUDIO_MPEG).build()
    private val raw = aac.buildUpon().setSampleMimeType(MimeTypes.AUDIO_RAW).build()
    private val supported = AudioOffloadSupport.Builder().setIsFormatSupported(true).setIsSpeedChangeSupported(true).build()
    private val output = mock(AudioSink::class.java).also {
        `when`(it.getFormatOffloadSupport(aac)).thenReturn(supported)
        `when`(it.getFormatOffloadSupport(mp3)).thenReturn(supported)
    }
    private var pcm = false
    private var current = AudioOutputRoute.SPEAKER
    private fun policy(sdk: Int = 34, manufacturer: String = "test") = SystemAudioOffload({ pcm }, { current }, sdk, manufacturer)

    @Test
    fun `only supported ordinary system streams may offload`() {
        val owner = policy()
        assertFalse(policy(sdk = 28).supportFor(aac, output).isFormatSupported)
        pcm = true
        assertFalse(owner.supportFor(aac, output).isFormatSupported)
        pcm = false
        for (other in listOf(
            raw,
            aac.buildUpon().setCryptoType(C.CRYPTO_TYPE_FRAMEWORK).build(),
            aac.buildUpon().setSampleRate(Format.NO_VALUE).build(),
            aac.buildUpon().setChannelCount(6).build()
        )) {
            assertFalse(owner.supportFor(other, output).isFormatSupported)
        }
        assertSame(supported, owner.supportFor(aac, output))
        verify(output, times(1)).getFormatOffloadSupport(aac)
        `when`(output.getFormatOffloadSupport(mp3)).thenReturn(AudioOffloadSupport.DEFAULT_UNSUPPORTED)
        assertFalse(owner.supportFor(mp3, output).isFormatSupported)
    }

    @Test
    fun `streams with encoder trimming require gapless support`() {
        val owner = policy()
        val padded = mp3.buildUpon().setEncoderDelay(1_105).setEncoderPadding(512).build()
        `when`(output.getFormatOffloadSupport(padded)).thenReturn(supported)
        assertFalse(owner.supportFor(padded, output).isFormatSupported)
        val gapless = AudioOffloadSupport.Builder().setIsFormatSupported(true).setIsGaplessSupported(true).build()
        `when`(output.getFormatOffloadSupport(padded)).thenReturn(gapless)
        assertSame(gapless, owner.supportFor(padded, output))
    }

    @Test
    fun `vivo and iQOO phones decode in the app on every output`() {
        for (manufacturer in listOf("vivo", " VIVO ")) {
            val owner = policy(manufacturer = manufacturer)
            for (route in listOf(AudioOutputRoute.SPEAKER, AudioOutputRoute.WIRED, AudioOutputRoute.BLUETOOTH)) {
                current = route
                assertFalse(owner.supportFor(aac, output).isFormatSupported)
                assertFalse(owner.supportFor(mp3, output).isFormatSupported)
            }
        }
        verify(output, never()).getFormatOffloadSupport(aac)
        current = AudioOutputRoute.SPEAKER
        assertTrue(policy(manufacturer = "OnePlus").supportFor(aac, output).isFormatSupported)
    }

    @Test
    fun `a broken capabilities query is isolated before trying the output again`() {
        `when`(output.getFormatOffloadSupport(aac)).thenThrow(IllegalArgumentException("broken device"))
        val owner = policy()
        repeat(2) { assertFalse(owner.supportFor(aac, output).isFormatSupported) }
        verify(output, times(1)).getFormatOffloadSupport(aac)
        assertTrue(owner.supportFor(mp3, output).isFormatSupported)
    }

    @Test
    fun `recoverable sink failures disable the route before the renderer reselects tracks`() {
        for (failure in listOf(
            AudioSink.InitializationException("init", 0, aac, true, null),
            AudioSink.WriteException(-6, aac, true)
        )) {
            val owner = policy()
            assertSame(failure, runCatching { owner.watchSystemWrite { throw failure } }.exceptionOrNull())
            assertFalse(owner.supportFor(aac, output).isFormatSupported)
            assertTrue(owner.supportFor(mp3, output).isFormatSupported)
            assertFalse(owner.retryAsPcm(error(failure), FakeExoPlayer().player))
            current = AudioOutputRoute.BLUETOOTH
            assertTrue(owner.supportFor(aac, output).isFormatSupported)
            current = AudioOutputRoute.SPEAKER
        }
    }

    @Test
    fun `a confirmed stall stays local when the renderer already reported the same failure`() {
        val owner = policy()
        val failure = AudioSink.WriteException(-6, aac, true)
        assertSame(failure, runCatching { owner.watchSystemWrite { throw failure } }.exceptionOrNull())

        assertTrue(owner.disable(aac))
        assertFalse(owner.disable(raw))
        assertFalse(owner.retryAsPcm(error(failure), FakeExoPlayer().player))
        assertFalse(owner.supportFor(aac, output).isFormatSupported)
        assertTrue(owner.supportFor(mp3, output).isFormatSupported)
        current = AudioOutputRoute.BLUETOOTH
        assertTrue(owner.supportFor(aac, output).isFormatSupported)
    }

    @Test
    fun `late callbacks cannot move a terminal failure onto a newly connected output`() {
        for (failure in listOf(
            AudioSink.ConfigurationException("configure", mp3),
            AudioSink.InitializationException("init", 0, mp3, false, null),
            AudioSink.WriteException(-3, mp3, false)
        )) {
            val owner = policy()
            current = AudioOutputRoute.SPEAKER
            assertSame(failure, runCatching { owner.watchSystemWrite { throw failure } }.exceptionOrNull())
            current = AudioOutputRoute.BLUETOOTH
            val fake = FakeExoPlayer()
            assertTrue(owner.retryAsPcm(error(failure), fake.player))
            assertTrue(owner.supportFor(mp3, output).isFormatSupported)
            current = AudioOutputRoute.SPEAKER
            assertFalse(owner.supportFor(mp3, output).isFormatSupported)
            assertTrue(owner.supportFor(aac, output).isFormatSupported)
            assertFalse(owner.retryAsPcm(error(failure), fake.player))
            assertEquals(listOf("prepare"), fake.commands)
        }
    }

    @Test
    fun `a recoverable failure during a route change stays on the original output`() {
        val owner = policy()
        val failure = AudioSink.WriteException(-6, aac, true)
        val thrown = runCatching {
            owner.watchSystemWrite {
                current = AudioOutputRoute.WIRED
                throw failure
            }
        }.exceptionOrNull()
        assertSame(failure, thrown)
        assertTrue(owner.supportFor(aac, output).isFormatSupported)
        assertFalse(owner.retryAsPcm(error(failure), FakeExoPlayer().player))
        current = AudioOutputRoute.SPEAKER
        assertFalse(owner.supportFor(aac, output).isFormatSupported)
    }

    @Test
    fun `the failing track wins over a stale route and cannot be cleared by an older release`() {
        val owner = policy()
        val track = mock(AudioTrack::class.java)
        val previous = mock(AudioTrack::class.java)
        val device = mock(AudioDeviceInfo::class.java)
        `when`(device.type).thenReturn(AudioDeviceInfo.TYPE_WIRED_HEADPHONES)
        `when`(track.routedDevice).thenReturn(device)
        owner.onTrackPlayback(previous, true)
        owner.onTrackPlayback(track, true)
        owner.onTrackPlayback(previous, false)
        val failure = AudioSink.WriteException(-6, aac, false)
        assertSame(failure, runCatching { owner.watchSystemWrite { throw failure } }.exceptionOrNull())
        owner.onTrackPlayback(track, false)
        assertTrue(owner.retryAsPcm(error(failure), FakeExoPlayer().player))
        assertTrue(owner.supportFor(aac, output).isFormatSupported)
        current = AudioOutputRoute.WIRED
        assertFalse(owner.supportFor(aac, output).isFormatSupported)
    }

    @Test
    fun `a detached track cannot mask the original exception or a later route change`() {
        val owner = policy()
        val track = mock(AudioTrack::class.java)
        `when`(track.routedDevice).thenThrow(IllegalStateException("removed"))
        owner.onTrackPlayback(track, true)
        val failure = AudioSink.WriteException(-6, aac, true)
        assertSame(failure, runCatching { owner.watchSystemWrite { throw failure } }.exceptionOrNull())
        assertFalse(owner.supportFor(aac, output).isFormatSupported)
        current = AudioOutputRoute.BLUETOOTH
        assertTrue(owner.supportFor(aac, output).isFormatSupported)
    }

    @Test
    fun `configuration and terminal output failures retry in place exactly once`() {
        for (failure in listOf(
            AudioSink.ConfigurationException("configure", mp3),
            AudioSink.InitializationException("init", 0, mp3, false, null),
            AudioSink.WriteException(-3, mp3, false)
        )) {
            val owner = policy()
            val fake = FakeExoPlayer().apply { positionMs = 45_123L }
            assertSame(failure, runCatching { owner.watchSystemWrite { throw failure } }.exceptionOrNull())
            assertTrue(owner.retryAsPcm(error(failure), fake.player))
            assertFalse(owner.retryAsPcm(error(failure), fake.player))
            assertFalse(owner.supportFor(mp3, output).isFormatSupported)
            assertEquals(listOf("prepare"), fake.commands)
            assertEquals(45_123L, fake.positionMs)
            assertFalse(fake.playWhenReady)
        }
    }

    @Test
    fun `no retry for PCM failures unrelated errors or empty queues`() {
        val owner = policy()
        val fake = FakeExoPlayer()
        assertFalse(owner.retryAsPcm(error(AudioSink.WriteException(-6, raw, false)), fake.player))
        assertFalse(owner.retryAsPcm(error(IllegalStateException()), fake.player))
        fake.mediaItem = null
        assertFalse(owner.retryAsPcm(error(AudioSink.WriteException(-6, mp3, false)), fake.player))
        assertTrue(fake.commands.isEmpty())
    }

    private fun error(cause: Exception) = PlaybackException(
        "output", cause, PlaybackException.ERROR_CODE_AUDIO_TRACK_OFFLOAD_WRITE_FAILED
    )
}
