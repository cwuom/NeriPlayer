package moe.ouom.neriplayer.ui.screen.tab.settings.component.playback

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.player.spatial.calibration.CalibrationCurve
import moe.ouom.neriplayer.core.player.spatial.calibration.HeadphoneImport
import moe.ouom.neriplayer.core.player.spatial.calibration.HeadphoneStatus
import moe.ouom.neriplayer.data.model.playback.spatial.HeadphoneProfile
import moe.ouom.neriplayer.ui.screen.calibration.SavedCalibrationActions
import moe.ouom.neriplayer.ui.screen.calibration.SavedCalibrations
import moe.ouom.neriplayer.ui.screen.calibration.profileFileName
import moe.ouom.neriplayer.ui.screen.calibration.sampleHeadphones
import moe.ouom.neriplayer.ui.screen.calibration.sampleProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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
    fun `what it says follows the headphones`() {
        rule.setContent {
            MaterialTheme { Column { HeadphoneCalibrationSection(headphones, { done += "calibrate" }, { done += "import" }) } }
        }
        rule.onNodeWithText(text(CoreCommonR.string.headphone_calibration_desc)).assertExists()
        headphones = sampleHeadphones()
        rule.onNodeWithText(text(CoreCommonR.string.headphone_not_calibrated, "OPPO Enco X3")).assertExists()
        rule.onNodeWithText(text(CoreCommonR.string.calibration_now)).performClick()
        rule.onNodeWithText(text(CoreCommonR.string.settings_backup_action_import)).performClick()
        headphones = sampleHeadphones(title = "AirPods Pro", borrowed = sampleProfile())
        rule.onNodeWithText(text(CoreCommonR.string.headphone_borrowed, "AirPods Pro", "OPPO Enco X3")).assertExists()
        headphones = sampleHeadphones(calibrated = true)
        rule.onNodeWithText(text(CoreCommonR.string.headphone_calibrated, "OPPO Enco X3")).assertExists()
        rule.onNodeWithText(text(CoreCommonR.string.calibration_again)).performClick()
        assertEquals(listOf("calibrate", "import", "calibrate"), done)
    }

    /** 列表不看现在接着哪副耳机 */
    @Test
    fun `every saved result can be opened, exported and deleted`() {
        var saved by mutableStateOf(emptyList<HeadphoneProfile>())
        val checked = List(CalibrationCurve.POINTS) { 0.5f }
        rule.setContent {
            MaterialTheme {
                Column { SavedCalibrations(saved, SavedCalibrationActions({ profile, title -> done += "export ${profile.headphones} as $title" }, { done += "remove ${it.headphones}"; saved = saved - it })) }
            }
        }
        rule.onAllNodesWithText(text(CoreCommonR.string.calibration_saved)).assertCountEquals(0)
        saved = listOf(sampleProfile("AirPods Pro").copy(checked = checked), sampleProfile("wired"))
        rule.onNodeWithText(text(CoreCommonR.string.calibration_saved)).assertExists()
        rule.onAllNodesWithText("→", substring = true).assertCountEquals(1)
        val wired = text(CoreCommonR.string.device_wired_headset)
        rule.onNodeWithText(wired).performClick()
        rule.onNodeWithText(text(CoreCommonR.string.settings_backup_action_export)).performClick()
        rule.onNodeWithText(text(CoreCommonR.string.action_close)).performClick()
        rule.onNodeWithText("AirPods Pro").performClick()
        val bin = rule.onNodeWithContentDescription(text(CoreCommonR.string.action_delete))
        assertTrue("删除不能挨着关闭", bin.getBoundsInRoot().bottom < rule.onNodeWithText(text(CoreCommonR.string.action_close)).getBoundsInRoot().top - 100.dp)
        bin.performClick()
        // 删除要再确认一次
        rule.onNodeWithText(text(CoreCommonR.string.headphone_calibration_remove)).assertExists()
        rule.onNodeWithText(text(CoreCommonR.string.action_cancel)).performClick()
        bin.performClick()
        assertEquals(listOf("export wired as $wired"), done)
        rule.onNodeWithText(text(CoreCommonR.string.action_delete)).performClick()
        assertEquals("remove AirPods Pro", done.last())
        rule.onAllNodesWithText("AirPods Pro").assertCountEquals(0)
        rule.onNodeWithText(wired).assertExists()
    }

    @Test
    fun `file names are safe and answers differ`() {
        assertEquals("NeriPlayer-OPPO Enco X3.json", profileFileName("OPPO Enco X3"))
        assertEquals("NeriPlayer-a_b_c_.json", profileFileName("a/b:c\n"))
        assertEquals(HeadphoneImport.entries.size, HeadphoneImport.entries.map { it.message }.toSet().size)
    }
}
