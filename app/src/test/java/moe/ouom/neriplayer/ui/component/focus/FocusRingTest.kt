package moe.ouom.neriplayer.ui.component.focus

import android.app.Application
import android.widget.EditText
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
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
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.relocation.BringIntoViewModifierNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [35], qualifiers = "w400dp-h600dp-mdpi")
class FocusRingTest {
    @get:Rule
    val rule = createRemoteControlRule()

    private val page = ScrollState(0)
    private lateinit var input: InputModeManager
    private lateinit var focus: FocusManager
    private lateinit var editor: EditText
    private var redraws = 0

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
        ring()
        assertEquals("没有动过就不用重画", 0, redrawsDuring { ring() })
        assertTrue("焦点换了一项", redrawsDuring { rule.onNodeWithTag("row1").requestFocus(); ring() } > 0)
        assertEquals("停下来以后不再重画", 0, redrawsDuring { ring() })
    }

    private fun redrawsDuring(action: () -> Unit): Int = redraws.let { before -> action(); redraws - before }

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
        rule.runOnUiThread { touchTheScreen() }
        assertNull(ring())
    }

    /** 测试里点一下不会经过窗口，直接告诉它 */
    private fun touchTheScreen() {
        val window = rule.activity.window.decorView.parent
        ReflectionHelpers.callInstanceMethod<Boolean>(window, "ensureTouchMode", ClassParameter.from(Boolean::class.javaPrimitiveType, true))
    }

    /** 页面上还有别的控件时系统会马上另选一项，所以这里只放一个 */
    @Test
    fun nothingIsDrawnOnceTheFocusIsGone() {
        val shown = mutableStateOf(true)
        show { if (shown.value) Box(Modifier.padding(30.dp).size(100.dp, 40.dp).testTag("only").focusable()) }
        rule.onNodeWithTag("only").requestFocus()
        assertRingAround(30f, 30f, 130f, 70f)
        rule.runOnIdle { shown.value = false }
        assertNull(ring())
    }

    /** 读屏内容被整个换掉的控件查不到自己，框仍要画出来 */
    @Test
    fun aControlHiddenFromScreenReadersStillGetsARing() {
        show { Box(Modifier.padding(30.dp).clearAndSetSemantics { }.size(100.dp, 40.dp).focusable()) }
        rule.runOnUiThread { focus.moveFocus(FocusDirection.Next) }
        assertRingAround(30f, 30f, 130f, 70f)
    }

    /** 能点的行多半把边距放在里面，只有边距滚出去时框也不能画到列表外面 */
    @Test
    fun aRowWithItsPaddingInsideStopsAtTheEdgeOfTheListToo() {
        show {
            Box(Modifier.size(80.dp, 100.dp))
            Column(Modifier.padding(start = 10.dp).height(300.dp).verticalScroll(page)) {
                repeat(20) { Box(Modifier.testTag("row$it").focusable().padding(20.dp).size(100.dp, 40.dp)) }
            }
        }
        rule.onNodeWithTag("row1").requestFocus()
        assertRingAround(10f, 180f, 150f, 260f)
        scrollTo(90)
        assertRingAround(10f, 100f, 150f, 170f)
    }

    /** 焦点框只画在上面，方向键停在哪里要和没有它时一样 */
    @Test
    fun theRingDoesNotChangeWhereTheArrowKeysGo() {
        val ringed = mutableStateOf(false)
        show {
            Row {
                Row(if (ringed.value) Modifier.focusRing() else Modifier) {
                    repeat(3) { Box(Modifier.padding(end = 8.dp).size(48.dp).testTag("action$it").focusable()) }
                }
                Box(Modifier.padding(top = 1.dp).size(42.dp).testTag("refresh").focusable())
            }
            Box(Modifier.padding(start = 90.dp, top = 11.dp).size(130.dp, 60.dp).testTag("card").focusable())
        }
        fun aboveTheCard(): String {
            rule.onNodeWithTag("card").requestFocus()
            rule.runOnUiThread { focus.moveFocus(FocusDirection.Up) }
            rule.waitForIdle()
            return listOf("action0", "action1", "action2", "refresh").single { tag ->
                rule.onNodeWithTag(tag).fetchSemanticsNode().config.getOrElse(SemanticsProperties.Focused) { false }
            }
        }
        val plain = aboveTheCard()
        rule.runOnIdle { ringed.value = true }
        assertEquals(plain, aboveTheCard())
    }

    /** 选中的长文字滚动时，框也只围住看得见的部分 */
    @Test
    fun selectableTextGetsARingInsideItsScrollArea() {
        show {
            Box(Modifier.size(80.dp, 100.dp))
            SelectableText(Modifier.padding(start = 10.dp).height(200.dp).verticalScroll(page)) { Box(Modifier.size(200.dp, 900.dp)) }
        }
        rule.runOnUiThread { focus.moveFocus(FocusDirection.Next) }
        scrollTo(300)
        assertRingAround(10f, 100f, 210f, 300f)
    }

    /** 模组页面上的字外面还有一层能停的位置，几行字时停不住，不能因此认不出里面选中的这一段 */
    @Test
    fun aShortSelectableTextInsideAReadingStopIsClippedToo() {
        show {
            Box(Modifier.size(80.dp, 100.dp))
            Column(Modifier.padding(start = 10.dp).height(300.dp).verticalScroll(page)) {
                SelectableText(Modifier.readingStop()) { Box(Modifier.size(200.dp, 40.dp)) }
                Box(Modifier.size(200.dp, 900.dp))
            }
        }
        rule.runOnUiThread { focus.moveFocus(FocusDirection.Next) }
        assertRingAround(10f, 100f, 210f, 140f)
        scrollTo(20)
        assertRingAround(10f, 100f, 210f, 120f)
    }

    @Test
    fun selectableTextKeepsTheFocusWhenItIsScrolledFarAway() {
        val list = LazyListState()
        show {
            LazyColumn(Modifier.padding(start = 10.dp).height(300.dp), list) {
                item { SelectableText(Modifier.padding(top = 20.dp)) { Box(Modifier.size(200.dp, 40.dp)) } }
                items(100) { Box(Modifier.size(200.dp, 100.dp)) }
            }
        }
        rule.runOnUiThread { focus.moveFocus(FocusDirection.Next) }
        assertRingAround(10f, 20f, 210f, 60f)
        rule.runOnIdle { list.requestScrollToItem(60) }
        assertNull(ring())
        rule.runOnIdle { list.requestScrollToItem(0) }
        assertRingAround(10f, 20f, 210f, 60f)
    }

    /** 收起以后不能还抓着原来那一页的控件；换一页、换一项都要重新认 */
    @Test
    fun theRingFindsTheNextItemAfterItsPageIsGone() {
        val second = mutableStateOf(false)
        show {
            val tag = if (second.value) "second" else "first"
            key(tag) { Box(Modifier.padding(start = if (second.value) 60.dp else 20.dp, top = 20.dp).size(100.dp, 40.dp).testTag(tag).focusable()) }
        }
        rule.onNodeWithTag("first").requestFocus()
        assertRingAround(20f, 20f, 120f, 60f)
        rule.runOnIdle { second.value = true }
        rule.onNodeWithTag("second").requestFocus()
        assertRingAround(60f, 20f, 160f, 60f)
    }

    /** 外层还在滚过去的途中，要露出来的那一项没了，不能改成把整块区域都滚出来 */
    @Test
    fun aRequestWhoseItemIsGoneKeepsItsLastPlace() {
        var asked: (() -> Rect?)? = null
        val shown = mutableStateOf(true)
        rule.setContent {
            input = LocalInputModeManager.current
            Box(OutsideScroller { asked = it }.size(300.dp, 500.dp).focusRing()) {
                if (shown.value) Box(Modifier.padding(start = 20.dp, top = 40.dp).size(100.dp, 40.dp).testTag("item").focusable())
            }
        }
        rule.runOnIdle { input.requestInputMode(InputMode.Keyboard) }
        rule.onNodeWithTag("item").requestFocus()
        val item = Rect(20f, 40f, 120f, 80f)
        assertEquals(item, rule.runOnIdle { asked?.invoke() })
        rule.runOnIdle { shown.value = false }
        assertEquals(item, rule.runOnIdle { asked?.invoke() })
    }

    /** 代码编辑器这类系统控件有自己的光标 */
    @Test
    fun embeddedEditorsKeepTheirOwnCursorOnly() {
        show { AndroidView({ EditText(it).also { view -> editor = view } }, Modifier.size(200.dp, 80.dp)) }
        rule.runOnUiThread { assertTrue(editor.requestFocus()) }
        assertNull(ring())
    }
}

/** 站在焦点框外面，只记下它交上来的滚动请求 */
private data class OutsideScroller(val onAsked: (() -> Rect?) -> Unit) : ModifierNodeElement<OutsideScrollerNode>() {
    override fun create() = OutsideScrollerNode(onAsked)
    override fun update(node: OutsideScrollerNode) = Unit
}

private class OutsideScrollerNode(private val onAsked: (() -> Rect?) -> Unit) : Modifier.Node(), BringIntoViewModifierNode {
    override suspend fun bringIntoView(childCoordinates: LayoutCoordinates, boundsProvider: () -> Rect?) = onAsked(boundsProvider)
}
