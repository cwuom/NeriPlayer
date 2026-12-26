package moe.ouom.neriplayer.platform.netease.playlist

import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.SongSourceTags
import moe.ouom.neriplayer.data.model.netease.cache.CachedNeteasePlaylistDetail
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceStatus
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSourceFetchResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NeteasePlaylistSourceFetcherTest {
    @Test
    fun `returns Unchanged when full trackIds signature matches without fetching song details`() = runTest {
        val detailJson = """
            {
              "code": 200,
              "playlist": {
                "id": 88,
                "name": "Daily Mix",
                "coverImgUrl": "http://img.example/cover.jpg",
                "trackCount": 2,
                "tracks": [],
                "trackIds": [{"id": 10}, {"id": 20}]
              }
            }
        """.trimIndent()
        val sig = computeNeteaseTrackIdsSignature(2, listOf(10L, 20L))
        val gateway = FakeNeteaseGateway(detailRaw = detailJson)
        val fetcher = NeteasePlaylistSourceFetcher(gateway)

        val result = fetcher.fetchPlaylist(playlistId = 88L, previousSignature = sig, forceRefresh = false)

        assertTrue(result is PlaylistSourceFetchResult.Unchanged)
        assertEquals(0, gateway.songDetailBatches.size)
        assertEquals("https://img.example/cover.jpg", (result as PlaylistSourceFetchResult.Unchanged).coverUrl)
    }

    @Test
    fun `fetches only missing trackIds and uses canonical Netease album prefix`() = runTest {
        val detailJson = """
            {
              "code": 200,
              "playlist": {
                "id": 88,
                "name": "Daily Mix",
                "coverImgUrl": "http://img.example/cover.jpg",
                "trackCount": 3,
                "tracks": [
                  {"id": 10, "name": "One", "dt": 180000, "ar": [{"id": 1, "name": "Artist 1"}], "al": {"id": 100, "name": "Alb1", "picUrl": "http://img.example/1.jpg"}}
                ],
                "trackIds": [{"id": 10}, {"id": 20}, {"id": 30}]
              }
            }
        """.trimIndent()
        val songDetailJson = """
            {
              "code": 200,
              "songs": [
                {"id": 30, "name": "Three", "dt": 210000, "ar": [{"id": 3, "name": "Artist 3"}], "al": {"id": 300, "name": "Alb3", "picUrl": "http://img.example/3.jpg"}}
              ]
            }
        """.trimIndent()
        val existingSong20 = SongItem(
            id = 20L,
            name = "Two",
            artist = "Artist 2",
            album = "${SongSourceTags.NETEASE}Alb2",
            albumId = 200L,
            durationMs = 190000L,
            coverUrl = "https://img.example/2.jpg",
            channelId = "netease",
            audioId = "20"
        )
        val gateway = FakeNeteaseGateway(detailRaw = detailJson, songDetailRaw = songDetailJson)
        val fetcher = NeteasePlaylistSourceFetcher(gateway)

        val result = fetcher.fetchPlaylist(
            playlistId = 88L,
            existingSongsById = mapOf(20L to existingSong20)
        )

        assertTrue(result is PlaylistSourceFetchResult.Updated)
        val updated = result as PlaylistSourceFetchResult.Updated
        assertEquals(listOf(listOf(30L)), gateway.songDetailBatches)
        assertEquals(listOf(10L, 20L, 30L), updated.songs.map { it.id })
        assertEquals("${SongSourceTags.NETEASE}Alb1", updated.songs[0].album)
        assertEquals("${SongSourceTags.NETEASE}Alb3", updated.songs[2].album)
        assertEquals("netease", updated.songs[2].channelId)
    }

    @Test
    fun `classifies 301 and 404 responses`() = runTest {
        val authFetcher = NeteasePlaylistSourceFetcher(FakeNeteaseGateway(detailRaw = """{"code":301,"message":"login"}"""))
        val authResult = authFetcher.fetchPlaylist(88L)
        assertEquals(PlaylistSyncSourceStatus.AUTH_REQUIRED, (authResult as PlaylistSourceFetchResult.Failed).status)

        val notFoundFetcher = NeteasePlaylistSourceFetcher(FakeNeteaseGateway(detailRaw = """{"code":404,"message":"missing"}"""))
        val notFoundResult = notFoundFetcher.fetchPlaylist(88L)
        assertEquals(PlaylistSyncSourceStatus.NOT_FOUND, (notFoundResult as PlaylistSourceFetchResult.Failed).status)
    }

    @Test
    fun `returns INCOMPLETE and does not save cache when trackIds are empty or truncated for positive trackCount`() = runTest {
        val emptyIdsJson = """
            {
              "code": 200,
              "playlist": {
                "id": 88,
                "name": "Daily Mix",
                "trackCount": 5,
                "tracks": [],
                "trackIds": []
              }
            }
        """.trimIndent()
        val gateway = FakeNeteaseGateway(detailRaw = emptyIdsJson)
        val result = NeteasePlaylistSourceFetcher(gateway).fetchPlaylist(88L)
        assertEquals(PlaylistSyncSourceStatus.INCOMPLETE, (result as PlaylistSourceFetchResult.Failed).status)
        assertNull(gateway.savedCache)

        val truncatedJson = """
            {
              "code": 200,
              "playlist": {
                "id": 88,
                "name": "Daily Mix",
                "trackCount": 5,
                "tracks": [],
                "trackIds": [{"id": 10}, {"id": 20}]
              }
            }
        """.trimIndent()
        val truncatedGateway = FakeNeteaseGateway(detailRaw = truncatedJson)
        val truncatedResult = NeteasePlaylistSourceFetcher(truncatedGateway).fetchPlaylist(88L)
        assertEquals(PlaylistSyncSourceStatus.INCOMPLETE, (truncatedResult as PlaylistSourceFetchResult.Failed).status)
        assertNull(truncatedGateway.savedCache)
    }

    @Test
    fun `returns INCOMPLETE and does not save cache when missing song details resolve partially`() = runTest {
        val detailJson = """
            {
              "code": 200,
              "playlist": {
                "id": 88,
                "name": "Daily Mix",
                "trackCount": 2,
                "tracks": [
                  {"id": 10, "name": "One", "dt": 180000, "ar": [{"id": 1, "name": "Artist 1"}], "al": {"id": 100, "name": "Alb1", "picUrl": "http://img.example/1.jpg"}}
                ],
                "trackIds": [{"id": 10}, {"id": 20}]
              }
            }
        """.trimIndent()
        val gateway = FakeNeteaseGateway(detailRaw = detailJson, songDetailRaw = """{"code":200,"songs":[]}""")
        val result = NeteasePlaylistSourceFetcher(gateway).fetchPlaylist(88L)

        assertEquals(PlaylistSyncSourceStatus.INCOMPLETE, (result as PlaylistSourceFetchResult.Failed).status)
        assertNull(gateway.savedCache)
    }

    @Test
    fun `paginates all NetEase user playlists when more is true`() = runTest {
        val page1 = """
            {
              "code": 200,
              "more": true,
              "playlist": [
                {"id": 1, "name": "List 1", "trackCount": 10, "creator": {"nickname": "A"}},
                {"id": 2, "name": "List 2", "trackCount": 20, "creator": {"nickname": "B"}}
              ]
            }
        """.trimIndent()
        val page2 = """
            {
              "code": 200,
              "more": false,
              "playlist": [
                {"id": 3, "name": "List 3", "trackCount": 30, "creator": {"nickname": "C"}}
              ]
            }
        """.trimIndent()
        val gateway = FakeNeteaseGateway(
            detailRaw = """{"code":200}""",
            userPlaylistPages = mapOf(0 to page1, 2 to page2)
        )
        val candidates = NeteasePlaylistSourceFetcher(gateway).loadUserPlaylistCandidates()

        assertEquals(listOf(1L, 2L, 3L), candidates.map { it.remoteId })
        assertEquals(listOf(0, 2), gateway.playlistOffsets)
    }

    private class FakeNeteaseGateway(
        private val detailRaw: String,
        private val songDetailRaw: String = """{"code":200,"songs":[]}""",
        private val userPlaylistPages: Map<Int, String> = mapOf(0 to """{"code":200,"more":false,"playlist":[]}""")
    ) : NeteasePlaylistSourceGateway {
        val songDetailBatches = mutableListOf<List<Long>>()
        val playlistOffsets = mutableListOf<Int>()
        var savedCache: CachedNeteasePlaylistDetail? = null

        override fun syncCookiesAndHasLogin(): Boolean = true
        override suspend fun getCurrentUserId(): Long = 1L
        override suspend fun getUserPlaylists(userId: Long, offset: Int, limit: Int): String {
            playlistOffsets.add(offset)
            return userPlaylistPages[offset] ?: """{"code":200,"more":false,"playlist":[]}"""
        }
        override suspend fun getPlaylistDetail(playlistId: Long): String = detailRaw
        override suspend fun getSongDetail(ids: List<Long>): String {
            songDetailBatches.add(ids)
            return songDetailRaw
        }
        override fun readCache(playlistId: Long): CachedNeteasePlaylistDetail? = null
        override fun saveCache(cache: CachedNeteasePlaylistDetail) {
            savedCache = cache
        }
    }
}
