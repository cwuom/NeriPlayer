package moe.ouom.neriplayer.ui.bigscreen.settings

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.network.proxy.GitHubProxy
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w960dp-h540dp-land")
class BigGitHubProxyAddressTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val saved = mutableListOf<String>()

    @Test
    fun `a domain is enough and is saved as a full address`() {
        rule.setContent { BigGitHubProxyAddressForm("mirror.example", onSave = saved::add) }
        rule.onNodeWithText(hint()).assertDoesNotExist()

        confirm()

        assertEquals(listOf("https://mirror.example/"), saved)
    }

    @Test
    fun `an address without https is explained and not saved`() {
        rule.setContent { BigGitHubProxyAddressForm("http://mirror.example/", onSave = saved::add) }

        confirm()

        rule.onNodeWithText(hint()).assertExists()
        assertEquals(emptyList<String>(), saved)
    }

    private fun confirm() {
        rule.onNodeWithText(rule.activity.getString(CoreCommonR.string.action_confirm)).performClick()
        rule.waitForIdle()
    }

    private fun hint() = rule.activity.getString(R.string.github_proxy_address_hint, GitHubProxy.builtIn.first().prefix.toString())
}
