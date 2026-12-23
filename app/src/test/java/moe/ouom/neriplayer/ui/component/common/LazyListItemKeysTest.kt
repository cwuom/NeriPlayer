package moe.ouom.neriplayer.ui.component.common

import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.ui.component.lyrics.lyricListItemKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Test

class LazyListItemKeysTest {
    @Test
    fun `repeated lookups in a sliding range do not rebuild the same keys`() {
        val items = List(20_000) { Any() }
        var calls = 0
        val keys = LazyListItemKeys<Any, String> { index, _ ->
            calls++
            "track-$index"
        }
        assertEquals(0, calls)
        repeat(12) {
            for (index in 1_100 until 1_330) assertEquals("track-$index", keys(index, items[index]))
        }
        assertEquals(230, calls)
        for (index in 1_130 until 1_360) keys(index, items[index])
        assertEquals(260, calls)
    }

    @Test
    fun `moving and editing a line keeps session and duplicate identity intact`() {
        val line = LyricEntry("same", 0L, 2_000L)
        val edited = line.copy(text = "new")
        fun forSong(id: String) = LazyListItemKeys<LyricEntry, Pair<String, String>> { index, lyric ->
            id to lyricListItemKey(index, lyric)
        }
        val keys = forSong("first")
        val first = keys(0, line)
        assertSame(first, keys(0, line))
        assertNotEquals(first, keys(1, line))
        assertNotEquals(first, keys(0, edited))
        assertEquals(first, keys(0, line))
        assertNotEquals(first, forSong("second")(0, line))
        repeat(2_000) { index ->
            assertEquals("first" to lyricListItemKey(index, line), keys(index, line))
        }
        assertEquals(first, keys(0, line))
    }
}
