package moe.ouom.neriplayer.ui.component.focus

import android.app.Application
import android.widget.EditText
import androidx.activity.ComponentActivity
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [35], qualifiers = "w400dp-h600dp-mdpi")
class FocusRingTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val page = ScrollState(0)
    private lateinit var input: InputModeManager
    private lateinit var focus: FocusManager
    private lateinit var editor: EditText
    private var redraws = 0

    @Before
    fun useARemote() = InstrumentationRegistry.getInstrumentation().setInTouchMode(false)

    private fun show(content: @Composable ColumnScope.() -> Unit) {
        rule.setContent {
            input = LocalInputModeManager.current
            focus = LocalFocusManager.current
            MaterialTheme(lightColorScheme(primary = Color.Red, surface = Color.White)) {
                Column(Modifier.fillMaxSize().testTag("page").background(Color.White).focusRing().drawBehind { redraws++ }, content = content)
            }
        }
        rule.runOnIdle { input.requestInputMode(InputMode.Keyboard) }
    }

    /** 顶栏 100dp，下面是能滚动的列表 */
    private fun showList() = show {
        Box(Modifier.size(80.dp, 100.dp))
        Column(Modifier.height(300.dp).verticalScroll(page)) {
            repeat(20) { Box(Modifier.padding(start = 20.dp, top = 20.dp).size(100.dp, 40.dp).testTag("row$it").focusable()) }
        }
    }

    /** 红框最外沿围住的范围；没有框时为空 */
    private fun ring(): Rect? {
        rule.waitForIdle()
        val pixels = rule.onNodeWithTag("page").captureToImage().toPixelMap()
        val red = Color.Red.toArgb()
        val found = (0 until pixels.height).flatMap { y -> (0 until pixels.width).filter { x -> pixels[x, y].toArgb() == red }.map { x -> x to y } }
        if (found.isEmpty()) return null
        return Rect(
            found.minOf { it.first }.toFloat(), found.minOf { it.second }.toFloat(),
            found.maxOf { it.first } + 1f, found.maxOf { it.second } + 1f
        )
    }

    /** 框比控件大一圈：外扩 2dp，线宽 3dp 的一半在外面；抗锯齿的半个像素不是纯红 */
    private fun assertRingAround(left: Float, top: Float, right: Float, bottom: Float) {
        val ring = checkNotNull(ring()) { "没有焦点框" }
        val near = listOf(ring.left - left, ring.top - top, right - ring.right, bottom - ring.bottom).all { it in -4f..-2f }
        assertTrue("$ring 不在 ($left, $top, $right, $bottom) 外面一圈", near)
    }

    @Test
    fun theRingFollowsTheFocusedItem() {
        showList()
        assertNull(ring())
        rule.onNodeWithTag("row0").requestFocus()
        assertRingAround(20f, 120f, 120f, 160f)
        rule.onNodeWithTag("row2").requestFocus()
        assertRingAround(20f, 240f, 120f, 280f)
    }

    /** 控件自己被选中时没有任何变化，也要有人负责重画 */
    @Test
    fun movingTheFocusRedrawsEvenWhenNothingElseChanges() {
        showList()
        rule.onNodeWithTag("row0").requestFocus()
        rule.waitForIdle()
        val before = redraws
        rule.onNodeWithTag("row1").requestFocus()
        rule.waitForIdle()
        assertTrue("$before -> $redraws", redraws > before)
        rule.waitForIdle()
        val settled = redraws
        rule.mainClock.advanceTimeBy(1_000)
        assertEquals("停下来以后不再重画", settled, redraws)
    }

    @Test
    fun theRingMovesWithTheListAndStopsAtItsEdge() {
        showList()
        rule.onNodeWithTag("row2").requestFocus()
        rule.waitForIdle()
        scrollTo(60)
        assertRingAround(20f, 180f, 120f, 220f)
        scrollTo(160)
        assertRingAround(20f, 100f, 120f, 120f)
        scrollTo(400)
        assertNull("滚出去的那一项不能把框画到顶栏上", ring())
        scrollTo(0)
        assertRingAround(20f, 240f, 120f, 280f)
    }

    private fun scrollTo(value: Int) {
        rule.runOnUiThread { page.dispatchRawDelta((value - page.value).toFloat()) }
        rule.waitForIdle()
        assertEquals(value, page.value)
    }

    @Test
    fun touchingTheScreenHidesTheRing() {
        showList()
        rule.onNodeWithTag("row0").requestFocus()
        assertRingAround(20f, 120f, 120f, 160f)
        InstrumentationRegistry.getInstrumentation().setInTouchMode(true)
        assertNull(ring())
    }

    @Test
    fun nothingIsDrawnOnceTheFocusIsGone() {
        showList()
        rule.onNodeWithTag("row0").requestFocus()
        assertRingAround(20f, 120f, 120f, 160f)
        rule.runOnUiThread { focus.clearFocus(force = true) }
        assertNull(ring())
    }

    /** 读屏内容被整个换掉的控件查不到自己，框仍要画出来 */
    @Test
    fun aControlHiddenFromScreenReadersStillGetsARing() {
        show {
            Box(Modifier.padding(30.dp).clearAndSetSemantics { }) { Box(Modifier.size(100.dp, 40.dp).focusable()) }
        }
        rule.runOnUiThread { focus.moveFocus(FocusDirection.Next) }
        assertRingAround(30f, 30f, 130f, 70f)
    }

    /** 代码编辑器这类系统控件有自己的光标 */
    @Test
    fun embeddedEditorsKeepTheirOwnCursorOnly() {
        show { AndroidView({ EditText(it).also { view -> editor = view } }, Modifier.size(200.dp, 80.dp)) }
        rule.runOnUiThread { assertTrue(editor.requestFocus()) }
        assertNull(ring())
    }
}
