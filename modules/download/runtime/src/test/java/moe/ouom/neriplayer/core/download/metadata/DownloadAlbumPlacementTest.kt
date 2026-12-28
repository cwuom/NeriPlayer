package moe.ouom.neriplayer.core.download.metadata

import com.kyant.taglib.PropertyMap
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.platform.netease.mapping.NeteaseAlbumPlacement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadAlbumPlacementTest {

    private val duet = SongItem(
        id = 3363857892L, name = "Offline Saga", artist = "Empty old City / 水槽", album = "NeteaseStrings in Owl", albumId = 368130342L,
        durationMs = 200_000L, coverUrl = null, channelId = "netease", audioId = "3363857892"
    )
    private val placement = NeteaseAlbumPlacement("Strings in Owl", "Empty old City", trackNumber = 3, discNumber = 1)

    private fun tagsAfter(song: SongItem, placement: NeteaseAlbumPlacement?, vararg existing: Pair<String, String>): Map<String, String> {
        val tags: PropertyMap = HashMap()
        existing.forEach { (key, value) -> tags[key] = value.split('\n').toTypedArray() }
        DownloadedAudioTagWriter.applyAlbumPlacement(tags, song, placement)
        return tags.mapValues { it.value.joinToString("\n") }
    }

    @Test
    fun `a duet is tagged with the artist and the position of its album`() {
        val expected = mapOf("ALBUMARTIST" to "Empty old City", "TRACKNUMBER" to "3", "DISCNUMBER" to "1")
        listOf("NeteaseStrings in Owl", "Netease - Strings in Owl", "strings in owl").forEach { album ->
            assertEquals(expected, tagsAfter(duet.copy(album = album), placement))
        }
        assertEquals(expected, tagsAfter(duet, placement, "ALBUMARTIST" to duet.artist, "TRACKNUMBER" to "9/12", "DISCNUMBER" to "2"))
    }

    @Test
    fun `without an answer the file keeps what it has and nothing is guessed`() {
        // 客串的歌手可能排在第一位，猜错了就再也查不回来
        assertTrue(tagsAfter(duet, null).isEmpty())
        listOf("群星", duet.artist, "Empty old City\n水槽").forEach { artist ->
            val tags = mapOf("ALBUMARTIST" to artist, "TRACKNUMBER" to "7/12", "DISCNUMBER" to "2/2")
            assertEquals(tags, tagsAfter(duet, null, *tags.toList().toTypedArray()))
        }
    }

    @Test
    fun `platforms without a lookup get the first artist`() {
        val song = duet.copy(channelId = "bilibili", album = "Bilibili")
        assertEquals(mapOf("ALBUMARTIST" to "Empty old City"), tagsAfter(song, null))
        assertEquals("Empty old City", tagsAfter(song, null, "ALBUMARTIST" to duet.artist)["ALBUMARTIST"])
        assertEquals("群星", tagsAfter(song, null, "ALBUMARTIST" to "群星")["ALBUMARTIST"])
        assertTrue(tagsAfter(song.copy(artist = ""), null).isEmpty())
    }

    @Test
    fun `positions of another album and unknown numbers are not written`() {
        assertTrue(tagsAfter(duet.copy(album = "My favourites"), placement).isEmpty())
        assertEquals(
            mapOf("ALBUMARTIST" to "群星", "TRACKNUMBER" to "9", "DISCNUMBER" to "1"),
            tagsAfter(duet, placement.copy(albumArtist = "群星", trackNumber = null), "TRACKNUMBER" to "9", "DISCNUMBER" to "2")
        )
        assertEquals(
            mapOf("ALBUMARTIST" to "群星", "TRACKNUMBER" to "3/10", "DISCNUMBER" to "2"),
            tagsAfter(
                duet, placement.copy(albumArtist = null, discNumber = null),
                "ALBUMARTIST" to "群星", "TRACKNUMBER" to "3/10", "DISCNUMBER" to "2"
            )
        )
    }

    @Test
    fun `only netease songs are looked up`() = runTest {
        val asked = mutableListOf<List<Long>>()
        val answer = """{"code":200,"songs":[{"id":3363857892,"no":3,"disc":"01","album":{"name":"Strings in Owl","artists":[{"name":"Empty old City"}]}}]}"""
        suspend fun find(song: SongItem) = findAlbumPlacement(song) { asked += it; answer }

        assertEquals(placement, find(duet))
        assertNull(find(duet.copy(channelId = "bilibili", album = "Bilibili")))
        assertEquals(listOf(listOf(duet.id)), asked)
    }

    @Test
    fun `a failed or endless lookup does not fail the download`() = runTest {
        assertNull(findAlbumPlacement(duet) { throw IOException("offline") })
        assertNull(findAlbumPlacement(duet) { "not json" })
        assertNull(findAlbumPlacement(duet) { awaitCancellation() })
    }

    @Test
    fun `cancelling the download also cancels the lookup`() = runTest {
        val stopped = runCatching { findAlbumPlacement(duet) { throw CancellationException("stopped") } }
        assertTrue(stopped.exceptionOrNull() is CancellationException)
    }
}
