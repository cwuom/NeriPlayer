@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.usb.sink

import android.content.Context
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.audio.AudioSink
import java.nio.ByteBuffer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.usb.path.UsbExclusiveAudioPathTracker
import moe.ouom.neriplayer.core.player.usb.route.UsbRouteTransitionOwner
import moe.ouom.neriplayer.core.player.usb.route.UsbSinkRouteOwner
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.ArgumentMatchers.eq
import org.mockito.Mockito.any
import org.mockito.Mockito.clearInvocations
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockingDetails
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`

class UsbExclusiveAudioSinkFallbackTest {
    private val fallbackSink = mock(AudioSink::class.java)
    private val originalOutput = PlayerManager.playerPreferences.output
    private val sinkRouteOwner = mock(UsbSinkRouteOwner::class.java)
    private lateinit var originalSinkRouteOwner: UsbSinkRouteOwner
    private lateinit var originalTransitionOwner: UsbRouteTransitionOwner

    @Before
    fun installRouteOwners() {
        originalSinkRouteOwner = PlayerManager.usbSinkRouteOwner
        originalTransitionOwner = PlayerManager.usbRouteTransitionOwner
        PlayerManager.runtimeSession.installForTest(usbSinkRouteOwner = sinkRouteOwner)
    }

    @After
    fun resetUsbState() {
        PlayerManager.runtimeSession.installForTest(
            usbSinkRouteOwner = originalSinkRouteOwner,
            usbRouteTransitionOwner = originalTransitionOwner
        )
        PlayerManager.playerPreferences.updateOutput { originalOutput }
        PlayerManager.markUsbExclusivePlaybackPreparing(false, "test_reset")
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
    fun `cached sink state is replayed when the system AudioTrack is configured`() {
        val sink = createSink()
        sink.configure(rawPcmFormat(), 0, null)
        verify(fallbackSink).disableTunneling()
        verify(fallbackSink, never()).setPreferredDevice(any())
        verify(fallbackSink, never()).setOutputStreamOffsetUs(5L)
        verify(fallbackSink, never()).setAudioSessionId(7)

        val attributes = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).build()
        sink.setAudioAttributes(attributes)
        sink.setAudioSessionId(7)
        sink.setPreferredDevice(null)
        sink.setOutputStreamOffsetUs(5L)
        sink.enableTunnelingV21()
        clearInvocations(fallbackSink)

        sink.configure(rawPcmFormat(), 0, null)

        verify(fallbackSink).setAudioAttributes(attributes)
        verify(fallbackSink).setAudioSessionId(7)
        verify(fallbackSink).setAuxEffectInfo(any())
        verify(fallbackSink).setPreferredDevice(null)
        verify(fallbackSink).setOutputStreamOffsetUs(5L)
        verify(fallbackSink).enableTunnelingV21()
        verify(fallbackSink, never()).disableTunneling()
        verify(fallbackSink).configure(rawPcmFormat(), 0, null)
    }

    @Test
    fun `transient open gate holds playback instead of configuring the system AudioTrack`() {
        val sink = createSink()
        val reason = "native_open_deferred:route_jitter"
        UsbExclusiveAudioPathTracker.forceSystemFallback(reason)

        sink.configure(rawPcmFormat(), 0, null)
        assertEquals(reason, UsbExclusiveAudioPathTracker.state.value.fallbackReason)
        assertTrue(PlayerManager.usbExclusivePlaybackPreparingFlow.value)
        sink.play()

        verify(fallbackSink, never()).configure(any(), eq(0), any())
        verify(fallbackSink, never()).play()

        UsbExclusiveAudioPathTracker.clearForcedSystemFallback()
        sink.configure(rawPcmFormat(), 0, null)
        UsbExclusiveAudioPathTracker.forceSystemFallback(reason)
        sink.configure(rawPcmFormat(), 0, null)

        verify(fallbackSink).pause()
        verify(fallbackSink).reset()
        assertEquals(emptyList<String>(), scheduledReconfigurations())
    }

    @Test
    fun `usb open gate retries are scheduled at most three times`() {
        PlayerManager.playerPreferences.updateOutput { current -> current.copy(usbExclusivePlaybackEnabled = true) }
        val sink = createSink()
        UsbExclusiveAudioPathTracker.forceSystemFallback("native_open_deferred:route_jitter")

        repeat(4) { sink.configure(rawPcmFormat(), 0, null) }

        assertEquals(
            List(3) { "usb_exclusive_open_gate_retry:allowWhilePlaying=true" },
            scheduledReconfigurations()
        )
        verify(fallbackSink, never()).configure(any(), eq(0), any())
    }

    @Test
    fun `usb release barrier holds system audio until the release finishes`() {
        val transitionOwner = UsbRouteTransitionOwner(CoroutineScope(Dispatchers.Unconfined), {})
        PlayerManager.runtimeSession.installForTest(usbRouteTransitionOwner = transitionOwner)
        val sink = createSink()
        transitionOwner.beginSystemAudioRelease()

        sink.configure(rawPcmFormat(), 0, null)
        sink.play()

        verify(fallbackSink, never()).configure(any(), eq(0), any())
        verify(fallbackSink, never()).play()

        transitionOwner.finishSystemAudioRelease()
        sink.configure(rawPcmFormat(), 0, null)
        sink.play()

        verify(fallbackSink).configure(rawPcmFormat(), 0, null)
        verify(fallbackSink).play()
        assertTrue(UsbExclusiveAudioPathTracker.state.value.sinkPlaying)
    }

    @Test
    fun `pause flush and reset forward to the configured system AudioTrack only`() {
        val sink = createSink()
        sink.pause()
        sink.flush()
        sink.reset()
        verify(fallbackSink).pause()
        verify(fallbackSink, never()).flush()
        verify(fallbackSink, never()).reset()

        sink.configure(rawPcmFormat(), 0, null)
        sink.play()
        assertTrue(UsbExclusiveAudioPathTracker.state.value.sinkPlaying)
        sink.pause()
        sink.flush()
        assertFalse(UsbExclusiveAudioPathTracker.state.value.sinkPlaying)
        verify(fallbackSink, times(2)).pause()
        verify(fallbackSink).flush()

        sink.reset()
        sink.reset()
        verify(fallbackSink).reset()
        assertEquals("none", UsbExclusiveAudioPathTracker.state.value.inputFormat)
    }

    @Test
    fun `tunneling changes reconfigure the sink only while usb exclusive is enabled`() {
        val sink = createSink()
        sink.enableTunnelingV21()
        sink.disableTunneling()
        assertEquals(emptyList<String>(), scheduledReconfigurations())

        PlayerManager.playerPreferences.updateOutput { current -> current.copy(usbExclusivePlaybackEnabled = true) }
        sink.enableTunnelingV21()
        sink.disableTunneling()
        sink.disableTunneling()

        assertEquals(
            listOf(
                "tunneling_enabled:allowWhilePlaying=false",
                "tunneling_disabled:allowWhilePlaying=false"
            ),
            scheduledReconfigurations()
        )
        verify(fallbackSink, times(3)).disableTunneling()
    }

    @Test
    fun `non pcm formats keep system support while usb exclusive is enabled`() {
        PlayerManager.playerPreferences.updateOutput { current -> current.copy(usbExclusivePlaybackEnabled = true) }
        val flac = Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_FLAC)
            .setSampleRate(44_100)
            .setChannelCount(2)
            .build()
        `when`(fallbackSink.supportsFormat(flac)).thenReturn(false)
        `when`(fallbackSink.getFormatSupport(flac)).thenReturn(AudioSink.SINK_FORMAT_UNSUPPORTED)
        val sink = createSink()

        assertFalse(sink.supportsFormat(flac))
        assertEquals(AudioSink.SINK_FORMAT_UNSUPPORTED, sink.getFormatSupport(flac))

        `when`(fallbackSink.getFormatSupport(flac))
            .thenReturn(AudioSink.SINK_FORMAT_SUPPORTED_WITH_TRANSCODING)
        assertEquals(AudioSink.SINK_FORMAT_SUPPORTED_WITH_TRANSCODING, sink.getFormatSupport(flac))
    }

    @Test
    fun `usb native pcm upgrades transcoded system support to direct output`() {
        PlayerManager.playerPreferences.updateOutput { current -> current.copy(usbExclusivePlaybackEnabled = true) }
        `when`(fallbackSink.getFormatSupport(rawPcmFormat()))
            .thenReturn(AudioSink.SINK_FORMAT_SUPPORTED_WITH_TRANSCODING)
        val sink = createSink()

        assertEquals(AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY, sink.getFormatSupport(rawPcmFormat()))
    }

    @Test
    fun `mixed playback without a DAC negotiates system PCM and finishes preparing`() {
        val sink = mixedSinkWithoutDac()
        val format = rawPcmFormat()
        `when`(fallbackSink.supportsFormat(format)).thenReturn(true)
        `when`(fallbackSink.getFormatSupport(format)).thenReturn(AudioSink.SINK_FORMAT_SUPPORTED_WITH_TRANSCODING)
        PlayerManager.markUsbExclusivePlaybackPreparing(true, "playback_start")

        assertTrue(sink.supportsFormat(format))
        assertEquals(AudioSink.SINK_FORMAT_SUPPORTED_WITH_TRANSCODING, sink.getFormatSupport(format))
        sink.play()
        sink.configure(format, 0, null)
        val pcm = ByteBuffer.allocateDirect(4)
        `when`(fallbackSink.handleBuffer(pcm, 0L, 1)).thenReturn(true)

        verify(fallbackSink).configure(format, 0, null)
        verify(fallbackSink).play()
        assertTrue(sink.handleBuffer(pcm, 0L, 1))
        assertTrue(sink.isPlayingSystemPcm())
        assertFalse(PlayerManager.usbExclusivePlaybackPreparingFlow.value)
    }

    @Test
    fun `mixed playback does not advertise PCM the system cannot play without a DAC`() {
        val sink = mixedSinkWithoutDac()
        assertFalse(sink.supportsFormat(rawPcmFormat()))
        assertEquals(AudioSink.SINK_FORMAT_UNSUPPORTED, sink.getFormatSupport(rawPcmFormat()))
    }

    @Test
    fun `disabling mixed playback blocks further system writes in exclusive mode`() {
        val sink = mixedSinkWithoutDac()
        sink.configure(rawPcmFormat(), 0, null)
        sink.play()
        verify(fallbackSink).play()
        PlayerManager.playerPreferences.updateOutput { it.copy(allowMixedPlaybackEnabled = false) }

        val pcm = ByteBuffer.allocateDirect(4)
        assertFalse(sink.handleBuffer(pcm, 0L, 1))
        verify(fallbackSink, never()).handleBuffer(pcm, 0L, 1)
    }

    @Test
    fun `mixed playback never redirects a detached DAC to the system speaker`() {
        val sink = mixedSinkWithoutDac()
        UsbExclusiveAudioPathTracker.forceSystemFallback("usb_device_detached")
        `when`(fallbackSink.supportsFormat(rawPcmFormat())).thenReturn(true)

        assertFalse(sink.supportsFormat(rawPcmFormat()))
        sink.configure(rawPcmFormat(), 0, null)
        sink.play()

        verify(fallbackSink, never()).configure(any(), eq(0), any())
        verify(fallbackSink, never()).play()
        assertEquals("usb_device_detached", UsbExclusiveAudioPathTracker.state.value.fallbackReason)
    }

    @Test
    fun `channel fallback never plays or writes without the selected system DAC`() {
        val other = usbOutput("Other")
        for (outputs in listOf(emptyArray<AudioDeviceInfo>(), arrayOf(other))) {
            val sink = formatFallbackSink(outputs)
            val pcm = ByteBuffer.allocateDirect(4)
            sink.play()
            assertFalse(sink.handleBuffer(pcm, 0L, 1))
            verify(fallbackSink, never()).configure(any(), eq(0), any())
            verify(fallbackSink, never()).play()
            verify(fallbackSink, never()).handleBuffer(pcm, 0L, 1)
        }
    }

    @Test
    fun `channel fallback keeps the selected DAC as the preferred output`() {
        val target = usbOutput("Target")
        val sink = formatFallbackSink(arrayOf(target))
        val pcm = ByteBuffer.allocateDirect(4)
        `when`(fallbackSink.handleBuffer(pcm, 0L, 1)).thenReturn(true)
        sink.play()
        assertTrue(sink.handleBuffer(pcm, 0L, 1))
        verify(fallbackSink).setPreferredDevice(target)
        verify(fallbackSink).play()
    }

    @Test
    fun `unsupported 8 bit PCM only falls back to the selected system DAC`() {
        val reason = "bit_depth_unsupported:requested=8 native=16,24,32"
        val format = rawPcmFormat().buildUpon().setPcmEncoding(C.ENCODING_PCM_8BIT).build()
        val pcm = ByteBuffer.allocateDirect(4)
        for (outputs in listOf(emptyArray<AudioDeviceInfo>(), arrayOf(usbOutput("Other")))) {
            val sink = formatFallbackSink(outputs, reason, format)
            sink.play()
            assertFalse(sink.handleBuffer(pcm, 0L, 1))
            assertEquals("no_system_usb_output:$reason", UsbExclusiveAudioPathTracker.state.value.fallbackReason)
            verify(fallbackSink, never()).configure(any(), eq(0), any())
            verify(fallbackSink, never()).play()
            verify(fallbackSink, never()).handleBuffer(pcm, 0L, 1)
        }

        val target = usbOutput("Target")
        val sink = formatFallbackSink(arrayOf(target), reason, format)
        sink.play()
        verify(fallbackSink).setPreferredDevice(target)
        verify(fallbackSink).configure(format, 0, null)
        verify(fallbackSink).play()
    }

    private fun usbOutput(name: String): AudioDeviceInfo = mock(AudioDeviceInfo::class.java).also {
        `when`(it.type).thenReturn(AudioDeviceInfo.TYPE_USB_DEVICE)
        `when`(it.isSink).thenReturn(true)
        `when`(it.productName).thenReturn(name)
    }

    private fun formatFallbackSink(
        outputs: Array<AudioDeviceInfo>,
        reason: String = "channel_count_unsupported:input=1 supported=[2]",
        format: Format = rawPcmFormat().buildUpon().setChannelCount(1).build()
    ): UsbExclusiveAudioSink {
        PlayerManager.playerPreferences.updateOutput {
            it.copy(
                usbExclusivePlaybackEnabled = true,
                usbExclusivePreferences = it.usbExclusivePreferences.copy(selectedDeviceKey = "usb:7:8:target")
            )
        }
        val context = mock(Context::class.java)
        val usb = mock(UsbManager::class.java)
        val audio = mock(AudioManager::class.java)
        val device = mock(UsbDevice::class.java)
        val streaming = mock(UsbInterface::class.java)
        `when`(context.applicationContext).thenReturn(context)
        `when`(context.getSystemService(Context.USB_SERVICE)).thenReturn(usb)
        `when`(context.getSystemService(Context.AUDIO_SERVICE)).thenReturn(audio)
        `when`(usb.deviceList).thenReturn(hashMapOf("dac" to device))
        `when`(usb.hasPermission(device)).thenReturn(true)
        `when`(device.deviceName).thenReturn("dac")
        `when`(device.vendorId).thenReturn(7)
        `when`(device.productId).thenReturn(8)
        `when`(device.productName).thenReturn("Target")
        `when`(device.interfaceCount).thenReturn(1)
        `when`(device.getInterface(0)).thenReturn(streaming)
        `when`(streaming.interfaceClass).thenReturn(UsbConstants.USB_CLASS_AUDIO)
        `when`(streaming.interfaceSubclass).thenReturn(2)
        `when`(audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)).thenReturn(outputs)
        UsbExclusiveAudioPathTracker.forceSystemFallback(reason)
        return UsbExclusiveAudioSink(context, fallbackSink, observeSystemVolume = false).also {
            it.configure(format, 0, null)
        }
    }

    @Test
    fun `system output rejects pcm the fallback cannot play`() {
        `when`(fallbackSink.supportsFormat(rawPcmFormat())).thenReturn(false)
        val sink = createSink()

        assertFalse(sink.supportsFormat(rawPcmFormat()))
    }

    private fun scheduledReconfigurations(): List<String> =
        mockingDetails(sinkRouteOwner).invocations
            .filter { it.method.name == "schedule" }
            .map { "${it.arguments[0]}:allowWhilePlaying=${it.arguments[1]}" }

    private fun mixedSinkWithoutDac(): UsbExclusiveAudioSink {
        PlayerManager.playerPreferences.updateOutput {
            it.copy(usbExclusivePlaybackEnabled = true, allowMixedPlaybackEnabled = true)
        }
        UsbExclusiveAudioPathTracker.updateRequested(enabled = true)
        val context = mock(Context::class.java)
        val usbManager = mock(UsbManager::class.java)
        val audioManager = mock(AudioManager::class.java)
        val bluetooth = mock(AudioDeviceInfo::class.java)
        `when`(context.applicationContext).thenReturn(context)
        `when`(context.getSystemService(Context.USB_SERVICE)).thenReturn(usbManager)
        `when`(context.getSystemService(Context.AUDIO_SERVICE)).thenReturn(audioManager)
        `when`(usbManager.deviceList).thenReturn(hashMapOf())
        `when`(bluetooth.type).thenReturn(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
        `when`(bluetooth.isSink).thenReturn(true)
        `when`(audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)).thenReturn(arrayOf(bluetooth))
        return UsbExclusiveAudioSink(context, fallbackSink, observeSystemVolume = false)
    }

    private fun createSink(): UsbExclusiveAudioSink {
        val context = mock(Context::class.java)
        `when`(context.applicationContext).thenReturn(context)
        `when`(context.getSystemService(Context.AUDIO_SERVICE)).thenReturn(null)
        return UsbExclusiveAudioSink(
            context = context,
            fallbackSink = fallbackSink,
            observeSystemVolume = false,
            nativeUsbAudioDeviceAvailable = { true }
        )
    }

    private fun rawPcmFormat(): Format = Format.Builder()
        .setSampleMimeType(MimeTypes.AUDIO_RAW)
        .setSampleRate(44_100)
        .setChannelCount(2)
        .setPcmEncoding(C.ENCODING_PCM_16BIT)
        .build()
}
