package moe.ouom.neriplayer.ui.screen.tab.settings.auth

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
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
}
