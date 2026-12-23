package moe.ouom.neriplayer.ui.screen.tab.settings.auth

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryTab
import moe.ouom.neriplayer.ui.screen.tab.settings.page.buildSettingsSearchEntries
import moe.ouom.neriplayer.ui.settings.LocalSettingsHighlight
import moe.ouom.neriplayer.ui.settings.SettingsHighlight
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(sdk = [32], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RegionalAccountCardsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val netease = SettingsAccountCardUiState(SettingsAccountPlatform.Netease)
    private val bilibili = SettingsAccountCardUiState(SettingsAccountPlatform.Bilibili)
    private val youtube = SettingsAccountCardUiState(SettingsAccountPlatform.YouTube)
    private val accounts = listOf(netease, bilibili, youtube)

    @Test
    fun `mainland users keep every platform in the original order`() {
        assertEquals(RegionalAccountGroups(accounts, emptyList()), accounts.groupedForRegion(international = false))
    }

    @Test
    fun `international users see YouTube and signed in platforms first`() {
        assertEquals(
            RegionalAccountGroups(listOf(youtube), listOf(netease, bilibili)),
            accounts.groupedForRegion(international = true)
        )
        val signedIn = bilibili.copy(hasSavedAuthorization = true)
        assertEquals(
            RegionalAccountGroups(listOf(youtube, signedIn), listOf(netease)),
            listOf(netease, signedIn, youtube).groupedForRegion(international = true)
        )
    }

    @Test
    fun `more platforms open on demand`() {
        composeRule.setContent {
            MaterialTheme {
                RegionalAccountCards(accounts, international = true, onLogin = {}, onManageSaved = {})
            }
        }

        composeRule.onNodeWithTag("settingsAccountMoreCards").assertDoesNotExist()
        composeRule.onNodeWithTag("settingsAccountMorePlatforms").performClick()
        composeRule.onNodeWithTag("settingsAccountMoreCards").assertIsDisplayed()
    }

    @Test
    fun `cards opened by settings search stay open after the highlight ends`() {
        var highlight by mutableStateOf(SettingsHighlight(targetId = "manual:netease_login", pulse = 1))
        composeRule.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalSettingsHighlight provides highlight) {
                    RegionalAccountCards(accounts, international = true, onLogin = {}, onManageSaved = {})
                }
            }
        }
        composeRule.onNodeWithTag("settingsAccountMoreCards").assertIsDisplayed()

        highlight = SettingsHighlight()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("settingsAccountMoreCards").assertIsDisplayed()
    }

    @Test
    fun `sync switches of signed out platforms are left out of settings search`() {
        assertEquals(emptySet<String>(), signedOutSyncSettingKeys(emptySet()))
        val hidden = signedOutSyncSettingKeys(setOf(LibraryTab.NETEASE, LibraryTab.BILI))
        val resources = ApplicationProvider.getApplicationContext<Application>().resources
        fun found(unavailable: Set<String>) =
            buildSettingsSearchEntries(resources, true, unavailable).map { it.id }.filter { it.removePrefix("setting:") in hidden }

        assertEquals(3, found(emptySet()).size)
        assertEquals(emptyList<String>(), found(hidden))
    }
}
