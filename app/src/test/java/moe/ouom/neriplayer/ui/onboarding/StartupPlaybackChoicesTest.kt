package moe.ouom.neriplayer.ui.onboarding

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.data.settings.SettingsRepository
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class StartupPlaybackChoicesTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun `choosing local music counts at once so the next step asks nothing about accounts`() {
        val repo = SettingsRepository(composeRule.activity)
        lateinit var choices: StartupPlaybackChoices
        composeRule.setContent { choices = StartupPlaybackChoices.remember(repo) }

        composeRule.runOnIdle {
            assertFalse(choices.localOnly)
            choices.changeLocalOnly(true)
            assertTrue("the setting is still being written", choices.localOnly)
            choices.changeLocalOnly(false)
            assertFalse(choices.localOnly)
        }
    }
}
