package moe.ouom.neriplayer.ui.screen.playlist.lyrics

import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.lyrics.LyricHit
import moe.ouom.neriplayer.data.local.lyrics.LyricPlace
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.lyrics.search.LyricExcerpt
import moe.ouom.neriplayer.ui.screen.tab.library.lyrics.LyricSearchStep
import moe.ouom.neriplayer.ui.screen.tab.library.lyrics.LyricSearchView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaylistSongSearchTest {
    private val songs = List(4) { song(it + 1L, "歌 ${it + 1}") }
    private val rows = PlaylistLyricRows(songs, songs.map { it.stableKey() })

    @Test
    fun `songs found by a lyric follow in the order they were found`() {
        val found = rows.foundBy(listOf(hit(songs[3]), hit(songs[0]), hit(song(9L, "不在这里"))), except = emptyList())
        assertEquals(listOf(songs[3], songs[0]), found.map { it.item })
    }

    @Test
    fun `a song that already matched by name is not listed twice`() {
        val found = rows.foundBy(listOf(hit(songs[0]), hit(songs[1])), except = listOf(songs[0]))
        assertEquals(listOf(songs[1]), found.map { it.item })
        assertEquals(emptyList<Any>(), rows.foundBy(emptyList(), except = emptyList()))
    }

    @Test
    fun `the line is shown for songs found by it and for the song that was looked for`() {
        val located = LocatedLyric(hit(songs[2]))
        val search = PlaylistSongSearch(songs, LyricSearchView(), {}, mapOf(songs[1].stableKey() to hit(songs[1])), located)

        assertEquals(songs[1], search.lyricOf(songs[1])?.song)
        assertNull(search.lyricOf(songs[0]))
        assertNull("not recognized in this playlist yet", search.lyricOf(songs[2]))

        located.row = songs[2].stableKey()
        assertEquals(songs[2], search.lyricOf(songs[2])?.song)
    }

    @Test
    fun `nothing is found only after the lyrics were searched`() {
        fun search(step: LyricSearchStep) = PlaylistSongSearch(emptyList<SongItem>(), LyricSearchView(step), {}, emptyMap(), null)

        assertFalse(search(LyricSearchStep.READING).foundNothing)
        assertFalse(search(LyricSearchStep.OFFERING).foundNothing)
        assertTrue(search(LyricSearchStep.DONE).foundNothing)
        assertTrue("the words are too short for lyrics", search(LyricSearchStep.IDLE).foundNothing)
    }

    @Test
    fun `a song is located by its id, then by title and artist`() {
        val twin = song(30L, "歌 2")
        assertEquals(4, (songs + twin).indexOfHit(hit(twin)) { it })
        assertEquals(1, songs.indexOfHit(hit(twin)) { it })
        assertEquals(-1, songs.indexOfHit(hit(song(31L, "没有"))) { it })
    }

    @Test
    fun `a downloaded song with a new name is located as the online version`() {
        val online = song(7L, "纸船").copy(channelId = "netease", audioId = "7")
        val download = online.copy(name = "改过的名字", localFilePath = "/music/a.flac", mediaUri = "/music/a.flac")
        assertEquals(4, (songs + online).indexOfHit(hit(download)) { it })
    }

    @Test
    fun `opening another playlist forgets the song`() {
        val locator = LyricLocator()
        locator.locate(LyricPlace("常听", LyricPlace.LOCAL, 5L), hit(songs[0]))

        assertNull(locator.take(LyricPlace.NETEASE, 5L))
        assertNull(locator.take(LyricPlace.LOCAL, 5L))
    }

    private fun hit(song: SongItem) = LyricHit(song, emptyList(), LyricExcerpt("纸船漂过清晨的河", 2, 6))

    private fun song(id: Long, name: String) =
        SongItem(id = id, name = name, artist = "某人", album = "", albumId = 0L, durationMs = 0L, coverUrl = null)
}
