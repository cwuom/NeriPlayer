package moe.ouom.neriplayer.ui.screen.tab.settings.component.playback

import android.app.Application
import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsRepository
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class PlaybackLoudnessTuningSettingsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val repository = AutoSettingsRepository(context)
    private val maxBoostTitle = context.getString(CoreCommonR.string.settings_playback_loudness_max_boost)
    private val reduceOnly = context.getString(CoreCommonR.string.settings_playback_loudness_max_boost_reduce_only)
    private val offsetsTitle = context.getString(CoreCommonR.string.settings_playback_loudness_source_offsets)
    private val bilibili = context.getString(CoreCommonR.string.settings_playback_loudness_offset_bilibili)

    @Test
    fun `tuning rows are disabled and do not open dialogs while normalization is off`() {
        setContent(enabled = mutableStateOf(false))

        composeRule.onNodeWithText(maxBoostTitle).assertIsNotEnabled().performClick()
        composeRule.onNodeWithText(offsetsTitle).assertIsNotEnabled().performClick()

        composeRule.onNodeWithText(reduceOnly).assertDoesNotExist()
        composeRule.onNodeWithText(bilibili).assertDoesNotExist()
    }

    @Test
    fun `turning normalization off closes an open tuning dialog`() {
        val enabled = mutableStateOf(true)
        setContent(enabled)

        composeRule.onNodeWithText(offsetsTitle).assertIsEnabled().performClick()
        composeRule.onNodeWithText(bilibili).assertExists()

        enabled.value = false
        composeRule.waitForIdle()

        composeRule.onNodeWithText(bilibili).assertDoesNotExist()
        composeRule.onNodeWithText(offsetsTitle).assertIsNotEnabled()
    }

    private fun setContent(enabled: MutableState<Boolean>) {
        composeRule.setContent {
            val isEnabled by enabled
            MaterialTheme {
                Column {
                    PlaybackLoudnessMaxBoostSetting(
                        repository = repository,
                        enabled = isEnabled,
                        highlightTargetId = null,
                        highlightPulse = 0,
                        onHighlightFinished = null
                    )
                    PlaybackLoudnessSourceOffsetsSetting(
                        repository = repository,
                        enabled = isEnabled,
                        highlightTargetId = null,
                        highlightPulse = 0,
                        onHighlightFinished = null
                    )
                }
            }
        }
    }
}
