@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.usb

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.audio.AudioSink
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.usb.sink.UsbExclusiveAudioSink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class UsbExclusivePlayerHostTest {
    @Test
    fun formatSupportFollowsExclusiveModeAndNativeDeviceAvailability() {
        val host = object : UsbExclusivePlayerHost by mock(UsbExclusivePlayerHost::class.java) {
            override var usbExclusivePlaybackEnabled = false
        }
        val context = mock(Context::class.java)
        `when`(context.applicationContext).thenReturn(context)
        val fallbackSink = mock(AudioSink::class.java)
        val format = Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setSampleRate(48_000)
            .setChannelCount(2)
            .setPcmEncoding(C.ENCODING_PCM_16BIT)
            .build()
        `when`(fallbackSink.getFormatSupport(format)).thenReturn(AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY)
        var nativeDeviceAvailable = false
        val sink = UsbExclusiveAudioSink(
            context = context,
            fallbackSink = fallbackSink,
            observeSystemVolume = false,
            host = host,
            nativeUsbAudioDeviceAvailable = { nativeDeviceAvailable }
        )

        assertEquals(AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY, sink.getFormatSupport(format))

        host.usbExclusivePlaybackEnabled = true
        assertEquals(AudioSink.SINK_FORMAT_UNSUPPORTED, sink.getFormatSupport(format))

        nativeDeviceAvailable = true
        `when`(fallbackSink.getFormatSupport(format)).thenReturn(AudioSink.SINK_FORMAT_UNSUPPORTED)
        assertEquals(AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY, sink.getFormatSupport(format))
    }

    @Test
    fun playerManagerPortReturnsTheOriginalAudioDeviceFlow() {
        assertSame(PlayerManager.currentAudioDeviceFlow, PlayerManagerUsbExclusiveHostPort.currentAudioDeviceFlow)
    }
}
