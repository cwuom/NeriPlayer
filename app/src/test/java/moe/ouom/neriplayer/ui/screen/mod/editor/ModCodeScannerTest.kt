package moe.ouom.neriplayer.ui.screen.mod.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ModCodeScannerTest {
    private fun scan(code: String): List<Pair<ModCodeStyle, String>> {
        val tokens = ModCodeScanner(code).scan()
        return (0 until tokens.size).map { tokens.style(it) to code.substring(tokens.start(it), tokens.end(it)) }
    }

    private fun texts(code: String, style: ModCodeStyle) = scan(code).filter { it.first == style }.map { it.second }

    @Test
    fun separatesKeywordsLiteralsAndComments() {
        assertEquals(
            listOf(
                ModCodeStyle.Keyword to "const", ModCodeStyle.Number to "0x1F", ModCodeStyle.Comment to "// 注释 'x'",
                ModCodeStyle.Keyword to "return", ModCodeStyle.Text to "\"a\\\"b\""
            ),
            scan("const a1 = 0x1F // 注释 'x'\nreturn \"a\\\"b\" + a1")
        )
    }

    @Test
    fun namesAfterADotAreNotKeywords() {
        assertEquals(listOf("await"), texts("await map.delete(key).catch(x)", ModCodeStyle.Keyword))
    }

    @Test
    fun marksHeaderTags() {
        val header = "/**\n * @neri 1\n * @name:en Mail a@b.c\n */"
        assertEquals(listOf("@neri", "@name:en"), texts(header, ModCodeStyle.Tag))
        assertEquals(header, scan(header).joinToString("") { it.second })
    }

    @Test
    fun tellsRegexFromDivision() {
        assertEquals(listOf("/[/']+/gi"), texts("const r = /[/']+/gi", ModCodeStyle.Text))
        assertEquals(listOf("/'/"), texts("return /'/.test(a)", ModCodeStyle.Text))
        assertEquals(emptyList<String>(), texts("(a + b) / c / d; list[0] / 2", ModCodeStyle.Text))
    }

    @Test
    fun templatesMayContainCodeAndOtherTemplates() {
        val code = "`a \${ { x: `in \${y} ner` } } b` + 'tail'"
        assertEquals(listOf("`a \${", "`in \${", "} ner`", "} b`", "'tail'"), texts(code, ModCodeStyle.Text))
    }

    @Test
    fun unfinishedCodeDoesNotFail() {
        for (code in listOf("'abc", "`abc \${", "/* abc", "/abc", "\"\\", "`\\", "}", "`\${}")) scan(code)
        assertEquals("an unclosed quote ends with its line", listOf("'abc", "'d'"), texts("'abc\n'd'", ModCodeStyle.Text))
    }

    @Test
    fun findsTheFirstTokenOnScreen() {
        val tokens = ModCodeScanner("1 22 333 4444").scan()
        assertEquals(4, tokens.size)
        assertEquals(0, tokens.firstAfter(0))
        assertEquals("a token that starts before the screen but reaches into it counts", 2, tokens.firstAfter(6))
        assertEquals(4, tokens.firstAfter(13))
        assertEquals(0, ModCodeTokens.None.firstAfter(10))
    }

    @Test
    fun longScriptsAreScannedQuickly() {
        val code = "function f(a) { return `v \${a + 1}` + 'x' /* note */ }\n".repeat(20_000)
        val started = System.nanoTime()
        val tokens = ModCodeScanner(code).scan()
        val millis = (System.nanoTime() - started) / 1_000_000
        assertEquals(7 * 20_000, tokens.size)
        assertTrue("took $millis ms", millis < 5_000)
    }

    /** 逐行找标签，不能让每个空行都把后面的空行重看一遍 */
    @Test(timeout = 5_000)
    fun aHeaderFullOfEmptyLinesIsReadOnce() {
        assertEquals(listOf("@neri"), texts("/**" + "\n".repeat(200_000) + " * @neri 1\n */", ModCodeStyle.Tag))
    }

    @Test
    fun newLinesKeepTheIndent() {
        assertEquals("  ", indentAfter("a {\n  b", 7))
        assertEquals("    ", indentAfter("  if (x) {", 10))
        assertEquals("", indentAfter("", 0))
        assertEquals("only what is before the cursor counts", "  ", indentAfter("  f({ a: 1 })", 3))
    }

    @Test
    fun wideCharactersTakeTwoColumns() {
        assertEquals(0, longestLine(""))
        assertEquals(6, longestLine("ab\n汉字ab\nabc"))
    }
}
