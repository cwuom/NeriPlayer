package moe.ouom.neriplayer.ui.screen.mod.reference

import android.app.Application
import android.os.Vibrator
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import java.io.File
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.mod.authoring.ModAuthoring
import moe.ouom.neriplayer.mod.authoring.manual.ApiTopic
import moe.ouom.neriplayer.mod.haptic.HapticFeel
import moe.ouom.neriplayer.ui.theme.NeriTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "zh-rCN-w411dp-h891dp")
class ModReferenceBrowserTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()
    private val manual = ModAuthoring({ File("../np-submodule/NeriPlayer-Core/mod/assets/mod", it).readText() }, { "zh-CN" }).manual()
    private val state = ModReferenceState()
    private val used = mutableListOf<String>()
    private var closed = false

    private fun open() = rule.setContent {
        val use = ModReferenceUse(CoreCommonR.string.mod_reference_use, ApiTopic::runnable) { _, topic -> used += topic.name }
        NeriTheme(false, false, false, "4F6BED") { ModReferenceScreen(manual, state, use) { closed = true } }
    }

    private fun tap(text: String) {
        rule.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText(text))
        rule.onNodeWithText(text).performScrollTo().performClick()
        rule.waitForIdle()
    }

    /** 从分类一层层点到最里面的字段 */
    @Test
    fun everyLevelCanBeOpened() {
        open()
        tap("音源")
        tap("neri.source(definition)")
        tap("login")
        tap("fields")
        rule.onNodeWithText("placeholder").performScrollTo().assertIsDisplayed()
        tap("用它新建模组")
        assertEquals(listOf("neri.source"), used)

        rule.onNodeWithContentDescription("返回").performClick()
        rule.onNodeWithContentDescription("关闭").performClick()
        assertTrue(closed)
    }

    @Test
    fun aPermissionLeadsToWhatNeedsIt() {
        open()
        tap("权限")
        tap("ui.toast")
        tap("neri.ui.toast(message)")
        assertEquals(ModReferencePage.Group("menu"), state.page())
        rule.onNodeWithText("await neri.ui.toast('已完成')").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun aFeelCanBeTriedRightThere() {
        val vibrator = shadowOf(rule.activity.getSystemService(Vibrator::class.java))
        vibrator.setHasVibrator(true)
        open()
        rule.runOnIdle { state.show(checkNotNull(manual.find("neri.ui.vibrate"))) }
        rule.waitForIdle()
        rule.onNodeWithText("点一下就能感受", substring = true).performScrollTo().assertIsDisplayed()
        tap("swell")
        assertEquals(HapticFeel.Swell.steps.size, vibrator.pattern.size)
        tap("strength")
        assertEquals("fields are not feels", HapticFeel.Swell.steps.size, vibrator.pattern.size)
    }

    /** 排在后面的接口也要直接停在它那里，不能停在这一类的开头 */
    @Test
    fun jumpingToATopicScrollsToIt() {
        open()
        val last = manual.groups.maxBy { it.topics.size }.topics.last()
        rule.runOnIdle { state.show(last) }
        rule.waitForIdle()
        assertNull(state.wanted)
        assertTrue(rule.onAllNodes(hasText(last.name, substring = true)).fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun searchCoversEverythingAndGoesBackToWhereItWas() {
        open()
        tap("播放器")
        rule.runOnIdle { state.query = "歌单 新建" }
        rule.onNodeWithText("neri.library.create(title, songs?)").assertIsDisplayed()
        rule.runOnIdle { state.query = "没有这种东西" }
        rule.onNodeWithText("没有找到", substring = true).assertIsDisplayed()
        assertTrue(state.back())
        assertEquals(ModReferencePage.Group("player"), state.page())
        assertTrue(state.back())
        assertFalse(state.back())
    }

    /** 看不见屏幕的人也要知道点一下会展开 */
    @Test
    fun cardsSayWhetherTheyAreOpen() {
        open()
        rule.runOnIdle { state.open("storage") }
        fun saying(text: String) = SemanticsMatcher("a card that is $text") {
            it.config.getOrNull(SemanticsProperties.StateDescription) == text && SemanticsActions.OnClick in it.config
        }
        assertEquals(4, rule.onAllNodes(saying("已收起")).fetchSemanticsNodes().size)
        tap("neri.storage.get(key)")
        rule.onNode(saying("已展开") and hasText("neri.storage.get(key)")).assertIsDisplayed()
    }
}
