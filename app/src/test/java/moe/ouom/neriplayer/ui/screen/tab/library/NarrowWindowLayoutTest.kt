package moe.ouom.neriplayer.ui.screen.tab.library

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.ui.component.overlay.DialogMessage
import moe.ouom.neriplayer.ui.component.playback.WaveformSlider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-rUS-w600dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NarrowWindowLayoutTest {
    @get:Rule val rule = createComposeRule()

    @Test
    fun `selection actions wrap below the count instead of squeezing it`() {
        var width by mutableStateOf(520.dp)
        val taps = mutableListOf<String>()
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, fontScale = 1.3f)) {
                MaterialTheme {
                    Box(Modifier.width(width)) {
                        LibrarySelectionHeader(3, false, true, { taps += "exit" }, { taps += "all" }, { taps += "delete" })
                    }
                }
            }
        }
        val resources = ApplicationProvider.getApplicationContext<Application>().resources
        val count = rule.onNodeWithText(resources.getQuantityString(AppR.plurals.common_selected_count, 3, 3))
        val delete = rule.onNodeWithText(resources.getString(CoreCommonR.string.common_delete_selected))
        val roomy = count.getUnclippedBoundsInRoot()
        assertTrue(delete.getUnclippedBoundsInRoot().top < roomy.bottom)

        rule.runOnIdle { width = 320.dp }
        val narrow = count.getUnclippedBoundsInRoot()
        assertEquals(roomy.width.value, narrow.width.value, 1f)
        assertTrue(delete.getUnclippedBoundsInRoot().top >= narrow.bottom)
        delete.performClick()
        rule.onNodeWithText(resources.getString(CoreCommonR.string.action_select_all)).performClick()
        rule.onNodeWithContentDescription(resources.getString(CoreCommonR.string.action_exit_multi_select)).performClick()
        rule.runOnIdle { assertEquals(listOf("delete", "all", "exit"), taps) }
    }

    @Test
    @Config(qualifiers = "fr-rFR-w600dp-h800dp-mdpi")
    fun `a long deselect label never squeezes out the delete button`() {
        val taps = mutableListOf<String>()
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, fontScale = 2f)) {
                MaterialTheme {
                    Box(Modifier.width(300.dp)) {
                        LibrarySelectionHeader(3, true, true, { taps += "exit" }, { taps += "all" }, { taps += "delete" })
                    }
                }
            }
        }
        val resources = ApplicationProvider.getApplicationContext<Application>().resources
        val delete = rule.onNodeWithText(resources.getString(CoreCommonR.string.common_delete_selected))
        val toggle = rule.onNodeWithText(resources.getString(CoreCommonR.string.action_deselect_all))
        assertTrue(delete.getUnclippedBoundsInRoot().run { width >= 48.dp && top >= toggle.getUnclippedBoundsInRoot().bottom })
        delete.performClick()
        rule.runOnIdle { assertEquals(listOf("delete"), taps) }
    }

    @Test
    fun `long dialog messages can be scrolled to the end`() {
        val message = (1..60).joinToString("\n") { "line $it" }
        rule.setContent { MaterialTheme { Box(Modifier.width(200.dp).height(120.dp)) { DialogMessage(message) } } }
        val text = rule.onNodeWithText(message)
        fun scrolled() = text.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
        text.assertIsDisplayed()
        assertEquals(0f, scrolled())
        text.performTouchInput { swipeUp() }
        rule.runOnIdle { assertTrue(scrolled() > 0f) }
    }

    @Test
    fun `a progress bar squeezed to a sliver still draws`() {
        var width by mutableStateOf(200.dp)
        // 播放中的波浪一直在动，自动走时钟会永远等不到空闲
        rule.mainClock.autoAdvance = false
        rule.setContent {
            MaterialTheme { Box(Modifier.width(width)) { WaveformSlider(0.5f, {}, {}, isPlaying = true, durationMs = 200_000L) } }
        }
        for (next in listOf(3.dp, 1.dp, 0.dp)) {
            rule.runOnUiThread { width = next }
            rule.mainClock.advanceTimeBy(64)
        }
    }
}
