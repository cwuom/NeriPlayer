package moe.ouom.neriplayer.core.player.usb.sink

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.database.ContentObserver
import android.media.AudioManager
import moe.ouom.neriplayer.data.model.playback.usb.UsbHardwareVolumeStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyBoolean
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`

class UsbExclusiveSinkVolumeOwnerTest {
    @Test
    fun `fallback and native routes use volume owner's player state`() {
        val context = mock(Context::class.java)
        `when`(context.applicationContext).thenReturn(context)
        `when`(context.getSystemService(Context.AUDIO_SERVICE)).thenReturn(null)
        val port = RecordingVolumePort(bitPerfect = true)
        val owner = UsbExclusiveSinkVolumeOwner(
            context = context,
            observeSystemVolume = false,
            port = port,
        )
        try {
            owner.setPlayerVolume(0.25f)
            assertEquals(0.25f, owner.playerVolume)
            assertEquals(listOf(0.25f), port.fallbackVolumes)
            assertEquals(listOf(0.25f), port.publishedVolumes)

            owner.setNativeHandle(7L)
            owner.setPlayerVolume(0.5f)
            assertEquals(listOf(7L to 1f), port.nativeVolumes)
            assertEquals(listOf(0.25f, 1f), port.publishedVolumes)

            owner.setNativeHandle(0L)
            owner.setPlayerVolume(0.75f)
            assertEquals(listOf(0.25f, 0.75f), port.fallbackVolumes)
            assertEquals(listOf(0.25f, 1f, 0.75f), port.publishedVolumes)
        } finally {
            owner.release()
        }
    }

    @Test
    fun `channel balance reaches native output on open and on the next write after a change`() {
        val port = RecordingVolumePort(channelBalance = -0.3f)
        val owner = UsbExclusiveSinkVolumeOwner(contextWithoutAudioManager(), false, port)
        try {
            owner.nativeWriteVolume()
            assertTrue(port.nativeChannelBalances.isEmpty())

            owner.setNativeHandle(7L)
            owner.nativeWriteVolume()
            assertEquals(listOf(7L to -0.3f), port.nativeChannelBalances)

            port.channelBalance = 0.5f
            owner.nativeWriteVolume()
            owner.nativeWriteVolume()
            assertEquals(listOf(7L to -0.3f, 7L to 0.5f), port.nativeChannelBalances)

            // 新句柄的原生管线默认居中，重开后必须重新下发
            owner.setNativeHandle(0L)
            owner.setNativeHandle(9L)
            assertEquals(9L to 0.5f, port.nativeChannelBalances.last())
        } finally {
            owner.release()
        }
    }

    @Test
    fun `system volume changes update native gain without changing player volume`() {
        val context = mock(Context::class.java)
        `when`(context.applicationContext).thenReturn(context)
        `when`(context.getSystemService(Context.AUDIO_SERVICE)).thenReturn(null)
        val port = RecordingVolumePort()
        val owner = UsbExclusiveSinkVolumeOwner(context, false, port)
        try {
            owner.setNativeHandle(7L)
            owner.setPlayerVolume(0.8f)
            owner.updateSystemVolumeFraction(0.5f)

            assertEquals(0.8f, owner.playerVolume)
            assertEquals(7L to 0.2f, port.nativeVolumes.last())
            assertEquals(0.2f, port.publishedVolumes.last())
        } finally {
            owner.release()
        }
    }

    @Test
    fun `bit perfect volume keys move the DAC hardware volume and keep PCM at unity`() {
        val port = RecordingVolumePort(bitPerfect = true, hardwareVolume = true)
        val owner = UsbExclusiveSinkVolumeOwner(contextWithoutAudioManager(), false, port)
        try {
            owner.setNativeHandle(7L)
            owner.updateSystemVolumeFraction(0.4f)
            owner.updateSystemVolumeFraction(0.6f)

            assertEquals(listOf(7L to 1f, 7L to 0.4f, 7L to 0.6f), port.hardwareVolumes)
            assertTrue(port.nativeVolumes.all { it.second == 1f })
            owner.setNativeHandle(0L)
            assertEquals(listOf(true, false), port.publishedHardwareVolume)
        } finally {
            owner.release()
        }
    }

    @Test
    fun `digital volume keeps the DAC at unity and DACs without hardware volume are left alone`() {
        val digital = RecordingVolumePort(hardwareVolume = true)
        val digitalOwner = UsbExclusiveSinkVolumeOwner(contextWithoutAudioManager(), false, digital)
        val fixed = RecordingVolumePort(bitPerfect = true)
        val fixedOwner = UsbExclusiveSinkVolumeOwner(contextWithoutAudioManager(), false, fixed)
        try {
            digitalOwner.setNativeHandle(7L)
            digitalOwner.updateSystemVolumeFraction(0.5f)
            assertTrue(digital.hardwareVolumes.all { it.second == 1f })
            assertEquals(7L to 0.25f, digital.nativeVolumes.last())

            fixedOwner.setNativeHandle(9L)
            fixedOwner.updateSystemVolumeFraction(0.5f)
            assertTrue(fixed.hardwareVolumes.isEmpty())
            assertEquals(listOf(false), fixed.publishedHardwareVolume)
        } finally {
            digitalOwner.release()
            fixedOwner.release()
        }
    }

    @Test
    fun `failure at open mutes PCM until the complete DAC write can be retried`() {
        val port = RecordingVolumePort(bitPerfect = true, hardwareVolume = true)
        port.writeSucceeds = false
        val owner = UsbExclusiveSinkVolumeOwner(contextWithoutAudioManager(), false, port)
        try {
            owner.setNativeHandle(7L)
            repeat(10) { assertEquals(0f, owner.nativeWriteVolume()) }
            assertEquals(1, port.hardwareVolumes.size)
            assertTrue(port.failures.last())
            assertEquals(UsbHardwareVolumeStatus.RETRY, port.lastStatus)
            assertEquals(0f, owner.applyEffectiveNativeVolume())
            port.writeSucceeds = true
            owner.updateSystemVolumeFraction(1f)
            assertEquals(2, port.hardwareVolumes.size)
            assertEquals(1f, owner.nativeWriteVolume())
            assertFalse(port.failures.last())
        } finally {
            owner.release()
        }
    }

    @Test
    fun `unconfirmed initial controls stay protected until a new DAC session`() {
        val port = RecordingVolumePort(bitPerfect = true, hardwareVolume = true)
        port.mode = UsbHardwareVolumeStatus.RECONNECT
        val owner = UsbExclusiveSinkVolumeOwner(contextWithoutAudioManager(), false, port)
        try {
            owner.setNativeHandle(7L)
            assertEquals(UsbHardwareVolumeStatus.RECONNECT, port.lastStatus)
            owner.updateSystemVolumeFraction(0.5f)
            port.bitPerfect = false
            assertEquals(0f, owner.nativeWriteVolume())
            assertTrue(port.hardwareVolumes.isEmpty())
            assertEquals(UsbHardwareVolumeStatus.RECONNECT, port.lastStatus)
            owner.setNativeHandle(0L)
            assertEquals(UsbHardwareVolumeStatus.FIXED, port.lastStatus)
            port.mode = UsbHardwareVolumeStatus.ACTIVE
            owner.setNativeHandle(8L)
            assertEquals(8L to 1f, port.hardwareVolumes.single())
            assertEquals(UsbHardwareVolumeStatus.ACTIVE, port.lastStatus)
            assertEquals(0.25f, owner.nativeWriteVolume())
            port.bitPerfect = true
            assertEquals(1f, owner.nativeWriteVolume())
            assertEquals(8L to 0.5f, port.hardwareVolumes.last())
        } finally {
            owner.release()
        }
    }

    @Test
    fun `failed volume writes remain muted across mode changes and do not outlive the handle`() {
        val port = RecordingVolumePort(bitPerfect = true, hardwareVolume = true)
        val owner = UsbExclusiveSinkVolumeOwner(contextWithoutAudioManager(), false, port)
        try {
            owner.setNativeHandle(7L)
            port.writeSucceeds = false
            owner.updateSystemVolumeFraction(0.5f)
            assertEquals(7L to 0f, port.nativeVolumes.last())
            port.bitPerfect = false
            assertEquals(0f, owner.nativeWriteVolume())
            assertEquals(7L to 1f, port.hardwareVolumes.last())
            port.writeSucceeds = true
            owner.updateSystemVolumeFraction(0.5f)
            assertEquals(0.25f, owner.nativeWriteVolume())
            port.writeSucceeds = false
            port.bitPerfect = true
            assertEquals(0f, owner.nativeWriteVolume())
            owner.setNativeHandle(0L)
            assertFalse(port.failures.last())
            port.writeSucceeds = true
            owner.setNativeHandle(9L)
            assertEquals(1f, owner.nativeWriteVolume())
            assertFalse(port.failures.last())
        } finally {
            owner.release()
        }
    }

    @Test
    fun `fixed volume DACs honor explicit silence and reject invalid gain`() {
        val port = RecordingVolumePort(bitPerfect = true)
        val owner = UsbExclusiveSinkVolumeOwner(contextWithoutAudioManager(), false, port)
        try {
            owner.setNativeHandle(7L)
            owner.updateSystemVolumeFraction(0f)
            assertEquals(0f, owner.nativeWriteVolume())
            owner.updateSystemVolumeFraction(0.5f)
            assertEquals(1f, owner.nativeWriteVolume())
            owner.updateSystemVolumeFraction(Float.NaN)
            assertEquals(0f, owner.nativeWriteVolume())
            owner.updateSystemVolumeFraction(0.5f)
            owner.setPlayerVolume(Float.POSITIVE_INFINITY)
            assertEquals(0f, owner.nativeWriteVolume())
        } finally {
            owner.release()
        }
    }

    @Test
    fun `opening native output reads the current system volume instead of a stale cache`() {
        val context = mock(Context::class.java)
        val manager = musicVolumeManager(min = 0, max = 10, current = 5)
        `when`(context.applicationContext).thenReturn(context)
        `when`(context.getSystemService(Context.AUDIO_SERVICE)).thenReturn(manager)
        val port = RecordingVolumePort(bitPerfect = true, hardwareVolume = true)
        val owner = UsbExclusiveSinkVolumeOwner(context, false, port)
        try {
            `when`(manager.getStreamVolume(AudioManager.STREAM_MUSIC)).thenReturn(8)
            owner.setNativeHandle(7L)

            assertEquals(7L to 0.8f, port.hardwareVolumes.single())
        } finally {
            owner.release()
        }
    }

    @Test
    fun `system mute overrides a retained stream index when opening a DAC`() {
        val context = mock(Context::class.java)
        val manager = musicVolumeManager(min = 0, max = 10, current = 7)
        `when`(context.applicationContext).thenReturn(context)
        `when`(context.getSystemService(Context.AUDIO_SERVICE)).thenReturn(manager)
        `when`(manager.isStreamMute(AudioManager.STREAM_MUSIC)).thenReturn(true)
        val port = RecordingVolumePort(bitPerfect = true, hardwareVolume = true)
        val owner = UsbExclusiveSinkVolumeOwner(context, false, port)
        try {
            owner.setNativeHandle(7L)
            assertEquals(7L to 0f, port.hardwareVolumes.single())
            assertEquals(0f, owner.nativeWriteVolume())
        } finally {
            owner.release()
        }
    }

    @Test
    fun `a volume callback cannot apply a stale read after the native handle changes`() {
        val context = contextWithoutAudioManager()
        val manager = musicVolumeManager(min = 0, max = 10, current = 5)
        val resolver = mock(ContentResolver::class.java)
        `when`(context.getSystemService(Context.AUDIO_SERVICE)).thenReturn(manager)
        `when`(context.contentResolver).thenReturn(resolver)
        val port = RecordingVolumePort(bitPerfect = true, hardwareVolume = true)
        val owner = UsbExclusiveSinkVolumeOwner(context, true, port)
        try {
            owner.setNativeHandle(7L)
            val listener = ArgumentCaptor.forClass(ContentObserver::class.java)
            verify(resolver).registerContentObserver(any(), anyBoolean(), listener.capture())
            var reopened = false
            `when`(manager.getStreamVolume(AudioManager.STREAM_MUSIC)).thenAnswer {
                if (reopened) 2 else {
                    reopened = true
                    owner.setNativeHandle(8L)
                    10
                }
            }
            listener.value.onChange(false, null)
            assertEquals(listOf(7L to 0.5f, 8L to 0.2f), port.hardwareVolumes)
            `when`(manager.getStreamVolume(AudioManager.STREAM_MUSIC)).thenReturn(3)
            listener.value.onChange(false, null)
            assertEquals(8L to 0.3f, port.hardwareVolumes.last())
            owner.setNativeHandle(0L)
            listener.value.onChange(false, null)
            assertEquals(3, port.hardwareVolumes.size)
        } finally {
            owner.release()
        }
    }

    @Test
    fun `a failed content observer registration releases its broadcast receiver`() {
        val context = contextWithoutAudioManager()
        val resolver = mock(ContentResolver::class.java)
        `when`(context.contentResolver).thenReturn(resolver)
        doThrow(SecurityException("unavailable")).`when`(resolver).registerContentObserver(any(), anyBoolean(), any())
        val owner = UsbExclusiveSinkVolumeOwner(context, true, RecordingVolumePort())
        try {
            owner.setNativeHandle(7L)
            verify(context, never()).unregisterReceiver(any())
            owner.setNativeHandle(0L)
            verify(context, times(1)).unregisterReceiver(any())
            verify(resolver, never()).unregisterContentObserver(any())
        } finally {
            owner.release()
        }
    }

    @Test
    fun `system volume is observed only while native output is open`() {
        val context = contextWithoutAudioManager()
        val resolver = mock(ContentResolver::class.java)
        `when`(context.contentResolver).thenReturn(resolver)
        val owner = UsbExclusiveSinkVolumeOwner(context, true, RecordingVolumePort())
        try {
            verify(resolver, never()).registerContentObserver(any(), anyBoolean(), any())

            owner.setNativeHandle(7L)
            owner.setNativeHandle(9L)
            verify(resolver, times(1)).registerContentObserver(any(), anyBoolean(), any())

            owner.setNativeHandle(0L)
            verify(resolver, times(1)).unregisterContentObserver(any())
        } finally {
            owner.release()
        }
    }

    @Test
    fun `only media stream volume broadcasts refresh the native gain`() {
        val music = AudioManager.STREAM_MUSIC
        assertTrue(isUsbExclusiveMusicVolumeBroadcast(USB_EXCLUSIVE_ACTION_VOLUME_CHANGED, music))
        assertTrue(isUsbExclusiveMusicVolumeBroadcast(USB_EXCLUSIVE_ACTION_STREAM_MUTE_CHANGED, music))
        assertTrue(isUsbExclusiveMusicVolumeBroadcast(USB_EXCLUSIVE_ACTION_STREAM_DEVICES_CHANGED, music))
        assertTrue(isUsbExclusiveMusicVolumeBroadcast(USB_EXCLUSIVE_ACTION_VOLUME_CHANGED, null))
        assertTrue(isUsbExclusiveMusicVolumeBroadcast(USB_EXCLUSIVE_ACTION_VOLUME_CHANGED, -1))
        assertFalse(isUsbExclusiveMusicVolumeBroadcast(USB_EXCLUSIVE_ACTION_VOLUME_CHANGED, AudioManager.STREAM_RING))
        assertFalse(isUsbExclusiveMusicVolumeBroadcast("android.intent.action.SCREEN_OFF", music))
        assertFalse(isUsbExclusiveMusicVolumeBroadcast(null, music))
    }

    @Test
    fun `volume receiver refreshes only for media stream broadcasts`() {
        var refreshes = 0
        val receiver = UsbExclusiveMusicVolumeReceiver { refreshes++ }

        receiver.onReceive(null, volumeIntent(USB_EXCLUSIVE_ACTION_VOLUME_CHANGED, AudioManager.STREAM_MUSIC))
        receiver.onReceive(null, volumeIntent(USB_EXCLUSIVE_ACTION_STREAM_MUTE_CHANGED, AudioManager.STREAM_MUSIC))
        receiver.onReceive(null, volumeIntent(USB_EXCLUSIVE_ACTION_VOLUME_CHANGED, AudioManager.STREAM_RING))
        receiver.onReceive(null, volumeIntent(null, AudioManager.STREAM_MUSIC))
        receiver.onReceive(null, null)

        assertEquals(2, refreshes)
    }

    @Test
    fun `native bit perfect mode follows the preference once per change and per handle`() {
        val port = RecordingVolumePort(bitPerfect = true)
        val owner = UsbExclusiveSinkVolumeOwner(contextWithoutAudioManager(), false, port)
        try {
            owner.nativeWriteVolume()
            assertTrue(port.nativeBitPerfect.isEmpty())

            owner.setNativeHandle(7L)
            owner.nativeWriteVolume()
            owner.applyEffectiveNativeVolume()
            assertEquals(listOf(7L to true), port.nativeBitPerfect)

            port.bitPerfect = false
            assertEquals(1f, owner.nativeWriteVolume())
            owner.nativeWriteVolume()
            assertEquals(listOf(7L to true, 7L to false), port.nativeBitPerfect)

            owner.setNativeHandle(9L)
            assertEquals(7L to true, port.nativeBitPerfect[0])
            assertEquals(9L to false, port.nativeBitPerfect.last())
        } finally {
            owner.release()
        }
    }

    @Test
    fun `digital and hardware volume handoff lowers the new gain before releasing the old one`() {
        val port = RecordingVolumePort(hardwareVolume = true)
        val owner = UsbExclusiveSinkVolumeOwner(contextWithoutAudioManager(), false, port)
        try {
            owner.setNativeHandle(7L)
            owner.updateSystemVolumeFraction(0.5f)
            port.events.clear()
            port.bitPerfect = true
            assertEquals(1f, owner.nativeWriteVolume())
            assertEquals(listOf("dac 0.5", "mode true"), port.events)
            port.events.clear()
            port.bitPerfect = false
            assertEquals(0.25f, owner.nativeWriteVolume())
            assertEquals(listOf("pcm 0.25", "mode false", "dac 1.0"), port.events)
        } finally {
            owner.release()
        }
    }

    @Test
    fun `toggling bit perfect mid session moves the DAC between unity and the volume keys`() {
        val port = RecordingVolumePort(bitPerfect = false, hardwareVolume = true)
        val owner = UsbExclusiveSinkVolumeOwner(contextWithoutAudioManager(), false, port)
        try {
            owner.setNativeHandle(7L)
            owner.updateSystemVolumeFraction(0.3f)
            assertEquals(7L to 1f, port.hardwareVolumes.last())

            port.bitPerfect = true
            owner.nativeWriteVolume()
            assertEquals(7L to 0.3f, port.hardwareVolumes.last())

            port.bitPerfect = false
            owner.applyEffectiveNativeVolume()
            assertEquals(7L to 1f, port.hardwareVolumes.last())
            val writes = port.hardwareVolumes.size
            owner.nativeWriteVolume()
            assertEquals(writes, port.hardwareVolumes.size)
        } finally {
            owner.release()
        }
    }

    @Test
    fun `system volume read failure falls back without aborting owner creation`() {
        val context = mock(Context::class.java)
        val manager = mock(AudioManager::class.java)
        `when`(context.applicationContext).thenReturn(context)
        `when`(context.getSystemService(Context.AUDIO_SERVICE)).thenReturn(manager)
        `when`(manager.getStreamMinVolume(AudioManager.STREAM_MUSIC))
            .thenThrow(IllegalStateException("volume unavailable"))
        val owner = UsbExclusiveSinkVolumeOwner(context, false, RecordingVolumePort(bitPerfect = true))

        owner.release()
    }

    @Test
    fun `owner reads stream volume through its system source`() {
        val context = mock(Context::class.java)
        val manager = musicVolumeManager(min = 0, max = 10, current = 5)
        `when`(context.applicationContext).thenReturn(context)
        `when`(context.getSystemService(Context.AUDIO_SERVICE)).thenReturn(manager)
        val owner = UsbExclusiveSinkVolumeOwner(context, false, RecordingVolumePort())
        try {
            verify(manager).getStreamVolume(AudioManager.STREAM_MUSIC)
        } finally {
            owner.release()
        }
    }

    private fun volumeIntent(action: String?, streamType: Int): Intent =
        mock(Intent::class.java).also {
            `when`(it.action).thenReturn(action)
            `when`(it.getIntExtra(USB_EXCLUSIVE_EXTRA_VOLUME_STREAM_TYPE, -1)).thenReturn(streamType)
        }

    private fun musicVolumeManager(min: Int, max: Int, current: Int): AudioManager =
        mock(AudioManager::class.java).also {
            `when`(it.getStreamMinVolume(AudioManager.STREAM_MUSIC)).thenReturn(min)
            `when`(it.getStreamMaxVolume(AudioManager.STREAM_MUSIC)).thenReturn(max)
            `when`(it.getStreamVolume(AudioManager.STREAM_MUSIC)).thenReturn(current)
        }

    private fun contextWithoutAudioManager(): Context {
        val context = mock(Context::class.java)
        `when`(context.applicationContext).thenReturn(context)
        `when`(context.getSystemService(Context.AUDIO_SERVICE)).thenReturn(null)
        return context
    }

    private class RecordingVolumePort(
        var bitPerfect: Boolean = false,
        hardwareVolume: Boolean = false,
        var channelBalance: Float = 0f,
    ) : UsbExclusiveSinkVolumePort {
        val nativeBitPerfect = mutableListOf<Pair<Long, Boolean>>()
        val nativeChannelBalances = mutableListOf<Pair<Long, Float>>()
        val nativeVolumes = mutableListOf<Pair<Long, Float>>()
        val fallbackVolumes = mutableListOf<Float>()
        val publishedVolumes = mutableListOf<Float>()
        val hardwareVolumes = mutableListOf<Pair<Long, Float>>()
        val publishedHardwareVolume = mutableListOf<Boolean>()
        val failures = mutableListOf<Boolean>()
        val events = mutableListOf<String>()
        var writeSucceeds = true

        var mode = if (hardwareVolume) UsbHardwareVolumeStatus.ACTIVE else UsbHardwareVolumeStatus.FIXED
        var lastStatus = UsbHardwareVolumeStatus.FIXED
        override fun hardwareVolumeMode(handle: Long): UsbHardwareVolumeStatus = mode

        override fun setHardwareVolume(handle: Long, fraction: Float): Boolean {
            events += "dac $fraction"
            hardwareVolumes += handle to fraction
            return writeSucceeds
        }

        override fun publishHardwareVolume(status: UsbHardwareVolumeStatus) {
            lastStatus = status
            publishedHardwareVolume += status == UsbHardwareVolumeStatus.ACTIVE
            failures += status.failed
        }

        override fun bitPerfect(): Boolean = bitPerfect

        override fun setNativeBitPerfect(handle: Long, enabled: Boolean) {
            events += "mode $enabled"
            nativeBitPerfect += handle to enabled
        }

        override fun channelBalance(): Float = channelBalance

        override fun setNativeChannelBalance(handle: Long, balance: Float) {
            nativeChannelBalances += handle to balance
        }

        override fun setNativeVolume(handle: Long, volume: Float) {
            events += "pcm $volume"
            nativeVolumes += handle to volume
        }

        override fun setFallbackVolume(volume: Float) {
            fallbackVolumes += volume
        }

        override fun publishVolume(volume: Float) {
            publishedVolumes += volume
        }
    }
}
