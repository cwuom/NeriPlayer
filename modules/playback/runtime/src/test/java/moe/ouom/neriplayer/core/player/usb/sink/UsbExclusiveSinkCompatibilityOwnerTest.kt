package moe.ouom.neriplayer.core.player.usb.sink

import android.media.AudioDeviceInfo
import androidx.media3.common.AudioAttributes
import androidx.media3.common.AuxEffectInfo
import androidx.media3.common.C
import androidx.media3.common.PlaybackParameters
import androidx.media3.exoplayer.audio.AudioSink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.Mockito.clearInvocations
import org.mockito.Mockito.inOrder
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions

class UsbExclusiveSinkCompatibilityOwnerTest {
    private class FakePort(
        override var nativeActive: Boolean = false,
        override var exclusiveEnabled: Boolean = true,
    ) : UsbExclusiveSinkCompatibilityPort {
        var pauses = 0
        val reconfigurations = mutableListOf<String>()
        override fun pauseNativeTransport() {
            pauses += 1
        }

        override fun scheduleReconfiguration(reason: String) {
            reconfigurations += reason
        }
    }

    private val fallback = mock(AudioSink::class.java)
    private val port = FakePort()
    // 构造时读取一次系统 sink 的音频属性，之后的断言只看设置转发
    private val owner = UsbExclusiveSinkCompatibilityOwner(fallback, port).also { clearInvocations(fallback) }

    @Test
    fun `system output receives settings and only compatibility flips reconfigure the sink`() {
        val faster = PlaybackParameters(1.25f)

        owner.setPlaybackParameters(faster)
        owner.setPlaybackParameters(PlaybackParameters(1.5f))
        owner.setSkipSilenceEnabled(true)
        owner.setSkipSilenceEnabled(true)

        verify(fallback).setPlaybackParameters(faster)
        verify(fallback, times(2)).setSkipSilenceEnabled(true)
        assertEquals(
            listOf("audio_sink_playback_parameters_changed", "skip_silence_compatibility_changed"),
            port.reconfigurations
        )
        assertEquals("playback_parameters_require_system_processor", owner.nativeBlockReason())
    }

    @Test
    fun `exclusive native output pins settings to bit-perfect defaults`() {
        port.nativeActive = true

        owner.setPlaybackParameters(PlaybackParameters(2f))
        owner.setSkipSilenceEnabled(true)
        owner.setAuxEffectInfo(AuxEffectInfo(7, 1f))
        owner.enableTunneling()

        assertEquals(PlaybackParameters.DEFAULT, owner.playbackParameters)
        assertFalse(owner.skipSilenceEnabled)
        assertNull(owner.nativeBlockReason())
        assertEquals(0, port.pauses)
        assertTrue(port.reconfigurations.isEmpty())
        verifyNoInteractions(fallback)
    }

    @Test
    fun `native output outside exclusive mode pauses for settings it cannot honour`() {
        port.nativeActive = true
        port.exclusiveEnabled = false

        owner.setSkipSilenceEnabled(true)
        owner.setAuxEffectInfo(AuxEffectInfo(7, 1f))
        owner.enableTunneling()

        assertEquals(3, port.pauses)
        assertTrue("reconfiguration belongs to exclusive mode", port.reconfigurations.isEmpty())
        assertEquals("skip_silence_requires_system_processor", owner.nativeBlockReason())
        verify(fallback, never()).setSkipSilenceEnabled(true)
    }

    @Test
    fun `block reasons follow the original priority`() {
        owner.enableTunneling()
        owner.setAuxEffectInfo(AuxEffectInfo(7, 1f))
        assertEquals("tunneling_requires_system_audio_track", owner.nativeBlockReason())

        owner.disableTunneling()
        assertEquals("aux_effect_requires_system_audio_track", owner.nativeBlockReason())
        assertEquals(
            listOf("tunneling_enabled", "aux_effect_compatibility_changed", "tunneling_disabled"),
            port.reconfigurations
        )
    }

    @Test
    fun `switching back to system output replays settings cached during native playback`() {
        port.nativeActive = true
        val attributes = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).build()
        owner.setAudioAttributes(attributes)
        owner.setAudioSessionId(42)
        owner.setPreferredDevice(null)
        owner.setOutputStreamOffsetUs(5_000L)
        verifyNoInteractions(fallback)

        owner.applyToFallback(volume = 0.5f)

        val order = inOrder(fallback)
        order.verify(fallback).setAudioAttributes(attributes)
        order.verify(fallback).setAudioSessionId(42)
        order.verify(fallback).setAuxEffectInfo(AuxEffectInfo(AuxEffectInfo.NO_AUX_EFFECT_ID, 0f))
        order.verify(fallback).setPlaybackParameters(PlaybackParameters.DEFAULT)
        order.verify(fallback).setSkipSilenceEnabled(false)
        order.verify(fallback).setVolume(0.5f)
        order.verify(fallback).setPreferredDevice(null)
        order.verify(fallback).setOutputStreamOffsetUs(5_000L)
        order.verify(fallback).disableTunneling()
    }

    @Test
    fun `a format the dac cannot play goes to the dac through the system, whatever the phone plays on`() {
        val dac = mock(AudioDeviceInfo::class.java)
        owner.systemUsbOutput = dac
        owner.applyToFallback(volume = 1f)
        // 播放期间改设置也会清一次首选设备，声音不能因此跑到扬声器
        owner.setPreferredDevice(null)
        verify(fallback, times(2)).setPreferredDevice(dac)
        verify(fallback, never()).setPreferredDevice(null)

        owner.systemUsbOutput = null
        owner.applyToFallback(volume = 1f)
        verify(fallback).setPreferredDevice(null)
    }

    @Test
    fun `unset device and offset are not replayed`() {
        owner.applyToFallback(volume = 1f)

        verify(fallback, never()).setPreferredDevice(any())
        verify(fallback, never()).setOutputStreamOffsetUs(anyLong())
        verify(fallback, never()).setAudioSessionId(anyInt())
    }
}

class UsbExclusiveRestartBudgetTest {
    @Test
    fun `attempts are capped and spaced by the minimum interval`() {
        val budget = UsbExclusiveRestartBudget(maxAttempts = 2, minIntervalMs = 700L)

        assertTrue(budget.tryAcquire(10_000L))
        assertFalse("too soon after the last restart", budget.tryAcquire(10_500L))
        assertTrue(budget.tryAcquire(10_700L))
        assertFalse("attempts exhausted", budget.tryAcquire(20_000L))
        assertEquals(2, budget.attempts)
    }

    @Test
    fun `forgiving attempts keeps the interval while reset clears both`() {
        val budget = UsbExclusiveRestartBudget(maxAttempts = 1, minIntervalMs = 1_500L)
        assertTrue(budget.tryAcquire(10_000L))

        budget.forgiveAttempts()
        assertEquals(0, budget.attempts)
        assertFalse(budget.tryAcquire(11_000L))

        budget.reset()
        assertTrue(budget.tryAcquire(11_000L))
    }
}
