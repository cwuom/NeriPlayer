package moe.ouom.neriplayer.data.model.extension

import moe.ouom.neriplayer.data.model.SongItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class SongLabelsTest {
    private fun song(id: Long) = SongItem(id, "Song (Official Video)", "Artist - Topic", "Album", 1L, 200_000L, "https://a.test/1.jpg")

    @Test
    fun `a song no mod touched stays the same object`() {
        val untouched = song(7_001L)
        assertSame(untouched, SongLabels.original(untouched))

        SongLabels.remember(untouched, untouched.copy())
        assertSame(untouched, SongLabels.original(untouched))
    }

    @Test
    fun `two mods in a row still lead back to the first name, and other changes to the song are kept`() {
        val song = song(7_002L)
        val named = song.copy(name = "Song")
        val shown = named.copy(coverUrl = "https://b.test/2.jpg")
        SongLabels.remember(song, named)
        SongLabels.remember(named, shown)

        val played = shown.copy(durationMs = 1L, matchedLyric = "[00:01.00]line", customName = "Mine")
        assertEquals(song.copy(durationMs = 1L, matchedLyric = "[00:01.00]line", customName = "Mine"), SongLabels.original(played))
        assertEquals(song, SongLabels.original(named))
        val namesake = song(7_003L).copy(name = "Song")
        assertSame("another song may really have that name", namesake, SongLabels.original(namesake))
    }

    @Test
    fun `an original name noted while the changed one was shown is put right as well`() {
        val song = song(7_004L)
        val shown = song.copy(name = "Song", artist = "Artist", coverUrl = "https://b.test/2.jpg")
        SongLabels.remember(song, shown)

        val edited = shown.copy(customName = "Mine", originalName = "Song", originalArtist = "Artist", originalCoverUrl = "https://b.test/2.jpg")
        val saved = SongLabels.original(edited)
        assertEquals(listOf(song.name, song.artist, song.coverUrl), listOf(saved.originalName, saved.originalArtist, saved.originalCoverUrl))
        assertEquals("Older", SongLabels.original(edited.copy(originalName = "Older")).originalName)
    }

    @Test
    fun `taking back only the artist still leads to the song's own name`() {
        val song = song(7_005L)
        val shown = SongLabels.remember(song, song.copy(name = "Song", artist = "Artist", coverUrl = "https://b.test/2.jpg"))

        val edited = SongLabels.edited(shown, shown.copy(artist = "Real Artist", originalName = "Song", originalArtist = "Artist"))
        assertEquals("the name stays as the mod shows it", "Song", edited.name)
        val saved = SongLabels.original(edited)
        assertEquals(listOf(song.name, "Real Artist", song.coverUrl), listOf(saved.name, saved.artist, saved.coverUrl))
        assertEquals(listOf(song.name, song.artist), listOf(saved.originalName, saved.originalArtist))
        assertEquals("an edit on top of an edit", "Mine", SongLabels.original(SongLabels.edited(edited, edited.copy(customName = "Mine"))).customName)

        val untouched = song(7_006L)
        val renamed = untouched.copy(name = "Other")
        assertSame("no mod changed this one", renamed, SongLabels.edited(untouched, renamed))
    }

    @Test
    fun `a full book leaves further songs alone and forgets none it knows`() {
        val book = SongLabelBook(room = 2)
        val songs = List(3) { song(it.toLong()) }
        val shown = songs.map { book.remember(it, it.copy(name = "Song")) }

        assertEquals(listOf("Song", "Song", songs[2].name), shown.map(SongItem::name))
        assertEquals("saving always gives the real names", songs, shown.map(book::original))
        assertEquals("one it knows can still be shown", shown[0], book.remember(songs[0], shown[0]))
    }
}
