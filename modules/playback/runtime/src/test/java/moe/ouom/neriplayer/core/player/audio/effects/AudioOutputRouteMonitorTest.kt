package moe.ouom.neriplayer.core.player.audio.effects

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioRouting
import android.media.AudioTrack
import android.os.Looper
import moe.ouom.neriplayer.data.model.playback.effects.AudioEffectsOutput
import moe.ouom.neriplayer.data.model.playback.effects.AudioOutputRoute
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockingDetails
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

class AudioOutputRouteMonitorTest {
    @Test
    fun `display uses only a unique device on the routed output and tolerates detach`() {
        val stale = device(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
        `when`(stale.type).thenThrow(IllegalStateException("detached"))
        val usb = device(AudioDeviceInfo.TYPE_USB_DEVICE)
        `when`(usb.productName).thenReturn(" DAC ")
        val routed = AudioEffectsOutput(AudioOutputRoute.USB)
        assertEquals(routed.copy(displayName = "DAC"), resolveAudioOutputForDisplay(null, arrayOf(stale, usb)))
        val second = device(AudioDeviceInfo.TYPE_USB_HEADSET)
        assertEquals(routed, resolveAudioOutputForDisplay(routed, arrayOf(usb, second)))
        `when`(usb.productName).thenThrow(SecurityException())
        assertEquals(routed, resolveAudioOutputForDisplay(routed, arrayOf(usb)))
        val named = routed.copy(displayName = "Player DAC")
        assertEquals(named, resolveAudioOutputForDisplay(named, arrayOf(usb, second)))
    }

    @Test
    fun `media stream device changes override the connected device guess`() {
        var connected = listOf(
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_USB_DEVICE
        )
        val manager = mock(AudioManager::class.java)
        `when`(manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)).thenAnswer { connected.map(::device).toTypedArray() }
        val context = mock(Context::class.java)
        `when`(context.applicationContext).thenReturn(context)
        `when`(context.getSystemService(AudioManager::class.java)).thenReturn(manager)
        val routes = mutableListOf<AudioOutputRoute>()
        val monitor = AudioOutputRouteMonitor(context) { routes += it.route }

        monitor.start()
        assertEquals(AudioOutputRoute.BLUETOOTH, routes.last())
        val receiver = registeredReceiver(context)

        receiver.onReceive(context, streamDevicesIntent(AudioManager.STREAM_MUSIC, 0x4000))
        assertEquals(AudioOutputRoute.USB, routes.last())
        val route = requireNotNull(monitor.mediaRoute())
        assertEquals(true, route.inferredFromTypes)
        assertEquals(AudioDeviceInfo.TYPE_USB_DEVICE, route.devices.single().type)

        val refreshes = routes.size
        receiver.onReceive(context, streamDevicesIntent(AudioManager.STREAM_RING, 0x2))
        assertEquals(refreshes, routes.size)

        connected = listOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
        monitor.refresh()
        assertEquals(AudioOutputRoute.BLUETOOTH, routes.last())

        monitor.stop()
        verify(context).unregisterReceiver(receiver)
    }

    @Test
    fun `audio service access denied at startup can still use the speaker fallback`() {
        val context = mock(Context::class.java)
        `when`(context.applicationContext).thenReturn(context)
        `when`(context.getSystemService(AudioManager::class.java)).thenThrow(SecurityException("denied"))
        val routes = mutableListOf<AudioOutputRoute>()
        val monitor = AudioOutputRouteMonitor(context) { routes += it.route }
        monitor.start()
        monitor.refresh()
        assertEquals(listOf(AudioOutputRoute.SPEAKER), routes)
        monitor.stop()
    }

    @Test
    fun `a stale connected device cannot prevent routing to a live wired output`() {
        val stale = device(AudioDeviceInfo.TYPE_USB_DEVICE)
        `when`(stale.type).thenThrow(IllegalStateException("detached"))
        val wired = device(AudioDeviceInfo.TYPE_WIRED_HEADPHONES)
        val manager = mock(AudioManager::class.java)
        `when`(manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)).thenReturn(arrayOf(stale, wired))
        val context = mock(Context::class.java)
        `when`(context.applicationContext).thenReturn(context)
        `when`(context.getSystemService(AudioManager::class.java)).thenReturn(manager)
        val routes = mutableListOf<AudioOutputRoute>()
        val monitor = AudioOutputRouteMonitor(context) { routes += it.route }
        monitor.start()
        assertEquals(AudioOutputRoute.WIRED, routes.last())
        registeredReceiver(context).onReceive(context, streamDevicesIntent(AudioManager.STREAM_MUSIC, 0x8))
        val route = requireNotNull(monitor.mediaRoute())
        assertEquals(true, route.inferredFromTypes)
        assertEquals(listOf(wired), route.devices)
        monitor.stop()
    }

    @Test
    fun `speaker stays detected when the device lists an fm output`() {
        val outputs = arrayOf(device(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER), device(AudioDeviceInfo.TYPE_FM))
        val manager = mock(AudioManager::class.java)
        `when`(manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)).thenReturn(outputs)
        val context = mock(Context::class.java)
        `when`(context.applicationContext).thenReturn(context)
        `when`(context.getSystemService(AudioManager::class.java)).thenReturn(manager)
        val routes = mutableListOf<AudioOutputRoute>()
        val monitor = AudioOutputRouteMonitor(context) { routes += it.route }

        monitor.start()
        assertEquals(AudioOutputRoute.SPEAKER, routes.last())

        registeredReceiver(context).onReceive(context, streamDevicesIntent(AudioManager.STREAM_MUSIC, 0x2 or 0x100000))
        assertEquals(AudioOutputRoute.SPEAKER, routes.last())
        monitor.stop()
    }

    @Test
    fun `stream device masks decode in media routing priority`() {
        assertEquals(
            listOf(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER),
            audioOutputTypesForStreamDevices(0x2 or 0x100)
        )
        assertEquals(listOf(AudioDeviceInfo.TYPE_USB_HEADSET), audioOutputTypesForStreamDevices(0x4000000))
        assertEquals(listOf(AudioDeviceInfo.TYPE_WIRED_HEADPHONES), audioOutputTypesForStreamDevices(0x8))
        assertEquals(emptyList<Int>(), audioOutputTypesForStreamDevices(0))
    }

    private fun registeredReceiver(context: Context): BroadcastReceiver =
        mockingDetails(context).invocations.single { it.method.name == "registerReceiver" }.getArgument(0)

    private fun device(type: Int): AudioDeviceInfo =
        mock(AudioDeviceInfo::class.java).also { `when`(it.type).thenReturn(type) }

    private fun streamDevicesIntent(streamType: Int, devices: Int): Intent =
        mock(Intent::class.java).also {
            `when`(it.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1)).thenReturn(streamType)
            `when`(it.getIntExtra("android.media.EXTRA_VOLUME_STREAM_DEVICES", 0)).thenReturn(devices)
        }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class AudioOutputRouteMonitorPlaybackTest {
    @Test
    fun `phone model stays in external audio profile keys but never labels the output`() {
        val context = mock(Context::class.java)
        `when`(context.applicationContext).thenReturn(context)
        val outputs = mutableListOf<AudioEffectsOutput>()
        val monitor = AudioOutputRouteMonitor(context, outputs::add)
        val track = mock(AudioTrack::class.java)
        val device = mock(AudioDeviceInfo::class.java)
        `when`(track.routedDevice).thenReturn(device)
        `when`(device.productName).thenReturn(android.os.Build.MODEL)
        for ((type, route) in listOf(
            AudioDeviceInfo.TYPE_USB_DEVICE to AudioOutputRoute.USB,
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP to AudioOutputRoute.BLUETOOTH
        )) {
            `when`(device.type).thenReturn(type)
            monitor.onTrackPlayback(track, true)
            shadowOf(Looper.getMainLooper()).idle()
            val output = outputs.last()
            assertEquals(AudioEffectsOutput(route), resolveAudioOutputForDisplay(output, emptyArray()))
            assertEquals(AudioEffectsOutput(route), resolveAudioOutputForDisplay(null, arrayOf(device)))
            assertEquals("${route.storageValue}:${android.os.Build.MODEL}", output.deviceKey)
        }
        monitor.stop()
    }

    @Test
    fun `a temporary stale track descriptor does not terminate monitoring`() {
        val context = mock(Context::class.java)
        `when`(context.applicationContext).thenReturn(context)
        val track = mock(AudioTrack::class.java)
        val stale = mock(AudioDeviceInfo::class.java)
        `when`(stale.type).thenThrow(IllegalStateException("removed"))
        val headset = mock(AudioDeviceInfo::class.java)
        `when`(headset.type).thenReturn(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
        `when`(track.routedDevice).thenReturn(stale)
        val routes = mutableListOf<AudioOutputRoute>()
        val monitor = AudioOutputRouteMonitor(context) { routes += it.route }
        monitor.onTrackPlayback(track, true)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(AudioOutputRoute.SPEAKER, routes.last())
        assertEquals(emptyList<AudioDeviceInfo>(), monitor.mediaRoute()?.devices)
        `when`(track.routedDevice).thenReturn(headset)
        monitor.refresh()
        assertEquals(AudioOutputRoute.BLUETOOTH, routes.last())
        monitor.stop()
    }

    @Test
    @Config(sdk = [34])
    fun `offload status belongs to the live system track and follows release and native takeover`() {
        val context = mock(Context::class.java)
        `when`(context.applicationContext).thenReturn(context)
        val monitor = AudioOutputRouteMonitor(context) {}
        val first = mock(AudioTrack::class.java)
        val next = mock(AudioTrack::class.java)
        `when`(first.isOffloadedPlayback).thenReturn(true)
        `when`(next.isOffloadedPlayback).thenReturn(false).thenThrow(IllegalStateException("released"))
        assertEquals(null, monitor.offloadedPlayback())
        monitor.onTrackPlayback(first, true)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(true, monitor.offloadedPlayback())
        monitor.onNativeOutputChanged(AudioEffectsOutput(AudioOutputRoute.USB))
        assertEquals(false, monitor.offloadedPlayback())
        monitor.onNativeOutputChanged(null)
        monitor.onTrackPlayback(next, true)
        monitor.onTrackPlayback(first, false)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(false, monitor.offloadedPlayback())
        assertEquals(null, monitor.offloadedPlayback())
        monitor.onTrackPlayback(next, false)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(null, monitor.offloadedPlayback())
        monitor.stop()
    }

    /** Media3 紧接着就在另一条线程释放音轨，主线程再移除会和它撞上，部分系统会因此崩溃 */
    @Test
    fun `the route listener is gone before the player may release the track`() {
        val context = mock(Context::class.java)
        `when`(context.applicationContext).thenReturn(context)
        val monitor = AudioOutputRouteMonitor(context) {}
        val track = mock(AudioTrack::class.java)
        shadowOf(Looper.getMainLooper()).pause()

        monitor.onTrackPlayback(track, true)
        assertEquals(listOf("addOnRoutingChangedListener"), routingCalls(track))
        monitor.onTrackPlayback(track, false)
        assertEquals(listOf("addOnRoutingChangedListener", "removeOnRoutingChangedListener"), routingCalls(track))

        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("addOnRoutingChangedListener", "removeOnRoutingChangedListener"), routingCalls(track))
        monitor.stop()
    }

    @Test
    fun `the main thread never touches the listener of a playing track`() {
        val context = mock(Context::class.java)
        `when`(context.applicationContext).thenReturn(context)
        val monitor = AudioOutputRouteMonitor(context) {}
        val first = mock(AudioTrack::class.java)
        val next = mock(AudioTrack::class.java)

        monitor.onTrackPlayback(first, true)
        monitor.onTrackPlayback(next, true)
        shadowOf(Looper.getMainLooper()).idle()
        monitor.stop()
        assertEquals(listOf("addOnRoutingChangedListener"), routingCalls(first))
        assertEquals(listOf("addOnRoutingChangedListener"), routingCalls(next))

        // 引擎关闭时监听器先停，音轨随后才由播放线程交出
        monitor.onTrackPlayback(next, false)
        assertEquals(listOf("addOnRoutingChangedListener", "removeOnRoutingChangedListener"), routingCalls(next))
    }

    private fun routingCalls(track: AudioTrack): List<String> =
        mockingDetails(track).invocations.map { it.method.name }.filter { it.endsWith("OnRoutingChangedListener") }

    @Test
    fun `a restricted product name keeps the actual route without a device key`() {
        val context = mock(Context::class.java)
        `when`(context.applicationContext).thenReturn(context)
        val outputs = mutableListOf<AudioEffectsOutput>()
        val monitor = AudioOutputRouteMonitor(context, outputs::add)
        val buds = mock(AudioDeviceInfo::class.java)
        `when`(buds.type).thenReturn(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
        `when`(buds.productName).thenThrow(SecurityException("restricted"))
        val track = mock(AudioTrack::class.java)
        `when`(track.routedDevice).thenReturn(buds)
        monitor.onTrackPlayback(track, true)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(AudioEffectsOutput(AudioOutputRoute.BLUETOOTH), outputs.single())
        monitor.stop()
    }

    @Test
    fun `an output rebuild cannot hide a disconnect by reporting another initial route`() {
        val context = mock(Context::class.java)
        `when`(context.applicationContext).thenReturn(context)
        val monitor = AudioOutputRouteMonitor(context) {}
        val observations = mutableListOf<Boolean>()
        monitor.start(observations::add)
        val first = mock(AudioTrack::class.java)
        monitor.onTrackPlayback(first, true)
        monitor.onTrackPlayback(first, false)
        monitor.onTrackPlayback(mock(AudioTrack::class.java), true)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(true, false), observations)
        monitor.stop()
    }

    @Test
    fun `playing track takes priority over connected devices and follows same-type reroutes`() {
        fun device(type: Int, name: String) = mock(AudioDeviceInfo::class.java).also {
            `when`(it.type).thenReturn(type)
            `when`(it.productName).thenReturn(name)
        }
        val speaker = device(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, "Phone")
        val buds = device(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, "Buds")
        val car = device(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, "Car")
        val manager = mock(AudioManager::class.java)
        `when`(manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)).thenReturn(arrayOf(speaker, buds, car))
        val context = mock(Context::class.java)
        `when`(context.applicationContext).thenReturn(context)
        `when`(context.getSystemService(AudioManager::class.java)).thenReturn(manager)
        val outputs = mutableListOf<AudioEffectsOutput>()
        val monitor = AudioOutputRouteMonitor(context, outputs::add)
        val changes = mutableListOf<Boolean>()
        monitor.start(changes::add)
        val track = mock(AudioTrack::class.java)
        var current = speaker
        `when`(track.routedDevice).thenAnswer { current }

        monitor.onTrackPlayback(track, true)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(AudioOutputRoute.SPEAKER, outputs.last().route)
        assertEquals(false, monitor.offloadedPlayback())
        assertEquals(listOf(true), changes)
        val route = requireNotNull(monitor.mediaRoute())
        assertEquals(false, route.inferredFromTypes)
        assertEquals(speaker, route.devices.single())
        val listener = mockingDetails(track).invocations.single { it.method.name == "addOnRoutingChangedListener" }
            .getArgument<AudioRouting.OnRoutingChangedListener>(0)
        for (output in listOf(buds, car, buds)) {
            current = output
            listener.onRoutingChanged(track)
            assertEquals("bluetooth:${output.productName}", outputs.last().deviceKey)
            assertEquals(output, requireNotNull(monitor.mediaRoute()?.devices).single())
            assertEquals(false, changes.last())
        }
        for (type in listOf(AudioDeviceInfo.TYPE_HDMI, AudioDeviceInfo.TYPE_HDMI_ARC, AudioDeviceInfo.TYPE_HDMI_EARC)) {
            for (name in listOf("TV", "Projector", "TV", "HDMI", "HDMI_eARC", android.os.Build.MODEL, "")) {
                current = device(type, name)
                listener.onRoutingChanged(track)
                assertEquals(AudioOutputRoute.HDMI, outputs.last().route)
                val expected = if (name in listOf("TV", "Projector")) "hdmi:$name" else null
                assertEquals(expected, outputs.last().deviceKey)
            }
        }
        assertEquals(listOf(AudioDeviceInfo.TYPE_HDMI_EARC), audioOutputTypesForStreamDevices(0x40001))
        val dac = AudioEffectsOutput.fromProductName(AudioOutputRoute.USB, "Buds")
        monitor.onNativeOutputChanged(dac)
        assertEquals("usb:Buds", outputs.last().deviceKey)
        current = speaker
        listener.onRoutingChanged(track)
        assertEquals(dac, outputs.last())
        monitor.onNativeOutputChanged(null)
        assertEquals(AudioOutputRoute.SPEAKER, outputs.last().route)
        val count = outputs.size
        monitor.onTrackPlayback(track, false)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(count, outputs.size)
        verify(track).removeOnRoutingChangedListener(listener)
        monitor.stop()
        listener.onRoutingChanged(track)
        assertEquals(count, outputs.size)
    }
}
