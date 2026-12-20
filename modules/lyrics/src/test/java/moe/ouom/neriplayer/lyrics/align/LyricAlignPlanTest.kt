package moe.ouom.neriplayer.lyrics.align

import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricAlignPlanTest {
    private val requests = ArrayList<Pair<String, LyricAlignLanguage>>()

    /** 每个字母或汉字一个符号，"谜" 读不出来 */
    private val pronouncer = LyricPronouncer { text, unitEnds, language ->
        requests += text to language
        var from = 0
        unitEnds.map { end ->
            val unit = text.substring(from, end).also { from = end }
            unit.filter { it.isLetter() && it != '谜' }.map { it.code % 100 + 1 }.toIntArray()
        }
    }

    private fun timed(vararg lines: Pair<Long, String>): List<LyricEntry> = lines.mapIndexed { index, (start, text) ->
        LyricEntry(text, start, lines.getOrNull(index + 1)?.first ?: (start + 4_000))
    }

    @Test
    fun `plan flattens symbols and remembers where each line came from`() {
        val plan = requireNotNull(
            planLyricAlignment(
                timed(0L to "作词：某人", 10_000L to "你好，", 12_340L to "", 15_000L to "big day", 21_000L to "再见"),
                pronouncer
            )
        )
        assertEquals(listOf(1, 3, 4), plan.lines.map { it.entryIndex })
        assertArrayEquals(intArrayOf(1, 2, 5, 8, 9, 10), plan.unitEnds)
        assertArrayEquals(intArrayOf(2, 4, 6), plan.lineEnds)
        assertArrayEquals(intArrayOf(10_000, 15_000, 21_000), plan.lineStartMs)
        assertEquals(10, plan.symbols.size)
        assertTrue(plan.timed)
        assertArrayEquals(intArrayOf(1, 3), plan.lines[0].unitEnds)
        assertEquals(LyricAlignLanguage.ENGLISH, requests.single { it.first == "big day" }.second)
    }

    /** 粤语每个字两个符号，其他语言一个；[unknown] 是粤语读不出的字 */
    private fun bilingual(unknown: String = "") = LyricPronouncer { text, unitEnds, language ->
        var from = 0
        unitEnds.map { end ->
            val unit = text.substring(from, end).also { from = end }.filter(Char::isLetter)
            when {
                language != LyricAlignLanguage.CANTONESE || unit.all { it < '\u3000' } -> IntArray(unit.length) { 1 }
                unit.any { it in unknown } -> IntArray(0)
                else -> IntArray(2 * unit.length) { 2 }
            }
        }
    }

    @Test
    fun `chinese lyrics can also be read in cantonese`() {
        val entries = timed(10_000L to "海阔天空", 15_200L to "oh baby", 21_000L to "你共我")
        val plan = requireNotNull(planLyricAlignment(entries, bilingual()))
        val cantonese = requireNotNull(plan.cantonese)
        assertEquals(4 + 6 + 3, plan.symbols.size)
        assertEquals(8 + 6 + 6, cantonese.symbols.size)
        // 行、字和时间都一样，哪一种读法胜出都能直接用
        assertEquals(plan.lines.map { it.unitEnds.toList() }, cantonese.lines.map { it.unitEnds.toList() })
        assertArrayEquals(plan.lineEnds, cantonese.lineEnds)
        assertArrayEquals(plan.lineStartMs, cantonese.lineStartMs)
        assertNull(cantonese.cantonese)
    }

    @Test
    fun `cantonese is only tried for chinese lyrics it can read`() {
        fun cantonese(vararg lines: String, unknown: String = "") =
            requireNotNull(planLyricAlignment(List(lines.size) { LyricEntry(lines[it], 0L, 0L) }, bilingual(unknown))).cantonese

        assertNull(cantonese("only words", "big day"))
        assertNull(cantonese("永遠", "君の名は", "さよなら"))
        // 读音表里没有粤语：整行读不出，或者只剩下夹着的英文
        assertNull(cantonese("你好", "再见", unknown = "你好再见"))
        assertNull(cantonese("你好 baby", "再见 baby", unknown = "你好再见"))
        // 偶尔一个生僻字不要紧
        assertNotNull(cantonese("一二三四五六七八九十", "再见", unknown = "五"))
    }

    @Test
    fun `unreadable characters join the one before them`() {
        val plan = requireNotNull(planLyricAlignment(timed(1_000L to "谜我谜谜你", 5_300L to "谜谜", 9_000L to "好的"), pronouncer))
        assertEquals(listOf(0, 2), plan.lines.map { it.entryIndex })
        assertArrayEquals(intArrayOf(4, 5), plan.lines[0].unitEnds)
        assertArrayEquals(intArrayOf(1, 2, 3, 4), plan.unitEnds)
    }

    @Test
    fun `bracketed words are asides unless the whole line is bracketed`() {
        val plan = requireNotNull(
            planLyricAlignment(
                timed(
                    1_000L to "money on my mind (yeah, yeah)", 5_200L to "(skr) 我来了（来了）！",
                    9_900L to "(hey hey)", 13_000L to "half (open", 16_300L to "谜(谜)好"
                ),
                pronouncer
            )
        )
        val lines = plan.lineEnds.indices.map { line ->
            val from = if (line == 0) 0 else plan.lineEnds[line - 1]
            plan.asides.slice(from until plan.lineEnds[line])
        }
        assertEquals(List(4) { false } + List(2) { true }, lines[0])
        assertEquals(listOf(true, false, false, false, true, true), lines[1])
        assertEquals(listOf(false, false), lines[2])
        assertEquals(listOf(false, false), lines[3])
        assertEquals(listOf(false), lines[4])
        assertEquals(plan.unitEnds.size, plan.asides.size)
    }

    @Test
    fun `lyrics without timestamps carry no line times`() {
        val spread = List(8) { LyricEntry("第${it}句歌词", it * 30_000L, (it + 1) * 30_000L) }
        val plan = requireNotNull(planLyricAlignment(spread, pronouncer))
        assertFalse(plan.timed)
        assertEquals(0, plan.lineStartMs.size)
        assertEquals(8, plan.lines.size)
    }

    @Test
    fun `line times too large for the aligner are limited`() {
        val starts = listOf(1_000L, 5_000L, 10_700L, 1L shl 31, Long.MAX_VALUE)
        val entries = starts.map { LyricEntry("你好", it, it) }

        val plan = checkNotNull(planLyricAlignment(entries) { _, ends, _ -> List(ends.size) { intArrayOf(1) } })

        assertEquals(listOf(1_000, 5_000, 10_700, 86_400_000, 86_400_000), plan.lineStartMs.toList())
    }

    @Test
    fun `nothing to align returns null`() {
        assertNull(planLyricAlignment(emptyList(), pronouncer))
        assertNull(planLyricAlignment(timed(0L to "纯音乐，请欣赏"), pronouncer))
        assertNull(planLyricAlignment(timed(0L to "사랑해", 3_000L to "안녕", 7_500L to "谜"), pronouncer))
        val endless = List(3_000) { LyricEntry("一二三四五六七八", it * 1_000L + it % 7 * 90, 0L) }
        assertNull(planLyricAlignment(endless, pronouncer))
    }

    @Test
    fun `a line of the same time in another script is a translation`() {
        val entries = timed(
            1_000L to "君の名は", 1_000L to "你的名字",
            5_200L to "永遠", 5_200L to "永远",
            9_700L to "hello", 9_700L to "你好",
            12_000L to "さよなら"
        )
        val roles = assignLineRoles(entries, timed = true)
        assertEquals(listOf(0, 2, 4, 6), roles.sung)
        assertEquals(mapOf(1 to 0, 3 to 2, 5 to 4), roles.translationOf)
        // 时间是编的，就不能按时间认译文
        assertTrue(assignLineRoles(entries, timed = false).translationOf.isEmpty())
    }

    @Test
    fun `a chinese line that lost its pair translates the line before it`() {
        val pairs = arrayOf(
            1_000L to "君の名は", 1_000L to "你的名字", 5_200L to "声がする", 5_200L to "听见声音",
            9_700L to "hello", 9_700L to "你好", 12_000L to "空を見る", 12_000L to "望着天空"
        )
        val stray = timed(*pairs, 15_600L to "昨日のこと", 18_850L to "昨天的事", 25_270L to "さよなら", 25_270L to "再见")
        assertEquals(listOf(0, 2, 4, 6, 8, 10), assignLineRoles(stray, timed = true).sung)
        assertEquals(8, assignLineRoles(stray, timed = true).translationOf[9])
        // 前一行已经有译文，这一行汉字就是唱的
        val sung = timed(*pairs, 15_600L to "永遠", 18_000L to "さよなら", 18_000L to "再见")
        assertEquals(listOf(0, 2, 4, 6, 8, 9), assignLineRoles(sung, timed = true).sung)
    }

    @Test
    fun `lines sharing a time in the same script are all sung`() {
        val entries = timed(1_000L to "你唱", 1_000L to "我和", 5_000L to "一起", 5_000L to "唱吧", 9_000L to "再来")
        assertEquals(listOf(0, 1, 2, 3, 4), assignLineRoles(entries, timed = true).sung)
    }

    @Test
    fun `translation of a language the model cannot read is not sung`() {
        val entries = timed(1_000L to "사랑해", 1_000L to "我爱你", 4_000L to "안녕", 4_000L to "你好")
        assertTrue(assignLineRoles(entries, timed = true).sung.isEmpty())
    }

    @Test
    fun `section names are not sung but bracketed backing vocals are`() {
        val entries = timed(
            0L to "[Verse 1: Someone]", 1_000L to "first line", 3_300L to "(Chorus)", 4_000L to "（副歌）",
            5_000L to "(break it down)", 8_800L to "【间奏】", 9_900L to "[Aメロ]", 12_000L to "solo tonight"
        )
        assertEquals(listOf(1, 4, 7), assignLineRoles(entries, timed = true).sung)
    }

    @Test
    fun `times from the aligner are split back into lines`() {
        val plan = requireNotNull(planLyricAlignment(timed(1_000L to "你好", 5_300L to "再见"), pronouncer))
        val alignment = plan.toAlignment(
            times = intArrayOf(900, 1_200, -1, -1, 1_200, 1_500, -1, -1),
            trusted = booleanArrayOf(true, true),
            offsetMs = -100
        )
        assertArrayEquals(intArrayOf(900, 1_200), alignment.lines[0].startMs)
        assertArrayEquals(intArrayOf(1_200, 1_500), alignment.lines[0].endMs)
        assertTrue(alignment.lines[0].trusted)
        assertFalse(alignment.lines[1].trusted)
        assertEquals(-100, alignment.offsetMs)
        assertEquals(1, alignment.trustedLines)
        assertTrue(alignment.usable)
    }

    @Test
    fun `fingerprint changes with words and times`() {
        val base = timed(0L to "你好", 1_000L to "再见")
        assertEquals(lyricFingerprint(base), lyricFingerprint(base.map { it.copy(endTimeMs = 9) }))
        assertNotEquals(lyricFingerprint(base), lyricFingerprint(timed(0L to "你好", 1_010L to "再见")))
        assertNotEquals(lyricFingerprint(base), lyricFingerprint(timed(0L to "你好再", 1_000L to "见")))
        assertNotNull(lyricFingerprint(emptyList()))
    }
}
