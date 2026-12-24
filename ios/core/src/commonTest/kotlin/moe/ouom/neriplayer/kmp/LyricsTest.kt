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
}
