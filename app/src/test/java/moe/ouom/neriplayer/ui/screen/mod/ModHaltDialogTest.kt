package moe.ouom.neriplayer.ui.screen.mod

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.MutableStateFlow
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.manifest.ModKind
import moe.ouom.neriplayer.mod.manifest.ModManifest
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.mod.store.ModHalt
import moe.ouom.neriplayer.ui.theme.NeriTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35], qualifiers = "zh-rCN")
class ModHaltDialogTest {
    @get:Rule
    val rule = createComposeRule()

    private val crashed = mod("a.b", "雪花", ModHalt.Crashed)
    private val faulty = mod("c.d", "示例\n音源", ModHalt.Faulty)

    private fun mod(id: String, name: String, halt: ModHalt) =
        InstalledMod(ModManifest(id, ModKind.Neri, name), "", enabled = true, halt = halt, haltMessage = "boom", haltNews = true)

    private fun text(id: Int, vararg values: Any) = ApplicationProvider.getApplicationContext<Application>().getString(id, *values)

    @Test
    fun theUserIsToldOnceWhatWasTurnedOffAndWhy() {
        val news = MutableStateFlow(listOf(crashed))
        val manager = mock(ModManager::class.java)
        `when`(manager.haltNews).thenReturn(news)
        // 关掉的同时又停用了一个
        `when`(manager.haltsSeen(listOf(crashed))).then { news.value = listOf(faulty) }
        `when`(manager.haltsSeen(listOf(faulty))).then { news.value = emptyList() }
        rule.setContent {
            NeriTheme(followSystemDark = false, forceDark = false, dynamicColor = false, seedColorHex = "885522", uiStyle = UiStyle.Clean) { ModHaltHost(manager) }
        }
        rule.onNodeWithText(text(CoreCommonR.string.mod_halt_title, "雪花")).assertExists()
        rule.onNodeWithText(text(CoreCommonR.string.mod_halt_crashed)).assertExists()
        rule.onNodeWithText(text(CoreCommonR.string.mod_halt_kept)).assertExists()
        rule.onNodeWithText(text(CoreCommonR.string.mod_halt_close)).performClick()
        rule.onNodeWithText(text(CoreCommonR.string.mod_halt_title, "雪花")).assertDoesNotExist()
        rule.onNodeWithText(text(CoreCommonR.string.mod_halt_title, "示例 音源")).assertExists()
        rule.onNodeWithText(text(CoreCommonR.string.mod_halt_close)).performClick()
        rule.onNodeWithText(text(CoreCommonR.string.mod_halt_close)).assertDoesNotExist()
    }

    @Test
    fun severalModsShareOneDialog() {
        rule.setContent {
            NeriTheme(followSystemDark = false, forceDark = false, dynamicColor = false, seedColorHex = "885522", uiStyle = UiStyle.Material) {
                ModHaltDialog(listOf(crashed, faulty)) {}
            }
        }
        rule.onNodeWithText(text(CoreCommonR.string.mod_halt_title_many)).assertExists()
        rule.onNodeWithText("雪花").assertExists()
        rule.onNodeWithText("示例 音源").assertExists()
        rule.onNodeWithText(text(CoreCommonR.string.mod_halt_crashed)).assertExists()
        rule.onNodeWithText(text(CoreCommonR.string.mod_halt_faulty)).assertExists()
        rule.onAllNodesWithText(text(CoreCommonR.string.mod_halt_kept)).fetchSemanticsNodes().single()
    }

    @Test
    fun thePageOfTheModNamesTheReason() {
        var shown by mutableStateOf(crashed)
        rule.setContent {
            NeriTheme(followSystemDark = false, forceDark = false, dynamicColor = false, seedColorHex = "885522", uiStyle = UiStyle.Clean) { ModHaltNotice(shown) }
        }
        rule.onNodeWithText(text(CoreCommonR.string.mod_crashed_message, "boom")).assertExists()
        shown = faulty
        rule.onNodeWithText(text(CoreCommonR.string.mod_halted_message, "boom")).assertExists()
    }
}
