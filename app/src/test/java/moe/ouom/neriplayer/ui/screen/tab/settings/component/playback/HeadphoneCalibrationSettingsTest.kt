package moe.ouom.neriplayer.ui.screen.tab.settings.component.playback

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.player.spatial.calibration.HeadphoneImport
import moe.ouom.neriplayer.core.player.spatial.calibration.HeadphoneStatus
import moe.ouom.neriplayer.ui.screen.calibration.sampleHeadphones
import moe.ouom.neriplayer.ui.screen.calibration.sampleProfile
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w411dp-h900dp")
class HeadphoneCalibrationSettingsTest {
    @get:Rule
    val rule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private var headphones by mutableStateOf<HeadphoneStatus?>(null)
    private val done = mutableListOf<String>()

    private fun text(id: Int, vararg with: Any) = context.getString(id, *with)

    @Test
    fun `what can be done follows the headphones`() {
        rule.setContent {
            MaterialTheme {
                Column {
                    HeadphoneCalibrationSection(
                        headphones,
                        HeadphoneCalibrationSettingsActions({ done += "calibrate" }, { done += "export" }, { done += "import" }, { done += "remove" })
                    )
                }
            }
        }
        rule.onNodeWithText(text(CoreCommonR.string.headphone_calibration_desc)).assertExists()
        headphones = sampleHeadphones()
        rule.onNodeWithText(text(CoreCommonR.string.headphone_not_calibrated, "OPPO Enco X3")).assertExists()
        rule.onAllNodesWithText(text(CoreCommonR.string.settings_backup_action_export)).assertCountEquals(0)
        rule.onNodeWithText(text(CoreCommonR.string.calibration_now)).performClick()
        rule.onNodeWithText(text(CoreCommonR.string.settings_backup_action_import)).performClick()
        headphones = sampleHeadphones(title = "AirPods Pro", borrowed = sampleProfile())
        rule.onNodeWithText(text(CoreCommonR.string.headphone_borrowed, "AirPods Pro", "OPPO Enco X3")).assertExists()
        rule.onAllNodesWithText(text(CoreCommonR.string.action_delete)).assertCountEquals(0)
        headphones = sampleHeadphones(calibrated = true)
        rule.onNodeWithText(text(CoreCommonR.string.headphone_calibrated, "OPPO Enco X3")).assertExists()
        rule.onNodeWithText(text(CoreCommonR.string.settings_backup_action_export)).performClick()
        rule.onNodeWithText(text(CoreCommonR.string.action_delete)).performClick()
        // 删除要再确认一次
        assertEquals(listOf("calibrate", "import", "export"), done)
        rule.onAllNodesWithText(text(CoreCommonR.string.action_delete)).onLast().performClick()
        assertEquals("remove", done.last())
    }

    @Test
    fun `file names are safe and answers differ`() {
        assertEquals("NeriPlayer-OPPO Enco X3.json", profileFileName("OPPO Enco X3"))
        assertEquals("NeriPlayer-a_b_c_.json", profileFileName("a/b:c\n"))
        assertEquals(HeadphoneImport.entries.size, HeadphoneImport.entries.map { it.message }.toSet().size)
    }
}
