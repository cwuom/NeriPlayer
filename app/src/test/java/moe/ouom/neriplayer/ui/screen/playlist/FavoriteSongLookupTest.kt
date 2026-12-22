package moe.ouom.neriplayer.ui.screen.playlist

import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.playback.SongIdentityLookup
import moe.ouom.neriplayer.data.model.music.MusicPlatform
import moe.ouom.neriplayer.data.model.server.ServerSongRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class FavoriteSongLookupTest {
    @Test
    fun `remote and matched local favorites are recognized in both directions`() {
        val remote = remoteSong()
        val local = localSong()
        assertTrue(FavoriteSongLookup(listOf(remote)).contains(local))
        assertTrue(FavoriteSongLookup(listOf(local)).contains(remote))
        assertTrue(FavoriteSongLookup(listOf(remote, local)).contains(remote))
        assertTrue(FavoriteSongLookup(listOf(local)).contains(local.copy(
            id = 101L, audioId = "101", mediaUri = "content://media/external/audio/media/101"
        )))
        assertFalse(SongIdentityLookup.forSongs(listOf(remote)).contains(local))
        assertFalse(SongIdentityLookup.forSongs(listOf(local)).contains(remote))
    }

    @Test
    fun `download provenance associates favorites without requiring a lyric match`() {
        val remote = remoteSong()
        val download = localSong().copy(
            matchedLyricSource = null,
            matchedSongId = null,
            sourceStableKey = "42|netease|"
        )
        assertTrue(FavoriteSongLookup(listOf(remote)).contains(download))
        assertTrue(FavoriteSongLookup(listOf(download)).contains(remote))
    }

    @Test
    fun `candidate collisions cannot override platform or provenance rules`() {
        val lookup = FavoriteSongLookup(listOf(remoteSong()))
        val local = localSong()
        listOf(
            local.copy(matchedLyricSource = null),
            local.copy(matchedLyricSource = MusicPlatform.QQ_MUSIC),
            local.copy(matchedSongId = "0"),
            local.copy(matchedSongId = "-42"),
            local.copy(matchedSongId = "invalid"),
            local.copy(matchedSongId = "43"),
            local.copy(sourceStableKey = "77|bilibili|"),
            remoteSong().copy(album = "bilibili", channelId = "bilibili")
        ).forEach { query -> assertFalse("不能误认候选: $query", lookup.contains(query)) }
    }

    @Test
    fun `normal identity and moved local sources keep their existing membership`() {
        val local = localSong().copy(matchedSongId = null, matchedLyricSource = null)
        val lookup = FavoriteSongLookup(listOf(remoteSong(), local))
        assertTrue(lookup.contains(remoteSong().copy(name = "Renamed remote")))
        assertTrue(lookup.contains(local.copy(
            id = 101L, mediaUri = "content://media/external/audio/media/101"
        )))
        assertFalse(lookup.contains(local.copy(
            id = 101L, audioId = "101", mediaUri = "content://media/external/audio/media/101"
        )))
        assertFalse(FavoriteSongLookup(emptyList()).contains(remoteSong()))
    }

    @Test
    fun `indexed lookups agree with repository rules for mixed favorite representations`() {
        val candidates = listOf(
            remoteSong(), remoteSong(43L), localSong(),
            localSong().copy(matchedSongId = "43"),
            localSong().copy(sourceStableKey = "77|bilibili|"),
            localSong().copy(sourceStableKey = "43|netease|"),
            remoteSong().copy(album = "bilibili", channelId = "bilibili"),
            remoteSong().copy(album = "youtubeMusic", channelId = "youtubeMusic", audioId = "video")
        )
        candidates.forEach { favorite ->
            val lookup = FavoriteSongLookup(listOf(favorite))
            candidates.forEach { query ->
                assertEquals("收藏=$favorite 查询=$query", FavoritesPlaylist.matchesSong(favorite, query), lookup.contains(query))
            }
        }
    }

    @Test
    fun `a lookup over mixed favorites agrees with scanning every favorite`() {
        val corpus = mixedPlatformSongs()
        val favoriteLists = listOf(corpus, emptyList()) + corpus.map(::listOf) + listOf(
            corpus.filterIndexed { index, _ -> index % 2 == 0 },
            corpus.filterIndexed { index, _ -> index % 2 == 1 }
        )
        favoriteLists.forEach { favorites ->
            val lookup = FavoriteSongLookup(favorites)
            corpus.forEach { query ->
                assertEquals(
                    "收藏=${favorites.map(SongItem::id)} 查询=$query",
                    favorites.any { FavoritesPlaylist.matchesSong(it, query) },
                    lookup.contains(query)
                )
            }
        }
    }

    @Test
    fun `the mixed corpus covers cross-representation matches`() {
        val corpus = mixedPlatformSongs().associateBy(SongItem::id)
        fun matches(favorite: Long, query: Long) =
            FavoriteSongLookup(listOf(corpus.getValue(favorite))).contains(corpus.getValue(query))
        assertTrue("网易收藏应认出关联它的本地歌", matches(42L, 99L))
        assertTrue("同一文件的本地副本互认", matches(120L, 121L))
        assertTrue("同一 content 引用的本地副本互认", matches(99L, 130L))
        assertTrue("改名的服务器歌仍是同一首", matches(SUBSONIC_ID, SUBSONIC_RENAMED_ID))
        assertTrue("同一 YouTube 视频的不同条目互认", matches(7L, 9L))
        assertFalse("不同 YouTube 视频不能互认", matches(7L, 8L))
        assertFalse("不同平台的歌不能互认", matches(77L, 42L))
    }

    @Test
    fun `row queries use the prepared snapshot without reading the favorites list again`() {
        var reads = 0
        val source = object : AbstractList<SongItem>() {
            override val size = 100
            override fun get(index: Int): SongItem {
                reads++
                return remoteSong(index + 1L)
            }
        }
        val lookup = FavoriteSongLookup(source)
        val preparationReads = reads
        repeat(100) {
            assertTrue(lookup.contains(localSong()))
            assertFalse(lookup.contains(localSong().copy(matchedSongId = "101")))
        }
        assertEquals(preparationReads, reads)
    }

    @Test
    fun `pages share one index and follow every change of the favorites`() {
        val songs = List(5) { remoteSong(it + 1L) }
        val first = FavoriteSongLookup.shared(songs)
        assertSame(first, FavoriteSongLookup.shared(ArrayList(songs)))

        val added = FavoriteSongLookup.shared(listOf(remoteSong(9L)) + songs)
        assertTrue(added.contains(remoteSong(9L)))
        assertTrue(added.contains(remoteSong(5L)))

        val removed = FavoriteSongLookup.shared(songs.drop(1))
        assertFalse(removed.contains(remoteSong(1L)))
        assertFalse(removed.contains(remoteSong(9L)))
        assertTrue(removed.contains(remoteSong(2L)))
        assertFalse(FavoriteSongLookup.shared(emptyList()).contains(remoteSong(2L)))
    }

    private fun mixedPlatformSongs(): List<SongItem> {
        val ref = ServerSongRef("00000000-0000-0000-0000-000000000001", "track / 中文")
        val subsonic = remoteSong(SUBSONIC_ID).copy(
            album = "Server Album", channelId = ServerSongRef.CHANNEL, audioId = ref.audioId, mediaUri = ref.mediaUri
        )
        val spacedFile = localSong().copy(
            id = 120L, audioId = null, matchedSongId = null, matchedLyricSource = null,
            mediaUri = "/storage/emulated/0/Music/My Song.flac", localFilePath = "/storage/emulated/0/Music/My Song.flac"
        )
        return listOf(
            remoteSong(), remoteSong(43L),
            remoteSong(7L).copy(
                album = "youtubeMusic", channelId = "youtubeMusic", audioId = "dQw4w9WgXcQ",
                mediaUri = "https://music.youtube.com/watch?v=dQw4w9WgXcQ"
            ),
            remoteSong(9L).copy(
                name = "Same video", album = "youtubeMusic", channelId = "youtubeMusic", audioId = "dQw4w9WgXcQ",
                mediaUri = "https://music.youtube.com/watch?v=dQw4w9WgXcQ"
            ),
            remoteSong(8L).copy(
                album = "youtubeMusic", channelId = "youtubeMusic", audioId = "9bZkp7q19f0",
                mediaUri = "https://music.youtube.com/watch?v=9bZkp7q19f0"
            ),
            remoteSong(77L).copy(album = "bilibili", channelId = "bilibili"),
            subsonic,
            subsonic.copy(id = SUBSONIC_RENAMED_ID, name = "Renamed on server"),
            localSong(),
            localSong().copy(id = 130L, name = "Same content copy", matchedSongId = null, matchedLyricSource = null),
            localSong().copy(
                id = 140L, audioId = "140", mediaUri = "content://media/external/audio/media/140", matchedSongId = "43"
            ),
            spacedFile,
            spacedFile.copy(
                id = 121L, name = "Same file copy", localFilePath = null,
                mediaUri = "file:///storage/emulated/0/Music/My%20Song.flac"
            )
        )
    }

    private fun remoteSong(id: Long = 42L) = SongItem(
        id = id, name = "Remote $id", artist = "Artist", album = "netease", albumId = 0L,
        durationMs = 60_000L, coverUrl = null, channelId = "netease", audioId = id.toString()
    )

    private fun localSong() = remoteSong().copy(
        id = 99L, name = "Local", album = "__local_files__", channelId = "local", audioId = "99",
        mediaUri = "content://media/external/audio/media/99", matchedLyricSource = MusicPlatform.CLOUD_MUSIC,
        matchedSongId = "42"
    )

    private companion object {
        const val SUBSONIC_ID = 500L
        const val SUBSONIC_RENAMED_ID = 501L
    }
}
