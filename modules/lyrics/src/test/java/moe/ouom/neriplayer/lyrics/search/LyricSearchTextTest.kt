package moe.ouom.neriplayer.lyrics.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricSearchTextTest {
    @Test
    fun `traditional and simplified, case, width and accents do not matter`() {
        assertEquals(lyricSearchKey("开往远方的列车"), lyricSearchKey("開往遠方的列車"))
        assertEquals(lyricSearchKey("Hello World"), lyricSearchKey("ＨＥＬＬＯ　ｗｏｒｌｄ"))
        assertEquals(lyricSearchKey("Déjà vu à Đà Nẵng"), lyricSearchKey("deja vu a da nang"))
        assertEquals(lyricSearchKey("Déjà"), lyricSearchKey("De\u0301ja\u0300"))
        assertEquals(lyricSearchKey("don't stop"), lyricSearchKey("dont stop"))
    }

    @Test
    fun `punctuation and line breaks are ignored between chinese characters`() {
        assertEquals("窗外的雨下了一整夜", lyricSearchKey("窗外的雨，\n下了 一整夜……"))
    }

    @Test
    fun `latin words stay apart so a query cannot start in the middle of two words`() {
        assertEquals("the artist sings", lyricSearchKey("The artist --\nsings!"))
        assertTrue("heart" !in lyricSearchKey("The artist"))
        assertEquals("说love you到老", lyricSearchKey("说 LOVE you 到老"))
    }

    @Test
    fun `half width and decomposed kana are the same as full width kana`() {
        assertEquals("アイシテル", lyricSearchKey("ｱｲｼﾃﾙ"))
        assertEquals("ガラスノパズルー", lyricSearchKey("ｶﾞﾗｽﾉﾊﾟｽﾞﾙｰ"))
        assertEquals(lyricSearchKey("がぱ"), lyricSearchKey("か\u3099は\u309A"))
        assertEquals("a mark that fits nothing is ignored", "あい", lyricSearchKey("あ\u3099いﾞﾟ"))

        val excerpt = findLyricExcerpt(listOf("夜のｶﾞﾗｽ、ｱｲｼﾃﾙ"), lyricSearchKey("ガラス"))!!
        assertEquals("ｶﾞﾗｽ", excerpt.text.substring(excerpt.start, excerpt.end))
        val last = findLyricExcerpt(listOf("そのｺﾄﾊﾞを"), lyricSearchKey("コトバ"))!!
        assertEquals("the mark belongs to the last character", "ｺﾄﾊﾞ", last.text.substring(last.start, last.end))
    }

    @Test
    fun `vowel signs of other scripts are kept`() {
        assertEquals("รักเธอที่สุด", lyricSearchKey("รักเธอที่สุด"))
        assertEquals("दिल से", lyricSearchKey("दिल, से"))
    }

    @Test
    fun `one chinese character counts as two letters`() {
        assertEquals(4, lyricSearchWeight(lyricSearchKey("下雨")))
        assertEquals(4, lyricSearchWeight(lyricSearchKey("ra in")))
        assertEquals(0, lyricSearchWeight(lyricSearchKey("…… !?")))
        assertEquals(4, lyricSearchWeight(lyricSearchKey("사랑")))
        assertEquals("counted before it is folded", 4, lyricSearchWeight("ｱｲ"))
    }

    @Test
    fun `an excerpt is the original line with the matching part marked`() {
        val lines = listOf("第一句", "窗外的雨，下了一整夜", "第三句")

        val excerpt = findLyricExcerpt(lines, lyricSearchKey("雨 下了"))!!

        assertEquals("窗外的雨，下了一整夜", excerpt.text)
        assertEquals("雨，下了", excerpt.text.substring(excerpt.start, excerpt.end))
    }

    @Test
    fun `a query across two lines shows both of them`() {
        val lines = listOf("Paper boats on", "the Morning river", "drift away")

        val excerpt = findLyricExcerpt(lines, lyricSearchKey("on the morning"))!!

        assertEquals("Paper boats on the Morning river", excerpt.text)
        assertEquals("on the Morning", excerpt.text.substring(excerpt.start, excerpt.end))
    }

    @Test
    fun `nothing is found for an empty query or another text`() {
        assertNull(findLyricExcerpt(listOf("第一句"), ""))
        assertNull(findLyricExcerpt(listOf("第一句"), lyricSearchKey("第二句")))
        assertNull(findLyricExcerpt(emptyList(), lyricSearchKey("第一句")))
    }
}
