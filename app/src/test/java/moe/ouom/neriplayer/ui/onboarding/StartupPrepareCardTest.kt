package moe.ouom.neriplayer.ui.onboarding

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.format.formatFileSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w411dp-h891dp")
class StartupPrepareCardTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val application = ApplicationProvider.getApplicationContext<Application>()
    private var free by mutableStateOf<Long?>(null)
    private var downloads by mutableStateOf(false)
    private var prepares by mutableStateOf(false)

    @Test
    fun `it is recommended only where automatic downloads have room to run`() {
        show()
        composeRule.onNodeWithText(text(AppR.string.onboarding_prepare_desc)).assertIsDisplayed()
        composeRule.runOnIdle { free = 64 * GB }
        composeRule.onNodeWithText(text(AppR.string.onboarding_prepare_space_ample, formatFileSize(64 * GB))).assertIsDisplayed()
        listOf(64 * GB - 1, 32 * GB).forEach { enoughButNotAmple ->
            composeRule.runOnIdle { free = enoughButNotAmple }
            composeRule.onNodeWithText(text(AppR.string.onboarding_prepare_desc)).assertIsDisplayed()
        }
        composeRule.runOnIdle { free = 31 * GB }
        composeRule.onNodeWithText(text(AppR.string.onboarding_prepare_space_low, formatFileSize(31 * GB), 32)).assertIsDisplayed()
    }

    @Test
    fun `both are off until they are switched on one by one`() {
        free = 64 * GB
        show()
        val download = row(CoreCommonR.string.settings_auto_download_favorites).assertIsOff()
        val prepare = row(CoreCommonR.string.settings_auto_prepare).assertIsOff()

        prepare.performClick()
        prepare.assertIsOn()
        download.assertIsOff().performClick()
        composeRule.runOnIdle { assertEquals(true to true, downloads to prepares) }
        prepare.performClick()
        composeRule.runOnIdle { assertEquals(true to false, downloads to prepares) }
    }

    @Test
    fun `it comes after the step that restores favorites`() {
        assertTrue(StartupStep.LearningGuide.ordinal > StartupStep.BackupRestore.ordinal)

        composeRule.setContent { StartupFinishStepBody(summaries = emptyList(), onChoiceClick = {}) }

        composeRule.onNodeWithText(text(AppR.string.onboarding_prepare_title)).assertExists()
        row(CoreCommonR.string.settings_auto_download_favorites).assertIsOff()
        row(CoreCommonR.string.settings_auto_prepare).assertIsOff()
    }

    private fun show() = composeRule.setContent {
        StartupPrepareCard(free, downloads, prepares, onDownloadsChange = { downloads = it }, onPreparesChange = { prepares = it })
    }

    private fun row(title: Int) = composeRule.onNode(isToggleable() and hasText(text(title)))

    private fun text(id: Int, vararg arguments: Any): String = application.getString(id, *arguments)

    private companion object {
        const val GB = 1L shl 30
    }
}
