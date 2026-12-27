package moe.ouom.neriplayer.platform.netease.mapping

import moe.ouom.neriplayer.platform.netease.api.client.NeteaseApiException
import org.json.JSONException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class NeteaseAlbumPlacementTest {

    private fun song(id: Long, position: String, album: String) = """{"id":$id,$position,"artists":[{"name":"客串"}],"album":$album}"""

    private fun placements(vararg songs: String) = parseNeteaseAlbumPlacements("""{"code":200,"songs":[${songs.joinToString()}]}""")

    @Test
    fun `album artist comes from the album and not from the track`() {
        val album = """{"name":"Strings in Owl","artist":{"name":""},"artists":[{"name":"Empty old City"}]}"""

        assertEquals(
            mapOf(3363857892L to NeteaseAlbumPlacement("Strings in Owl", "Empty old City", 3, 1)),
            placements(song(3363857892L, """"no":3,"disc":"01"""", album))
        )
    }

    @Test
    fun `several album artists are kept together and blank ones are left out`() {
        val several = """{"name":"合辑","artists":[{"name":"华语群星"},null,{"name":" "},{"name":"群星"}]}"""
        val blank = """{"name":"合辑","artists":[{"name":null}]}"""
        val nobody = """{"name":"合辑","artist":{"name":""}}"""
        val found = placements(song(1, """"no":1""", several), song(2, """"no":2""", blank), song(3, """"no":3""", nobody))

        assertEquals(listOf("华语群星 / 群星", null, null), found.values.map { it.albumArtist })
    }

    @Test
    fun `unusable positions are treated as unknown`() {
        val album = """{"name":"A"}"""
        val found = placements(
            song(1, """"no":0,"disc":"Chapter 3"""", album), song(2, """"no":2,"disc":"2/3"""", album),
            song(3, """"no":3,"disc":null""", album), song(4, """"no":4,"disc":""""", album)
        )

        assertEquals(listOf(null, 2, 3, 4), found.values.map { it.trackNumber })
        assertEquals(listOf(null, 2, null, null), found.values.map { it.discNumber })
    }

    @Test
    fun `unknown songs are missing while a refused request is an error`() {
        assertTrue(placements().isEmpty())
        assertTrue(placements("""{"id":0,"album":{"name":"A"}}""", """{"id":5}""", "null").isEmpty())
        assertThrows(NeteaseApiException::class.java) { parseNeteaseAlbumPlacements("""{"code":-460}""") }
        assertThrows(JSONException::class.java) { parseNeteaseAlbumPlacements("""{"code":200}""") }
    }

    @Test
    fun `a placement only counts for its own album`() {
        val placement = NeteaseAlbumPlacement("Night", null, 1, 1)

        assertTrue(placement.isFor(" night "))
        assertFalse(placement.isFor("Day"))
        assertFalse(placement.isFor(null))
        assertFalse(NeteaseAlbumPlacement("", null, 1, 1).isFor(""))
    }
}
