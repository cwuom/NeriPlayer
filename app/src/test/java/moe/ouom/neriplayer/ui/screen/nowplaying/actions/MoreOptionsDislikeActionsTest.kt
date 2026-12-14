package moe.ouom.neriplayer.ui.screen.nowplaying.actions

import moe.ouom.neriplayer.data.model.NeteaseArtistSummary
import moe.ouom.neriplayer.data.model.SongItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 播放页「不喜欢这位歌手」：每位歌手的键要覆盖心动选歌时会命中的所有键。 */
class MoreOptionsDislikeActionsTest {

    @Test
    fun `duet splits into one choice per artist keyed by id`() {
        val choices = song(artist = "A-Lin / 林俊杰", artists = listOf(7L to "A-Lin", 3684L to "林俊杰")).dislikeArtistChoices()

        assertEquals(listOf("A-Lin", "林俊杰"), choices.map { it.name })
        assertEquals(listOf("netease-artist:7", "netease-artist:3684"), choices.map { it.key })
    }

    @Test
    fun `artist marked by name in an older version shows as marked`() {
        val choice = song(artist = "Beyond", artists = listOf(11127L to "Beyond")).dislikeArtistChoices().single()

        // 没有 id 的歌曲曾按名字标记过，播放时这个键照样命中
        assertTrue(choice.isMarked(setOf("artist:beyond")))
        assertTrue(choice.isMarked(setOf("beyond")))
        assertFalse(choice.isMarked(setOf("netease-artist:1")))
    }

    @Test
    fun `every choice of a picker covers the keys the matcher uses`() {
        val song = song(artist = "A-Lin / 林俊杰", artists = listOf(7L to "A-Lin", 3684L to "林俊杰"))

        val pickerKeys = song.dislikeArtistChoices().flatMap { it.keys }.toSet()

        assertEquals(song.dislikeArtistKeys(), pickerKeys)
    }

    @Test
    fun `songs without artist ids fall back to names`() {
        val choices = song(artist = "周杰伦/费玉清", artists = emptyList()).dislikeArtistChoices()

        assertEquals(listOf("artist:周杰伦", "artist:费玉清"), choices.map { it.key })
    }

    private fun song(artist: String, artists: List<Pair<Long, String>>) = SongItem(
        id = 1L,
        name = "song",
        artist = artist,
        album = "",
        albumId = 0L,
        durationMs = 0L,
        coverUrl = null,
        neteaseArtists = artists.map { (id, name) -> NeteaseArtistSummary(id, name) },
    )
}
