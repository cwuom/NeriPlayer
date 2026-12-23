package moe.ouom.neriplayer.ui.screen.mod.editor

import android.os.Looper
import android.widget.EditText
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.time.Duration
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ModCodeViewTest {
    private val scope = MainScope()
    private val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
    private var edits = 0
    private val view = ModCodeView(controller.get(), scope) { edits++ }.also { controller.get().setContentView(it) }
    private val input: EditText get() = (view.getChildAt(0) as ViewGroup).getChildAt(0) as EditText
    private val script = (1..4_000).joinToString("\n") { "const value$it = await request(\"https://example.com/$it\") // 第 $it 行" }

    @After
    fun tearDown() {
        scope.cancel()
        controller.close()
    }

    private fun settle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(20))

    @Test
    fun aLongScriptArrivesInPiecesButIsAlwaysReadWhole() {
        view.load(script)
        assertTrue("only the first lines are laid out at once", input.text.length < script.length / 10)
        assertFalse(input.isEnabled)
        view.insert("ignored while loading")
        view.showProblem(3_900)
        assertEquals(script, view.source)

        settle()
        assertEquals(script, input.text.toString())
        assertTrue(input.isEnabled)
        assertEquals("loading is not an edit", 0, edits)
        assertEquals(3_899, input.layout.getLineForOffset(input.selectionStart))
        view.undo()
        assertEquals("loading cannot be undone", script, view.source)

        view.insert("x")
        assertEquals(1, edits)
        assertEquals(script.length + 1, view.source.length)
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
        view.load(other)
        settle()
        assertEquals(other, input.text.toString())
    }

    @Test
    fun piecesEndAtLineBreaks() {
        assertEquals(listOf(2, 4, 5, 5), listOf(1, 2, 3, 9).map { endOfLines("a\nb\nc", 0, it) })
        assertEquals(4, endOfLines("a\nb\nc", 2, 1))
    }
}
