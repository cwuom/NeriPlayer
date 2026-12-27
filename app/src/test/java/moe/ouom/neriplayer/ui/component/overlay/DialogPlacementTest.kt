package moe.ouom.neriplayer.ui.component.overlay

import android.app.Application
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsAnimation
import android.view.WindowManager
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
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

    private fun show(style: UiStyle, lines: Int = 1, properties: DialogProperties? = null) {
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
                        Column(Modifier.fillMaxWidth()) { repeat(lines) { Text("line", Modifier.height(24.dp)) } }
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

    private fun sendKeyboard(height: Int) {
        ViewCompat.dispatchApplyWindowInsets(
            decor.findCompose(),
            WindowInsetsCompat.Builder().setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, height))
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
        assertEquals(200, KeyboardMotion(shown = 0, from = 0, to = 800).between(200, 100))
        assertEquals(150, KeyboardMotion(shown = 400, from = 0, to = 800).between(200, 100))
        assertEquals(100, KeyboardMotion(shown = 800, from = 0, to = 800).between(200, 100))
        assertEquals(125, KeyboardMotion(shown = 600, from = 800, to = 0).between(100, 200))
        assertEquals("键盘没动时就在该在的地方", 200, KeyboardMotion(shown = 0, from = 0, to = 0).between(100, 200))
    }

    /** 新的高度正好落在两帧之间，按上一帧算起就会走过头再回来 */
    @Test
    fun theCardStartsOverWhenTheKeyboardChangesItsMind() {
        val opening = KeyboardMotion(shown = 388, from = 0, to = 480)
        assertEquals(KeyboardMotion(shown = 405, from = 0, to = 480), opening.advance(405, 480))
        val changed = opening.advance(405, 396)
        assertEquals(KeyboardMotion(shown = 405, from = 405, to = 396), changed)
        assertEquals(73, changed.between(73, 48))
        assertEquals(48, changed.advance(396, 396).between(73, 48))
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

    @Test
    @Config(qualifiers = "w891dp-h411dp-land-xhdpi")
    fun aLongCardGoesStraightToItsPlaceInLandscape() = checkPath(UiStyle.Clean, lines = 40)

    /** 键盘打开、又高一截、变矮、收起，每一段里卡片只朝一个方向走，一步也不大 */
    private fun checkPath(style: UiStyle, lines: Int) {
        show(style, lines)
        val height = rule.runOnIdle { decor.height }
        val rest = rule.runOnIdle { card.boundsInRoot() }
        rule.mainClock.autoAdvance = false
        var before = 0
        listOf(45, 52, 45, 0).map { height * it / 100 }.forEach { keyboard ->
            val frames = mutableListOf(card.boundsInRoot())
            rule.runOnIdle { sendKeyboard(keyboard) }
            repeat(40) {
                rule.mainClock.advanceTimeByFrame()
                rule.runOnIdle { frames += card.boundsInRoot() }
            }
            val steps = frames.zipWithNext { from, to -> to.top - from.top }
            assertTrue("$before -> $keyboard: $frames", steps.none { it > 1f } || steps.none { it < -1f })
            val length = abs(frames.last().top - frames.first().top)
            assertTrue("$before -> $keyboard: $frames", steps.all { abs(it) <= length / 3 + 1 })
            assertTrue("$before -> $keyboard: $frames", frames.last().bottom <= height - keyboard)
            before = keyboard
        }
        assertEquals(rest, card.boundsInRoot())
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
