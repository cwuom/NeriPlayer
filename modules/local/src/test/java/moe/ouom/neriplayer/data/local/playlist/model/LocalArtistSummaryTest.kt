package moe.ouom.neriplayer.data.local.playlist.model

import moe.ouom.neriplayer.data.local.playlist.artist.buildLocalArtistSummaries
import moe.ouom.neriplayer.data.local.playlist.artist.findLocalArtistSummary
import moe.ouom.neriplayer.data.local.playlist.artist.resolveLocalArtistsForSong
import moe.ouom.neriplayer.data.local.playlist.artist.splitLocalArtistNames
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.model.playlist.localArtistStableKey

import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.model.NeteaseArtistSummary
import moe.ouom.neriplayer.data.model.SongItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalArtistSummaryTest {

    @Test
    fun `slash separated duet belongs to each local artist`() {
        val duet = song(
            id = 1L,
            name = "花的共用世界",
            artist = "yihuik苡慧 / 吴炳文"
        )

        val summaries = buildLocalArtistSummaries(
            songs = listOf(duet),
            unknownArtist = "Unknown Artist"
        ).associateBy { artist -> artist.name }

        assertTrue("yihuik苡慧" in summaries)
        assertTrue("吴炳文" in summaries)
        assertFalse("yihuik苡慧 / 吴炳文" in summaries)
        assertEquals(listOf(duet), summaries.getValue("yihuik苡慧").songs)
        assertEquals(listOf(duet), summaries.getValue("吴炳文").songs)
    }

    @Test
    fun `compact slash artist name is not split`() {
        assertEquals(
            listOf("AC/DC"),
            splitLocalArtistNames("AC/DC", unknownArtist = "Unknown Artist")
        )
    }

    @Test
    fun `compact slash collaboration is split into every artist`() {
        assertEquals(
            listOf("尹美莱", "Tiger JK", "Bizzy"),
            splitLocalArtistNames("尹美莱/Tiger JK/Bizzy", unknownArtist = "Unknown Artist")
        )
    }

    @Test
    fun `mixed spaced and compact slash collaboration is fully split`() {
        assertEquals(
            listOf("尹美莱", "Tiger JK", "Bizzy"),
            splitLocalArtistNames("尹美莱 / Tiger JK/Bizzy", unknownArtist = "Unknown Artist")
        )
    }

    @Test
    fun `structured netease artists are used before raw artist text`() {
        val duet = song(
            id = 2L,
            name = "是多遗憾",
            artist = "吴俊佑 / 庄淇玟(29#)",
            neteaseArtists = listOf(
                NeteaseArtistSummary(id = 100L, name = "吴俊佑"),
                NeteaseArtistSummary(id = 101L, name = "庄淇玟(29#)")
            )
        )

        val names = buildLocalArtistSummaries(
            songs = listOf(duet),
            unknownArtist = "Unknown Artist"
        ).map { artist -> artist.name }.toSet()

        assertEquals(setOf("吴俊佑", "庄淇玟(29#)"), names)
    }

    @Test
    fun `downloaded local file rescans are collapsed in artist summaries`() {
        val contentEntry = song(
            id = 10L,
            name = "晴天",
            artist = "周杰伦",
            album = LocalSongSupport.LOCAL_ALBUM_IDENTITY,
            durationMs = 269_000L,
            mediaUri = "content://media/external/audio/media/10",
            localFileName = "周杰伦 - 晴天.mp3"
        )
        val fileEntry = song(
            id = 11L,
            name = "晴天",
            artist = "周杰伦",
            album = LocalSongSupport.LOCAL_ALBUM_IDENTITY,
            durationMs = 269_000L,
            mediaUri = "/storage/emulated/0/Music/NeriPlayer/周杰伦 - 晴天.mp3",
            localFileName = "周杰伦 - 晴天.mp3",
            localFilePath = "/storage/emulated/0/Music/NeriPlayer/周杰伦 - 晴天.mp3"
        )

        val summary = buildLocalArtistSummaries(
            songs = listOf(contentEntry, fileEntry),
            unknownArtist = "Unknown Artist"
        ).single()

        assertEquals("周杰伦", summary.name)
        assertEquals(listOf(contentEntry), summary.songs)
    }

    @Test
    fun `downloaded local copy does not duplicate original remote song in artist summaries`() {
        val remoteEntry = song(
            id = 20L,
            name = "一路向北",
            artist = "周杰伦",
            album = "netease",
            durationMs = 295_000L,
            channelId = "netease",
            audioId = "18888"
        )
        val localCopy = song(
            id = 21L,
            name = "一路向北",
            artist = "周杰伦",
            album = LocalSongSupport.LOCAL_ALBUM_IDENTITY,
            durationMs = 295_000L,
            mediaUri = "/storage/emulated/0/Music/NeriPlayer/周杰伦 - 一路向北.mp3",
            localFileName = "周杰伦 - 一路向北.mp3",
            localFilePath = "/storage/emulated/0/Music/NeriPlayer/周杰伦 - 一路向北.mp3"
        )

        val summary = buildLocalArtistSummaries(
            songs = listOf(remoteEntry, localCopy),
            unknownArtist = "Unknown Artist"
        ).single()

        assertEquals("周杰伦", summary.name)
        assertEquals(listOf(remoteEntry), summary.songs)
    }

    @Test
    fun `targeted artist lookup preserves source order and removes duplicate songs`() {
        val first = song(
            id = 30L,
            name = "晴天",
            artist = "周杰伦",
            durationMs = 269_000L
        )
        val duplicate = first.copy(localFileName = "周杰伦 - 晴天.mp3")
        val second = song(
            id = 31L,
            name = "稻香",
            artist = "周杰伦",
            durationMs = 223_000L
        )
        val unrelated = song(id = 32L, name = "起风了", artist = "买辣椒也用券")

        val summary = findLocalArtistSummary(
            playlists = listOf(
                LocalPlaylist(id = 1L, name = "first", songs = mutableListOf(first, unrelated)),
                LocalPlaylist(id = 2L, name = "second", songs = mutableListOf(duplicate, second))
            ),
            artistKey = localArtistStableKey("周杰伦"),
            unknownArtist = "Unknown Artist"
        )

        assertEquals("周杰伦", summary?.name)
        assertEquals(listOf(first, second), summary?.songs)
    }

    @Test
    fun `compact slash names stay whole only for two short upper case tokens`() {
        assertEquals(listOf("A1/B2"), splitLocalArtistNames("A1/B2", unknownArtist = "Unknown Artist"))
        assertEquals(listOf("ac", "dc"), splitLocalArtistNames("ac/dc", unknownArtist = "Unknown Artist"))
        assertEquals(listOf("ABCDE", "F"), splitLocalArtistNames("ABCDE/F", unknownArtist = "Unknown Artist"))
        assertEquals(listOf("A", "B", "C"), splitLocalArtistNames("A/B/C", unknownArtist = "Unknown Artist"))
    }

    @Test
    fun `metadata duplicates use original tags and need a duration and both names`() {
        val remote = song(id = 40L, name = "Song", artist = "Singer", durationMs = 200_000L, channelId = "netease", audioId = "40")
        val renamedCopy = song(
            id = 41L, name = "Renamed", artist = "Singer", durationMs = 200_000L,
            mediaUri = "/music/a.mp3", localFilePath = "/music/a.mp3"
        ).copy(originalName = " SONG ")
        val untimedRemote = remote.copy(id = 42L, audioId = "42", durationMs = 0L)
        val untimedCopy = renamedCopy.copy(id = 43L, audioId = "43", durationMs = 0L, originalName = "Song")
        val untitledRemote = remote.copy(id = 44L, audioId = "44", name = " ")
        val untitledCopy = renamedCopy.copy(id = 45L, audioId = "45", name = " ", originalName = null)

        fun songsOf(vararg songs: SongItem) =
            buildLocalArtistSummaries(songs = songs.toList(), unknownArtist = "Unknown Artist").single().songs

        assertEquals(listOf(remote), songsOf(remote, renamedCopy))
        assertEquals(listOf(renamedCopy), songsOf(renamedCopy, remote))
        assertEquals(listOf(untimedRemote, untimedCopy), songsOf(untimedRemote, untimedCopy))
        assertEquals(listOf(untitledRemote, untitledCopy), songsOf(untitledRemote, untitledCopy))
    }

    @Test
    fun `unknown artists saved in different languages are one group`() {
        val songs = listOf("未知艺术家", "不明なアーティスト", "").mapIndexed { index, artist ->
            song(id = index + 1L, name = "Song $index", artist = artist)
        }

        val summary = buildLocalArtistSummaries(songs = songs, unknownArtist = "Artiste inconnu").single()

        assertEquals("Artiste inconnu", summary.name)
        assertEquals(3, summary.songs.size)
    }

    @Test
    fun `blank artist falls back to unknown artist`() {
        assertEquals(
            listOf("Unknown Artist"),
            splitLocalArtistNames("  ", unknownArtist = "Unknown Artist")
        )
    }

    @Test
    fun `resolveLocalArtistsForSong returns single matched artist with deduplicated songs`() {
        val first = song(
            id = 50L,
            name = "晴天",
            artist = "周杰伦",
            durationMs = 269_000L,
            mediaUri = "/music/qingtian.mp3",
            localFilePath = "/music/qingtian.mp3"
        )
        val duplicate = first.copy(id = 51L)
        val second = song(
            id = 52L,
            name = "稻香",
            artist = "周杰伦",
            durationMs = 223_000L,
            mediaUri = "/music/daoxiang.mp3",
            localFilePath = "/music/daoxiang.mp3"
        )
        val other = song(
            id = 53L,
            name = "起风了",
            artist = "买辣椒也用券",
            mediaUri = "/music/qifengle.mp3",
            localFilePath = "/music/qifengle.mp3"
        )

        val resolved = resolveLocalArtistsForSong(
            song = first,
            playlists = listOf(
                LocalPlaylist(id = 1L, name = "Local", songs = mutableListOf(first, other)),
                LocalPlaylist(id = 2L, name = "Favorites", songs = mutableListOf(duplicate, second))
            ),
            unknownArtist = "Unknown Artist"
        )

        assertEquals(1, resolved.size)
        assertEquals("周杰伦", resolved.single().name)
        assertEquals(listOf(first, second), resolved.single().songs)
    }

    @Test
    fun `resolveLocalArtistsForSong preserves multi-artist order and collects each artist catalog`() {
        val duet = song(
            id = 60L,
            name = "千里之外",
            artist = "周杰伦 / 费玉清",
            mediaUri = "/music/qianlizhiwai.mp3",
            localFilePath = "/music/qianlizhiwai.mp3"
        )
        val jaySolo = song(
            id = 61L,
            name = "夜曲",
            artist = "周杰伦",
            mediaUri = "/music/yequ.mp3",
            localFilePath = "/music/yequ.mp3"
        )
        val feiSolo = song(
            id = 62L,
            name = "一剪梅",
            artist = "费玉清",
            mediaUri = "/music/yijianmei.mp3",
            localFilePath = "/music/yijianmei.mp3"
        )

        val resolved = resolveLocalArtistsForSong(
            song = duet,
            playlists = listOf(
                LocalPlaylist(id = 1L, name = "Local", songs = mutableListOf(feiSolo, duet, jaySolo))
            ),
            unknownArtist = "Unknown Artist"
        )

        assertEquals(listOf("周杰伦", "费玉清"), resolved.map { it.name })
        assertEquals(listOf(duet, jaySolo), resolved[0].songs)
        assertEquals(listOf(feiSolo, duet), resolved[1].songs)
    }

    @Test
    fun `resolveLocalArtistsForSong respects customArtist and keeps compact slash band intact`() {
        val bandSong = song(
            id = 70L,
            name = "Back in Black",
            artist = "AC/DC",
            mediaUri = "/music/back_in_black.mp3",
            localFilePath = "/music/back_in_black.mp3"
        )
        val editedSong = bandSong.copy(id = 71L, artist = "Original", customArtist = "AC/DC")

        val resolved = resolveLocalArtistsForSong(
            song = editedSong,
            playlists = listOf(
                LocalPlaylist(id = 1L, name = "Local", songs = mutableListOf(bandSong))
            ),
            unknownArtist = "Unknown Artist"
        )

        assertEquals(listOf("AC/DC"), resolved.map { it.name })
        assertEquals(listOf(bandSong), resolved.single().songs)
    }

    @Test
    fun `resolveLocalArtistsForSong returns empty list when playlists are empty or artist is absent`() {
        val localSong = song(
            id = 80L,
            name = "Standalone",
            artist = "Missing Singer",
            mediaUri = "/music/standalone.mp3",
            localFilePath = "/music/standalone.mp3"
        )
        val other = song(
            id = 81L,
            name = "Other",
            artist = "Existing Singer",
            mediaUri = "/music/other.mp3",
            localFilePath = "/music/other.mp3"
        )

        assertTrue(
            resolveLocalArtistsForSong(localSong, emptyList(), unknownArtist = "Unknown Artist").isEmpty()
        )
        assertTrue(
            resolveLocalArtistsForSong(
                localSong,
                listOf(LocalPlaylist(id = 1L, name = "Local", songs = mutableListOf(other))),
                unknownArtist = "Unknown Artist"
            ).isEmpty()
        )
    }

    private fun song(
        id: Long,
        name: String,
        artist: String,
        album: String = "album",
        durationMs: Long = 0L,
        mediaUri: String? = null,
        localFileName: String? = null,
        localFilePath: String? = null,
        channelId: String? = null,
        audioId: String? = null,
        neteaseArtists: List<NeteaseArtistSummary>? = emptyList()
    ): SongItem {
        val isLocalReference = mediaUri != null || localFilePath != null
        return SongItem(
            id = id,
            name = name,
            artist = artist,
            album = album,
            albumId = 1L,
            durationMs = durationMs,
            coverUrl = null,
            mediaUri = mediaUri,
            localFileName = localFileName,
            localFilePath = localFilePath,
            channelId = channelId ?: if (isLocalReference) "local" else null,
            audioId = audioId ?: if (isLocalReference) id.toString() else null,
            neteaseArtists = neteaseArtists,
            addedAt = id
        )
    }
}
