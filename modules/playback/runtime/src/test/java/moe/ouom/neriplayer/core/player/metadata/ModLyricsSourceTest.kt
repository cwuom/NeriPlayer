package moe.ouom.neriplayer.core.player.metadata

import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.player.url.resolve.FakeModAudio
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModLyricKind
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.model.lyrics.WordTiming
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ModLyricsSourceTest {
    private val song = SongItem(1, "n", "a", "b", 0, 0, null)
    private val mods = FakeModAudio()
    private val plain = LyricEntry("spam credits", 0L, 1_000L)
    private val timed = LyricEntry("la la", 1_000L, 2_000L, listOf(WordTiming(1_000L, 1_500L, 3), WordTiming(1_500L, 2_000L, 2)))

    @After
    fun clearLyricSources() = PlayerLyricsProvider.clearLyricsCaches()

    /** CC 字幕没读到时来源会保留，模组补上的原文不能再配 CC 翻译 */
    @Test
    fun lyricsAModAddsToAnEmptyOriginalAreNotBilibiliSubtitles() = runTest {
        val biliSong = song.copy(album = "Bilibili|101", channelId = "bilibili", audioId = "170001")
        val outdated = PlayerLyricsProvider.currentLyricsCacheGeneration()
        PlayerLyricsProvider.clearLyricsCaches()
        val current = PlayerLyricsProvider.currentLyricsCacheGeneration()
        PlayerLyricsProvider.markBiliCcOriginal(biliSong, fromCc = true)
        mods.changesLyrics = true

        assertTrue(emptyList<LyricEntry>().originalChangedByMods(mods, biliSong, current).isEmpty())
        assertEquals("credits", listOf(plain).originalChangedByMods(mods, biliSong, current).single().text.trim())
        assertTrue("rewritten subtitles keep their source", PlayerLyricsProvider.isBiliCcOriginal(biliSong))

        mods.lyricsForSilence = "[00:01.00]from the mod"
        assertEquals(1, emptyList<LyricEntry>().originalChangedByMods(mods, biliSong, outdated).size)
        assertTrue("an answer from before the caches were cleared", PlayerLyricsProvider.isBiliCcOriginal(biliSong))
        val added = emptyList<LyricEntry>().originalChangedByMods(mods, biliSong, current)
        assertEquals(listOf("from the mod"), added.map { it.text })
        assertFalse(PlayerLyricsProvider.isBiliCcOriginal(biliSong))
    }

    @Test
    fun lyricsAreNotConvertedWhenNoModChangesThem() = runTest {
        val lines = listOf(plain, timed)
        assertSame(lines, lines.changedByMods(null, song, ModLyricKind.Original))
        assertSame(lines, lines.changedByMods(mods, song, ModLyricKind.Original))
        mods.changesLyrics = true
        val untouched = listOf(timed)
        assertSame("nothing to change", untouched, untouched.changedByMods(mods, song, ModLyricKind.Original))
        assertTrue(mods.lyricTexts.single().isNotEmpty())
    }

    /** 只有几行带逐字时间的歌词，其余的行不能在来回转换时丢掉 */
    @Test
    fun linesWithoutWordTimesSurviveNextToTimedOnes() = runTest {
        mods.changesLyrics = true
        val changed = listOf(plain, timed).changedByMods(mods, song, ModLyricKind.Original)
        assertEquals(listOf("credits", "la la"), changed.map { it.text.trim() })
        assertEquals(listOf(0L, 1_000L), changed.map { it.startTimeMs })
        assertEquals(2, changed.last().words?.size)
    }
}
