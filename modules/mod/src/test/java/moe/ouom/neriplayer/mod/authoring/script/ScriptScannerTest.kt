package moe.ouom.neriplayer.mod.authoring.script

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScriptScannerTest {
    private fun scan(code: String): List<Pair<ScriptStyle, String>> {
        val tokens = ScriptScanner(code).scan()
        return (0 until tokens.size).filter { tokens.style(it).colored }.map { tokens.style(it) to code.substring(tokens.start(it), tokens.end(it)) }
    }

    private fun texts(code: String, style: ScriptStyle) = scan(code).filter { it.first == style }.map { it.second }

    @Test
    fun separatesKeywordsLiteralsAndComments() {
        assertEquals(
            listOf(
                ScriptStyle.Keyword to "const", ScriptStyle.Number to "0x1F", ScriptStyle.Comment to "// 注释 'x'",
                ScriptStyle.Keyword to "return", ScriptStyle.Text to "\"a\\\"b\""
            ),
            scan("const a1 = 0x1F // 注释 'x'\nreturn \"a\\\"b\" + a1")
        )
    }

    @Test
    fun namesAfterADotAreNotKeywords() {
        assertEquals(listOf("await"), texts("await map.delete(key).catch(x)", ScriptStyle.Keyword))
    }

    @Test
    fun marksHeaderTags() {
        val header = "/**\n * @neri 1\n * @name:en Mail a@b.c\n */"
        assertEquals(listOf("@neri", "@name:en"), texts(header, ScriptStyle.Tag))
        assertEquals(header, scan(header).joinToString("") { it.second })
    }

    @Test
    fun tellsRegexFromDivision() {
        assertEquals(listOf("/[/']+/gi"), texts("const r = /[/']+/gi", ScriptStyle.Text))
        assertEquals(listOf("/'/"), texts("return /'/.test(a)", ScriptStyle.Text))
        assertEquals(emptyList<String>(), texts("(a + b) / c / d; list[0] / 2", ScriptStyle.Text))
    }

    @Test
    fun templatesMayContainCodeAndOtherTemplates() {
        val code = "`a \${ { x: `in \${y} ner` } } b` + 'tail'"
        assertEquals(listOf("`a \${", "`in \${", "} ner`", "} b`", "'tail'"), texts(code, ScriptStyle.Text))
    }

    @Test
    fun unfinishedCodeDoesNotFail() {
        for (code in listOf("'abc", "`abc \${", "/* abc", "/abc", "\"\\", "`\\", "}", "`\${}")) scan(code)
        assertEquals("an unclosed quote ends with its line", listOf("'abc", "'d'"), texts("'abc\n'd'", ScriptStyle.Text))
    }

    @Test
    fun findsTheFirstTokenOnScreen() {
        val tokens = ScriptScanner("1 22 333 4444").scan()
        assertEquals(4, tokens.size)
        assertEquals(0, tokens.firstAfter(0))
        assertEquals("a token that starts before the screen but reaches into it counts", 2, tokens.firstAfter(6))
        assertEquals(4, tokens.firstAfter(13))
        assertEquals(0, ScriptTokens.None.firstAfter(10))
    }

    @Test
    fun longScriptsAreScannedQuickly() {
        val code = "function f(a) { return `v \${a + 1}` + 'x' /* note */ }\n".repeat(20_000)
        val started = System.nanoTime()
        val tokens = ScriptScanner(code).scan()
        val millis = (System.nanoTime() - started) / 1_000_000
        assertEquals(16 * 20_000, tokens.size)
        assertTrue("took $millis ms", millis < 5_000)
    }

    /** 逐行找标签，不能让每个空行都把后面的空行重看一遍 */
    @Test(timeout = 5_000)
    fun aHeaderFullOfEmptyLinesIsReadOnce() {
        assertEquals(listOf("@neri"), texts("/**" + "\n".repeat(200_000) + " * @neri 1\n */", ScriptStyle.Tag))
    }
}
