package moe.ouom.neriplayer.ui.screen.debug

import android.app.Application
import android.content.ClipboardManager
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CompletableDeferred
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.core.player.spatial.probe.SpatialSpeed
import moe.ouom.neriplayer.core.player.spatial.probe.SpatialStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w411dp-h891dp-xhdpi")
class SpatialAudioDebugScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val application = ApplicationProvider.getApplicationContext<Application>()
    private var circling by mutableStateOf(false)
    private var found = true
    private var gate = CompletableDeferred<Unit>()

    @Test
    fun `the circle says why nothing is heard`() {
        show()
        composeRule.onNodeWithText(text(R.string.debug_spatial_circle)).performScrollTo().performClick()
        assertTrue(circling)
        composeRule.onNodeWithText(text(R.string.debug_spatial_circle_silent)).assertExists()
    }

    @Test
    fun `results appear one by one and can be copied`() {
        show()
        val start = composeRule.onNodeWithText(text(R.string.debug_spatial_speed_start)).performScrollTo()
        start.performClick()
        composeRule.onNode(hasText(text(R.string.debug_spatial_step_placement, 2), substring = true)).assertExists()
        composeRule.onNodeWithText(text(R.string.debug_spatial_speed_running)).assertIsNotEnabled()

        composeRule.runOnIdle { gate.complete(Unit) }
        start.assertIsEnabled()
        val failed = text(R.string.debug_spatial_step_failed, text(R.string.debug_spatial_step_placement, 4))
        composeRule.onNode(hasText(failed, substring = true)).assertExists()
        composeRule.onNodeWithText(text(R.string.debug_usb_exclusive_copy_report)).performScrollTo().performClick()
        val clip = (application.getSystemService(Application.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip
        val fast = text(R.string.debug_spatial_step_result, text(R.string.debug_spatial_step_placement, 2), "4.00", 50)
        assertEquals("$fast\n$failed", clip?.getItemAt(0)?.text.toString())
    }

    @Test
    fun `without a song it says so`() {
        found = false
        gate.complete(Unit)
        show()
        composeRule.onNodeWithText(text(R.string.debug_spatial_speed_start)).performScrollTo().performClick()
        composeRule.onNodeWithText(text(R.string.debug_spatial_speed_no_song)).assertExists()
    }

    private fun text(id: Int, vararg values: Any) = application.getString(id, *values)

    private fun show() = composeRule.setContent {
        MaterialTheme {
            SpatialAudioDebugContent(status = null, circling = circling, seat = 0, onCirclingChange = { circling = it }, export = { TakesResult.SAVED }) { report ->
                if (found) report(SpatialSpeed(SpatialStep.PLACEMENT, 2, 200.0, 4.0))
                gate.await()
                if (found) report(SpatialSpeed(SpatialStep.PLACEMENT, 4, 200.0, null))
                found
            }
        }
    }
}
