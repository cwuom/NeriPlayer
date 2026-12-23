package moe.ouom.neriplayer.ui.screen.mod

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.mod.ModConsentAsk
import moe.ouom.neriplayer.mod.consent.ModConsent
import moe.ouom.neriplayer.mod.consent.ModConsentAnswer
import moe.ouom.neriplayer.mod.consent.ModWish
import moe.ouom.neriplayer.mod.manifest.ModManifestParser
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.store.InstalledMod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@OptIn(DelicateCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35], qualifiers = "zh-rCN")
class ModConsentDialogTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val mod = InstalledMod(
        ModManifestParser.parse(
            "/**\n * @neri 1\n * @id a.b\n * @name 小助手\n * @permission player.volume\n * @permission network api.example.com\n" +
                " * @permission library.write\n" +
                " * @setting {\"key\":\"bell\",\"type\":\"switch\",\"title\":\"整点响铃\",\"description\":\"每小时一次\",\"default\":false}\n */"
        ), sha256 = "", enabled = true
    )
    private var shown by mutableStateOf<ModConsentAsk?>(null)

    private fun wish(key: String) = checkNotNull(ModWish.find(mod.manifest, key))

    private fun ask(key: String, canMute: Boolean = false, reason: String = ""): Deferred<ModConsentAnswer> {
        val ask = ModConsentAsk(ModConsent(mod, wish(key), reason, canMute))
        shown = ask
        rule.waitForIdle()
        return GlobalScope.async(start = CoroutineStart.UNDISPATCHED) { ask.await() }
    }

    private fun show() = rule.setContent { MaterialTheme { shown?.let { ModConsentDialog(it) } } }
    private fun button(text: String) = rule.onNode(hasText(text) and hasClickAction())
    private fun buttons() = listOf("同意", "拒绝", "不再提示").filter { rule.onAllNodesWithText(it).fetchSemanticsNodes().isNotEmpty() }
    private fun later() = rule.mainClock.advanceTimeBy(600L)

    private fun answered(answer: Deferred<ModConsentAnswer>, tap: String): ModConsentAnswer {
        button(tap).performClick()
        rule.waitForIdle()
        return runBlocking { answer.await() }
    }

    @Test
    fun theThirdTimeHasAThirdButton() {
        show()
        repeat(2) {
            val answer = ask("player.volume", canMute = false)
            assertEquals(listOf("同意", "拒绝"), buttons())
            assertEquals("refusing needs no wait", ModConsentAnswer.Deny, answered(answer, "拒绝"))
        }
        val answer = ask("player.volume", canMute = true)
        assertEquals(listOf("同意", "拒绝", "不再提示"), buttons())
        later()
        assertEquals(ModConsentAnswer.Never, answered(answer, "不再提示"))
    }

    @Test
    fun aTapMeantForSomethingElseDoesNotAgree() {
        show()
        val answer = ask("player.volume", canMute = true)
        button("同意").assertIsNotEnabled().performClick()
        button("不再提示").assertIsNotEnabled()
        assertFalse(answer.isCompleted)
        later()
        assertEquals(ModConsentAnswer.Allow, answered(answer, "同意"))
        val next = ask("network")
        button("同意").assertIsNotEnabled()
        next.cancel()
    }

    @Test
    fun theAppExplainsAndTheModIsQuoted() {
        show()
        ask("library.write", reason = "这很安全").cancel()
        for (text in listOf("模组「小助手」想要一项权限", "需要留意", "模组的说明", "这很安全")) rule.onNodeWithText(text).assertExists()
        ask("network").cancel()
        rule.onNodeWithText("api.example.com").assertExists()
        rule.onNodeWithText("模组的说明").assertDoesNotExist()
        ask("setting:bell").cancel()
        for (text in listOf("模组「小助手」想打开它的一个选项", "模组自己写的选项", "整点响铃\n每小时一次")) rule.onNodeWithText(text).assertExists()
    }

    @Test
    fun mutedItemsCanBeAskedForAgain() {
        val restored = mutableListOf<ModWish>()
        val muted = mod.copy(muted = setOf("player.volume", "setting:bell", "ui.menu"))
        rule.setContent { MaterialTheme { Column { ModMutedRows(mod) {}; ModMutedRows(muted, restored::add) } } }
        val buttons = rule.onAllNodesWithText("恢复询问")
        assertEquals("what the header no longer lists is left out", 2, buttons.fetchSemanticsNodes().size)
        rule.onNodeWithText("整点响铃").assertExists()
        buttons[0].performClick()
        buttons[1].performClick()
        assertEquals(listOf(ModWish.Permission(ModPermission.Volume), wish("setting:bell")), restored)
    }
}
