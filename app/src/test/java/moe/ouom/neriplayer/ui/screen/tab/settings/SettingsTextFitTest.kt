package moe.ouom.neriplayer.ui.screen.tab.settings

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextOverflow
import moe.ouom.neriplayer.common.locale.LanguageManager
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsPage
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 每个设置页用每种语言在窄屏手机上排一遍版，译文太长被截断时直接指出是哪一句 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "sw360dp-w360dp-h9000dp-xhdpi")
class SettingsTextFitTest {
    @get:Rule(order = 0)
    val app = SettingsAppRule()

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private var page by mutableStateOf<SettingsPage?>(null)
    private var style by mutableStateOf(UiStyle.Material)
    private var language by mutableStateOf(LanguageManager.Language.ENGLISH)

    @Test
    fun `settings fit on a narrow phone in every language`() {
        composeRule.setContent { composeRule.activity.TestSettingsPage(page, language, style) }
        composeRule.waitForIdle()
        val cut = sortedSetOf<String>()
        for (look in UiStyle.entries) for (shown in listOf(null) + settingsPagesToTest) {
            composeRule.runOnIdle {
                style = look
                page = shown
            }
            for (tested in LanguageManager.Language.translated) {
                composeRule.runOnIdle { language = tested }
                composeRule.waitForIdle()
                texts().filter { isCut(it) && !isMeantToBeCut(shown, it) }
                    .mapTo(cut) { "${shown ?: "Start"} $look ${tested.name}: ${it.layoutInput.text}" }
            }
        }
        cut.forEach { println("CUT $it") }
        assertEquals(emptySet<String>(), cut)
    }

    /** 歌词预览会横向滚动；模组介绍由作者来写，列表里只留两行 */
    private fun isMeantToBeCut(page: SettingsPage?, layout: TextLayoutResult) =
        layout.layoutInput.overflow == TextOverflow.Visible ||
            page == SettingsPage.Mods && layout.layoutInput.maxLines == 2

    /** 不能用 hasVisualOverflow：短文字的排版宽度是可用宽度，比它自己占的地方大，会被当成放不下 */
    private fun isCut(layout: TextLayoutResult): Boolean {
        val text = layout.multiParagraph
        return text.didExceedMaxLines || text.height > layout.size.height + 1 ||
            (0 until layout.lineCount).any { line ->
                layout.isLineEllipsized(line) || layout.getLineRight(line) - layout.getLineLeft(line) > layout.size.width + 1
            }
    }

    private fun texts(): List<TextLayoutResult> =
        composeRule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), useUnmergedTree = true)
            .fetchSemanticsNodes().mapNotNull(::layoutOf)

    private fun layoutOf(node: SemanticsNode): TextLayoutResult? {
        val layouts = mutableListOf<TextLayoutResult>()
        node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts)
        return layouts.firstOrNull()
    }
}
