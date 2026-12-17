package moe.ouom.neriplayer.ui.screen.tab.settings.component.usb

import android.media.AudioFormat
import moe.ouom.neriplayer.data.model.playback.usb.UsbExclusiveNativeState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UsbBitPerfectStatusTest {
    private fun input(rate: Int, channels: Int = 2, encoding: Int = AudioFormat.ENCODING_PCM_16BIT) =
        "mime=audio/raw sampleRate=$rate channels=$channels encoding=$encoding"

    private fun output(rate: Int, channels: Int = 2, bits: Int = 24) =
        "rate=$rate channels=$channels bits=$bits subslot=4 rateMode=follow_source"

    private val report = "source=player_pcm sampleRate=44100 negotiatedRate=44100 rateControl=set_cur_verified " +
        "bitPerfect=true channels=2 bits=24 subslotBytes=4 " +
        "running=true deviceOnline=true transportFailed=false lastError=none"

    @Test
    fun `status is only resolved once the native output format is known`() {
        assertNull(resolveUsbBitPerfectStatus(true, input(44_100), "none"))
        assertNull(resolveUsbBitPerfectStatus(true, "none", output(44_100)))
        assertEquals(UsbBitPerfectStatus.Off, resolveUsbBitPerfectStatus(false, input(44_100), output(48_000)))
    }

    @Test
    fun `only the active stream can confirm a previously matching clock`() {
        val live = UsbExclusiveNativeState(opened = true, streaming = true, runtimeReport = report)
        assertEquals(report, live.confirmableRuntimeReport())
        for (stale in listOf(
            live.copy(opened = false),
            live.copy(streaming = false),
            live.copy(transitioning = true),
            live.copy(lastError = "sample_rate_readback_mismatch"),
            live.copy(runtimeReportValid = false)
        )) assertEquals("", stale.confirmableRuntimeReport())
    }

    @Test
    fun `matching requested rate alone cannot verify DAC output`() {
        assertEquals(UsbBitPerfectStatus.Unverified, resolveUsbBitPerfectStatus(true, input(44_100), output(44_100)))
    }

    @Test
    fun `float input converted to 16 bits cannot confirm lossless output`() {
        assertEquals(
            UsbBitPerfectStatus.FloatConverted(16),
            resolveUsbBitPerfectStatus(true, input(96_000, encoding = AudioFormat.ENCODING_PCM_FLOAT), output(96_000, bits = 16))
        )
        assertEquals(
            UsbBitPerfectStatus.FloatConverted(24),
            resolveUsbBitPerfectStatus(true, input(44_100, encoding = AudioFormat.ENCODING_PCM_FLOAT), output(44_100), report)
        )
    }

    @Test
    fun `a mono input mapped to stereo is a channel change`() {
        assertEquals(
            UsbBitPerfectStatus.ChannelsMapped(1, 2),
            resolveUsbBitPerfectStatus(true, input(48_000, channels = 1), output(48_000))
        )
    }

    @Test
    fun `matching integer PCM needs current rate confirmation and a native bypass`() {
        for (control in listOf("set_cur_verified", "set_cur_verified_after_settle", "fixed_get_cur_verified", "read_only_get_cur_verified")) {
            val verified = report.replace("set_cur_verified", control)
            assertEquals(
                UsbBitPerfectStatus.FormatMatched,
                resolveUsbBitPerfectStatus(true, input(44_100), output(44_100), verified)
            )
        }
        for (stale in listOf(
            report.replace("set_cur_verified", "set_cur_unverified_readback=0"),
            report.replace("set_cur_verified", "fixed_descriptor_no_control"),
            report.replace("set_cur_verified", "set_cur_unverified_short_get"),
            report.replace("negotiatedRate=44100", "negotiatedRate=48000"),
            report.replace("bitPerfect=true", "bitPerfect=false"),
            report.replace("source=player_pcm", "source=tone"),
            report.replace("running=true", "running=false"),
            report.replace("deviceOnline=true", "deviceOnline=false"),
            report.replace("transportFailed=false", "transportFailed=true"),
            report.replace("lastError=none", "lastError=stream_activation_sample_rate_failed"),
            report.substringBefore("running="),
            "$report running=false",
            report.replace("channels=2", "channels=1"),
            report.replace("bits=24", "bits=16"),
            report.replace("subslotBytes=4", "subslotBytes=2")
        )) {
            assertEquals(stale, UsbBitPerfectStatus.Unverified, resolveUsbBitPerfectStatus(true, input(44_100), output(44_100), stale))
        }
    }

    @Test
    fun `unknown input depth and incomplete formats are never confirmed`() {
        for (source in listOf(input(44_100, encoding = -1), input(44_100, channels = 0), "sampleRate=44100 channels=2")) {
            assertEquals(UsbBitPerfectStatus.Unverified, resolveUsbBitPerfectStatus(true, source, output(44_100), report))
        }
        assertEquals(
            UsbBitPerfectStatus.Unverified,
            resolveUsbBitPerfectStatus(true, input(44_100), "rate=44100 channels=2", report)
        )
    }

    @Test
    fun `fallbacks that alter samples are reported`() {
        assertEquals(
            UsbBitPerfectStatus.Resampled(44_100, 48_000),
            resolveUsbBitPerfectStatus(true, input(44_100), output(48_000))
        )
        assertEquals(
            UsbBitPerfectStatus.Truncated(24, 16),
            resolveUsbBitPerfectStatus(
                true,
                input(96_000, encoding = AudioFormat.ENCODING_PCM_24BIT_PACKED),
                output(96_000, bits = 16)
            )
        )
        assertEquals(
            UsbBitPerfectStatus.ChannelsMapped(6, 2),
            resolveUsbBitPerfectStatus(true, input(48_000, channels = 6), output(48_000))
        )
    }
}
