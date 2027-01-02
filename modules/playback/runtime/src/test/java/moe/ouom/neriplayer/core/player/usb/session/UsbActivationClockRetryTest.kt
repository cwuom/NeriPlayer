package moe.ouom.neriplayer.core.player.usb.session

import moe.ouom.neriplayer.core.player.usb.sink.ResolvedUsbOutputFormat
import moe.ouom.neriplayer.data.model.playback.usb.UsbExclusiveNativeState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UsbActivationClockRetryTest {
    private val dac = UsbSessionDevice(7, "/usb/7", "a")
    private val rates = listOf(96_000, 44_100, 48_000).map {
        ResolvedUsbOutputFormat(it, 2, 24, 4, 250, "rate=$it")
    }
    private val error = "stream_activation_sample_rate_failed:sample_rate_readback_mismatch_requested=96000/actual=48000"
    private val failed = UsbExclusiveNativeState(
        opened = true,
        handle = 5,
        source = "player_pcm",
        outputSampleRate = 96_000,
        inputFormat = "input",
        runtimeReport = "deviceOnline=true running=false transportFailed=true lastError=$error"
    )
    private val retry = UsbActivationClockRetry().apply { opened(5, rates) }

    @Test
    fun `one fresh open prioritizes the reported rate and never cycles back to the rejected clock`() {
        assertTrue(retry.request(5, failed, dac, 100))
        assertFalse(retry.request(5, failed, dac, 101))
        assertEquals(listOf(rates[2], rates[1]), retry.select(dac, "input", rates, 900))
        retry.opened(8, rates)
        val next = failed.copy(
            handle = 8,
            outputSampleRate = 48_000,
            runtimeReport = failed.runtimeReport.replace("96000/actual=48000", "48000/actual=96000")
        )
        assertFalse(retry.request(8, next, dac, 1000))
        assertEquals(rates, retry.select(dac, "input", rates, 1100))
        retry.opened(9, rates)
        assertTrue(retry.request(9, failed.copy(handle = 9), dac, 90_000))
    }

    @Test
    fun `replacement devices and settings cannot inherit a rejected device clock`() {
        for (other in listOf(dac.copy(id = 8), dac.copy(path = "/usb/8"), dac.copy(key = "b"))) {
            val guard = UsbActivationClockRetry()
            guard.opened(5, rates)
            assertTrue(guard.request(5, failed, dac, 0))
            assertTrue(guard.select(other, "input", rates, 1).isEmpty())
        }
        assertTrue(retry.request(5, failed, dac, 0))
        assertTrue(retry.select(dac, "input", rates.take(1), 2).isEmpty())
    }

    @Test
    fun `input changes and stale plans use normal selection`() {
        assertEquals(rates, retry.select(dac, "input", rates, 0))
        assertTrue(retry.request(5, failed, dac, 0))
        assertEquals(rates, retry.select(dac, "other input", rates, 1))
        retry.opened(5, rates)
        assertTrue(retry.request(5, failed, dac, 60_000))
        assertEquals(rates, retry.select(dac, "input", rates, 120_000))
    }

    @Test
    fun `a rate measured while streaming reopens at the measured rate`() {
        val measured = failed.copy(
            streaming = true,
            outputSampleRate = 44_100,
            runtimeReport = "deviceOnline=true running=true transportFailed=true " +
                "lastError=feedback_rate_mismatch_requested=44100/actual=48000"
        )
        for (state in listOf(
            measured.copy(transitioning = true),
            measured.copy(outputSampleRate = 48_000),
            measured.copy(runtimeReport = measured.runtimeReport.replace("transportFailed=true", "transportFailed=false"))
        )) assertFalse(retry.request(5, state, dac, 10))
        assertTrue(retry.request(5, measured, dac, 100))
        assertEquals(listOf(rates[2], rates[0]), retry.select(dac, "input", rates, 900))
    }

    @Test
    fun `stale or unrelated errors cannot request a clock retry`() {
        for (state in listOf(
            failed.copy(handle = 3),
            failed.copy(transitioning = true),
            failed.copy(source = "tone"),
            failed.copy(opened = false),
            failed.copy(outputSampleRate = 44_100),
            failed.copy(runtimeReport = failed.runtimeReport.replace("running=false", "running=true")),
            failed.copy(runtimeReport = failed.runtimeReport.replace("deviceOnline=true", "deviceOnline=false")),
            failed.copy(runtimeReport = failed.runtimeReport.replace("48000", "0")),
            failed.copy(runtimeReport = failed.runtimeReport.replace("48000", "96000")),
            failed.copy(runtimeReport = failed.runtimeReport.replace(error, "usb_device_detached"))
        )) assertFalse(retry.request(5, state, dac, 10))
        assertFalse(retry.request(3, failed.copy(handle = 3), dac, 10))
        assertFalse(retry.request(5, failed, null, 10))
        retry.opened(5, rates.take(1))
        assertFalse(retry.request(5, failed, dac, 10))
    }
}
