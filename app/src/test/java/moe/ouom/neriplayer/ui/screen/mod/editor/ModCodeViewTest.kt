package moe.ouom.neriplayer.ui.screen.mod.editor

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewGroup
import android.widget.EditText
import androidx.activity.ComponentActivity
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.time.Duration
import moe.ouom.neriplayer.mod.authoring.script.ScriptApi
import moe.ouom.neriplayer.mod.authoring.script.ScriptChange
import moe.ouom.neriplayer.mod.authoring.script.ScriptDesk
import moe.ouom.neriplayer.mod.authoring.script.ScriptEdits
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ModCodeViewTest {
    private class Events : ModCodeEvents {
        val edits = ArrayList<String>()
        var carets = ArrayList<Int>()
        var caretMoves = 0
        var takesKeys = false
        val zooms = ArrayList<Float>()

        override fun onEdited(revision: Int, text: String, caret: Int) {
            edits += text
            carets += caret
        }

        override fun onCaretMoved() {
            caretMoves++
        }

        override fun onAnalysed() = Unit
        override fun onZoomed(by: Float, at: Float) {
            zooms += by
        }

        override fun onScrolled() = Unit
        override fun onFocusChanged(focused: Boolean) = Unit
        override fun onKey(event: KeyEvent): Boolean = takesKeys
    }

    private val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
    private val events = Events()
    private val view = ModCodeView(controller.get(), events).also { controller.get().setContentView(it) }
    private val input: EditText get() = (view.getChildAt(0) as ViewGroup).getChildAt(0) as EditText
    private val script = (1..4_000).joinToString("\n") { "const value$it = await request(\"https://example.com/$it\") // 第 $it 行" }
    private val desk = ScriptDesk(ScriptApi.parse(File("../np-submodule/NeriPlayer-Core/mod/assets/mod/api.json").readText()), chinese = true, language = "zh")

    @After
    fun tearDown() {
        controller.close()
    }

    private fun settle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(20))

    /** `|` 是光标 */
    private fun open(marked: String) {
        view.load(marked.replace("|", ""))
        settle()
        input.setSelection(marked.indexOf('|'))
    }

    private fun type(text: String) = text.forEach { input.text.replace(input.selectionStart, input.selectionEnd, it.toString()) }

    private fun shown() = StringBuilder(view.source).insert(input.selectionStart, "|").toString()

    @Test
    fun aLongScriptArrivesInPiecesButIsAlwaysReadWhole() {
        view.load(script)
        assertTrue("only the first lines are laid out at once", input.text.length < script.length / 10)
        assertFalse(input.isEnabled)
        view.insert("ignored while loading")
        view.apply(ScriptChange(0, 5, "", 0))
        view.showLine(3_900, isProblem = true)
        assertEquals(script, view.source)
        assertEquals("the whole script is analysed at once", listOf(script), events.edits)
        assertEquals("nothing to complete yet", listOf(-1), events.carets)

        settle()
        assertEquals(script, input.text.toString())
        assertTrue(input.isEnabled)
        assertEquals("loading is not an edit", 1, events.edits.size)
        assertEquals(3_899, input.layout.getLineForOffset(input.selectionStart))
        view.undo()
        assertEquals("loading cannot be undone", script, view.source)

        view.insert("x")
        assertEquals(2, events.edits.size)
        assertEquals(input.selectionStart, events.carets.last())
        view.undo()
        assertEquals(script, view.source)
    }

    @Test
    fun aNewerScriptReplacesTheOneStillLoading() {
        view.load(script)
        view.load("short")
        settle()
        assertEquals("short", input.text.toString())
        view.load(script)
        val other = script.replace("value", "other")
        view.load(other, ModCodePosition(caret = 40_000, scroll = 0))
        settle()
        assertEquals(other, input.text.toString())
        assertEquals("the place is kept", 40_000, view.position.caret)
    }

    @Test
    fun bracketsCloseThemselvesAndUndoInOneStep() {
        open("call|")
        type("('a")
        assertEquals("call('a|')", shown())
        type("')")
        assertEquals("typing what is already there only moves", "call('a')|", shown())
        type(" {")
        assertEquals("call('a') {|}", shown())
        type("\n")
        assertEquals("call('a') {\n  |\n}", shown())
        repeat(12) { view.undo() }
        assertEquals("call", view.source)
        repeat(12) { view.redo() }
        assertEquals("nothing is added a second time", "call('a') {\n  \n}", view.source)
    }

    @Test
    fun deletingAnOpeningBracketTakesTheOther() {
        open("call(|)")
        input.text.delete(4, 5)
        assertEquals("call|", shown())
        open("(|a)")
        input.text.delete(0, 1)
        assertEquals("|a)", shown())
    }

    @Test
    fun editsKeepTheSelection() {
        open("a\nb|")
        view.edit(ScriptEdits::toggleComment)
        assertEquals("a\n// b|", shown())
        view.undo()
        assertEquals("a\nb", view.source)
        view.edit { text, start, end -> ScriptEdits.move(text, start, end, up = true) }
        assertEquals("b\na", view.source)
        view.moveCaret(-100)
        assertEquals("|b\na", shown())
        assertEquals(1 to 1, view.caretPlace())
    }

    @Test
    fun onlyFreshResultsAreShown() {
        open("const a = 'text' // note|")
        view.applyColors(colors)
        val glance = desk.glance(view.source, -1)
        view.show(glance, view.revision - 1)
        assertEquals("an old result is ignored", 0, spans())
        view.show(glance, view.revision)
        assertEquals("keyword, text and comment", 3, spans())
        view.insert("x")
        view.show(glance, view.revision - 1)
        assertEquals("colors move along until the next result", 3, spans())
        view.showProblems(mapOf(0 to 1))
        view.showMatches(intArrayOf(6), 1, 0)
        settle()
        assertTrue("the caret has a place for the list", (view.caretBox()?.left ?: 0) > 0)
    }

    @Test
    fun resultsOfALongerScriptDoNoHarm() {
        open("find|")
        view.showMatches(intArrayOf(0, 5_000), 4, 1)
        settle()
        view.draw(Canvas(Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)))
        assertEquals("find", view.source)
    }

    private fun spans() = input.text.getSpans(0, input.text.length, android.text.style.ForegroundColorSpan::class.java).size

    @Test
    fun movingTheCaretIsReportedButTypingIsNot() {
        open("abc|")
        events.caretMoves = 0
        type("d")
        assertEquals(0, events.caretMoves)
        input.setSelection(1)
        assertEquals(1, events.caretMoves)
    }

    @Test
    fun keysAreOfferedToThePageFirst() {
        open("abc|")
        val down = KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_TAB)
        events.takesKeys = true
        assertTrue(input.onKeyDown(KeyEvent.KEYCODE_TAB, down))
        assertEquals("abc", view.source)
    }

    @Test
    fun theCaretHasAPlaceBeforeTheFirstLayout() {
        val fresh = ModCodeView(controller.get(), events)
        fresh.load("a\nbc")
        assertEquals(1 to 1, fresh.caretPlace())
        fresh.moveCaret(3)
        assertEquals(2 to 2, fresh.caretPlace())
    }

    @Test
    fun theTypingKeysMoveAndSelect() {
        open("neri.on('a', x)\nab\nsave(tit|le)")
        view.widenSelection()
        assertEquals("not analysed yet", "|", shown().filter { it == '|' })
        assertEquals(input.selectionStart, input.selectionEnd)
        view.show(desk.glance(view.source, -1), view.revision)
        view.widenSelection()
        assertEquals("title", view.source.substring(input.selectionStart, input.selectionEnd))
        input.setSelection(input.selectionEnd)
        view.moveLine(down = false)
        assertEquals(2 to 3, view.caretPlace())
        view.moveLine(down = true)
        assertEquals(3, view.caretPlace().first)
        var read = 0
        view.readAnalysed { _, _, caret -> read = caret }
        assertEquals(input.selectionEnd, read)
    }

    @Test
    fun twoFingersChangeTheTextSize() {
        open(script.take(20_000) + "|")
        val size = input.textSize
        view.scrollTo(0, 2_000)
        val line = input.layout.getLineForVertical(2_000)
        fingers(MotionEvent.ACTION_DOWN, 400f)
        fingers(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 400f, 600f)
        for (step in 1..6) fingers(MotionEvent.ACTION_MOVE, 400f - step * 20, 600f + step * 20)
        assertEquals("only the picture grows until the fingers leave", size, input.textSize, 0f)
        fingers(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 280f, 720f)
        fingers(MotionEvent.ACTION_UP, 280f)
        assertTrue("${events.zooms}", events.zooms.single() > 1.2f)
        assertEquals("nothing was selected or moved", view.source.length, input.selectionStart)

        view.setCodeSize(20f)
        settle()
        assertEquals("the same line stays on top", line, input.layout.getLineForVertical(view.scrollY + 1))
    }

    private var clock = 0L

    /** 代码横着滑过去时要停在行号右边，压在一起两样都看不清 */
    @Test
    fun codeNeverCoversTheLineNumbers() {
        val ink = Color.WHITE
        view.applyColors(ModCodeColors(ink, ink, 0, 0, 0, 0, 0, 0, 0, IntArray(5) { ink }, IntArray(3) { ink }))
        open("|" + "/".repeat(400) + "\n" + "/".repeat(400))
        val sideways = view.getChildAt(0)
        val still = numbers()
        assertTrue("the numbers are drawn", still.distinct().size > 1)
        sideways.scrollTo(300, 0)
        settle()
        assertEquals(300, sideways.scrollX)
        assertTrue("the numbers look the same", still.contentEquals(numbers()))
    }

    private fun numbers(): IntArray {
        val picture = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(picture))
        val width = input.paddingLeft - (14 * input.resources.displayMetrics.density).toInt()
        return IntArray(width * view.height).also { picture.getPixels(it, 0, width, 0, 0, width, view.height) }
    }

    private fun fingers(action: Int, vararg heights: Float) {
        clock += 16
        val properties = Array(heights.size) { index -> MotionEvent.PointerProperties().apply { id = index } }
        val places = Array(heights.size) { index -> MotionEvent.PointerCoords().apply { x = 200f; y = heights[index]; pressure = 1f; size = 1f } }
        val event = MotionEvent.obtain(0, clock, action, heights.size, properties, places, 0, 0, 1f, 1f, 0, 0, 0, 0)
        view.dispatchTouchEvent(event)
        event.recycle()
    }

    @Test
    fun piecesEndAtLineBreaks() {
        assertEquals(listOf(2, 4, 5, 5), listOf(1, 2, 3, 9).map { endOfLines("a\nb\nc", 0, it) })
        assertEquals(4, endOfLines("a\nb\nc", 2, 1))
    }

    @Test
    fun popupStaysInside() {
        assertEquals("below the line", 40, popupOffset(10, 20, 40, 800, 600, 400, 200).y)
        assertEquals("above when there is no room", 300, popupOffset(10, 500, 520, 800, 600, 400, 200).y)
        assertEquals("moved to the left", 400, popupOffset(700, 20, 40, 800, 600, 400, 200).x)
        assertEquals("a small area", 100, popupOffset(700, 150, 170, 300, 300, 400, 200).y)
        assertNull(mostRelevant(emptyList(), 1))
    }

    private val colors = ModCodeColors(0, 0, 0, 0, 0, 0, 0, 0, 0, IntArray(5) { it + 1 }, IntArray(3))
}
