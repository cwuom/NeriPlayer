package moe.ouom.neriplayer.core.player

import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.model.lyrics.WordTiming
import org.junit.Assert.assertEquals
import org.junit.Test

class PlayerScriptPortTest {
    /** 说好了给的是 LRC，歌词带逐字时间也不能变成别的格式 */
    @Test
    fun wordTimingsAreLeftOutOfLineLyrics() {
        val lines = listOf(
            LyricEntry("abcd", 1_000L, 2_000L, words = listOf(WordTiming(1_000L, 1_500L, charCount = 2), WordTiming(1_500L, 2_000L, charCount = 2))),
            LyricEntry("plain", 61_230L, 62_000L)
        )
        assertEquals("[00:01.00]abcd\n[01:01.23]plain", lineLyrics(lines))
        assertEquals("", lineLyrics(emptyList()))
    }
}
