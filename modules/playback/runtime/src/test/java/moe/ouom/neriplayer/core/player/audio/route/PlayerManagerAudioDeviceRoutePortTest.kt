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
import moe.ouom.neriplayer.data.model.playback.effects.AudioOutputRoute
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
    fun `exclusive startup still finds a connected DAC before any media route is available`() {
        val app = RuntimeEnvironment.getApplication()
        val system = app.getSystemService(AudioManager::class.java)
        val connected = system.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList()
        val previousApp = PlayerManager.engine.applicationForTest
        val previousOutput = PlayerManager.playerPreferences.output
        val usb = device(AudioDeviceInfo.TYPE_USB_DEVICE)
        `when`(usb.productName).thenReturn("DAC")
        `when`(usb.id).thenReturn(272)
        try {
            PlayerManager.engine.installForTest(application = app)
            PlayerManager.playerPreferences.updateOutput { it.copy(usbExclusivePlaybackEnabled = true) }
            shadowOf(system).setOutputDevices(listOf(device(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP), usb))
            val selected = PlayerManagerAudioDeviceRoutePort.readCurrentDevice()
            assertEquals(usb.type, selected.type)
            assertEquals("DAC", selected.name)
            assertEquals(272, selected.portId)
            val other = device(AudioDeviceInfo.TYPE_USB_DEVICE)
            `when`(other.id).thenReturn(289)
            shadowOf(system).setOutputDevices(listOf(usb, other))
            assertEquals(null, PlayerManagerAudioDeviceRoutePort.readCurrentDevice().portId)
        } finally {
            shadowOf(system).setOutputDevices(connected)
            PlayerManager.playerPreferences.updateOutput { previousOutput }
            PlayerManager.engine.installForTest(application = previousApp)
        }
    }

    @Test
    fun `a connected bluetooth receiver remains visible alongside the selected USB output`() {
        val app = RuntimeEnvironment.getApplication()
        val system = app.getSystemService(AudioManager::class.java)
        val connected = system.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList()
        val previousApp = PlayerManager.engine.applicationForTest
        val previousOutput = PlayerManager.playerPreferences.output
        val receiver = PlayerManager.nowPlaying.bluetoothOutputConnected
        val previousReceiver = receiver.value
        val port = PlayerManagerAudioDeviceRoutePort
        val usb = device(AudioDeviceInfo.TYPE_USB_HEADSET)
        val bluetooth = device(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
        try {
            PlayerManager.engine.installForTest(application = app)
            PlayerManager.playerPreferences.updateOutput { it.copy(usbExclusivePlaybackEnabled = true) }
            shadowOf(system).setOutputDevices(listOf(usb))
            assertEquals(usb.type, port.readCurrentDevice(refreshConnections = true).type)
            assertEquals(false, receiver.value)
            shadowOf(system).setOutputDevices(listOf(bluetooth, usb))
            assertEquals(usb.type, port.readCurrentDevice(refreshConnections = true).type)
            assertEquals(true, receiver.value)
            shadowOf(system).setOutputDevices(listOf(usb))
            assertEquals(usb.type, port.readCurrentDevice().type)
            assertEquals(true, receiver.value)
            assertEquals(usb.type, port.readCurrentDevice(refreshConnections = true).type)
            assertEquals(false, receiver.value)
        } finally {
            PlayerManager.nowPlaying.publishBluetoothOutputConnected(previousReceiver)
            shadowOf(system).setOutputDevices(connected)
            PlayerManager.playerPreferences.updateOutput { previousOutput }
            PlayerManager.engine.installForTest(application = previousApp)
        }
    }

    @Test
    fun `unknown routes never restore playback to a merely connected headset`() {
        val app = RuntimeEnvironment.getApplication()
        val system = app.getSystemService(AudioManager::class.java)
        val previousDevices = system.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList()
        val previousApp = PlayerManager.engine.applicationForTest
        val output = PlayerManager.playerPreferences.output
        val session = PlayerManager.runtimeSession
        val context = mock(Context::class.java)
        val manager = mock(AudioManager::class.java)
        `when`(context.applicationContext).thenReturn(context)
        `when`(context.getSystemService(AudioManager::class.java)).thenReturn(manager)
        val buds = device(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
        val unknown = device(AudioDeviceInfo.TYPE_UNKNOWN)
        val stale = mock(AudioDeviceInfo::class.java)
        `when`(stale.type).thenThrow(IllegalStateException("detached"))
        `when`(manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)).thenReturn(arrayOf(buds))
        `when`(manager.getAudioDevicesForAttributes(any(AudioAttributes::class.java))).thenReturn(emptyList())
        val track = mock(AudioTrack::class.java)
        val effects = mutableListOf<AudioOutputRoute>()
        val monitor = AudioOutputRouteMonitor(context) { effects += it.route }
        val port = PlayerManagerAudioDeviceRoutePort
        check(session.audioOutputRouteMonitor == null)
        try {
            PlayerManager.engine.installForTest(application = app)
            PlayerManager.playerPreferences.updateOutput { it.copy(usbExclusivePlaybackEnabled = false) }
            shadowOf(system).setOutputDevices(listOf(buds))
            session.startAudioOutputRouteMonitor(monitor)
            assertEquals(buds.type, port.readCurrentDevice().type)
            for (outputDevice in listOf(unknown, stale)) {
                `when`(track.routedDevice).thenReturn(outputDevice)
                monitor.onTrackPlayback(track, true)
                shadowOf(Looper.getMainLooper()).idle()
                assertEquals(AudioOutputRoute.SPEAKER, effects.last())
                assertEquals(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, port.readCurrentDevice().type)
                assertEquals(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, port.readCurrentDevice(refreshConnections = true).type)
            }
            `when`(track.routedDevice).thenReturn(buds)
            assertEquals(buds.type, port.readCurrentDevice().type)
            monitor.onTrackPlayback(track, false)
            shadowOf(Looper.getMainLooper()).idle()
            `when`(manager.getAudioDevicesForAttributes(any(AudioAttributes::class.java))).thenReturn(listOf(unknown))
            assertEquals(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, port.readCurrentDevice().type)
        } finally {
            session.stopAudioOutputRouteMonitor()
            shadowOf(system).setOutputDevices(previousDevices)
            PlayerManager.playerPreferences.updateOutput { output }
            PlayerManager.engine.installForTest(application = previousApp)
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
        `when`(buds.id).thenReturn(924)
        `when`(usb.id).thenThrow(IllegalStateException("detached"))
        `when`(buds.productName).thenThrow(SecurityException("denied"))
        `when`(usb.productName).thenThrow(IllegalStateException("detached"))
        val track = mock(AudioTrack::class.java)
        var current = speaker
        `when`(track.routedDevice).thenAnswer { current }
        val monitor = AudioOutputRouteMonitor(context) {}
        val session = PlayerManager.runtimeSession
        val app = PlayerManager.engine.applicationForTest
        val output = PlayerManager.playerPreferences.output
        val system = RuntimeEnvironment.getApplication().getSystemService(AudioManager::class.java)
        val connected = system.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList()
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
                assertEquals(if (device === buds) 924 else null, read.portId)
                assertTrue(read.name.isNotBlank())
            }
            shadowOf(system).setOutputDevices(listOf(buds, usb, speaker))
            PlayerManager.playerPreferences.updateOutput {
                it.copy(usbExclusivePlaybackEnabled = true, allowMixedPlaybackEnabled = true)
            }
            assertEquals(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, port.readCurrentDevice().type)
            current = device(AudioDeviceInfo.TYPE_HDMI)
            `when`(current.productName).thenReturn("Monitor")
            assertEquals(AudioDeviceInfo.TYPE_HDMI, port.readCurrentDevice().type)
            assertEquals("Monitor", port.readCurrentDevice().name)
            current = device(AudioDeviceInfo.TYPE_LINE_ANALOG)
            assertEquals(AudioDeviceInfo.TYPE_LINE_ANALOG, port.readCurrentDevice().type)
            assertTrue(port.readCurrentDevice().name.isNotBlank())

            PlayerManager.playerPreferences.updateOutput { it.copy(allowMixedPlaybackEnabled = false) }
            assertEquals(current.type, port.readCurrentDevice().type)
            monitor.onTrackPlayback(track, false)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(wired.type, port.readCurrentDevice().type)
        } finally {
            session.stopAudioOutputRouteMonitor()
            shadowOf(system).setOutputDevices(connected)
            PlayerManager.playerPreferences.updateOutput { output }
            PlayerManager.engine.installForTest(application = app)
        }
    }

    private fun device(type: Int) = mock(AudioDeviceInfo::class.java).also { `when`(it.type).thenReturn(type) }
}
