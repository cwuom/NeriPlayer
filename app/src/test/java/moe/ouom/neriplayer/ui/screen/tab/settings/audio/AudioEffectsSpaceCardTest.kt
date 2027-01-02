package moe.ouom.neriplayer.ui.screen.tab.settings.audio

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertAll
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isNotEnabled
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.data.model.playback.effects.AudioEffectsSound
import moe.ouom.neriplayer.data.model.playback.effects.AudioOutputRoute
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-w420dp-h2400dp-mdpi")
class AudioEffectsSpaceCardTest {
    @get:Rule val rule = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val sliders = SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)
    private var replaced by mutableStateOf(false)

    @Test
    fun theSlidersPauseWithAReasonWhileMonoAndSwapStayUsable() {
        val editor = AudioEffectsEditor(AudioOutputRoute.BLUETOOTH, update = {}, changeSpeed = { _, _ -> })
        rule.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    AudioEffectsSpaceCard(AudioEffectsSound(stereoWidth = 1.4f, reverb = 0.3f), editor, replaced)
                }
            }
        }
        val reason = rule.onNodeWithText(context.getString(R.string.audio_effects_space_replaced))
        assertTrue(rule.onAllNodes(sliders).fetchSemanticsNodes().size >= 5)
        rule.onAllNodes(sliders).assertAll(isEnabled())
        reason.assertDoesNotExist()

        rule.runOnIdle { replaced = true }

        reason.assertExists()
        rule.onAllNodes(sliders).assertAll(isNotEnabled())
        rule.onAllNodes(isToggleable()).assertAll(isEnabled())
    }
}
