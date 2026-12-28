package moe.ouom.neriplayer.ui.component.overlay

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Build
import android.view.View
import android.view.ViewTreeObserver
import android.view.Window
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.IntRect
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.graphics.HardwareRendererCompat
import kotlin.math.abs
import kotlin.math.roundToInt
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.testing.TestComposeActivity
import moe.ouom.neriplayer.testutil.SoftwareKeyboardRule
import moe.ouom.neriplayer.testutil.SystemFontScale
import moe.ouom.neriplayer.testutil.SystemFontScaleRule
import moe.ouom.neriplayer.testutil.assumeComposeHostAvailable
import moe.ouom.neriplayer.testutil.awaitAboveKeyboard
import moe.ouom.neriplayer.testutil.performNativeClick
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsDialog
import moe.ouom.neriplayer.ui.theme.NeriTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith

/**
 * 用真的键盘看弹窗怎么让开：窗口不变大小，卡片只往上走，最后按钮完整露在键盘上面。键盘收起时原路落回去
 */
@RunWith(AndroidJUnit4::class)
class DialogKeyboardMotionTest {
    @get:Rule(order = 0) val keyboard: TestRule = SoftwareKeyboardRule()
    @get:Rule(order = 1) val fontScale: TestRule = SystemFontScaleRule()
    @get:Rule(order = 2) val compose = createAndroidComposeRule<TestComposeActivity>()

    private lateinit var view: View
    private lateinit var window: Window
    private lateinit var card: LayoutCoordinates
    private lateinit var keyboardHeight: () -> Int
    private var compact = false
    private val parts = sortedMapOf<String, LayoutCoordinates>()
    private val frames = mutableListOf<Frame>()

    @Test fun cleanDialogRisesOnce() = checkMotion(UiStyle.Clean)
    @Test fun materialDialogRisesOnce() = checkMotion(UiStyle.Material)
    @Test @SystemFontScale(2f) fun cleanDialogWithLargeTextRisesOnce() = checkMotion(UiStyle.Clean, lines = 6)
    @Test @SystemFontScale(2f) fun materialDialogWithLargeTextRisesOnce() = checkMotion(UiStyle.Material, lines = 6)
    @Test fun cleanDialogRisesOnceInLandscape() = checkMotion(UiStyle.Clean, lines = 2, landscape = true)
    @Test fun materialDialogRisesOnceInLandscape() = checkMotion(UiStyle.Material, lines = 2, landscape = true)
    @Test fun longCleanDialogRisesOnceInLandscape() = checkMotion(UiStyle.Clean, lines = 40, landscape = true)

    /** [keyboard] 是键盘要停下来的高度，[edges] 是卡片顶边、输入框顶边和两个按钮的底边 */
    private data class Frame(val window: IntRect, val keyboard: Int, val cardHeight: Int, val edges: List<Int>)

    /** [lines] 要让卡片高到会被键盘挡住，不然它原地不动，什么也测不出来 */
    private fun checkMotion(style: UiStyle, lines: Int = 12, landscape: Boolean = false) {
        assumeComposeHostAvailable()
        if (landscape) turnToLandscape()
        val draw = ViewTreeObserver.OnDrawListener(::record)
        val drawingEnabled = HardwareRendererCompat.isDrawingEnabled()
        try {
            HardwareRendererCompat.setDrawingEnabled(true)
            show(style, lines)
            // 上一个用例的键盘可能还没收完
            compose.waitUntil(10_000) { compose.runOnIdle { keyboardHeight() == 0 } }
            compose.mainClock.advanceTimeBy(1_000)
            val rest = compose.runOnIdle {
                window.decorView.viewTreeObserver.addOnDrawListener(draw)
                record()
                frames.last()
            }
            try {
                compose.onNodeWithTag("name").performNativeClick()
                compose.awaitAboveKeyboard(compose.onNodeWithText("Apply"))
                compose.awaitAboveKeyboard(compose.onNodeWithText("Cancel"))
                val open = compose.runOnIdle { record(); frames.last() }
                assertTrue("弹窗没有让开键盘: $frames", open.edges.last() < rest.edges.last())

                compose.runOnIdle { WindowInsetsControllerCompat(window, window.decorView).hide(WindowInsetsCompat.Type.ime()) }
                compose.waitUntil(10_000) { compose.runOnIdle { keyboardHeight() == 0 } }
                compose.mainClock.advanceTimeBy(1_000)
                compose.runOnIdle {
                    record()
                    assertEquals("卡片没有落回原处: $frames", rest, frames.last())
                    checkFrames()
                }
            } finally {
                compose.runOnIdle { window.decorView.viewTreeObserver.removeOnDrawListener(draw) }
            }
        } finally {
            HardwareRendererCompat.setDrawingEnabled(drawingEnabled)
        }
    }

    private fun turnToLandscape() {
        // 从 Android 16 起，大屏设备不理会应用的方向请求
        assumeTrue(Build.VERSION.SDK_INT < 36 || compose.activity.resources.configuration.run {
            smallestScreenWidthDp < 600 || orientation == Configuration.ORIENTATION_LANDSCAPE
        })
        compose.activityRule.scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
        compose.waitUntil(10_000) { compose.activity.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE }
    }

    @OptIn(ExperimentalLayoutApi::class)
    private fun show(style: UiStyle, lines: Int) = compose.setContent {
        NeriTheme(
            followSystemDark = false, forceDark = false, dynamicColor = false,
            seedColorHex = "6750A4", uiStyle = style, animateColors = false
        ) {
            compact = useCompactAlertLayout()
            MiuixSettingsDialog(
                onDismissRequest = {},
                modifier = Modifier.onGloballyPositioned { card = it },
                title = { Text("File name") },
                text = {
                    window = checkNotNull(LocalView.current.findOverlayDialogWindow())
                    view = LocalView.current
                    val density = LocalDensity.current
                    val keyboard = WindowInsets.imeAnimationTarget
                    keyboardHeight = { keyboard.getBottom(density) }
                    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                        OutlinedTextField("", {}, Modifier.fillMaxWidth().testTag("name").part("field"), singleLine = true)
                        repeat(lines) { Text("Placeholder $it") }
                    }
                },
                dismissButton = { TextButton(onClick = {}, Modifier.part("no")) { Text("Cancel") } },
                confirmButton = { TextButton(onClick = {}, Modifier.part("yes")) { Text("Apply") } }
            )
        }
    }

    private fun Modifier.part(name: String) = onGloballyPositioned { parts[name] = it }

    private fun record() {
        if (!card.isAttached || parts.values.any { !it.isAttached }) return
        val decor = window.decorView
        val place = IntArray(2).also(decor::getLocationOnScreen)
        val bounds = IntRect(place[0], place[1], place[0] + decor.width, place[1] + decor.height)
        // 窗口坐标在窗口更新时会短暂偏掉，从弹窗自己的 View 往下算才可靠
        val origin = IntArray(2).also(view::getLocationOnScreen)[1]
        fun LayoutCoordinates.top() = origin + positionInRoot().y.roundToInt()
        val frame = Frame(
            bounds, keyboardHeight(), card.size.height,
            listOf(card.top(), parts.getValue("field").top()) + listOf("no", "yes").map { parts.getValue(it).run { top() + size.height } }
        )
        if (frame != frames.lastOrNull()) frames += frame
    }

    private fun checkFrames() {
        val steps = frames.zipWithNext()
        assertEquals("窗口跟着键盘变了: $frames", 1, frames.distinctBy { it.window }.size)
        if (compact) {
            // 矮窗口里的排法随高度变。键盘来的时候一次让够，之后只挪位置。变矮或者走的时候跟着它一点点占回去，只会越来越高
            var lowering = false
            var layouts = 0
            steps.forEach { (before, after) ->
                if (after.keyboard != before.keyboard) {
                    lowering = after.keyboard < before.keyboard
                    layouts = 0
                }
                if (after.cardHeight != before.cardHeight) layouts++
                assertTrue("键盘来的时候换了 $layouts 次排法: $before -> $after, $frames", lowering || layouts <= 1)
                assertTrue("键盘走的时候卡片又缩了回去: $before -> $after, $frames", !lowering || after.cardHeight >= before.cardHeight)
            }
        }
        // 键盘停在一个高度之前，每条边只能朝一个方向走。取整会差一两像素，要和走得最远的地方比，一点一点退回去也算退
        val directions = IntArray(frames.first().edges.size)
        var farthest = frames.first().edges
        steps.forEach { (before, after) ->
            if (after.keyboard != before.keyboard) {
                directions.fill(0)
                farthest = before.edges
            }
            farthest = farthest.zip(after.edges).mapIndexed { i, (from, to) ->
                val direction = if (abs(to - from) <= 2) 0 else if (to > from) 1 else -1
                assertTrue("卡片来回跳: $before -> $after, $frames", direction * directions[i] >= 0)
                if (directions[i] == 0) directions[i] = direction
                if ((to - from) * directions[i] > 0) to else from
            }
        }
    }
}
