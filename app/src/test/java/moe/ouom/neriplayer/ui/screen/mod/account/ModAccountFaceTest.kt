package moe.ouom.neriplayer.ui.screen.mod.account

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.mod.account.ModAccountCard
import moe.ouom.neriplayer.mod.manifest.ModContributions
import moe.ouom.neriplayer.mod.manifest.ModIcon
import moe.ouom.neriplayer.mod.manifest.ModIconLayer
import moe.ouom.neriplayer.mod.manifest.ModLoginSpec
import moe.ouom.neriplayer.mod.manifest.ModManifestParser
import moe.ouom.neriplayer.mod.manifest.ModSourceSpec
import moe.ouom.neriplayer.mod.source.ModSync
import moe.ouom.neriplayer.mod.store.InstalledMod
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35], qualifiers = "zh-rCN")
class ModAccountFaceTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private var mod by mutableStateOf(
        InstalledMod(
            ModManifestParser.parse("/**\n * @neri 1\n * @id a.b\n * @name Demo\n * @permission source\n * @permission account\n */"), "", enabled = true,
            grants = setOf("source", "account"), accountName = "Neri",
            contributions = ModContributions(source = ModSourceSpec("示例平台", methods = listOf("like", "played"), login = ModLoginSpec()))
        )
    )

    @Test
    fun theSwitchesAreOffUntilTheUserTurnsThemOn() {
        val changes = mutableListOf<Pair<ModSync, Boolean>>()
        rule.setContent {
            MaterialTheme {
                Column {
                    ModSyncRows(mod) { sync, on ->
                        changes += sync to on
                        mod = mod.copy(synced = if (on) mod.synced + sync.id else mod.synced - sync.id)
                    }
                }
            }
        }
        rule.onNodeWithText("上报播放记录").assertIsOff()
        rule.onNodeWithText("同步喜欢的歌曲").assertIsOff().performClick()
        rule.onNodeWithText("同步喜欢的歌曲").assertIsOn().performClick()
        assertEquals(listOf(ModSync.Likes to true, ModSync.Likes to false), changes)

        mod = mod.copy(accountName = null)
        rule.onNodeWithText("同步喜欢的歌曲").assertDoesNotExist()
        rule.onNodeWithText("上报播放记录").assertDoesNotExist()
    }

    @Test
    fun onlyWhatTheSourceCanDoIsOffered() {
        fun with(vararg methods: String) = modSyncs(mod.copy(contributions = ModContributions(source = ModSourceSpec("示例平台", methods = methods.toList()))))
        assertEquals(listOf(ModSync.Likes), with("like", "liked"))
        assertEquals(listOf(ModSync.Plays), with("played"))
        assertEquals("reading alone is no sync", emptyList<ModSync>(), with("liked"))
        assertEquals("without the source permission nothing is offered", emptyList<ModSync>(), modSyncs(mod.copy(grants = setOf("account"))))
    }

    @Test
    fun theCardShowsWhatTheModSaidUntilItEnds() {
        var card by mutableStateOf(ModAccountCard(detail = "12 位粉丝", badge = "Plus", expiresAt = System.currentTimeMillis() + 86_400_000L))
        rule.setContent { MaterialTheme { Column { ModAccountFacts(card) } } }
        rule.onNodeWithText("12 位粉丝").assertIsDisplayed()
        rule.onNodeWithText("Plus").assertIsDisplayed()
        rule.onNodeWithText("到期", substring = true).assertIsDisplayed()
        card = card.copy(expiresAt = 1L)
        rule.onNodeWithText("Plus").assertDoesNotExist()
        rule.onNodeWithText("到期", substring = true).assertDoesNotExist()
        card = ModAccountCard(badge = "Plus")
        rule.onNodeWithText("Plus").assertIsDisplayed()
        rule.onNodeWithText("到期", substring = true).assertDoesNotExist()
    }

    @Test
    fun theIconOfTheSourceStandsInForItsFirstLetter() {
        rule.setContent { MaterialTheme { ModSourceFace(mod, 44.dp) } }
        rule.onNodeWithText("示").assertIsDisplayed()
        mod = mod.copy(contributions = ModContributions(source = ModSourceSpec("示例平台", icon = ModIcon(listOf(ModIconLayer("M4 4h16v16h-16z"))))))
        rule.onNodeWithText("示").assertDoesNotExist()
    }

    @Test
    fun thePictureIsOnlyShownWhileSignedIn() {
        mod = mod.copy(accountCard = ModAccountCard(avatarUrl = "https://a.b/me.jpg"))
        rule.setContent { MaterialTheme { ModAccountAvatar(mod) { Text("标") } } }
        rule.onNodeWithText("标").assertExists("it stays below until the picture is there")
        rule.onNodeWithContentDescription("示例平台 账号头像").assertExists()
        mod = mod.copy(accountName = null)
        rule.onNodeWithContentDescription("示例平台 账号头像").assertDoesNotExist()
    }
}
