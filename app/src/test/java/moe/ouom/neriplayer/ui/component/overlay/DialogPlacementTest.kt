package moe.ouom.neriplayer.ui.component.overlay

import android.app.Application
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsAnimation
import android.view.WindowManager
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.math.abs
import kotlin.math.roundToInt
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsDialog
import moe.ouom.neriplayer.ui.theme.NeriTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w411dp-h891dp-xhdpi")
class DialogPlacementTest {
    @get:Rule val rule = createComposeRule()

    private lateinit var decor: View
    private lateinit var card: LayoutCoordinates
    private var open by mutableStateOf(true)
    private var lines by mutableIntStateOf(1)

    private fun show(style: UiStyle, lines: Int = 1, properties: DialogProperties? = null) {
        this.lines = lines
        rule.setContent {
            NeriTheme(
                followSystemDark = false, forceDark = false, dynamicColor = false,
                seedColorHex = "6750A4", uiStyle = style, animateColors = false
            ) {
                if (open) MiuixSettingsDialog(
                    onDismissRequest = { open = false },
                    modifier = Modifier.onGloballyPositioned { card = it },
                    title = { Text("Name") },
                    text = {
                        decor = checkNotNull(LocalView.current.findOverlayDialogWindow()).decorView
                        Column(Modifier.fillMaxWidth()) { repeat(this@DialogPlacementTest.lines) { Text("line", Modifier.height(24.dp)) } }
                    },
                    confirmButton = { Text("OK") },
                    properties = properties
                )
            }
        }
        rule.waitForIdle()
    }

    private fun keyboard(height: Int) {
        rule.runOnIdle { sendKeyboard(height) }
        rule.waitForIdle()
    }

    private fun sendKeyboard(height: Int, bars: Int = 0) {
        ViewCompat.dispatchApplyWindowInsets(
            decor.findCompose(),
            WindowInsetsCompat.Builder().setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, height))
                .setInsets(WindowInsetsCompat.Type.systemBars(), Insets.of(0, bars, 0, bars))
                .setVisible(WindowInsetsCompat.Type.ime(), height > 0).build()
        )
    }

    @Test
    fun theCardStaysInTheMiddleUntilTheKeyboardTakesTheLowerPart() {
        assertEquals(700, dialogCardTop(window = 2000, card = 600, top = 0, bottom = 0))
        assertEquals(700, dialogCardTop(window = 2000, card = 600, top = 100, bottom = 60))
        assertEquals(350, dialogCardTop(window = 2000, card = 600, top = 100, bottom = 800))
    }

    @Test
    fun aCardThatFillsTheRoomEndsExactlyAboveTheKeyboard() {
        assertEquals(100, dialogCardTop(window = 2000, card = 1100, top = 100, bottom = 800))
        assertEquals(100, dialogCardTop(window = 2000, card = 1840, top = 100, bottom = 60))
        assertEquals(100, dialogCardTop(window = 2000, card = 1900, top = 100, bottom = 0))
    }

    @Test
    fun theCardGoesAsFarAsTheKeyboard() {
        assertEquals(200, dialogCardStep(start = 200, end = 100, from = 0, to = 800, shown = 0))
        assertEquals(150, dialogCardStep(start = 200, end = 100, from = 0, to = 800, shown = 400))
        assertEquals(100, dialogCardStep(start = 200, end = 100, from = 0, to = 800, shown = 800))
        assertEquals(125, dialogCardStep(start = 100, end = 200, from = 800, to = 0, shown = 600))
        assertEquals("键盘没动时就在该在的地方", 200, dialogCardStep(start = 100, end = 200, from = 0, to = 0, shown = 0))
    }

    /** 系统说了键盘要停在多高，动画却一直没有放完 */
    @Test
    fun theCardClearsAKeyboardWhoseAnimationNeverFinishes() {
        show(UiStyle.Clean, lines = 60)
        val animation = WindowInsetsAnimation(WindowInsets.Type.ime(), null, 300)
        rule.runOnIdle { decor.findCompose().dispatchWindowInsetsAnimationPrepare(animation) }
        val height = rule.runOnIdle { decor.height }

        keyboard(height / 2)

        rule.runOnIdle { assertTrue("${card.boundsInRoot()} in $height", card.boundsInRoot().bottom <= height / 2f) }
    }

    @Test fun theCleanCardGoesStraightToItsPlace() = checkPath(UiStyle.Clean, lines = 12)
    @Test fun theMaterialCardGoesStraightToItsPlace() = checkPath(UiStyle.Material, lines = 12)

    @Test
    @Config(qualifiers = "w891dp-h411dp-land-xhdpi")
    fun theCleanCardGoesStraightToItsPlaceInLandscape() = checkPath(UiStyle.Clean, lines = 2)

    @Test
    @Config(qualifiers = "w891dp-h411dp-land-xhdpi")
    fun theMaterialCardGoesStraightToItsPlaceInLandscape() = checkPath(UiStyle.Material, lines = 2)

    /** 左右排时没占满，换回上下排又要高出一截 */
    @Test
    @Config(qualifiers = "w891dp-h411dp-land-xhdpi")
    fun aMediumCardGoesStraightToItsPlaceInLandscape() = checkPath(UiStyle.Clean, lines = 5)

    @Test
    @Config(qualifiers = "w891dp-h411dp-land-xhdpi")
    fun aLongCardGoesStraightToItsPlaceInLandscape() = checkPath(UiStyle.Clean, lines = 40)

    /** 打字时搜索结果变少或变多，原来记下的高度不能再用。这时只能边走边估，可以改主意，但不能一下子跳过去 */
    @Test
    @Config(qualifiers = "w891dp-h411dp-land-xhdpi")
    fun aCardThatBecameShortNeverJumpsInLandscape() = checkChangedText(before = 40, after = 1)

    @Test
    @Config(qualifiers = "w891dp-h411dp-land-xhdpi")
    fun aCardThatBecameShorterNeverJumpsInLandscape() = checkChangedText(before = 40, after = 5)

    @Test
    @Config(qualifiers = "w891dp-h411dp-land-xhdpi")
    fun aCardThatBecameTallerNeverJumpsInLandscape() = checkChangedText(before = 8, after = 40)

    private fun checkChangedText(before: Int, after: Int) {
        show(UiStyle.Clean, lines = before)
        val height = decor.height
        keyboard(height * 52 / 100)
        rule.runOnIdle { lines = after }
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
        val frames = sendAndStep(0, frames = 40)
        checkClear(height * 52 / 100, 0, frames)
        assertTrue("$frames", frames.zipWithNext().all { (from, to) -> abs(to.top - from.top) <= 48 })
        assertEquals("$frames", height / 2f, frames.last().center.y, 1f)
    }

    /** 键盘换成矮一些的面板，正文刚好放得下了，还是左右排 */
    @Test
    @Config(qualifiers = "w891dp-h411dp-land-xhdpi")
    fun aCardThatFitsUnderALowerKeyboardGoesStraightToItsPlaceInLandscape() {
        show(UiStyle.Clean, lines = 8)
        keyboard(decor.height * 58 / 100)
        rule.mainClock.autoAdvance = false
        checkMove(decor.height * 58 / 100, decor.height * 33 / 100)
    }

    /** 键盘还没升到顶，就改成只升一半 */
    @Test
    @Config(qualifiers = "w891dp-h411dp-land-xhdpi")
    fun aCardStaysClearWhenTheKeyboardSettlesForLessInLandscape() {
        show(UiStyle.Clean, lines = 5)
        val height = decor.height
        rule.mainClock.autoAdvance = false
        val less = height * 33 / 100
        for (steps in 2..7) {
            sendAndStep(height * 45 / 100, frames = steps)
            val shown = systemKeyboard(0, height * 45 / 100, steps - 1)
            val frames = sendAndStep(less, frames = 40)
            frames.forEachIndexed { i, bounds ->
                // 弹窗自己的动画会晚一两帧起步
                val covered = minOf(systemKeyboard(shown, less, i), systemKeyboard(shown, less, maxOf(i - 2, 0)))
                assertTrue("$steps: 第 $i 帧键盘有 $covered, $frames", bounds.bottom <= height - covered)
            }
            assertEquals("$steps: $frames", (height - less) / 2f, frames.last().center.y, 1f)
            sendAndStep(0, frames = 40)
        }
    }

    /** 键盘还没停下就换了高度，或者刚打开就收起 */
    @Test
    @Config(qualifiers = "w891dp-h411dp-land-xhdpi")
    fun aCardThatIsInterruptedEndsInTheRightPlaceInLandscape() {
        show(UiStyle.Clean, lines = 2)
        val rest = rule.runOnIdle { card.boundsInRoot() }
        val height = decor.height
        rule.mainClock.autoAdvance = false
        listOf(52, 45, 0, 52, 0).forEach { sendAndStep(height * it / 100, frames = 5) }
        assertEquals(rest, sendAndStep(0, frames = 40).last())
    }

    /** 没有键盘时，窗口打开后才收到系统栏的高度 */
    @Test
    @Config(qualifiers = "w891dp-h411dp-land-xhdpi")
    fun theCardStaysInTheMiddleWhenTheSystemBarsArrive() {
        show(UiStyle.Clean, lines = 8)
        val before = rule.runOnIdle { card.boundsInRoot() }
        rule.runOnIdle { sendKeyboard(0, bars = decor.height / 8) }
        rule.waitForIdle()
        rule.runOnIdle {
            val after = card.boundsInRoot()
            assertTrue("$before -> $after", after.height < before.height)
            assertEquals("$before -> $after", decor.height / 2f, after.center.y, 1f)
        }
    }

    /** 键盘打开、又高一截、变矮、收起，再一下子打开、收起 */
    private fun checkPath(style: UiStyle, lines: Int) {
        show(style, lines)
        val height = rule.runOnIdle { decor.height }
        val rest = rule.runOnIdle { card.boundsInRoot() }
        rule.mainClock.autoAdvance = false
        listOf(0, 45, 52, 45, 0, 52, 0).map { height * it / 100 }.zipWithNext { before, keyboard -> checkMove(before, keyboard) }
        assertEquals(rest, card.boundsInRoot())
    }

    /** 键盘从 [before] 走到 [keyboard]，卡片只朝一个方向走，一步也不大。键盘往下走时卡片一直露在它上面 */
    private fun checkMove(before: Int, keyboard: Int) {
        val height = decor.height
        val frames = sendAndStep(keyboard, frames = 40)
        val course = "$before -> $keyboard: $frames"
        // 键盘只矮一截时，事先不知道空出来的地方够不够换成平时的排法，卡片可能往下挪了一点才换
        val switched = keyboard in 1 until before && frames.zipWithNext().any { (from, to) -> to.height - from.height > before - keyboard }
        if (!switched) {
            assertTrue(course, frames.map { it.top }.staysOnCourse(1f))
            val length = abs(frames.last().top - frames.first().top)
            assertTrue(course, frames.zipWithNext().all { (from, to) -> abs(to.top - from.top) <= length / 3 + 1 })
        }
        assertTrue(course, frames.last().bottom <= height - keyboard)
        if (keyboard < before) checkClear(before, keyboard, frames)
    }

    private fun checkClear(before: Int, keyboard: Int, frames: List<Rect>) = frames.forEachIndexed { i, bounds ->
        val covered = systemKeyboard(before, keyboard, i)
        assertTrue("第 $i 帧键盘盖住了 $covered, $before -> $keyboard: $frames", bounds.bottom <= decor.height - covered)
    }

    private fun sendAndStep(keyboard: Int, frames: Int): List<Rect> {
        val seen = mutableListOf(card.boundsInRoot())
        rule.runOnIdle { sendKeyboard(keyboard) }
        repeat(frames) {
            rule.mainClock.advanceTimeByFrame()
            rule.runOnIdle { seen += card.boundsInRoot() }
        }
        return seen
    }

    /** 系统的键盘从 [from] 走到 [to]，第 [frame] 帧有多高 */
    private fun systemKeyboard(from: Int, to: Int, frame: Int): Int =
        from + ((to - from) * CubicBezierEasing(0.2f, 0f, 0f, 1f).transform((frame * 16 / 285f).coerceAtMost(1f))).roundToInt()

    /** 每一步都和走得最远的地方比，一点一点退回去也算退 */
    private fun List<Float>.staysOnCourse(slack: Float): Boolean {
        val rising = last() < first()
        var farthest = first()
        return all {
            farthest = if (rising) minOf(farthest, it) else maxOf(farthest, it)
            abs(it - farthest) <= slack
        }
    }

    @Test fun theCleanWindowKeepsItsSizeWhenTheKeyboardOpens() = checkKeyboard(UiStyle.Clean, lines = 1)
    @Test fun theMaterialWindowKeepsItsSizeWhenTheKeyboardOpens() = checkKeyboard(UiStyle.Material, lines = 1)
    @Test fun aLongCleanDialogShrinksInsteadOfGoingBehindTheKeyboard() = checkKeyboard(UiStyle.Clean, lines = 60)
    @Test fun aLongMaterialDialogShrinksInsteadOfGoingBehindTheKeyboard() = checkKeyboard(UiStyle.Material, lines = 60)

    @Test
    @Config(qualifiers = "w891dp-h411dp-land-xhdpi")
    fun theCleanWindowKeepsItsSizeInLandscape() = checkKeyboard(UiStyle.Clean, lines = 2)

    @Test
    @Config(qualifiers = "w891dp-h411dp-land-xhdpi")
    fun theMaterialWindowKeepsItsSizeInLandscape() = checkKeyboard(UiStyle.Material, lines = 2)

    private fun checkKeyboard(style: UiStyle, lines: Int) {
        show(style, lines)
        val height = rule.runOnIdle { decor.height }
        val rest = rule.runOnIdle { card.boundsInWindow() }
        assertTrue("$rest in $height", abs(rest.center.y - height / 2f) <= 1f)
        val keyboard = height * 45 / 100

        keyboard(keyboard)

        rule.runOnIdle {
            val bounds = card.boundsInWindow()
            assertEquals("窗口跟着键盘变了", height, decor.height)
            assertTrue("$bounds, keyboard at ${height - keyboard}", bounds.bottom <= height - keyboard && bounds.top >= 0f)
            assertTrue("$bounds", abs(bounds.center.y - (height - keyboard) / 2f) <= 1f)
            // 全屏的弹窗会接管状态栏，沉浸播放页藏起来的状态栏会跟着出来
            assertEquals(WindowManager.LayoutParams.WRAP_CONTENT, window().attributes.height)
        }

        keyboard(0)

        rule.runOnIdle { assertEquals(rest, card.boundsInWindow()) }
    }

    private fun window() = checkNotNull(decor.findCompose().findOverlayDialogWindow())

    @Test fun aTapAboveTheCleanCardClosesIt() = checkOutsideTap(UiStyle.Clean)
    @Test fun aTapAboveTheMaterialCardClosesIt() = checkOutsideTap(UiStyle.Material)

    private fun checkOutsideTap(style: UiStyle) {
        show(style)
        val inside = card.boundsInWindow().run { Offset(center.x, top + 12f) }
        val outside = card.boundsInWindow().run { Offset(center.x, top - 12f) }
        touch(inside)
        assertTrue("点在卡片上不该关掉", open)
        touch(outside, inside)
        assertTrue("从外面滑到卡片上再抬起不该关掉", open)
        touch(inside, outside)
        assertTrue("从卡片上滑到外面再抬起不该关掉", open)
        touch(outside)
        assertFalse("点在卡片外面应当关掉", open)
    }

    @Test
    fun aDialogThatMustBeAnsweredIgnoresTapsAroundTheCard() {
        show(UiStyle.Clean, properties = DialogProperties(dismissOnClickOutside = false, decorFitsSystemWindows = false))
        touch(card.boundsInWindow().run { Offset(center.x, bottom + 12f) })
        assertTrue(open)
    }

    private fun touch(down: Offset, up: Offset = down) {
        rule.runOnIdle { decor.touch(down, up) }
        rule.mainClock.advanceTimeBy(1_000)
        rule.waitForIdle()
    }
}

private fun View.findCompose(): View = checkNotNull(composeOrNull()) { "弹窗里没有 Compose 视图" }

private fun View.composeOrNull(): View? = when (this) {
    is ViewRootForTest -> view
    is ViewGroup -> (0 until childCount).firstNotNullOfOrNull { getChildAt(it).composeOrNull() }
    else -> null
}

private fun View.touch(down: Offset, up: Offset) {
    val start = SystemClock.uptimeMillis()
    for ((action, at) in listOf(MotionEvent.ACTION_DOWN to down, MotionEvent.ACTION_MOVE to up, MotionEvent.ACTION_UP to up)) {
        val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, at.x, at.y, 0)
        dispatchTouchEvent(event)
        event.recycle()
    }
}
