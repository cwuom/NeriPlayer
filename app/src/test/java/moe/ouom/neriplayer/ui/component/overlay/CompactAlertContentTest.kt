package moe.ouom.neriplayer.ui.component.overlay

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w800dp-h392dp-land-xhdpi")
class CompactAlertContentTest {
    @get:Rule val rule = createComposeRule()

    private var room by mutableStateOf(360.dp)

    private fun show(width: Dp = 560.dp, icon: (@Composable () -> Unit)? = null, buttons: Dp = 40.dp, body: @Composable () -> Unit) = rule.setContent {
        MaterialTheme {
            Box(Modifier.width(width).heightIn(max = room).testTag("dialog")) {
                CompactAlertContent(
                    icon = icon, title = { Text("Loud", Modifier.testTag("title")) }, text = { Box(Modifier.testTag("body")) { body() } },
                    iconColor = Color.Black, titleColor = Color.Black, textColor = Color.Black,
                    actions = { Box(Modifier.size(120.dp, buttons).testTag("actions")) }
                )
            }
        }
    }

    private fun bounds(tag: String) = rule.onNodeWithTag(tag).getUnclippedBoundsInRoot()

    /** 只有两行字的提示不该拆成左右两块，中间空一大片 */
    @Test
    fun `a short message reads from top to bottom`() {
        show { Text("Your volume is high.", Modifier.fillMaxWidth()) }
        val (title, body, actions) = listOf("title", "body", "actions").map(::bounds)
        assertTrue(title.bottom <= body.top && body.bottom <= actions.top)
        assertEquals(title.left.value, body.left.value, 0.5f)
        assertEquals(body.right.value, actions.right.value, 0.5f)
        assertTrue(bounds("dialog").run { bottom - top } < 220.dp)
    }

    @Test
    fun `a long message takes the full height next to its title`() {
        show { Text("line\n".repeat(60)) }
        val (title, body, actions) = listOf("title", "body", "actions").map(::bounds)
        assertTrue(title.right <= body.left && actions.right <= body.left)
        assertTrue(title.bottom <= actions.top)
        assertTrue(bounds("dialog").run { bottom - top } <= 360.dp)
    }

    /** 键盘弹出来时会换一种排法，正在打字的那个输入框必须还是同一个，宽度也不变 */
    @Test
    fun `typing goes on while the keyboard takes the room away`() {
        show { BasicTextField("night", {}, Modifier.fillMaxWidth().testTag("field")) }
        rule.onNodeWithTag("field").performClick().assertIsFocused()
        val before = bounds("field").width
        room = 150.dp
        rule.waitForIdle()
        assertTrue(bounds("title").right <= bounds("body").left)
        rule.onNodeWithTag("field").assertIsFocused()
        assertEquals(before.value, bounds("field").width.value, 0.5f)
    }

    /** 只剩一小条时，内容放得下就照常留白，放不下才把留白让出来 */
    @Test
    fun `the card keeps its padding while the content fits`() {
        room = 150.dp
        var lines by mutableStateOf(1)
        show { Text("line\n".repeat(lines)) }
        fun padding() = bounds("dialog").bottom - bounds("actions").bottom
        assertEquals(22f, padding().value, 1f)
        lines = 60
        rule.waitForIdle()
        assertEquals(4f, padding().value, 1f)
    }

    /** 三行按钮把高度占满时，先让出留白，标题还要看得见 */
    @Test
    fun `the padding gives way before the title does`() {
        room = 210.dp
        show(buttons = 164.dp) { Text("line") }
        rule.onNodeWithTag("title").assertIsDisplayed()
        assertTrue(bounds("title").run { bottom - top } >= 20.dp)
        assertTrue(bounds("actions").bottom <= bounds("dialog").bottom)
    }

    /** 键盘打开以后又高了一截时，按钮只能跟着往上，不能因为留白变少反而往下掉 */
    @Test
    fun `the buttons only move up while the keyboard grows`() {
        room = 240.dp
        show { Text("line\n".repeat(60)) }
        val bottoms = (240 downTo 160 step 8).map {
            room = it.dp
            rule.waitForIdle()
            bounds("actions").bottom
        }
        assertTrue("$bottoms", bottoms.zipWithNext().all { (before, after) -> after < before })
    }

    /** 键盘弹出来只剩一点高度时，宁可不画图标，按钮也要按得到 */
    @Test
    fun `an icon gives way to the buttons`() {
        room = 130.dp
        show(icon = { Box(Modifier.size(36.dp).testTag("icon")) }, buttons = 106.dp) { Text("line\n".repeat(60)) }
        val dialog = bounds("dialog")
        assertTrue(bounds("actions").run { top >= dialog.top && bottom <= dialog.bottom })
        rule.onNodeWithTag("icon").assertIsNotDisplayed()
        room = 360.dp
        rule.waitForIdle()
        rule.onNodeWithTag("icon").assertIsDisplayed()
        assertTrue(bounds("icon").right <= bounds("title").left)
    }

    /** 再窄也要排得下，不能出现负的宽度 */
    @Test
    fun `a sliver of a window does not break it`() {
        room = 40.dp
        show(width = 60.dp) { Text("line\n".repeat(20)) }
        rule.waitForIdle()
        assertTrue(bounds("dialog").width <= 60.dp)
    }
}
