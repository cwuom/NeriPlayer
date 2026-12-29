package moe.ouom.neriplayer.ui.bigscreen.collection

import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BigCollectionKeysTest {
    private fun song(id: Long) = SongItem(id, "Song $id", "Artist", "netease", 0, 1_000L, null)

    @Test
    fun `a song listed twice gets its own key`() {
        val keys = uniqueSongKeys(listOf(song(1), song(2), song(1), song(1)))
        val first = song(1).stableKey()

        assertEquals(listOf(first, song(2).stableKey(), "$first#2", "$first#3"), keys)
    }

    @Test
    fun `history never marks a whole video for one of its parts`() {
        val video = SongItem(5L, "Video", "Uploader", "Bilibili||BV1part", 0, 1_000L, null, channelId = "bilibili", audioId = "5")
        val part = video.copy(album = "Bilibili|102|BV1part", subAudioId = "102")
        val songs = listOf(song(1), video)

        assertEquals(video, BigCollectionContent(songs).playingRow(part))
        assertNull(BigCollectionContent(songs, history = true).playingRow(part))
        assertEquals(video, BigCollectionContent(songs, history = true).playingRow(video))
        assertNull(BigCollectionContent(songs, history = true).playingRow(null))
    }
}
