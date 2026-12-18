package moe.ouom.neriplayer.core.player.audio.route

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Looper
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.audio.effects.AudioOutputRouteMonitor
import moe.ouom.neriplayer.data.model.playback.AudioDevice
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

    @Test
    @Config(sdk = [36])
    fun `the playing track retains its original port among same type outputs`() {
        val track = mock(AudioTrack::class.java)
        withHeadsets { port, monitor, first, other ->
            `when`(track.routedDevices).thenReturn(listOf(first, other))
            monitor.onTrackPlayback(track, true)
            shadowOf(Looper.getMainLooper()).idle()
            val original = port.readCurrentDevice()
            assertEquals(701, original.portId)
            `when`(track.routedDevices).thenReturn(listOf(other, first))
            assertEquals(original, port.readCurrentDevice(refreshConnections = true, previous = original))
            `when`(track.routedDevices).thenReturn(listOf(other))
            assertEquals(702, port.readCurrentDevice(previous = original).portId)
        }
    }

    @Test
    @Config(sdk = [36])
    fun `the listener pairs the recorded media output with its removal in either order`() = runTest {
        val track = mock(AudioTrack::class.java)
        val display = device(AudioDeviceInfo.TYPE_HDMI)
        val unrelated = device(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
        `when`(unrelated.id).thenReturn(703)
        `when`(unrelated.isSink).thenReturn(true)
        `when`(unrelated.productName).thenReturn("Headset")
        withHeadsets { port, monitor, first, other ->
            `when`(first.isSink).thenReturn(true)
            var outputs = listOf(first, other)
            `when`(track.routedDevices).thenAnswer { outputs }
            monitor.onTrackPlayback(track, true)
            shadowOf(Looper.getMainLooper()).idle()
            for (routeFirst in listOf(true, false)) {
                outputs = listOf(first, other)
                val listener = AudioDeviceRouteOwnerTest.RecordingPort(port.readCurrentDevice())
                listener.state = listener.state.copy(listenTogetherActive = true, isPlaying = true)
                val live = object : AudioDeviceRoutePort by listener {
                    override fun readCurrentDevice(refreshConnections: Boolean, previous: AudioDevice?): AudioDevice =
                        port.readCurrentDevice(refreshConnections, previous)
                }
                val owner = AudioDeviceRouteOwner(backgroundScope, live)
                owner.register()
                val callback = requireNotNull(listener.registeredCallback)
                outputs = listOf(other, first)
                owner.onPlaybackRouteChanged(initial = false)
                fun switchOutput() {
                    outputs = listOf(display)
                    owner.onPlaybackRouteChanged(initial = false)
                }
                if (routeFirst) switchOutput()
                callback.onAudioDevicesRemoved(arrayOf(unrelated))
                assertTrue(listener.events.none { it.startsWith("suppress:") })
                callback.onAudioDevicesRemoved(arrayOf(first))
                if (!routeFirst) switchOutput()
                assertEquals(1, listener.events.count { it == "suppress:listen_together_output_disconnect" })
                assertTrue(listener.events.none { it.startsWith("pause:") })
                owner.release()
            }
        }
    }

    @Test
    fun `an ambiguous connection list preserves a known media port but cannot pick a new one`() {
        val track = mock(AudioTrack::class.java)
        withHeadsets { port, monitor, _, other ->
            assertEquals(null, port.readCurrentDevice().portId)
            `when`(track.routedDevice).thenReturn(other)
            monitor.onTrackPlayback(track, true)
            shadowOf(Looper.getMainLooper()).idle()
            val original = port.readCurrentDevice()
            assertEquals(702, original.portId)
            `when`(track.routedDevice).thenReturn(null)
            assertEquals(original, port.readCurrentDevice(refreshConnections = true, previous = original))
            assertEquals(null, port.readCurrentDevice(previous = original.copy(portId = 703)).portId)
            assertEquals(null, port.readCurrentDevice(previous = original.copy(portId = null)).portId)
            assertEquals(null, port.readCurrentDevice(previous = original.copy(type = AudioDeviceInfo.TYPE_USB_DEVICE)).portId)
        }
    }

    private fun withHeadsets(
        block: (AudioDeviceRoutePort, AudioOutputRouteMonitor, AudioDeviceInfo, AudioDeviceInfo) -> Unit
    ) {
        val app = RuntimeEnvironment.getApplication()
        val system = app.getSystemService(AudioManager::class.java)
        val connected = system.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList()
        val session = PlayerManager.runtimeSession
        val previous = PlayerManager.engine.applicationForTest
        val output = PlayerManager.playerPreferences.output
        val oldBluetooth = PlayerManager.nowPlaying.bluetoothOutputConnected.value
        val context = mock(Context::class.java)
        `when`(context.applicationContext).thenReturn(context)
        val monitor = AudioOutputRouteMonitor(context) {}
        val first = device(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
        val other = device(first.type)
        `when`(first.id).thenReturn(701)
        `when`(other.id).thenReturn(702)
        for (headset in listOf(first, other)) `when`(headset.productName).thenReturn("Headset")
        check(session.audioOutputRouteMonitor == null)
        try {
            PlayerManager.engine.installForTest(application = app)
            PlayerManager.playerPreferences.updateOutput { it.copy(usbExclusivePlaybackEnabled = false) }
            shadowOf(system).setOutputDevices(listOf(first, other))
            session.startAudioOutputRouteMonitor(monitor)
            block(PlayerManagerAudioDeviceRoutePort, monitor, first, other)
        } finally {
            session.stopAudioOutputRouteMonitor()
            shadowOf(system).setOutputDevices(connected)
            PlayerManager.nowPlaying.publishBluetoothOutputConnected(oldBluetooth)
            PlayerManager.playerPreferences.updateOutput { output }
            PlayerManager.engine.installForTest(application = previous)
        }
    }

    private fun device(type: Int) = mock(AudioDeviceInfo::class.java).also { `when`(it.type).thenReturn(type) }
}
