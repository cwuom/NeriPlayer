package moe.ouom.neriplayer.kmp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import moe.ouom.neriplayer.kmp.lyrics.LyricsAssembler
import moe.ouom.neriplayer.kmp.netease.NeteaseRawLyrics

class LyricsTest {
    @Test
    fun wordTimesCoverTheWholeLineAndTranslationIsPaired() {
        val lyrics = LyricsAssembler.fromNetease(
            NeteaseRawLyrics(
                lrc = "[00:01.00]Hello (big) world\n[00:05.00]Second line",
                wordByWord = "[1000,2000](1000,500,0)Hello (1500,300,0)(big) (1800,1200,0)world\n[5000,1500](5000,700,0)Second (5700,800,0)line",
                translation = "[00:01.00]你好，大世界\n[00:05.00]第二行",
                wordTranslation = null
            )
        )
        assertTrue(lyrics.isSynced)
        assertEquals(listOf("Hello (big) world", "Second line"), lyrics.lines.map { it.text })
        assertEquals(listOf("Hello ", "(big) ", "world"), lyrics.lines[0].words.map { it.text })
        assertEquals(1500L, lyrics.lines[0].words[1].startMs)
        assertEquals("你好，大世界", lyrics.lines[0].translation)
        assertEquals("第二行", lyrics.lines[1].translation)
    }

    @Test
    fun missingSpacesBetweenWordsComeBackFromThePlainLyrics() {
        val lyrics = LyricsAssembler.fromNetease(
            NeteaseRawLyrics(
                lrc = "[00:01.00]Learn\u2005how\u2005to fly\n[00:05.00]Another sentence",
                wordByWord = "[1000,2000](1000,500,0)Learn(1500,300,0)how(1800,400,0)to (2200,800,0)fly\n[5000,1500](5000,700,0)Different(5700,800,0)words",
                translation = null,
                wordTranslation = null
            )
        )
        assertEquals("Learn how to fly", lyrics.lines[0].text)
        assertEquals(listOf("Learn ", "how ", "to ", "fly"), lyrics.lines[0].words.map { it.text })
        assertEquals(listOf(1000L, 1500L, 1800L, 2200L), lyrics.lines[0].words.map { it.startMs })
        // 对不上的句子原样保留
        assertEquals("Differentwords", lyrics.lines[1].text)
    }

    @Test
    fun lrcIsUsedWhenThereAreNoWordTimes() {
        val lyrics = LyricsAssembler.fromNetease(
            NeteaseRawLyrics("[00:01.00]第一句\n[00:04.50]第二句", null, "[00:01.00]first\n[00:04.50]//", null)
        )
        assertEquals(listOf(1000L, 4500L), lyrics.lines.map { it.startMs })
        assertEquals("first", lyrics.lines[0].translation)
        assertEquals(null, lyrics.lines[1].translation)
        assertFalse(lyrics.hasWordTiming)
    }

    @Test
    fun plainTextIsNotTreatedAsSynced() {
        val lyrics = LyricsAssembler.fromText("一\n二\n三", 90_000)
        assertFalse(lyrics.isSynced)
        assertEquals(listOf("一", "二", "三"), lyrics.lines.map { it.text })
    }

    @Test
    fun creditsOfAnInstrumentalAreNotLyrics() {
        val credits = """{"t":0,"c":[{"tx":"作词: "},{"tx":"Benjamin Roca"}]}""" + "\n" + """{"t":1000,"c":[{"tx":"作曲: "},{"tx":"Benjamin Roca"}]}"""
        assertTrue(LyricsAssembler.fromText(credits, 90_000).lines.isEmpty())
        assertEquals(listOf("一"), LyricsAssembler.fromText("$credits\n一", 90_000).lines.map { it.text })
    }

    @Test
    fun ttmlIsUnderstood() {
        val lyrics = LyricsAssembler.fromText(
            """<tt xmlns="http://www.w3.org/ns/ttml"><body><div><p begin="00:01.000" end="00:03.000"><span begin="00:01.000" end="00:02.000">你</span><span begin="00:02.000" end="00:03.000">好</span></p></div></body></tt>""",
            60_000
        )
        assertEquals("你好", lyrics.lines.single().text)
        assertEquals(2, lyrics.lines.single().words.size)
    }

    @Test
    fun readingsArePairedWithTheirLines() {
        val lyrics = LyricsAssembler.fromNetease(
            NeteaseRawLyrics("[00:01.00]頭の中\n[00:04.50]整理される", null, null, null, "[00:01.00]a ta ma no na ka\n[00:04.50]se i ri sa re ru")
        )
        assertEquals(listOf("a ta ma no na ka", "se i ri sa re ru"), lyrics.lines.map { it.romanized })
        assertTrue(lyrics.hasRomanized)
        val edited = LyricsAssembler.fromText("[1000,2000](1000,500,0)頭の(1500,300,0)中", 60_000, "[00:01.00]脑海里", "[00:01.00]a ta ma no na ka")
        assertEquals("脑海里", edited.lines.single().translation)
        assertEquals("a ta ma no na ka", edited.lines.single().romanized)
        assertTrue(edited.hasWordTiming)
    }

    private val sung = listOf(
        "青い空を見上げて" to "aoi sora wo miagete", "小さな夢を描いた" to "chiisana yume o egaita",
        "風が窓を叩く朝" to "kaze ga mado wo tataku asa", "君の声が聞こえる" to "kimi no koe ga kikoeru",
        "新しい道を歩こう" to "atarashii michi wo arukou", "ずっとそばにいるよ" to "zutto soba ni iru yo"
    )
    private val romaji = sung.map { it.second }

    private fun lrc(lines: List<String>): String = lines.mapIndexed { index, text -> "[00:${(index * 4 + 1).toString().padStart(2, '0')}.00]$text" }.joinToString("\n")

    private fun readings(original: List<String>, romanized: String): List<String?> =
        LyricsAssembler.fromText(lrc(original), 60_000, romanized = romanized).lines.map { it.romanized }

    @Test
    fun romajiWithoutTimesFollowsTheOriginal() {
        val original = sung.map { it.first }
        val lyrics = LyricsAssembler.fromText(lrc(original), 60_000, romanized = romaji.joinToString("\n"))
        assertEquals(romaji, lyrics.lines.map { it.romanized })
        assertEquals(LyricsAssembler.fromText(lrc(original), 60_000).lines, lyrics.lines.map { it.copy(romanized = null) })
        // 原文多一行歌名
        assertEquals(listOf(null) + romaji, readings(listOf("青空") + original, romaji.joinToString("\r\n\r\n")))
        // 音译漏了一行，漏哪行就只空哪行
        for (missing in romaji) assertEquals(romaji.map { it.takeIf { it != missing } }, readings(original, (romaji - missing).joinToString("\n")))
        // 占位符占一行，但不显示
        assertEquals(listOf(null, romaji[1], null) + romaji.drop(3), readings(original, (listOf("//", romaji[1], "//") + romaji.drop(3)).joinToString("\n")))
        assertTrue(readings(original, "//\n//").all { it == null })
    }

    /** 前一行还没唱完，后一行已经开始。只有后一行有音译时，不能放到前一行下面 */
    @Test
    fun romajiWithoutTimesStaysWithItsLineWhenLinesOverlap() {
        val original = "[1000,8000](1000,8000,0)青い空を見上げて\n[5000,2000](5000,2000,0)君の声が聞こえる"
        assertEquals(listOf(null, "kimi no koe ga kikoeru"), LyricsAssembler.fromText(original, 60_000, romanized = "kimi no koe ga kikoeru").lines.map { it.romanized })
    }

    /** 原文和译文写成同一时间的两行，或者两个人同时唱，音译都只跟着念得出它的那一行 */
    @Test
    fun romajiWithoutTimesStaysWithItsLineWhenLinesStartTogether() {
        val bilingual = "[00:01.00]青い空を見上げて\n[00:01.00]抬头看蓝天\n[00:05.00]君の声が聞こえる\n[00:05.00]听见你的声音"
        assertEquals(
            listOf(romaji[0], null, romaji[3], null),
            LyricsAssembler.fromText(bilingual, 60_000, romanized = "${romaji[0]}\n${romaji[3]}").lines.map { it.romanized }
        )
        val duet = "[00:01.00]青い空を見上げて\n[00:01.00]君の声が聞こえる\n[00:05.00]ずっとそばにいるよ"
        assertEquals(
            listOf(romaji[0], null, romaji[5]),
            LyricsAssembler.fromText(duet, 60_000, romanized = "${romaji[0]}\n//\n${romaji[5]}").lines.map { it.romanized }
        )
        // 自己带时间的没有说是哪一行，和以前一样放在后面那行
        assertEquals(listOf(null, "aoi sora", null, null), LyricsAssembler.fromText(bilingual, 60_000, romanized = "[00:01.00]aoi sora").lines.map { it.romanized })
    }

    @Test
    fun romajiWithoutTimesFollowsAnOriginalWithoutTimes() {
        // 不知道歌有多长时，均分出来的时间都是零
        for (durationMs in listOf(60_000L, 0L)) {
            val lyrics = LyricsAssembler.fromText((listOf("青空") + sung.map { it.first }).joinToString("\n"), durationMs, "不显示", romaji.joinToString("\n"))
            assertFalse(lyrics.isSynced)
            assertEquals(listOf(null) + romaji, lyrics.lines.map { it.romanized })
            assertFalse(lyrics.hasTranslation)
        }
    }

    @Test
    fun onlyRomajiWithoutTimesIsTreatedDifferently() {
        val original = lrc(sung.map { it.first })
        // 自己带时间的按时间配，不看内容
        val timed = LyricsAssembler.fromText(original, 60_000, romanized = "[00:05.00]kimi no koe ga kikoeru")
        assertEquals(listOf(null, "kimi no koe ga kikoeru", null, null, null, null), timed.lines.map { it.romanized })
        // 别的带时间的格式解析不出来，也不能把标记当成音译
        for (other in listOf("1\n00:00:01,000 --> 00:00:04,000\naoi sora", "[1000,3000]<0,300,0>aoi<300,300,0>sora", "aoi(0,80)sora(80,90)", "(00:01.00)aoi sora")) {
            assertFalse(LyricsAssembler.fromText(original, 60_000, romanized = other).hasRomanized, other)
        }
        // 没有时间的译文还是不显示
        assertFalse(LyricsAssembler.fromText(original, 60_000, "译文", "").hasTranslation)
    }

    @Test
    fun romajiInsideTheOriginalIsUsedUntilTheUserWritesTheirOwn() {
        val original = """<tt xmlns="http://www.w3.org/ns/ttml" xmlns:ttm="http://www.w3.org/ns/ttml#metadata"><body><div><p begin="00:01.000" end="00:03.000"><span begin="00:01.000" end="00:03.000">きみ</span><span ttm:role="x-roman">kimi</span></p></div></body></tt>"""
        fun reading(romanized: String?) = LyricsAssembler.fromText(original, 60_000, romanized = romanized).lines.single().romanized
        assertEquals("kimi", reading(null))
        assertEquals("kimi", reading(""))
        assertEquals("kimi", reading(" \n"))
        assertEquals("you", reading("[00:01.00]you"))
        assertEquals("ki mi", reading("ki mi"))
    }
}
