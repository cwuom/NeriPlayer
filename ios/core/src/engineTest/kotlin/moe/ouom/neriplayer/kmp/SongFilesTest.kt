package moe.ouom.neriplayer.kmp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import moe.ouom.neriplayer.engine.download.DownloadFiles
import moe.ouom.neriplayer.engine.download.DownloadText
import moe.ouom.neriplayer.kmp.app.editedLyricTags
import moe.ouom.neriplayer.kmp.lyrics.LyricSource
import moe.ouom.neriplayer.kmp.lyrics.LyricTexts

class SongFilesTest {
    private val song = DownloadText("晴天", "周杰伦", "叶惠美", "netease", "186016", "", "186016|叶惠美|")

    @Test
    fun namesFollowTheTemplate() {
        assertEquals("晴天 - 周杰伦 - 叶惠美 - netease.flac", DownloadFiles.name(song, "", "flac"))
        assertEquals("周杰伦 - 晴天 (186016).mp3", DownloadFiles.name(song, "%artist% - %title% (%id%)", "mp3"))
        assertEquals("AC_DC - _.m4a", DownloadFiles.name(song.copy(title = "?", artist = "AC/DC"), "%artist% - %title%", "m4a"))
    }

    @Test
    fun namesStayVisibleAndShort() {
        assertEquals("_..Baby One More Time.mp3", DownloadFiles.name(song.copy(title = "...Baby One More Time"), "%title%", "mp3"))
        val long = DownloadFiles.name(song.copy(title = "很长的名字".repeat(60)), "%title%", "flac")
        assertTrue(long.endsWith(".flac") && long.encodeToByteArray().size <= 128)
    }

    @Test
    fun tagsKeepWordTimingButGivePlainLinesToOtherPlayers() {
        val words = "[1000,2000](1000,500,0)故事(1500,1500,0)的小黄花"
        val tags = DownloadFiles.tags(song, words, "[00:01.00]The little yellow flower", "").toMap()
        assertEquals(words, tags["NERI_LYRICS_ORIGINAL"])
        assertEquals("[00:01.00]故事的小黄花\n[00:01.00]The little yellow flower", tags["LYRICS"]?.replace(Regex("""\.\d+]"""), ".00]"))
        assertEquals("186016|叶惠美|", tags["NERI_STABLE_KEY"])
        assertFalse("NERI_LYRICS_ROMANIZED" in tags)
    }

    /** 打开时没读到的翻译和音译，不能因为编辑器里是空的就从文件里删掉 */
    @Test
    fun onlyWhatTheUserRemovedIsTakenOutOfTheFile() {
        fun tags(texts: LyricTexts, opened: LyricTexts?) = editedLyricTags(texts, opened).associate { it.name to it.value }
        val texts = LyricTexts("[00:01.00]词")
        assertEquals(setOf("LYRICS", "NERI_LYRICS_ORIGINAL"), tags(texts, texts).keys)
        assertEquals(setOf("LYRICS", "NERI_LYRICS_ORIGINAL"), tags(texts, null).keys)
        val removed = tags(texts, LyricTexts("[00:01.00]词", "[00:01.00]译", "ci"))
        assertEquals(listOf("", "", "", ""), listOf("LYRICS:TRANSLATION", "LYRICS_TRANSLATED", "NERI_LYRICS_TRANSLATED", "NERI_LYRICS_ROMANIZED").map { removed[it] })
        val changed = tags(LyricTexts("[00:01.00]词", "[00:01.00]新译", "ci"), LyricTexts("[00:01.00]词", "[00:01.00]译", "ci"))
        assertEquals("[00:01.00]新译", changed["LYRICS:TRANSLATION"])
        assertEquals("", changed["LYRICS_TRANSLATED"])
        assertEquals("ci", changed["NERI_LYRICS_ROMANIZED"])
        // 安卓在 M4A 里只读得到另外两个名字
        val m4a = editedLyricTags(LyricTexts("[00:01.00]词", "[00:01.00]新译"), null, isMp4 = true).associate { it.name to it.value }
        assertEquals(listOf("[00:01.00]新译", "[00:01.00]新译"), listOf(m4a["LYRICS_TRANSLATED"], m4a["NERI_LYRICS_TRANSLATED"]))
    }

    /** 断网时要从文件里认出歌词是哪家的 */
    @Test
    fun theFileRemembersWhereItsLyricsCameFrom() {
        fun source(texts: LyricTexts) = editedLyricTags(texts, null).singleOrNull { it.name == "NERI_LYRICS_SOURCE" }?.value
        assertEquals("QQ", source(LyricTexts("[00:01.00]词", source = LyricSource.QQ)))
        assertEquals(null, source(LyricTexts("[00:01.00]词", source = LyricSource.FILE)))
        assertEquals(null, source(LyricTexts("[00:01.00]词")))
    }

    @Test
    fun albumArtistIsNotGuessedForDuets() {
        assertEquals("周杰伦", DownloadFiles.tags(song, "", "", "").toMap()["ALBUMARTIST"])
        val tags = DownloadFiles.tags(song.copy(artist = "周杰伦 / 杨瑞代"), "", "", "").toMap()
        assertEquals("周杰伦 / 杨瑞代", tags["ARTIST"])
        assertFalse("ALBUMARTIST" in tags)
        assertFalse("ALBUMARTIST" in DownloadFiles.tags(song.copy(artist = ""), "", "", "").toMap())
    }
}
