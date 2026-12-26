package moe.ouom.neriplayer.ui.bigscreen.collection

import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import org.junit.Assert.assertEquals
import org.junit.Test

class BigCollectionKeysTest {
    private fun song(id: Long) = SongItem(id, "Song $id", "Artist", "netease", 0, 1_000L, null)

    @Test
    fun `a song listed twice gets its own key`() {
        val keys = uniqueSongKeys(listOf(song(1), song(2), song(1), song(1)))
        val first = song(1).stableKey()

        assertEquals(listOf(first, song(2).stableKey(), "$first#2", "$first#3"), keys)
    }
}
