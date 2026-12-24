package moe.ouom.neriplayer.ui.screen.mod

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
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
import moe.ouom.neriplayer.core.mod.ModWorking
import moe.ouom.neriplayer.mod.dialog.ModDialog
import moe.ouom.neriplayer.mod.dialog.ModDialogButton
import moe.ouom.neriplayer.mod.dialog.ModDialogField
import moe.ouom.neriplayer.mod.dialog.ModDialogItem
import moe.ouom.neriplayer.mod.dialog.ModDialogStyle
import moe.ouom.neriplayer.mod.dialog.ModProgress
import moe.ouom.neriplayer.mod.dialog.ModProgressStep
import moe.ouom.neriplayer.mod.manifest.ModKind
import moe.ouom.neriplayer.mod.manifest.ModManifest
import moe.ouom.neriplayer.mod.manifest.ModSetting
import moe.ouom.neriplayer.mod.manifest.ModSettingType
import moe.ouom.neriplayer.ui.screen.mod.ask.ModProgressBox
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        val result = answer(ModDialog("填一下", fields = fields.map(ModDialogField::Control))) {
            rule.onNode(hasSetTextAction()).performTextInput("晚安")
            tap(text(CoreCommonR.string.action_ok))
        }
        assertEquals(mapOf("name" to JsonPrimitive("晚安"), "on" to JsonPrimitive(true)), result as JsonObject)
    }

    private fun choice(vararg titles: String, multiple: Boolean = false, min: Int = if (multiple) 0 else 1, max: Int = titles.size, picked: Set<Int> = emptySet()) =
        ModDialogField.Choice("pick", "挑几个", "", titles.map(::ModDialogItem), multiple, min, if (multiple) max else 1, picked)

    @Test
    fun oneOfSeveralIsConfirmed() {
        val dialog = ModDialog("质量", fields = listOf(choice("标准", "极高", "无损")))
        assertEquals("""{"pick":"无损"}""", answer(dialog) {
            val confirm = rule.onNodeWithText(text(CoreCommonR.string.action_ok))
            confirm.assertIsNotEnabled()
            tap("极高")
            tap("无损")
            rule.onNodeWithText("极高").assertIsNotSelected()
            rule.onNodeWithText("无损").assertIsSelected()
            confirm.assertIsEnabled().performClick()
        }.toString())
    }

    @Test
    fun severalArePickedWithinTheirLimits() {
        val dialog = ModDialog("挑歌", fields = listOf(choice("甲", "乙", "丙", multiple = true, min = 1, max = 2)))
        assertEquals("""{"pick":["甲","丙"]}""", answer(dialog) {
            rule.onNodeWithText(rule.activity.getString(CoreCommonR.string.mod_dialog_pick_least, 1)).assertExists()
            rule.onNodeWithText(text(CoreCommonR.string.action_ok)).assertIsNotEnabled()
            tap("丙")
            tap("甲")
            rule.onNodeWithText(rule.activity.getString(CoreCommonR.string.mod_dialog_picked_of, 2, 2)).assertExists()
            rule.onNodeWithText("乙").assertIsOff().assertIsNotEnabled()
            tap(text(CoreCommonR.string.action_ok))
        }.toString())
    }

    @Test
    fun buttonsAnswerWithTheForm() {
        val buttons = listOf(ModDialogButton("移出", JsonPrimitive("remove"), danger = true), ModDialogButton("只看看", JsonPrimitive("look")))
        val dialog = ModDialog("重复的歌", fields = listOf(choice("甲", "乙", multiple = true)), buttons = buttons, style = ModDialogStyle.Sheet)
        assertEquals("""{"button":"look","values":{"pick":["甲","乙"]}}""", answer(dialog) {
            tap(text(CoreCommonR.string.action_select_all))
            rule.onNodeWithText(text(CoreCommonR.string.action_deselect_all)).assertExists()
            tap("只看看")
        }.toString())
    }

    @Test
    fun aSheetGoesDownBeforeItAnswers() {
        val dialog = ModDialog("加到", items = listOf(ModDialogItem("常听", heading = true), ModDialogItem("跑步")), style = ModDialogStyle.Sheet, cancel = "算了")
        assertEquals(JsonPrimitive("跑步"), answer(dialog) {
            rule.onNodeWithText("常听").assertHasNoClickAction()
            rule.onNodeWithText("算了").assertExists()
            tap("跑步")
        })
    }

    @Test
    fun aLongListIsSearched() {
        val dialog = ModDialog("选一首", items = List(200) { ModDialogItem("第 ${it + 1} 首", "歌手 ${it % 7}", JsonPrimitive(it)) })
        assertEquals(JsonPrimitive(136), answer(dialog) {
            rule.onNodeWithText("第 137 首").assertDoesNotExist()
            rule.onNode(hasSetTextAction()).performTextInput("137")
            tap("第 137 首")
        })
    }

    @Test
    fun whatWasPickedSurvivesARebuild() {
        val ask = ModAsk("我的模组", ModDialog("挑歌", fields = listOf(choice("甲", "乙", multiple = true))))
        var round by mutableIntStateOf(0)
        rule.setContent { MaterialTheme { key(round) { ModAskDialog(ask) } } }
        tap("乙")
        round++
        rule.waitForIdle()
        rule.onNodeWithText("乙").assertIsOn()
    }

    @Test
    fun progressFollowsTheModAndCanBeStopped() {
        val owner = ModManifest("com.example.dlg", ModKind.Neri, "我的模组")
        val work = ModWorking(owner.name, ModProgress("正在整理", icon = null, cancel = "", owner, ModProgressStep(0.42f, "跑步")))
        @OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class)
        val stopped = GlobalScope.async(start = CoroutineStart.UNDISPATCHED) { work.awaitCancel() }
        rule.setContent { MaterialTheme { ModProgressBox(work) } }
        for (shown in listOf("正在整理", "来自模组「我的模组」", "跑步", "42%")) rule.onNodeWithText(shown).assertExists()
        assertFalse(stopped.isCompleted)
        tap(text(CoreCommonR.string.action_cancel))
        runBlocking { stopped.await() }
    }
}
