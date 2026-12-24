package moe.ouom.neriplayer.ui.component.settings

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.common.locale.LanguageManager
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [32], application = Application::class)
class LanguageSettingItemTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val previousLanguage = LanguageManager.getCurrentLanguage(context)

    @After
    fun restoreLanguage() = LanguageManager.setLanguage(context, previousLanguage)

    @Test
    fun `a language chosen elsewhere shows up on an open page`() {
        LanguageManager.setLanguage(context, LanguageManager.Language.ENGLISH)
        composeRule.setContent { MaterialTheme { LanguageSettingItem() } }
        composeRule.onNodeWithText("English").assertIsDisplayed()

        composeRule.runOnIdle { LanguageManager.setLanguage(context, LanguageManager.Language.JAPANESE) }

        composeRule.onNodeWithText("日本語").assertIsDisplayed()
    }
}
