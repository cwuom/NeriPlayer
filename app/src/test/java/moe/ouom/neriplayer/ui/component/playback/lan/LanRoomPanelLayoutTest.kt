package moe.ouom.neriplayer.ui.component.playback.lan

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import moe.ouom.neriplayer.common.R
import moe.ouom.neriplayer.data.model.lan.LanDiscoveredRoom
import moe.ouom.neriplayer.data.model.lan.LanMember
import moe.ouom.neriplayer.data.model.lan.LanPlayback
import moe.ouom.neriplayer.data.model.lan.LanRoom
import moe.ouom.neriplayer.data.model.lan.LanSessionState
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.lanltw.discovery.LanDiscovery
import moe.ouom.neriplayer.lanltw.session.LanSessionManager
import moe.ouom.neriplayer.ui.theme.NeriTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockingDetails
import org.mockito.Mockito.`when`
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "zh-rCN-w412dp-h860dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LanRoomPanelLayoutTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun materialLightShowsWaitingDevicesAndKeepsAdvancedSettingsCollapsed() = verify(UiStyle.Material, false)
    @Test fun materialDarkShowsWaitingDevicesAndKeepsAdvancedSettingsCollapsed() = verify(UiStyle.Material, true)
    @Test fun cleanLightShowsWaitingDevicesAndKeepsAdvancedSettingsCollapsed() = verify(UiStyle.Clean, false)
    @Test fun cleanDarkShowsWaitingDevicesAndKeepsAdvancedSettingsCollapsed() = verify(UiStyle.Clean, true)

    @Test fun materialPermissionsAndAdvancedSectionsAnimateInBothDirections() = verifySectionAnimations(UiStyle.Material)
    @Test fun cleanPermissionsAndAdvancedSectionsAnimateInBothDirections() = verifySectionAnimations(UiStyle.Clean)

    private fun verifySectionAnimations(style: UiStyle) {
        val manager = mock(LanSessionManager::class.java)
        val room = LanRoom("room", "Room", listOf(LanMember("host", "Host", host = true)))
        val state = LanSessionState(phase = "CONNECTED", room = room, selfId = "host", hosting = true, synced = true)
        compose.setContent {
            NeriTheme(false, false, false, "6750A4", uiStyle = style, animateColors = false) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Box(Modifier.testTag("room-panel")) { LanRoomPanelContent(manager, state) }
                }
            }
        }
        fun panelHeight() = compose.onNodeWithTag("room-panel").getUnclippedBoundsInRoot().let { (it.bottom - it.top).value }
        for (title in listOf(R.string.lan_permissions, R.string.lan_advanced)) {
            val header = compose.onNodeWithText(compose.activity.getString(title))
            header.performScrollTo()
            val collapsed = panelHeight()
            compose.mainClock.autoAdvance = false
            try {
                header.performClick()
                compose.mainClock.advanceTimeBy(96)
                val expanding = panelHeight()
                compose.mainClock.advanceTimeBy(400)
                val expanded = panelHeight()
                assertTrue("the section should pass through an intermediate height while expanding", expanding > collapsed && expanding < expanded)
                header.performClick()
                compose.mainClock.advanceTimeBy(96)
                val collapsing = panelHeight()
                compose.mainClock.advanceTimeBy(400)
                assertTrue("the section should pass through an intermediate height while collapsing", collapsing > collapsed && collapsing < expanded)
                assertEquals(collapsed, panelHeight(), 1f)
            } finally {
                compose.mainClock.autoAdvance = true
            }
        }
    }

    private fun verify(style: UiStyle, dark: Boolean) {
        val manager = mock(LanSessionManager::class.java)
        val members = listOf(
            LanMember("host", "我的手机", host = true, ready = true, outputReady = true),
            LanMember("guest", "朋友的手机", ready = true)
        )
        val track = ListenTogetherTrack("local:fixture", "local", "fixture", name = "一起听喜欢的歌", artist = "分享此刻的音乐")
        val room = LanRoom("room", "周末一起听", members,
            playback = LanPlayback(track, preparing = true, playAfterPreparation = true))
        val state = mutableStateOf(LanSessionState(phase = "CONNECTED", room = room, selfId = "host",
            hosting = true, synced = true, preparing = true, nudgeMs = 20))
        compose.setContent {
            NeriTheme(false, dark, false, "6750A4", uiStyle = style, animateColors = false) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
                        LanRoomPanelContent(manager, state.value)
                    }
                }
            }
        }
        val app = compose.activity
        compose.onNodeWithText(app.getString(R.string.lan_output_ready_count, 1, 2)).assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.lan_waiting_for_members, "朋友的手机")).assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.lan_nudge)).assertDoesNotExist()
        capture(style, dark, "waiting")
        compose.runOnIdle {
            state.value = state.value.copy(preparing = false, room = room.copy(
                playback = room.playback.copy(preparing = false, playAfterPreparation = false, playing = true),
                members = members.map { it.copy(outputReady = true) }))
        }
        compose.onNodeWithText(app.getString(R.string.lan_waiting_for_members, "朋友的手机")).assertDoesNotExist()
        capture(style, dark, "playing")
        compose.onNodeWithText(app.getString(R.string.lan_advanced)).performScrollTo().performClick()
        compose.onNodeWithText(app.getString(R.string.lan_nudge)).performScrollTo().assertIsDisplayed()
    }

    @Test fun refreshRestartsDiscoveryEvenWhenNoRoomsAreVisible() =
        assertEquals(listOf("stop", "discover"), callsAfterRefresh(LanSessionState()))

    @Test fun refreshDropsTheNoticeOfAFailedSearch() =
        assertEquals(listOf("stop", "clearError", "discover"), callsAfterRefresh(LanSessionState(error = "DISCOVERY")))

    @Test fun refreshKeepsErrorsThatAreNotAboutTheSearch() =
        assertEquals(listOf("stop", "discover"), callsAfterRefresh(LanSessionState(error = "NETWORK")))

    private fun callsAfterRefresh(state: LanSessionState): List<String> {
        val manager = mock(LanSessionManager::class.java)
        val discovery = mock(LanDiscovery::class.java)
        `when`(manager.discovery).thenReturn(discovery)
        `when`(manager.state).thenReturn(MutableStateFlow(state))
        `when`(discovery.nearby).thenReturn(MutableStateFlow(emptyList<LanDiscoveredRoom>()))
        compose.setContent {
            NeriTheme(false, false, false, "6750A4", uiStyle = UiStyle.Material, animateColors = false) {
                Surface {
                    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
                        LanRoomPanelContent(manager, state)
                    }
                }
            }
        }
        val refresh = compose.onNodeWithContentDescription(compose.activity.getString(R.string.action_refresh))
        refresh.performScrollTo().assertIsDisplayed()
        capture(UiStyle.Material, false, listOfNotNull("nearby", state.error?.lowercase()).joinToString("-"))
        refresh.performClick()
        return compose.runOnIdle {
            listOf(manager, discovery).flatMap { mockingDetails(it).invocations }.sortedBy { it.sequenceNumber }
                .map { it.method.name }.filter { it in setOf("clearError", "stop", "discover") }
        }
    }

    private fun capture(style: UiStyle, dark: Boolean, phase: String) {
        val path = System.getenv("NERIPLAYER_LAN_SCREENSHOT_DIR") ?: return
        val directory = File(path).apply { mkdirs() }
        val bitmap = compose.runOnIdle {
            val view = compose.activity.window.decorView
            Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
        }
        File(directory, "lan-${style.name.lowercase()}-${if (dark) "dark" else "light"}-$phase.png").outputStream().use {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        bitmap.recycle()
    }
}
