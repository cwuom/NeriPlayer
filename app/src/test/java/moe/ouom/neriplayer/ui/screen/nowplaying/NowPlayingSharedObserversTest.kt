package moe.ouom.neriplayer.ui.screen.nowplaying

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Headset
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
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.data.model.playback.dlna.DlnaCastState
import moe.ouom.neriplayer.data.model.playback.dlna.DlnaConnectionStatus
import moe.ouom.neriplayer.data.model.playback.dlna.DlnaDevice
import moe.ouom.neriplayer.ui.effect.LocalSystemPowerPressure
import moe.ouom.neriplayer.ui.effect.SystemPowerPressure
import moe.ouom.neriplayer.ui.effect.rememberSystemPowerPressure
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class NowPlayingSharedObserversTest {
    @get:Rule
    val rule = createComposeRule()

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
