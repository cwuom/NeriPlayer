package moe.ouom.neriplayer.core.player.audio.route

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Looper
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.audio.effects.AudioOutputRouteMonitor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.any
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlayerManagerAudioDeviceRoutePortTest {
    @Test
    fun `startup before the route monitor uses the connected outputs and releases the callback`() {
        val previous = PlayerManager.engine.applicationForTest
        val port = PlayerManagerAudioDeviceRoutePort
        val callback = object : AudioDeviceCallback() {}
        try {
            PlayerManager.engine.installForTest(application = RuntimeEnvironment.getApplication())
            port.registerCallback(callback)
            assertEquals(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, port.readCurrentDevice().type)
        } finally {
            port.unregisterCallback(callback)
            PlayerManager.engine.installForTest(application = previous)
        }
    }

    @Test
    fun `confirmation follows the routed track then media policy when a track disappears`() {
        val context = mock(Context::class.java)
        val manager = mock(AudioManager::class.java)
        `when`(context.applicationContext).thenReturn(context)
        `when`(context.getSystemService(AudioManager::class.java)).thenReturn(manager)
        val wired = device(AudioDeviceInfo.TYPE_WIRED_HEADPHONES)
        val buds = device(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
        val speaker = device(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
        val usb = device(AudioDeviceInfo.TYPE_USB_DEVICE)
        `when`(manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)).thenReturn(arrayOf(buds, wired, usb, speaker))
        `when`(manager.getAudioDevicesForAttributes(any(AudioAttributes::class.java))).thenReturn(listOf(wired))
        `when`(buds.productName).thenThrow(SecurityException("denied"))
        `when`(usb.productName).thenThrow(IllegalStateException("detached"))
        val track = mock(AudioTrack::class.java)
        var current = speaker
        `when`(track.routedDevice).thenAnswer { current }
        val monitor = AudioOutputRouteMonitor(context) {}
        val session = PlayerManager.runtimeSession
        val app = PlayerManager.engine.applicationForTest
        val output = PlayerManager.playerPreferences.output
        val port = PlayerManagerAudioDeviceRoutePort
        check(session.audioOutputRouteMonitor == null)
        try {
            PlayerManager.engine.installForTest(application = RuntimeEnvironment.getApplication())
            PlayerManager.playerPreferences.updateOutput { it.copy(usbExclusivePlaybackEnabled = false) }
            session.startAudioOutputRouteMonitor(monitor)
            assertEquals(wired.type, port.readCurrentDevice().type)
            monitor.onTrackPlayback(track, true)
            shadowOf(Looper.getMainLooper()).idle()
            for (device in listOf(speaker, buds, wired, usb, speaker)) {
                current = device
                val read = port.readCurrentDevice()
                assertEquals(device.type, read.type)
                assertTrue(read.name.isNotBlank())
            }
            monitor.onTrackPlayback(track, false)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(wired.type, port.readCurrentDevice().type)
        } finally {
            session.stopAudioOutputRouteMonitor()
            PlayerManager.playerPreferences.updateOutput { output }
            PlayerManager.engine.installForTest(application = app)
        }
    }

    private fun device(type: Int) = mock(AudioDeviceInfo::class.java).also { `when`(it.type).thenReturn(type) }
}
