package moe.ouom.neriplayer.lyrics.align

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricUnitsTest {
    private fun split(text: String): List<String> {
        var from = 0
        return splitLyricUnits(text).map { end -> text.substring(from, end).also { from = end } }
    }

    @Test
    fun `chinese lights up one character at a time and keeps punctuation attached`() {
        assertEquals(listOf("你", "好，", "世", "界！"), split("你好，世界！"))
        assertEquals(listOf("（啦", "啦）", "再 ", "「来」"), split("（啦啦）再 「来」"))
    }

    @Test
    fun `english lights up one word at a time`() {
        assertEquals(listOf("Don't ", "stop, ", "(no ", "no)"), split("Don't stop, (no no)"))
        assertEquals(listOf("la-", "la-", "la ", "24 ", "hours"), split("la-la-la 24 hours"))
        assertEquals(listOf("\"Hello ", "there\""), split("\"Hello there\""))
    }

    @Test
    fun `small kana and long marks stay with the sound before them`() {
        assertEquals(listOf("きょ", "う", "は"), split("きょうは"))
        assertEquals(listOf("ヒー", "ロー"), split("ヒーロー"))
        assertEquals(listOf("言っ", "て"), split("言って"))
    }

    @Test
    fun `mixed lines switch between characters and words`() {
        assertEquals(listOf("我 ", "love ", "你", "baby"), split("我 love 你baby"))
        assertEquals(listOf("人", "々"), split("人々"))
    }

    @Test
    fun `units always cover the whole line`() {
        assertArrayEquals(intArrayOf(), splitLyricUnits(""))
        assertArrayEquals(intArrayOf(3), splitLyricUnits("..."))
        for (text in listOf("  你好", "「", "a", "♪ 好 ♪", "ー", "안녕 hi", "𠮷野家")) {
            val ends = splitLyricUnits(text)
            assertEquals(text, text.length, ends.last())
            assertTrue(text, ends.toList().zipWithNext().all { (end, next) -> end < next })
        }
    }

    @Test
    fun `reading text keeps every character in place`() {
        assertEquals("cafe 'Ab1' ", pronounceableText("café 'Ａｂ１'　"))
        assertEquals("Uber", pronounceableText("Über"))
        assertEquals("你好★й", pronounceableText("你好★й"))
        assertEquals("東京", pronounceableText("東京"))
    }

    @Test
    fun `kana written apart from their voicing mark read the same`() {
        assertEquals("が\u3099ば\u3099ぱ\u309A", pronounceableText("か\u3099は\u3099は\u309A"))
        assertEquals(listOf("か\u3099", "く"), split("か\u3099く"))
        // 没有对应写法的保持原样
        assertEquals("あ\u3099", pronounceableText("あ\u3099"))
    }

    @Test
    fun `kanji only lines follow the language of the song`() {
        fun languages(vararg lines: String) = lyricLanguages(lines.map(::ScriptCount))
        assertEquals(
            listOf(LyricAlignLanguage.JAPANESE, LyricAlignLanguage.JAPANESE, LyricAlignLanguage.ENGLISH),
            languages("君の名は", "永遠", "forever")
        )
        assertEquals(listOf(LyricAlignLanguage.MANDARIN), languages("永远"))
        // 中文歌里夹一句日文，其余仍按中文读
        val mixed = languages("我爱你", "你爱我", "天天", "年年", "月月", "さよなら")
        assertEquals(5, mixed.count { it == LyricAlignLanguage.MANDARIN })
        assertEquals(LyricAlignLanguage.JAPANESE, mixed.last())
    }

    @Test
    fun `lines mostly in other scripts are left alone`() {
        assertTrue(ScriptCount("我爱你 baby").readable)
        assertTrue(ScriptCount("summer night в").readable)
        assertFalse(ScriptCount("사랑해 baby").readable)
        assertFalse(ScriptCount("♪ ~").readable)
    }
}
