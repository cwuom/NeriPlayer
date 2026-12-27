package moe.ouom.neriplayer.mod.authoring.script

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScriptEditsTest {
    /** `|` 是光标，两个 `|` 之间是选区 */
    private class Marked(marked: String) {
        val start = marked.indexOf('|')
        val end = marked.lastIndexOf('|').let { if (it == start) it else it - 1 }
        val text = marked.replace("|", "")
    }

    private fun result(text: String, change: ScriptChange?): String? {
        if (change == null) return null
        val changed = text.replaceRange(change.from, change.to, change.text)
        val end = StringBuilder(changed).insert(change.selectionEnd, "|")
        return (if (change.selectionStart == change.selectionEnd) end else end.insert(change.selectionStart, "|")).toString()
    }

    private fun typed(marked: String, char: Char) = Marked(marked).let { result(it.text, ScriptEdits.typed(it.text, it.start, it.end, char)) }

    private fun edit(marked: String, action: (String, Int, Int) -> ScriptChange?) = Marked(marked).let { result(it.text, action(it.text, it.start, it.end)) }

    @Test
    fun bracketsAndQuotesComeInPairs() {
        assertEquals("call(|)", typed("call|", '('))
        assertEquals("call('|')", typed("call(|)", '\''))
        assertEquals("[(|)]", typed("[|]", '('))
        assertNull("something follows", typed("|name", '('))
        assertNull("an apostrophe", typed("it|", '\''))
        assertNull("prose in a comment", typed("// say |", '"'))
        assertNull("closing a string that is already open", typed("'abc|", '\''))
        assertNull(typed("a|", 'b'))
    }

    @Test
    fun aSelectionIsWrapped() {
        assertEquals("(|name|)", typed("|name|", '('))
        assertEquals("'|a b|'", typed("|a b|", '\''))
    }

    @Test
    fun typingWhatIsAlreadyThereOnlyMoves() {
        assertEquals("call()|", typed("call(|)", ')'))
        assertEquals("'a'|", typed("'a|'", '\''))
        assertEquals("  })|", typed("  }|)", ')'))
        assertNull("one more is needed", typed("((a|)", ')'))
    }

    @Test
    fun newLinesKeepTheIndent() {
        assertEquals("  a\n  |", typed("  a|", '\n'))
        assertEquals("  if (x) {\n    |\n  }", typed("  if (x) {|}", '\n'))
        assertEquals("f(\n  |", typed("f(|", '\n'))
        assertEquals("only what is before the cursor counts", "  f\n  |({ a: 1 })", typed("  f|({ a: 1 })", '\n'))
        assertEquals("\n|", typed("|", '\n'))
        assertEquals("the header goes on", "/**\n * |", typed("/**|", '\n'))
        assertEquals("/**\n * @neri 1\n * |", typed("/**\n * @neri 1|", '\n'))
        assertEquals(" */\n |", typed(" */|", '\n'))
    }

    @Test
    fun deletingAnOpeningBracketTakesThePair() {
        assertTrue(ScriptEdits.removesPartner("call)", 4, '('))
        assertTrue(ScriptEdits.removesPartner("a = '", 4, '\''))
        assertFalse(ScriptEdits.removesPartner("(a)", 2, '('))
        assertFalse(ScriptEdits.removesPartner("call", 4, '('))
        assertFalse(ScriptEdits.removesPartner("call", 2, 'a'))
    }

    @Test
    fun commentsAreToggledPerLine() {
        val comment = ScriptEdits::toggleComment
        assertEquals("  // a|", edit("  a|", comment))
        assertEquals("  a|", edit("  // a|", comment))
        assertEquals("x\n|  // a\n\n  //   b|\ny", edit("x\n  |a\n\n    b|\ny", comment))
        assertEquals("|  a\n    b|", edit("|  // a\n  //   b|", comment))
        assertEquals("// |", edit("|", comment))
    }

    @Test
    fun linesAreIndentedCopiedMovedAndDeleted() {
        assertEquals("|  a\n  b|\nc", edit("|a\nb\n|c", ScriptEdits::tab))
        assertEquals("ab  |", edit("ab|", ScriptEdits::tab))
        assertEquals("a |", edit("a|", ScriptEdits::tab))
        assertEquals("|a\nb|", edit("|  a\n b|", ScriptEdits::outdent))
        assertEquals("|a", edit("\t|a", ScriptEdits::outdent))
        assertEquals("ab\nab|\nc", edit("ab|\nc", ScriptEdits::duplicate))
        assertEquals("a\n|c", edit("a\nb|b\nc", ScriptEdits::deleteLines))
        assertEquals("a|", edit("a\nb|b", ScriptEdits::deleteLines))
        assertEquals("|", edit("b|b", ScriptEdits::deleteLines))
        assertEquals("b|\na\nc", edit("a\nb|\nc") { text, start, end -> ScriptEdits.move(text, start, end, up = true) })
        assertEquals("a\nc\nb|", edit("a\nb|\nc") { text, start, end -> ScriptEdits.move(text, start, end, up = false) })
        assertEquals("the last line has no line break to keep selected", "b\n|a|", edit("|a\n|b") { text, start, end -> ScriptEdits.move(text, start, end, up = false) })
        assertNull(edit("a|\nb") { text, start, end -> ScriptEdits.move(text, start, end, up = true) })
        assertNull(edit("a\nb|") { text, start, end -> ScriptEdits.move(text, start, end, up = false) })
    }

    @Test
    fun bracketsFindTheirPartner() {
        fun match(marked: String): List<Int>? {
            val at = Marked(marked)
            return ScriptEdits.matchingBrackets(at.text, ScriptScanner(at.text).scan(), at.start)?.toList()
        }
        assertEquals(listOf(1, 10), match("f(|')', [1])"))
        assertEquals(listOf(1, 10), match("f(')', [1])|"))
        assertEquals(listOf(0, 1), match("|()"))
        assertNull(match("f('(|')"))
        assertNull(match("f(|"))
        assertNull(match("a|b"))
    }

    @Test
    fun searchesAndReplaces() {
        val text = "Song song\nsongs"
        assertArrayEquals(intArrayOf(0, 5, 10), ScriptSearch("song").find(text))
        assertArrayEquals(intArrayOf(5, 10), ScriptSearch("song", ignoreCase = false).find(text))
        assertEquals(0, ScriptSearch("").find(text).size)
        assertEquals("T T\nT|s", result(text, ScriptSearch("song").replaceAll(text, "T")))
        assertNull(ScriptSearch("nothing").replaceAll(text, "T"))
        assertEquals("Song T|\nsongs", result(text, ScriptSearch("song").replaceOne(text, 1, "T")))
        assertEquals("starts over at the end", "T| song\nsongs", result(text, ScriptSearch("song").replaceOne(text, 11, "T")))
        assertNull(ScriptSearch("nothing").replaceOne(text, 0, "T"))
        val many = "a".repeat(10_050)
        assertEquals("only what is shown is limited", 10_000, ScriptSearch("a").find(many).size)
        assertEquals("b".repeat(10_050) + "|", result(many, ScriptSearch("a").replaceAll(many, "b")))
        assertEquals(12, ScriptSearch(":12").line)
        assertNull(ScriptSearch(":x").line)
        assertNull(ScriptSearch(":0").line)
    }

    @Test
    fun wideCharactersTakeTwoColumns() {
        assertEquals(0, longestLine(""))
        assertEquals(6, longestLine("ab\n汉字ab\nabc"))
    }

    @Test
    fun aLongScriptIsReadInOneGo() {
        val desk = ScriptDesk(ScriptCompletionTest.api, chinese = true, language = "zh")
        val line = "const response = await neri.http.fetch(`https://example.com/\${page}`, { timeout: 10000 }) // 第一页\n"
        val text = "/**\n * @neri 1\n * @id a.b\n * @name A\n * @permission network example.com\n */\n" + line.repeat(5_000) + "neri.ht"
        repeat(3) { desk.review(desk.glance(text, text.length)) }
        val started = System.nanoTime()
        val glance = desk.glance(text, text.length)
        val glanced = System.nanoTime()
        val review = desk.review(glance)
        println("${text.length} characters: glance ${(glanced - started) / 1_000_000} ms, review ${(System.nanoTime() - glanced) / 1_000_000} ms")
        assertEquals("http", glance.suggestions.first().label)
        assertEquals("only the name that is still being typed", listOf("neri.ht"), review.problems.map(ScriptProblem::detail))
    }

    /** `|` 是光标，返回输入以后的样子 */
    private fun typeWide(marked: String, char: Char): String {
        val at = marked.indexOf('|')
        val text = marked.replace("|", "")
        val change = ScriptEdits.typed(text, at, at, char) ?: ScriptChange(at, at, char.toString(), at + 1)
        return StringBuilder(text).replace(change.from, change.to, change.text).insert(change.selectionStart, "|").toString()
    }

    @Test
    fun chinesePunctuationBecomesCode() {
        assertEquals("neri.|", typeWide("neri|", '。'))
        assertEquals("call(|)", typeWide("call|", '（'))
        assertEquals("call()|", typeWide("call(|)", '）'))
        assertEquals("a = \"|\"", typeWide("a = |", '“'))
        assertEquals("the other half ends the text", "a = \"你好\"|", typeWide("a = \"你好|\"", '”'))
        assertEquals("[|]", typeWide("|", '【'))
        assertEquals("`|`", typeWide("|", '·'))
        assertEquals("a ? b : c;|", typeWide("a ? b : c|", '；'))
        assertEquals("`\${a.|}`", typeWide("`\${a|}`", '。'))
    }

    @Test
    fun chinesePunctuationStaysInTextAndComments() {
        assertEquals("a = '你好，|'", typeWide("a = '你好|'", '，'))
        assertEquals("a = \"他说“你好”|\"", typeWide("a = \"他说“你好|\"", '”'))
        assertEquals("// 第一步。|", typeWide("// 第一步|", '。'))
        assertEquals("/*\n说明，|\n*/", typeWide("/*\n说明|\n*/", '，'))
        assertEquals("`第一行\n第二行，|`", typeWide("`第一行\n第二行|`", '，'))
        assertEquals("letters are not punctuation", "Ａ|", typeWide("|", 'Ａ'))
    }

    @Test
    fun aLineStillBeingWrittenDoesNotSwallowTheNext() {
        val api = ScriptApi.parse(java.io.File(System.getProperty("neri.mod.assets"), "api.json").readText())
        val desk = ScriptDesk(api, chinese = true, language = "zh")
        assertEquals(emptyList<ScriptMention>(), desk.glance("neri.storage.\nawait load()").reading.unknown)
        assertEquals(listOf("gte"), desk.glance("neri.storage\n  .gte('a')").reading.unknown.map(ScriptMention::name))
    }

    /** 网址里有 //，后面的代码会先被当成注释 */
    @Test
    fun addressesInChineseQuotesAreFixedToo() {
        val text = "fetch（“https://a.com/x”， “http://b.com”）；\nok（） // “https://c.com”"
        val edit = checkNotNull(WidePunctuation.fix(text, ScriptScanner(text).scan()))
        assertEquals("fetch(\"https://a.com/x\", \"http://b.com\");\nok() // “https://c.com”", text.replaceRange(edit.from, edit.to, edit.text))
    }

    @Test
    fun fullWidthQuotesProtectTheirText() {
        val text = "const a = ＂你好，世界＂； const b = ＇（空）＇"
        val edit = checkNotNull(WidePunctuation.fix(text, ScriptScanner(text).scan()))
        assertEquals("const a = \"你好，世界\"; const b = '（空）'", text.replaceRange(edit.from, edit.to, edit.text))
    }

    @Test
    fun pastedPunctuationIsFixedAtOnce() {
        val text = "const a = “文本，内容”；\nneri.ui（{ a }）； // 注释，不动\nconst b = '，'"
        val api = ScriptApi.parse(java.io.File(System.getProperty("neri.mod.assets"), "api.json").readText())
        val desk = ScriptDesk(api, chinese = true, language = "zh")
        val problem = desk.review(desk.glance(text)).problems.first()
        assertEquals(ScriptProblemKind.WidePunctuation, problem.kind)
        assertEquals(1, problem.line)
        val fix = checkNotNull(problem.fix)
        assertEquals("const a = \"文本，内容\";\nneri.ui({ a }); // 注释，不动\nconst b = '，'", text.replaceRange(fix.from, fix.to, fix.text))
    }
}
