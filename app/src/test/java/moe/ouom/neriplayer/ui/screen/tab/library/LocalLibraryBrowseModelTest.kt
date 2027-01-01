package moe.ouom.neriplayer.ui.screen.tab.library

import moe.ouom.neriplayer.data.local.library.buildLocalFolderTree
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.library.LocalAlbumSummary
import moe.ouom.neriplayer.data.model.library.LocalAlbumTrack
import moe.ouom.neriplayer.ui.screen.local.LOCAL_FOLDER_OTHER_LOCATIONS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalLibraryBrowseModelTest {

    private fun song(path: String, name: String = path.substringAfterLast('/'), addedAt: Long = 0L) = SongItem(
        id = path.hashCode().toLong(), name = name, artist = "Artist", album = "", albumId = 0L,
        durationMs = 1_000L, coverUrl = null, mediaUri = path, localFilePath = path,
        localFileName = path.substringAfterLast('/'), addedAt = addedAt
    )

    private fun album(
        title: String,
        artist: String = "",
        year: Int? = null,
        songs: Int = 1,
        addedAt: Long = 0L
    ) = LocalAlbumSummary(
        key = title.ifEmpty { "unknown" },
        title = title,
        artist = artist,
        variousArtists = false,
        year = year,
        tracks = List(songs) { index ->
            LocalAlbumTrack(song("/m/$title/$index.mp3", name = "$title $index", addedAt = addedAt), 1, index + 1)
        }
    )

    private val albums = listOf(
        album("", songs = 9),
        album("Track 10", artist = "Beta", year = 2001, songs = 3, addedAt = 5L),
        album("Track 2", artist = "alpha", year = 2020, songs = 1, addedAt = 9L),
        album("Zed", songs = 2, addedAt = 1L)
    )

    private fun titles(mode: LocalLibrarySortMode) = sortLocalAlbums(albums, mode).map { it.title }

    @Test
    fun `album search finds track titles and translations by text or pinyin`() {
        val track = song("/m/song.mp3", name = "Moonlight").copy(subtitle = "月光")
        val record = LocalAlbumSummary("Night", "Night", "Artist", false, null, listOf(LocalAlbumTrack(track, 1, 1)))
        val chinese = song("/m/chinese.mp3", name = "晴天")
        val other = LocalAlbumSummary("Day", "Day", "Artist", false, null, listOf(LocalAlbumTrack(chinese, 1, 1)))
        fun search(term: String) = filterLocalAlbums(albums + record + other, term, { it.title }, { it.artist })
        for (term in listOf("月光", "yueguang", "yg")) assertEquals(term, listOf(record), search(term))
        for (term in listOf("晴天", "qingtian", "qt")) assertEquals(term, listOf(other), search(term))
    }

    @Test
    fun `album sort modes keep the unknown album last`() {
        assertEquals(listOf("Track 2", "Track 10", "Zed", ""), titles(LocalLibrarySortMode.NAME))
        assertEquals(listOf("Track 2", "Track 10", "Zed", ""), titles(LocalLibrarySortMode.ARTIST))
        assertEquals(listOf("Track 2", "Track 10", "Zed", ""), titles(LocalLibrarySortMode.YEAR))
        assertEquals(listOf("Track 10", "Zed", "Track 2", ""), titles(LocalLibrarySortMode.SONG_COUNT))
        assertEquals(listOf("Track 2", "Track 10", "Zed", ""), titles(LocalLibrarySortMode.RECENT_ADDED))
    }

    @Test
    fun `album search matches title artist year and songs`() {
        fun search(query: String) = filterLocalAlbums(albums, query, { it.title.ifEmpty { "Unknown album" } }, { it.artist })
            .map { it.title }

        assertEquals(listOf("Track 10", "Track 2"), search("track"))
        assertEquals(listOf("Track 10"), search("BETA"))
        assertEquals(listOf("Track 2"), search("2020"))
        assertEquals(listOf(""), search("unknown"))
        assertEquals(listOf("Zed"), search("zed 1"))
        assertEquals(albums.map { it.title }, search("  "))
    }

    @Test
    fun `folder listing starts with the current location`() {
        val tree = buildLocalFolderTree(
            listOf(
                song("/storage/emulated/0/Music/loose.mp3"),
                song("/storage/emulated/0/Music/B/1.mp3", addedAt = 9L),
                song("/storage/emulated/0/Music/A/1.mp3"),
                song("/storage/emulated/0/Music/A/Sub/2.mp3"),
                song("content://media/external/audio/media/3")
            )
        ) { it.localFilePath?.takeIf { path -> path.startsWith("/") }?.substringBeforeLast('/') }

        val byName = localFolderEntries(tree, "", LocalLibrarySortMode.NAME)
        assertEquals(
            listOf("/storage/emulated/0/Music", "/storage/emulated/0/Music/A", "/storage/emulated/0/Music/B", LOCAL_FOLDER_OTHER_LOCATIONS),
            byName.map { it.path }
        )
        assertTrue(byName.first().isLocation)
        assertEquals(4, byName.first().songCount)
        assertEquals(listOf(2, 1), byName.subList(1, 3).map { it.songCount })

        val recent = localFolderEntries(tree, "", LocalLibrarySortMode.RECENT_ADDED)
        assertEquals(listOf("Music", "B", "A", ""), recent.map { it.name })
    }

    @Test
    fun `folder search lists matches from every level with their location`() {
        val tree = buildLocalFolderTree(
            listOf(
                song("/storage/emulated/0/Music/A/Live/1.mp3"),
                song("/storage/emulated/0/Music/B/live sets/1.mp3"),
                song("/storage/emulated/0/Music/B/2.mp3")
            )
        ) { it.localFilePath?.substringBeforeLast('/') }

        val matches = localFolderEntries(tree, "live", LocalLibrarySortMode.NAME)
        assertEquals(listOf("Live", "live sets"), matches.map { it.name })
        assertTrue(matches.all { it.showLocation })
    }
}
