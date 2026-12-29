@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.usb.sink

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioOffloadSupport
import androidx.media3.exoplayer.audio.AudioSink
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.audio.output.SystemAudioOffload
import moe.ouom.neriplayer.core.player.audio.output.sinkConfig
import moe.ouom.neriplayer.core.player.engine.SteadyFeedAudioRenderer
import moe.ouom.neriplayer.core.player.testing.FakeExoPlayer
import moe.ouom.neriplayer.core.player.usb.path.UsbExclusiveAudioPathTracker
import moe.ouom.neriplayer.core.player.usb.session.UsbExclusiveSessionController
import moe.ouom.neriplayer.data.model.playback.effects.AudioOutputRoute
import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Test
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`

class UsbExclusiveAudioSinkTest {

    @After
    fun resetUsbState() {
        PlayerManager.playerPreferences.updateOutput { current -> current.copy(usbExclusivePlaybackEnabled = false) }
        UsbExclusiveAudioPathTracker.updateRequested(enabled = false)
        UsbExclusiveAudioPathTracker.clearForcedSystemFallback()
        UsbExclusiveAudioPathTracker.updateConfigured(
            usingNative = false,
            fallbackReason = null,
            inputFormat = "none"
        )
        UsbExclusiveAudioPathTracker.updatePlaying(playing = false, usingNative = false)
    }

    @Test
    fun `aac requires decoding even when the device advertises direct output`() {
        assertRequiresDecoding(MimeTypes.AUDIO_AAC)
        assertRequiresDecoding(MimeTypes.AUDIO_AAC, advertisedDirectSupport = false)
    }

    @Test
    fun `mp3 requires decoding even when the device advertises direct output`() {
        assertRequiresDecoding(MimeTypes.AUDIO_MPEG)
        assertRequiresDecoding(MimeTypes.AUDIO_MPEG, advertisedDirectSupport = false)
    }

    @Test
    fun `offload capability remains independent of unsafe AAC and MP3 passthrough`() {
        val fallback = mock(AudioSink::class.java)
        val policy = SystemAudioOffload(requiresPcm = { false }, sdk = 34, manufacturer = "test")
        val sink = createSink(fallback, systemOffload = policy)
        val supported = AudioOffloadSupport.Builder()
            .setIsFormatSupported(true)
            .setIsGaplessSupported(true)
            .build()
        for (mime in listOf(MimeTypes.AUDIO_AAC, MimeTypes.AUDIO_MPEG)) {
            val format = Format.Builder().setSampleMimeType(mime).setSampleRate(44_100).setChannelCount(2).build()
            `when`(fallback.supportsFormat(format)).thenReturn(true)
            `when`(fallback.getFormatOffloadSupport(format)).thenReturn(supported)
            PlayerManager.playerPreferences.updateOutput { it.copy(usbExclusivePlaybackEnabled = false) }
            assertFalse(sink.supportsFormat(format))
            assertEquals(AudioSink.SINK_FORMAT_UNSUPPORTED, sink.getFormatSupport(format))
            assertEquals(supported, sink.getFormatOffloadSupport(format))
            PlayerManager.playerPreferences.updateOutput { it.copy(usbExclusivePlaybackEnabled = true) }
            assertFalse(sink.getFormatOffloadSupport(format).isFormatSupported)
        }
    }

    @Test
    fun `a failed compressed write reaches the renderer with offload already disabled`() {
        PlayerManager.playerPreferences.updateOutput { it.copy(usbExclusivePlaybackEnabled = false) }
        val fallback = mock(AudioSink::class.java)
        val policy = SystemAudioOffload(requiresPcm = { false }, sdk = 34, manufacturer = "test")
        val sink = createSink(fallback, systemOffload = policy)
        val format = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_MPEG).setSampleRate(44_100).setChannelCount(2).build()
        val supported = AudioOffloadSupport.Builder().setIsFormatSupported(true).build()
        `when`(fallback.getFormatOffloadSupport(format)).thenReturn(supported)
        assertTrue(sink.getFormatOffloadSupport(format).isFormatSupported)
        sink.setOffloadMode(AudioSink.OFFLOAD_MODE_ENABLED_GAPLESS_NOT_REQUIRED)
        sink.configure(sinkConfig(format))
        val input = ByteBuffer.allocateDirect(100)
        val failure = AudioSink.WriteException(-6, format, true)
        `when`(fallback.handleBuffer(input, 10_000L, 1)).thenThrow(failure).thenReturn(true)
        assertEquals(failure, runCatching { sink.handleBuffer(input, 10_000L, 1) }.exceptionOrNull())
        assertFalse(sink.getFormatOffloadSupport(format).isFormatSupported)
        assertEquals(0, input.position())
        sink.setOffloadMode(AudioSink.OFFLOAD_MODE_DISABLED)
        sink.configure(sinkConfig(rawPcmFormat()))
        assertTrue(sink.handleBuffer(input, 10_000L, 1))
    }

    @Test
    fun `configuration errors are attributed before playback receives the terminal callback`() {
        PlayerManager.playerPreferences.updateOutput { it.copy(usbExclusivePlaybackEnabled = false) }
        val fallback = mock(AudioSink::class.java)
        var route = AudioOutputRoute.WIRED
        val policy = SystemAudioOffload({ false }, { route }, sdk = 34, manufacturer = "test")
        val sink = createSink(fallback, systemOffload = policy)
        val format = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AAC).setSampleRate(44_100).setChannelCount(2).build()
        val supported = AudioOffloadSupport.Builder().setIsFormatSupported(true).build()
        `when`(fallback.getFormatOffloadSupport(format)).thenReturn(supported)
        val failure = AudioSink.ConfigurationException("unavailable", format)
        doThrow(failure).`when`(fallback).configure(sinkConfig(format))
        assertEquals(failure, runCatching { sink.configure(sinkConfig(format)) }.exceptionOrNull())
        route = AudioOutputRoute.BLUETOOTH
        val error = PlaybackException("output", failure, PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED)
        assertTrue(policy.retryAsPcm(error, FakeExoPlayer().player))
        assertTrue(sink.getFormatOffloadSupport(format).isFormatSupported)
        route = AudioOutputRoute.WIRED
        assertFalse(sink.getFormatOffloadSupport(format).isFormatSupported)
    }

    @Test
    fun `system pcm output keeps the fallback format support`() {
        PlayerManager.playerPreferences.updateOutput { current -> current.copy(usbExclusivePlaybackEnabled = false) }
        val fallbackSink = mock(AudioSink::class.java)
        val sink = createSink(fallbackSink)
        for (format in listOf(rawPcmFormat(), rawFloatPcmFormat())) {
            `when`(fallbackSink.supportsFormat(format)).thenReturn(true)
            `when`(fallbackSink.getFormatSupport(format))
                .thenReturn(AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY)

            assertTrue(sink.supportsFormat(format))
            assertEquals(AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY, sink.getFormatSupport(format))
        }
    }

    private fun assertRequiresDecoding(mimeType: String, advertisedDirectSupport: Boolean = true) {
        val format = Format.Builder()
            .setSampleMimeType(mimeType)
            .setSampleRate(44_100)
            .setChannelCount(2)
            .setAverageBitrate(320_000)
            .build()
        val fallbackSink = mock(AudioSink::class.java)
        `when`(fallbackSink.supportsFormat(format)).thenReturn(advertisedDirectSupport)
        `when`(fallbackSink.getFormatSupport(format))
            .thenReturn(
                if (advertisedDirectSupport) AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
                else AudioSink.SINK_FORMAT_UNSUPPORTED
            )
        `when`(fallbackSink.getFormatOffloadSupport(format)).thenReturn(
            AudioOffloadSupport.Builder().setIsFormatSupported(true).build()
        )
        val sink = createSink(fallbackSink)

        for (usbEnabled in listOf(false, true)) {
            PlayerManager.playerPreferences.updateOutput { current -> current.copy(usbExclusivePlaybackEnabled = usbEnabled) }

            assertFalse("compressed $mimeType must be decoded", sink.supportsFormat(format))
            assertEquals(AudioSink.SINK_FORMAT_UNSUPPORTED, sink.getFormatSupport(format))
            assertFalse(sink.getFormatOffloadSupport(format).isFormatSupported)
        }
    }

    private fun createSink(
        fallbackSink: AudioSink,
        pcmWritePort: UsbExclusivePcmWritePort = AndroidUsbExclusivePcmWritePort,
        systemOffload: SystemAudioOffload? = null
    ): UsbExclusiveAudioSink {
        val context = mock(Context::class.java)
        `when`(context.applicationContext).thenReturn(context)
        `when`(context.getSystemService(Context.AUDIO_SERVICE)).thenReturn(null)
        return UsbExclusiveAudioSink(
            context = context,
            fallbackSink = fallbackSink,
            observeSystemVolume = false,
            pcmWritePort = pcmWritePort,
            systemOffload = systemOffload,
            nativeUsbAudioDeviceAvailable = { true }
        )
    }

    @Test
    fun `system fallback keeps pending play until fallback sink is configured`() {
        PlayerManager.playerPreferences.updateOutput { current -> current.copy(usbExclusivePlaybackEnabled = false) }
        val context = mock(Context::class.java)
        `when`(context.applicationContext).thenReturn(context)
        `when`(context.getSystemService(Context.AUDIO_SERVICE)).thenReturn(null)
        val fallbackSink = mock(AudioSink::class.java)
        val sink = UsbExclusiveAudioSink(
            context = context,
            fallbackSink = fallbackSink,
            observeSystemVolume = false,
            nativeUsbAudioDeviceAvailable = { true }
        )
        val format = rawPcmFormat()

        sink.play()

        verify(fallbackSink, never()).play()
        assertFalse(sink.isPlayingSystemPcm())

        sink.configure(sinkConfig(format))

        verify(fallbackSink).configure(sinkConfig(format))
        verify(fallbackSink).play()
        assertTrue(sink.isPlayingSystemPcm())
    }

    @Test
    fun `only playing high rate system pcm caps the renderer sleep`() {
        PlayerManager.playerPreferences.updateOutput { current -> current.copy(usbExclusivePlaybackEnabled = false) }
        val sink = createSink(mock(AudioSink::class.java))
        val renderer = mock(Renderer::class.java)
        val dynamicDelayUs = 160_000L
        `when`(renderer.getDurationToProgressUs(0L, 0L)).thenReturn(dynamicDelayUs)
        val steadyRenderer = SteadyFeedAudioRenderer(
            renderer,
            steadyFeedRequired = { sink.isPlayingHighRateSystemPcm() },
            bluetoothPcmOutput = { false },
            highRateSystemOutput = { false }
        )
        val highRateFormat = rawPcmFormat().buildUpon().setSampleRate(192_000).build()

        sink.configure(sinkConfig(highRateFormat))
        assertEquals(dynamicDelayUs, steadyRenderer.getDurationToProgressUs(0L, 0L))

        sink.play()
        assertEquals(Renderer.DEFAULT_DURATION_TO_PROGRESS_US, steadyRenderer.getDurationToProgressUs(0L, 0L))

        sink.attachNativeOutputForTest(0L)
        assertEquals(dynamicDelayUs, steadyRenderer.getDurationToProgressUs(0L, 0L))
        sink.detachNativeOutputForTest()

        sink.pause()
        assertEquals(dynamicDelayUs, steadyRenderer.getDurationToProgressUs(0L, 0L))

        sink.play()
        sink.configure(sinkConfig(rawPcmFormat()))
        assertEquals(dynamicDelayUs, steadyRenderer.getDurationToProgressUs(0L, 0L))
    }

    @Test
    fun `Bluetooth PCM caps long background waits only while playing on the system route`() {
        PlayerManager.playerPreferences.updateOutput { it.copy(usbExclusivePlaybackEnabled = false) }
        val sink = createSink(mock(AudioSink::class.java))
        val renderer = mock(Renderer::class.java)
        `when`(renderer.getDurationToProgressUs(0L, 0L)).thenReturn(500_000L)
        var bluetooth = true
        var visualizer = false
        val output = SteadyFeedAudioRenderer(
            renderer,
            steadyFeedRequired = { visualizer || sink.isPlayingHighRateSystemPcm() },
            bluetoothPcmOutput = { bluetooth && sink.isPlayingSystemPcm() },
            highRateSystemOutput = sink::isPlayingHighRateSystemPcm
        )

        sink.configure(sinkConfig(rawPcmFormat()))
        assertEquals(500_000L, output.getDurationToProgressUs(0L, 0L))
        sink.play()
        visualizer = true
        assertEquals(Renderer.DEFAULT_DURATION_TO_PROGRESS_US, output.getDurationToProgressUs(0L, 0L))
        visualizer = false
        assertEquals(125_000L, output.getDurationToProgressUs(0L, 0L))
        bluetooth = false
        assertEquals(500_000L, output.getDurationToProgressUs(0L, 0L))
        bluetooth = true
        `when`(renderer.getDurationToProgressUs(0L, 0L)).thenReturn(40_000L)
        assertEquals(40_000L, output.getDurationToProgressUs(0L, 0L))

        val encoded = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AC3)
            .setSampleRate(48_000).setChannelCount(2).build()
        sink.configure(sinkConfig(encoded))
        `when`(renderer.getDurationToProgressUs(0L, 0L)).thenReturn(500_000L)
        assertEquals(500_000L, output.getDurationToProgressUs(0L, 0L))
    }

    @Test
    fun `usb native path accepts float pcm for software conversion`() {
        PlayerManager.playerPreferences.updateOutput { current -> current.copy(usbExclusivePlaybackEnabled = true) }
        val context = mock(Context::class.java)
        `when`(context.applicationContext).thenReturn(context)
        `when`(context.getSystemService(Context.AUDIO_SERVICE)).thenReturn(null)
        val fallbackSink = mock(AudioSink::class.java)
        `when`(fallbackSink.supportsFormat(rawFloatPcmFormat())).thenReturn(false)
        val sink = UsbExclusiveAudioSink(
            context = context,
            fallbackSink = fallbackSink,
            observeSystemVolume = false,
            nativeUsbAudioDeviceAvailable = { true }
        )

        assertTrue(sink.supportsFormat(rawFloatPcmFormat()))
    }

    @Test
    fun `usb native pcm is rejected before decoder selection when no device is available`() {
        PlayerManager.playerPreferences.updateOutput { current -> current.copy(usbExclusivePlaybackEnabled = true) }
        val context = mock(Context::class.java)
        `when`(context.applicationContext).thenReturn(context)
        `when`(context.getSystemService(Context.AUDIO_SERVICE)).thenReturn(null)
        val fallbackSink = mock(AudioSink::class.java)
        `when`(fallbackSink.supportsFormat(rawPcmFormat())).thenReturn(true)
        `when`(fallbackSink.getFormatSupport(rawPcmFormat()))
            .thenReturn(AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY)
        val sink = UsbExclusiveAudioSink(
            context = context,
            fallbackSink = fallbackSink,
            observeSystemVolume = false,
            nativeUsbAudioDeviceAvailable = { false }
        )

        assertFalse(sink.supportsFormat(rawPcmFormat()))
        assertEquals(AudioSink.SINK_FORMAT_UNSUPPORTED, sink.getFormatSupport(rawPcmFormat()))
    }

    @Test
    fun `pending native recovery runs before old transport resume`() {
        val calls = mutableListOf<String>()

        val result = prepareUsbExclusiveNativeWrite(
            executePendingRecovery = {
                calls += "recovery"
                true
            },
            resumeTransport = {
                calls += "resume"
                true
            }
        )

        assertEquals(UsbExclusivePreWriteResult.RecoveryScheduled, result)
        assertEquals(listOf("recovery"), calls)
    }

    @Test
    fun `old transport resumes only when no recovery action is pending`() {
        val calls = mutableListOf<String>()

        val result = prepareUsbExclusiveNativeWrite(
            executePendingRecovery = {
                calls += "recovery"
                false
            },
            resumeTransport = {
                calls += "resume"
                true
            }
        )

        assertEquals(UsbExclusivePreWriteResult.Ready, result)
        assertEquals(listOf("recovery", "resume"), calls)
    }

    @Test
    fun `failed old transport resume is reported after recovery check`() {
        val calls = mutableListOf<String>()

        val result = prepareUsbExclusiveNativeWrite(
            executePendingRecovery = {
                calls += "recovery"
                false
            },
            resumeTransport = {
                calls += "resume"
                false
            }
        )

        assertEquals(UsbExclusivePreWriteResult.TransportFailed, result)
        assertEquals(listOf("recovery", "resume"), calls)
    }

    @Test
    fun `native backpressure observation tolerates queue progress without an active native route`() {
        val context = mock(Context::class.java)
        `when`(context.applicationContext).thenReturn(context)
        `when`(context.getSystemService(Context.AUDIO_SERVICE)).thenReturn(null)
        val sink = UsbExclusiveAudioSink(
            context = context,
            fallbackSink = mock(AudioSink::class.java),
            observeSystemVolume = false,
            nativeUsbAudioDeviceAvailable = { false }
        )

        sink.observeBenignBackpressureForTest(1_000L, 8, 0, backpressureReport(4))
        val budget = sink.backpressureRestartBudgetForTest
        assertTrue(budget.tryAcquire(nowMs = 10_000L))
        assertEquals(1, budget.attempts)
        sink.observeBenignBackpressureForTest(1_500L, 8, 0, backpressureReport(5))
        assertEquals(0, budget.attempts)
    }

    @Test
    fun `native end of stream drains the resampler tail into the native queue`() {
        val context = mock(Context::class.java)
        `when`(context.applicationContext).thenReturn(context)
        `when`(context.getSystemService(Context.AUDIO_SERVICE)).thenReturn(null)
        val port = mock(UsbExclusivePcmWritePort::class.java)
        val sink = UsbExclusiveAudioSink(
            context = context,
            fallbackSink = mock(AudioSink::class.java),
            observeSystemVolume = false,
            pcmWritePort = port,
            nativeUsbAudioDeviceAvailable = { true }
        )
        sink.attachNativeOutputForTest(7L)

        sink.playToEndOfStream()

        verify(port).drainInputEnd(7L)
    }

    @Test
    fun `native end of stream remains unfinished until the resampler tail is accepted`() {
        val port = mock(UsbExclusivePcmWritePort::class.java)
        val sink = createSink(mock(AudioSink::class.java), port)
        val handle = UsbExclusiveSessionController.state.value.handle + 1L
        `when`(port.drainInputEnd(handle)).thenReturn(false, false, true, false)
        sink.attachNativeOutputForTest(handle)

        sink.playToEndOfStream()

        assertFalse(sink.hasPendingData())
        assertFalse("an empty native queue must not discard a pending resampler tail", sink.isEnded())

        sink.playToEndOfStream()
        assertFalse(sink.isEnded())

        sink.playToEndOfStream()
        assertTrue(sink.isEnded())

        sink.playToEndOfStream()
        assertTrue(sink.isEnded())
        verify(port, times(3)).drainInputEnd(handle)
    }

    private fun backpressureReport(completedTransfers: Int): String =
        "source=player_pcm pcmLevel=288000/288000 pcmFreeBytes=0 " +
            "completedTransfers=$completedTransfers inFlight=8 running=true transportFailed=false"

    private fun rawPcmFormat(): Format = Format.Builder()
        .setSampleMimeType(MimeTypes.AUDIO_RAW)
        .setSampleRate(44_100)
        .setChannelCount(2)
        .setPcmEncoding(C.ENCODING_PCM_16BIT)
        .build()

    private fun rawFloatPcmFormat(): Format = Format.Builder()
        .setSampleMimeType(MimeTypes.AUDIO_RAW)
        .setSampleRate(96_000)
        .setChannelCount(2)
        .setPcmEncoding(C.ENCODING_PCM_FLOAT)
        .build()
}
