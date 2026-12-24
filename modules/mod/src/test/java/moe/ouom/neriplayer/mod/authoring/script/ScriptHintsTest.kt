package moe.ouom.neriplayer.mod.authoring.script

import moe.ouom.neriplayer.mod.authoring.script.ScriptCompletionTest.Companion.api
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 竖线表示光标 */
class ScriptHintsTest {
    private fun hint(code: String): ScriptHint? {
        val text = code.replace("|", "")
        return ScriptHints.at(text, ScriptScanner(text).scan(), code.indexOf('|'), api)
    }

    /** 当前参数用方括号标出来 */
    private fun shown(code: String): String? = hint(code)?.let { found ->
        found.current?.let { StringBuilder(found.signature).insert(it.last + 1, "]").insert(it.first, "[").toString() } ?: found.signature
    }

    @Test
    fun namesTheArgumentBeingWritten() {
        assertEquals("neri.http.fetch([url], options?)", shown("await neri.http.fetch(|)"))
        assertEquals("neri.http.fetch([url], options?)", shown("await neri.http.fetch('https://a.example/?x=1,2|')"))
        assertEquals("neri.http.fetch(url, [options?])", shown("await neri.http.fetch(url, |)"))
        assertEquals("inside an object", "neri.http.fetch(url, [options?])", shown("neri.http.fetch(url, { method: 'POST', headers: { a: 1, |} })"))
        assertEquals("other calls are looked through", "neri.storage.set(key, [value])", shown("neri.storage.set('a', pack([1, 2, |]))"))
        assertEquals("one too many", "neri.ui.toast(message)", shown("neri.ui.toast('a', |)"))
        assertEquals("neri.settings.all()", shown("neri.settings.all(|)"))
    }

    @Test
    fun saysNothingElsewhere() {
        assertNull(hint("|"))
        assertNull(hint("neri.http.fetch(url)|"))
        assertNull(hint("format(|)"))
        assertNull("the body of a callback is new code", hint("neri.hook('lyrics.load', async (input) => { | })"))
        assertNull(hint("neri.on('player.track', function (state) {\n  const a = |\n})"))
        assertNull(hint("neri.ui.toast( // say |hi\n)"))
    }

    @Test
    fun widensTheSelectionStepByStep() {
        val text = "neri.on('player.track', (state) => {\n  save({ title: state.song })\n})\nlast()"
        val tokens = ScriptScanner(text).scan()
        fun steps(at: Int, count: Int): List<String> {
            var range = intArrayOf(at, at)
            return List(count) {
                range = ScriptEdits.widen(text, tokens, range[0], range[1])
                text.substring(range[0], range[1])
            }
        }
        assertEquals(
            listOf("title", "title: state.song", "{ title: state.song }", "({ title: state.song })", "save({ title: state.song })", "  save({ title: state.song })"),
            steps(text.indexOf("title") + 2, 6)
        )
        assertEquals(listOf("track", "player.track", "'player.track'"), steps(text.indexOf("track"), 3))
        assertEquals("the end is everything", text, steps(text.length, 3).last())
    }
}
