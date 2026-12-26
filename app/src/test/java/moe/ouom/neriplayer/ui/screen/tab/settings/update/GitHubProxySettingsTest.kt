package moe.ouom.neriplayer.ui.screen.tab.settings.update

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.MutableStateFlow
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.update.AppUpdateError
import moe.ouom.neriplayer.core.update.AppUpdateState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h1600dp")
class GitHubProxySettingsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val calls = mutableListOf<String>()

    @Test
    fun `the question names the third parties before anything is turned on`() {
        setContent { GitHubProxyConsentDialog("", onEnable = { calls += "on" }, onDismiss = { calls += "off" }) }

        composeRule.onNodeWithText(
            text(R.string.github_proxy_consent_third_party, "gh-proxy.com, gh-proxy.org, ghproxy.net")
        ).assertExists()
        composeRule.onNodeWithText(text(CoreCommonR.string.action_cancel)).performClick()
        composeRule.onNodeWithText(text(R.string.github_proxy_consent_confirm)).performClick()

        assertEquals(listOf("off", "on"), calls)
    }

    @Test
    fun `the question names a custom proxy instead of the built in ones`() {
        setContent { GitHubProxyConsentDialog("mirror.example", onEnable = {}, onDismiss = {}) }

        composeRule.onNodeWithText(text(R.string.github_proxy_consent_third_party, "mirror.example")).assertExists()
    }

    @Test
    fun `the switch asks first and the address opens only while the proxy is on`() {
        var enabled by mutableStateOf(false)
        setContent {
            GitHubProxySettings(
                enabled = enabled,
                address = "",
                onEnable = { calls += "ask" },
                onDisable = { calls += "disable" },
                onAddressChange = { calls += "address:$it" }
            )
        }
        val switch = text(CoreCommonR.string.settings_app_update_github_proxy)
        val address = text(CoreCommonR.string.settings_app_update_github_proxy_address)

        composeRule.onNodeWithText(address).performClick()
        composeRule.onNodeWithText(text(R.string.github_proxy_address_custom)).assertDoesNotExist()
        composeRule.onNodeWithText(switch).performClick()
        composeRule.runOnIdle { enabled = true }
        composeRule.onNodeWithText(switch).performClick()
        assertEquals(listOf("ask", "disable"), calls)

        composeRule.onNodeWithText(address).performClick()
        composeRule.onNodeWithText(text(R.string.github_proxy_address_custom)).performClick()
        composeRule.onNode(hasSetTextAction()).performTextInput("mirror.example/gh")
        composeRule.onNodeWithText(text(CoreCommonR.string.action_confirm)).performClick()
        assertEquals("address:https://mirror.example/gh/", calls.last())
        composeRule.onNodeWithText(text(R.string.github_proxy_address_custom)).assertDoesNotExist()
    }

    @Test
    fun `an unusable address cannot be saved and automatic clears it`() {
        setContent { GitHubProxyAddressDialog("https://mirror.example/", onDismiss = {}, onSave = { calls += "save:$it" }) }
        val confirm = composeRule.onNodeWithText(text(CoreCommonR.string.action_confirm))

        composeRule.onNode(hasSetTextAction()).performTextReplacement("http://mirror.example")
        confirm.assertIsNotEnabled()
        composeRule.onNodeWithText(text(R.string.github_proxy_address_automatic)).performClick()
        confirm.assertIsEnabled().performClick()

        assertEquals(listOf("save:"), calls)
    }

    @Test
    fun `only a new blocked failure on this page brings up the question, once`() {
        val states = MutableStateFlow<AppUpdateState>(AppUpdateState.Failed(AppUpdateError.Network))
        setContent { GitHubBlockedEffect(states, proxyEnabled = false) { calls += "blocked" } }
        composeRule.runOnIdle { assertEquals(emptyList<String>(), calls) }

        publish(states, AppUpdateState.Failed(AppUpdateError.Offline))
        assertEquals(emptyList<String>(), calls)
        publish(states, AppUpdateState.Failed(AppUpdateError.RateLimited))
        assertEquals(listOf("blocked"), calls)
        publish(states, AppUpdateState.Checking)
        publish(states, AppUpdateState.Failed(AppUpdateError.Network))
        assertEquals(listOf("blocked"), calls)
    }

    @Test
    fun `nothing is asked while the proxy is on or its state is still loading`() {
        var enabled by mutableStateOf<Boolean?>(null)
        val states = MutableStateFlow<AppUpdateState>(AppUpdateState.Idle)
        setContent { GitHubBlockedEffect(states, enabled) { calls += "blocked" } }

        publish(states, AppUpdateState.Failed(AppUpdateError.Network))
        composeRule.runOnIdle { enabled = true }
        publish(states, AppUpdateState.Failed(AppUpdateError.RateLimited))

        assertEquals(emptyList<String>(), calls)
    }

    private fun publish(states: MutableStateFlow<AppUpdateState>, state: AppUpdateState) {
        composeRule.runOnIdle { states.value = state }
        composeRule.waitForIdle()
    }

    private fun setContent(content: @Composable () -> Unit) {
        composeRule.setContent { MaterialTheme { Column { content() } } }
    }

    private fun text(id: Int, vararg args: Any): String = context.getString(id, *args)
}
