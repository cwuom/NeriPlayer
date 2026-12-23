package moe.ouom.neriplayer.ui.screen.mod

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.mod.account.ModAccounts
import moe.ouom.neriplayer.mod.manifest.ModContributions
import moe.ouom.neriplayer.mod.manifest.ModKind
import moe.ouom.neriplayer.mod.manifest.ModLoginSpec
import moe.ouom.neriplayer.mod.manifest.ModManifest
import moe.ouom.neriplayer.mod.manifest.ModSetting
import moe.ouom.neriplayer.mod.manifest.ModSettingType
import moe.ouom.neriplayer.mod.manifest.ModSourceSpec
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.ui.screen.mod.account.ModAccountRow
import moe.ouom.neriplayer.ui.viewmodel.mod.ModLoginViewModel
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.robolectric.annotation.Config

/** 关掉的模组没有人处理点击，页面被系统回收以后要能接着用 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35], qualifiers = "zh-rCN")
class ModSwitchedOffTest {
    @get:Rule
    val rule = createComposeRule()

    private val button = ModSetting("sync", ModSettingType.Button, "立即同步")
    private var mod by mutableStateOf(
        InstalledMod(
            ModManifest("a.b", ModKind.Neri, "我的模组", permissions = listOf("account"), settings = listOf(button)), "", enabled = true,
            grants = setOf("account"), contributions = ModContributions(source = ModSourceSpec("测试音源", login = ModLoginSpec())),
            accountName = "me", accountExpired = true
        )
    )

    @Test
    fun itsButtonsWaitUntilItIsOnAgain() {
        val accounts = ModLoginViewModel(mock(ModAccounts::class.java))
        var presses = 0
        rule.setContent {
            MaterialTheme {
                Column {
                    ModSettingRows(mod.manifest.settings, emptyMap(), running = mod.running, onPress = { presses++ }) { _, _ -> }
                    ModAccountRow(mod, {}, onLogin = { presses++ }, accounts)
                }
            }
        }
        rule.onNodeWithText("立即同步").assertIsEnabled().performClick()
        rule.onNodeWithText("重新登录").assertIsEnabled().performClick()
        assertEquals(2, presses)
        mod = mod.copy(enabled = false)
        rule.onNodeWithText("立即同步").assertIsNotEnabled().performClick()
        rule.onNodeWithText("重新登录").assertIsNotEnabled().performClick()
        assertEquals(2, presses)
    }

    @Test
    fun theOpenWindowIsStillThereAfterARestart() {
        val tester = StateRestorationTester(rule)
        lateinit var place: ModsPagePlace
        tester.setContent { place = rememberModsPagePlace() }
        rule.runOnIdle {
            place.selected.value = "a.b"
            place.script.value = "lx.one"
            place.dialog.value = ModDialog.Login
        }
        tester.emulateSavedInstanceStateRestore()
        rule.runOnIdle { assertEquals(listOf("a.b", "lx.one", ModDialog.Login), listOf(place.selected.value, place.script.value, place.dialog.value)) }
    }
}
