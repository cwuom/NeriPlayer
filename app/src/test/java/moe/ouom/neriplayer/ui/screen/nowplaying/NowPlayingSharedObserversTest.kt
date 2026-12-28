package moe.ouom.neriplayer.ui.screen.nowplaying

import android.app.Application
import android.media.AudioDeviceInfo
import android.media.AudioManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Headset
import androidx.compose.material.icons.filled.SpeakerGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.layout
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.playback.dlna.DlnaCastState
import moe.ouom.neriplayer.data.model.playback.dlna.DlnaConnectionStatus
import moe.ouom.neriplayer.data.model.playback.dlna.DlnaDevice
import moe.ouom.neriplayer.data.model.playback.effects.AudioEffectsOutput
import moe.ouom.neriplayer.data.model.playback.effects.AudioOutputRoute
import moe.ouom.neriplayer.ui.effect.LocalSystemPowerPressure
import moe.ouom.neriplayer.ui.effect.SystemPowerPressure
import moe.ouom.neriplayer.ui.effect.rememberSystemPowerPressure
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class NowPlayingSharedObserversTest {
    @get:Rule
    val rule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Application>()

    private fun device(type: Int, name: String) = mock(AudioDeviceInfo::class.java).also {
        `when`(it.type).thenReturn(type)
        `when`(it.productName).thenReturn(name)
    }

    @Test
    fun `USB and LE audio are named before the player has a route`() {
        val manager = mock(AudioManager::class.java)
        for (type in listOf(AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE,
            AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_HEARING_AID, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)) {
            val headphones = device(type, "Headphones")
            `when`(manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)).thenReturn(arrayOf(headphones))
            assertEquals("Headphones" to Icons.Default.Headset, getCurrentAudioDevice(manager, context))
        }
    }

    @Test
    fun `the media route wins over connected devices and ambiguous names are ignored`() {
        val usb = device(AudioDeviceInfo.TYPE_USB_HEADSET, "DAC")
        val ble = device(AudioDeviceInfo.TYPE_BLE_HEADSET, "LE buds")
        val classic = device(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, "Car")
        fun output(route: AudioOutputRoute, name: String? = null) =
            localAudioDevice(context, AudioEffectsOutput(route, name), arrayOf(classic, ble, usb))

        assertEquals("DAC" to Icons.Default.Headset, output(AudioOutputRoute.USB))
        assertEquals("LE buds" to Icons.Default.Headset, output(AudioOutputRoute.BLUETOOTH, "LE buds"))
        assertEquals("Receiver" to Icons.Default.SpeakerGroup, output(AudioOutputRoute.HDMI, "Receiver"))
        assertEquals(context.getString(CoreCommonR.string.nowplaying_phone_speaker) to Icons.Default.SpeakerGroup,
            output(AudioOutputRoute.SPEAKER))
        assertEquals(context.getString(CoreCommonR.string.nowplaying_bluetooth_device), output(AudioOutputRoute.BLUETOOTH).first)
        assertEquals(context.getString(CoreCommonR.string.nowplaying_wired_headset), output(AudioOutputRoute.WIRED).first)
        assertEquals(context.getString(CoreCommonR.string.device_external_audio), output(AudioOutputRoute.OTHER).first)
        assertEquals(context.getString(R.string.audio_effects_route_hdmi), output(AudioOutputRoute.HDMI).first)
    }

    @Test
    fun `restricted names retain the routed category and headset icon`() {
        val manager = mock(AudioManager::class.java)
        `when`(manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)).thenThrow(SecurityException())
        assertEquals(context.getString(CoreCommonR.string.nowplaying_phone_speaker), getCurrentAudioDevice(manager, context).first)
        val headset = device(AudioDeviceInfo.TYPE_BLE_HEADSET, "")
        `when`(headset.productName).thenThrow(SecurityException())
        val bluetooth = localAudioDevice(context, AudioEffectsOutput(AudioOutputRoute.BLUETOOTH), arrayOf(headset))
        assertEquals(context.getString(CoreCommonR.string.nowplaying_bluetooth_device) to Icons.Default.Headset, bluetooth)
        val usb = localAudioDevice(context, AudioEffectsOutput(AudioOutputRoute.USB, " "), emptyArray())
        assertEquals(context.getString(CoreCommonR.string.device_usb_audio) to Icons.Default.Headset, usb)
    }

    @Test
    fun `casting progress does not invalidate the host and renderer changes are visible`() {
        val remote = DlnaDevice("uuid:room", "Room", "http://192.0.2.1/desc", "192.0.2.1")
        val cast = mutableStateOf(
            DlnaCastState(activeDevice = remote, connectionStatus = DlnaConnectionStatus.CONNECTED)
        )
        val outputs = mutableListOf<Pair<String, Boolean>>()
        rule.setContent {
            val output = rememberDisplayedAudioDeviceInfo("Local" to Icons.Default.Headset, cast)
            SideEffect { outputs += output.device.first to output.isCastingActive }
        }
        rule.runOnIdle { cast.value = cast.value.copy(remotePositionMs = 900L, remoteVolume = 40) }
        rule.runOnIdle {
            assertEquals(listOf("Room" to true), outputs)
            cast.value = cast.value.copy(activeDevice = remote.copy(friendlyName = "Office"))
        }
        rule.runOnIdle { cast.value = DlnaCastState() }
        rule.runOnIdle {
            assertEquals(listOf("Room" to true, "Office" to true, "Local" to false), outputs)
        }
    }

    @Test
    fun `switching local devices and cast sessions detaches the old route`() {
        val retired = mutableStateOf(DlnaCastState())
        val active = mutableStateOf(DlnaCastState())
        var cast by mutableStateOf(retired)
        var local by mutableStateOf("Speaker" to Icons.Default.Headset)
        val outputs = mutableListOf<Pair<String, Boolean>>()
        rule.setContent {
            OutputRoute(local, cast) { outputs += it.device.first to it.isCastingActive }
        }
        rule.runOnIdle { local = "Wired" to Icons.Default.Headset }
        val remote = DlnaDevice("uuid:room", "Room", "http://192.0.2.1/desc", "192.0.2.1")
        val connected = DlnaCastState(activeDevice = remote, connectionStatus = DlnaConnectionStatus.CONNECTED)
        rule.runOnIdle { retired.value = connected }
        rule.runOnIdle { cast = active }
        rule.runOnIdle { retired.value = DlnaCastState() }
        rule.runOnIdle {
            assertEquals(listOf("Speaker" to false, "Wired" to false, "Room" to true, "Wired" to false), outputs)
            active.value = connected
        }
        rule.runOnIdle { assertEquals("Room" to true, outputs.last()) }
    }

    @Composable
    private fun OutputRoute(
        local: Pair<String, ImageVector>,
        cast: State<DlnaCastState>,
        publish: (NowPlayingAudioOutput) -> Unit
    ) {
        val output = rememberDisplayedAudioDeviceInfo(local, cast)
        SideEffect { publish(output) }
    }

    @Test
    fun `only a change in scrollability invalidates portrait controls after layout`() {
        var height by mutableStateOf(48.dp)
        val enabled = mutableListOf<Boolean>()
        rule.setContent {
            val scroll = rememberScrollState()
            val overflow = rememberHasMeasuredPortraitOverflow(scroll)
            SideEffect { enabled += overflow }
            Box(Modifier.height(96.dp).verticalScroll(scroll, enabled = overflow)) {
                Box(Modifier.layout { _, _ -> layout(1, height.roundToPx()) {} })
            }
        }
        rule.runOnIdle {
            assertEquals(listOf(false), enabled)
            height = 128.dp
        }
        rule.runOnIdle { height = 160.dp }
        rule.runOnIdle { height = 48.dp }
        rule.runOnIdle { assertEquals(listOf(false, true, false), enabled) }
    }

    @Test
    fun `overlapping pages use the host output route and follow power changes`() {
        var device by mutableStateOf("Headset")
        var pressure by mutableStateOf(SystemPowerPressure(false, true))
        val pages = mutableMapOf<Int, Pair<String, SystemPowerPressure>>()
        rule.setContent {
            CompositionLocalProvider(
                LocalNowPlayingAudioDevice provides NowPlayingAudioOutput(device to Icons.Default.Headset, false),
                LocalSystemPowerPressure provides pressure
            ) {
                repeat(2) { page ->
                    val output = rememberAudioDeviceInfo()
                    val power = rememberSystemPowerPressure()
                    SideEffect { pages[page] = output.first to power }
                }
            }
        }
        rule.runOnIdle {
            assertEquals(listOf(device to pressure, device to pressure), pages.values.toList())
            device = "Speaker"
            pressure = SystemPowerPressure(true, false)
        }
        rule.runOnIdle {
            assertEquals(listOf(device to pressure, device to pressure), pages.values.toList())
        }
    }
}
