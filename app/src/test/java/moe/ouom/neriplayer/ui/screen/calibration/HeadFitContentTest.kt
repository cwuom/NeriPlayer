package moe.ouom.neriplayer.ui.screen.calibration

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.player.spatial.fit.FitResult
import moe.ouom.neriplayer.core.player.spatial.fit.FitRound
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.ui.navigation.LocalMiniPlayerHeight
import moe.ouom.neriplayer.ui.pictures.PagePictures
import moe.ouom.neriplayer.ui.screen.tab.settings.component.playback.HeadFitRow
import moe.ouom.neriplayer.ui.theme.NeriTheme
import moe.ouom.neriplayer.ui.viewmodel.calibration.HeadFitProblem
import moe.ouom.neriplayer.ui.viewmodel.calibration.HeadFitState
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [35], qualifiers = "zh-w400dp-h860dp-port-xhdpi")
class HeadFitContentTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private var state by mutableStateOf(HeadFitState())
    private var onHeadphones by mutableStateOf(true)
    private val done = mutableListOf<String>()
    private val round = FitRound(number = 2, all = 4, onLeft = true, smallest = 0.1, largest = 1.7)

    private fun text(id: Int, vararg with: Any): String = rule.activity.getString(id, *with)
    private fun see(id: Int, vararg with: Any) = rule.onNodeWithText(text(id, *with)).assertIsDisplayed()
    private fun tap(id: Int) = rule.onNodeWithText(text(id)).performClick()

    private fun show(style: UiStyle = UiStyle.Clean, dark: Boolean = false) {
        rule.mainClock.autoAdvance = false
        rule.setContent {
            NeriTheme(followSystemDark = false, forceDark = dark, dynamicColor = false, seedColorHex = "#6750A4", uiStyle = style, animateColors = false) {
                // 迷你播放器占掉的那一条也要留出来
                CompositionLocalProvider(LocalMiniPlayerHeight provides 72.dp) {
                    Box(Modifier.background(MaterialTheme.colorScheme.background)) {
                        HeadFitContent(
                            state, onHeadphones,
                            HeadFitActions({ done += "back" }, { done += "start" }, { done += "drag $it" }, { done += if (it) "left" else "right" }, { done += "cancel" })
                        )
                    }
                }
            }
        }
        rule.mainClock.advanceTimeBy(1_000)
    }

    /** 页面停着不动时不会自己去看状态变没变，要先等它收到，再往前走 */
    private fun turnTo(next: HeadFitState, after: Long = 1_200) {
        state = next
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(after)
    }

    @Test
    fun `a side can be told only after dragging`() {
        show()
        see(CoreCommonR.string.head_fit_ready)
        tap(CoreCommonR.string.head_fit_start)
        turnTo(HeadFitState(round))
        see(CoreCommonR.string.head_fit_round, 2, 4)
        rule.onNodeWithText(text(CoreCommonR.string.head_fit_left)).assertIsNotEnabled()
        rule.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress)).performSemanticsAction(SemanticsActions.SetProgress) { it(0.5f) }
        turnTo(HeadFitState(round, at = 0.5f, moved = true))
        rule.onNodeWithText(text(CoreCommonR.string.head_fit_right)).assertIsEnabled()
        tap(CoreCommonR.string.head_fit_left)
        tap(CoreCommonR.string.head_fit_right)
        tap(CoreCommonR.string.action_cancel)
        rule.onNodeWithContentDescription(text(CoreCommonR.string.cd_back)).performClick()
        assertEquals(listOf("start", "drag 0.5", "left", "right", "cancel", "back"), done)
    }

    @Test
    fun `every ending says what to do`() {
        show()
        val endings = listOf(
            HeadFitState(result = FitResult.Fitted(1.07f)) to text(CoreCommonR.string.head_fit_out, 7),
            HeadFitState(result = FitResult.Fitted(0.93f)) to text(CoreCommonR.string.head_fit_in, 7),
            HeadFitState(result = FitResult.Fitted(1f)) to text(CoreCommonR.string.head_fit_same),
            HeadFitState(result = FitResult.Unsteady) to text(CoreCommonR.string.head_fit_unsteady_text),
            HeadFitState(result = FitResult.Reversed) to text(CoreCommonR.string.head_fit_reversed_text),
            HeadFitState(problem = HeadFitProblem.STOPPED) to text(CoreCommonR.string.head_fit_stopped_text),
            HeadFitState(problem = HeadFitProblem.NOT_SAVED) to text(CoreCommonR.string.calibration_not_saved_text)
        )
        for ((ending, advice) in endings) {
            turnTo(ending)
            rule.onNodeWithText(advice).assertIsDisplayed()
            tap(if (ending.result is FitResult.Fitted) CoreCommonR.string.calibration_again else CoreCommonR.string.spatial_model_retry)
        }
        assertEquals(List(endings.size) { "start" }, done)
        turnTo(HeadFitState(result = FitResult.Fitted(1f)))
        tap(CoreCommonR.string.action_done)
        assertEquals("back", done.last())
    }

    @Test
    fun `nothing starts without headphones`() {
        onHeadphones = false
        show()
        see(CoreCommonR.string.calibration_connect)
        rule.onNodeWithText(text(CoreCommonR.string.head_fit_start)).assertIsNotEnabled()
    }

    /** 声音在哪边、拖到哪里才合适，画面都不能说出来 */
    @Test
    fun `the drawing does not give the answer away`() {
        fun picture(round: FitRound, at: Float): IntArray {
            turnTo(HeadFitState(round, at, moved = true))
            val view = rule.activity.window.decorView
            val drawn = android.graphics.Bitmap.createBitmap(view.width, view.height, android.graphics.Bitmap.Config.ARGB_8888)
            rule.runOnUiThread { view.draw(android.graphics.Canvas(drawn)) }
            // 滑块以上才是画面
            val until = (rule.onNodeWithText(text(CoreCommonR.string.head_fit_drag)).getUnclippedBoundsInRoot().top.value * rule.density.density).toInt()
            return IntArray(drawn.width * until).also { drawn.getPixels(it, 0, drawn.width, 0, 0, drawn.width, until) }
        }
        show()
        val first = picture(round, 0.2f)
        // 声波每 2.4 秒重来一遍，隔整数遍再看才是同一瞬间
        rule.mainClock.advanceTimeBy(1_200)
        assertArrayEquals(first, picture(round.copy(onLeft = false, smallest = 0.2, largest = 1.5), 0.9f))
    }

    /** 小屏幕、字长的语言，按钮也要露在外面 */
    @Test
    @Config(qualifiers = "de-w360dp-h720dp-port-xhdpi")
    fun `everything fits on a small screen`() {
        show()
        turnTo(HeadFitState(round, at = 0.4f, moved = true))
        save("small")
        val bottom = rule.onRoot().getUnclippedBoundsInRoot().bottom - 72.dp
        for (button in listOf(CoreCommonR.string.head_fit_left, CoreCommonR.string.action_cancel)) {
            val bounds = rule.onNodeWithText(text(button)).getUnclippedBoundsInRoot()
            assertTrue("${text(button)} ${bounds.bottom} > $bottom", bounds.bottom <= bottom)
        }
    }

    @Test
    fun `the page in the clean look is drawn for comparison`() = draw("clean", UiStyle.Clean, dark = false)

    @Test
    fun `the page in the material look is drawn for comparison`() = draw("material", UiStyle.Material, dark = true)

    private fun draw(name: String, style: UiStyle, dark: Boolean) {
        show(style, dark)
        save("$name-ready")
        turnTo(HeadFitState(round, at = 0.55f, moved = true))
        save("$name-drag")
        turnTo(HeadFitState(round.copy(number = 3), answers = listOf(true, false)), after = 300)
        save("$name-answered")
        turnTo(HeadFitState(answers = listOf(true, false, true, false), result = FitResult.Fitted(1.08f)), after = 3_000)
        save("$name-done")
        turnTo(HeadFitState(result = FitResult.Reversed))
        save("$name-reversed")
    }

    private fun save(name: String) = rule.runOnUiThread { PagePictures.save("head-fit-$name", rule.activity.window.decorView) }

    @Test
    fun `the row in the settings opens the page`() {
        rule.setContent { MaterialTheme { HeadFitRow { done += "open" } } }
        rule.onNodeWithText(text(CoreCommonR.string.head_fit)).performClick()
        assertEquals(listOf("open"), done)
    }
}
