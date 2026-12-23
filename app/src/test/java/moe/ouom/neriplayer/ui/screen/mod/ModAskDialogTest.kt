package moe.ouom.neriplayer.ui.screen.mod

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.mod.ModAsk
import moe.ouom.neriplayer.mod.broker.ModDialog
import moe.ouom.neriplayer.mod.broker.ModDialogItem
import moe.ouom.neriplayer.mod.manifest.ModSetting
import moe.ouom.neriplayer.mod.manifest.ModSettingType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35], qualifiers = "zh-rCN")
class ModAskDialogTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private fun answer(dialog: ModDialog, act: () -> Unit): JsonElement? {
        val ask = ModAsk("我的模组", dialog)
        @OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class)
        val result = GlobalScope.async(start = CoroutineStart.UNDISPATCHED) { ask.await() }
        rule.setContent { MaterialTheme { ModAskDialog(ask) } }
        rule.onNodeWithText("来自模组「我的模组」").assertExists()
        act()
        rule.waitForIdle()
        return runBlocking { result.await() }
    }

    private fun tap(text: String) = rule.onNodeWithText(text).performClick()
    private fun text(id: Int) = rule.activity.getString(id)

    @Test
    fun aQuestionIsConfirmed() {
        assertEquals(JsonPrimitive(true), answer(ModDialog("确定吗", "说明", confirm = "清空")) { tap("清空") })
    }

    @Test
    fun aThousandLinesLeaveTheButtonsWhereTheyAre() {
        val ask = ModAsk("我的模组", ModDialog("移出 1000 首歌？", "说明", confirm = "移出"), List(1_000) { "第 $it 首" })
        rule.setContent { MaterialTheme { ModAskDialog(ask) } }
        rule.onNodeWithText("说明").assertIsDisplayed()
        rule.onNodeWithText("第 0 首").assertIsDisplayed()
        rule.onNodeWithText("第 999 首").assertDoesNotExist()
        rule.onNodeWithText("移出").assertIsDisplayed()
        rule.onNode(hasScrollToIndexAction()).performScrollToIndex(999)
        rule.onNodeWithText("第 999 首").assertIsDisplayed()
    }

    @Test
    fun closingIsNoAnswer() {
        assertNull(answer(ModDialog("确定吗")) { tap(text(CoreCommonR.string.action_cancel)) })
    }

    @Test
    fun oneItemIsPicked() {
        val dialog = ModDialog("选一个", items = listOf(ModDialogItem("甲"), ModDialogItem("乙", "说明", JsonPrimitive(2))))
        assertEquals(JsonPrimitive(2), answer(dialog) {
            rule.onNodeWithText(text(CoreCommonR.string.action_ok)).assertDoesNotExist()
            tap("乙")
        })
    }

    @Test
    fun theFormKeepsTheLastLetterTyped() {
        val fields = listOf(ModSetting("name", ModSettingType.Text, "名字"), ModSetting("on", ModSettingType.Switch, "开关", default = JsonPrimitive(true)))
        val result = answer(ModDialog("填一下", fields = fields)) {
            rule.onNode(hasSetTextAction()).performTextInput("晚安")
            tap(text(CoreCommonR.string.action_ok))
        }
        assertEquals(mapOf("name" to JsonPrimitive("晚安"), "on" to JsonPrimitive(true)), result as JsonObject)
    }
}
