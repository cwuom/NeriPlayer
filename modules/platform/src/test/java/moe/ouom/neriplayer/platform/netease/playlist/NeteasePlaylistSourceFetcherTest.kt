package moe.ouom.neriplayer.platform.netease.playlist

import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.SongSourceTags
import moe.ouom.neriplayer.data.model.netease.cache.CachedNeteaseArtist
import moe.ouom.neriplayer.data.model.netease.cache.CachedNeteasePlaylistDetail
import moe.ouom.neriplayer.data.model.netease.cache.CachedNeteasePlaylistHeader
import moe.ouom.neriplayer.data.model.netease.cache.CachedNeteasePlaylistTrack
import moe.ouom.neriplayer.data.model.netease.cache.NETEASE_TRACK_CACHE_PREFIX
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSourceAuthRequiredException
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceStatus
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSourceFetchResult
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseApiException
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock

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
                  {"id": 10, "name": "One", "tns": ["一"], "dt": 180000, "ar": [{"id": 1, "name": "Artist 1"}], "al": {"id": 100, "name": "Alb1", "picUrl": "http://img.example/1.jpg"}}
                ],
                "trackIds": [{"id": 10}, {"id": 20}, {"id": 30}]
              }
            }
        """.trimIndent()
        val songDetailJson = """
            {
              "code": 200,
              "songs": [
                {"id": 20, "name": "Two", "alia": ["二"], "dt": 190000, "ar": [], "al": {"id": 200, "name": "Alb2"}},
                {"id": 30, "name": "Three", "dt": 210000, "ar": [{"id": 3, "name": "Artist 3"}], "al": {"id": 300, "name": "Alb3", "picUrl": "http://img.example/3.jpg"}}
              ]
            }
        """.trimIndent()
        val gateway = FakeNeteaseGateway(detailRaw = detailJson, songDetailRaw = songDetailJson)
        val fetcher = NeteasePlaylistSourceFetcher(gateway)

        val result = fetcher.fetchPlaylist(playlistId = 88L)

        assertTrue(result is PlaylistSourceFetchResult.Updated)
        val updated = result as PlaylistSourceFetchResult.Updated
        assertEquals(listOf(listOf(20L, 30L)), gateway.songDetailBatches)
        assertEquals(listOf(10L, 20L, 30L), updated.songs.map { it.id })
        assertEquals(listOf("一", "二", null), updated.songs.map { it.subtitle })
        assertEquals(listOf("一", "二", null), gateway.savedCache?.tracks?.map { it.subtitle })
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
        val gateway = FakeNeteaseGateway(detailRaw = playlistWith(count = 5, tracks = emptyList(), ids = emptyList()))
        val result = NeteasePlaylistSourceFetcher(gateway).fetchPlaylist(88L)
        assertEquals(PlaylistSyncSourceStatus.INCOMPLETE, (result as PlaylistSourceFetchResult.Failed).status)
        assertNull(gateway.savedCache)

        val truncated = playlistWith(count = 5, tracks = emptyList(), ids = listOf(10L, 20L))
        val truncatedGateway = FakeNeteaseGateway(detailRaw = truncated, songDetail = { songDetailsOf(it) })
        val updated = NeteasePlaylistSourceFetcher(truncatedGateway).fetchPlaylist(88L) as PlaylistSourceFetchResult.Updated
        assertEquals("what it does list is still added", listOf(10L, 20L), updated.songs.map { it.id })
        assertFalse(updated.complete)
        assertNull(truncatedGateway.savedCache)
    }

    @Test
    fun `songs without details are reported as unavailable instead of blocking the playlist`() = runTest {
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
        var now = 1_000L
        val fetcher = NeteasePlaylistSourceFetcher(gateway, clock = { now })

        val updated = fetcher.fetchPlaylist(88L) as PlaylistSourceFetchResult.Updated

        assertEquals(listOf(10L), updated.songs.map { it.id })
        assertEquals(listOf(20L), updated.unavailableSongs.map { it.id })
        assertEquals("netease", updated.unavailableSongs.single().channelId)
        assertTrue(updated.complete)
        assertNull(gateway.savedCache)

        // 过一阵子要再问一次，歌重新上架后才加得进来
        now += NETEASE_UNRESOLVED_RETRY_MS - 1
        assertTrue(fetcher.fetchPlaylist(88L, updated.snapshotSignature) is PlaylistSourceFetchResult.Unchanged)
        assertEquals(1, gateway.songDetailBatches.size)
        now += 1
        assertTrue(fetcher.fetchPlaylist(88L, updated.snapshotSignature) is PlaylistSourceFetchResult.Updated)
        // 系统时间被调回去时算不出隔了多久，也再问一次
        now = 0L
        assertTrue(fetcher.fetchPlaylist(88L, updated.snapshotSignature) is PlaylistSourceFetchResult.Updated)
        assertEquals(3, gateway.songDetailBatches.size)
    }

    @Test
    fun `a playlist without any song details keeps its ids and is tried again right away`() = runTest {
        val gateway = FakeNeteaseGateway(
            detailRaw = """{"code":200,"playlist":{"id":88,"name":"Mix","trackCount":1,"tracks":[],"trackIds":[{"id":10}]}}"""
        )
        val fetcher = NeteasePlaylistSourceFetcher(gateway)

        val updated = fetcher.fetchPlaylist(88L) as PlaylistSourceFetchResult.Updated
        assertTrue(updated.songs.isEmpty())
        assertEquals(listOf(10L), updated.unavailableSongs.map { it.id })
        assertFalse(updated.complete)
        assertNull(gateway.savedCache)

        assertTrue(fetcher.fetchPlaylist(88L, updated.snapshotSignature) is PlaylistSourceFetchResult.Updated)
    }

    @Test
    fun `an answer without a song list is not a finished sync and is tried again at the next one`() = runTest {
        val ids = (1L..301L).toList()
        var damaged = true
        val gateway = FakeNeteaseGateway(detailRaw = playlistOf(ids), songDetail = { batch ->
            if (damaged && 301L in batch) """{"code":200}""" else songDetailsOf(batch)
        })
        val fetcher = NeteasePlaylistSourceFetcher(gateway)

        val partial = fetcher.fetchPlaylist(88L) as PlaylistSourceFetchResult.Updated
        assertEquals(ids.take(300), partial.songs.map { it.id })
        assertEquals(listOf(301L), partial.unavailableSongs.map { it.id })
        assertFalse(partial.complete)
        assertNull(gateway.savedCache)

        damaged = false
        val recovered = fetcher.fetchPlaylist(88L, partial.snapshotSignature) as PlaylistSourceFetchResult.Updated
        assertEquals(ids, recovered.songs.map { it.id })
        assertTrue(recovered.complete)
    }

    @Test
    fun `a large playlist loads its song details a few batches at a time and keeps the order`() = runTest {
        val ids = (1L..3_000L).toList()
        val running = AtomicInteger()
        val busiest = AtomicInteger()
        val gateway = FakeNeteaseGateway(detailRaw = playlistOf(ids), songDetail = { batch ->
            busiest.accumulateAndGet(running.incrementAndGet()) { most, now -> maxOf(most, now) }
            delay(20)
            running.decrementAndGet()
            songDetailsOf(batch)
        })

        val updated = NeteasePlaylistSourceFetcher(gateway).fetchPlaylist(88L) as PlaylistSourceFetchResult.Updated

        assertEquals(ids, updated.songs.map { it.id })
        assertTrue(updated.complete)
        assertTrue("${busiest.get()} at once", busiest.get() <= NETEASE_SOURCE_SONG_DETAIL_PARALLELISM)
    }

    @Test
    fun `a refused song detail batch ends the requests that are left`() = runTest {
        val asked = AtomicInteger()
        val firstOnesSent = CompletableDeferred<Unit>()
        val askedAgain = CountDownLatch(1)
        val gateway = FakeNeteaseGateway(detailRaw = playlistOf((1L..3_000L).toList()), songDetail = {
            val turn = asked.incrementAndGet()
            if (turn == NETEASE_SOURCE_SONG_DETAIL_PARALLELISM) firstOnesSent.complete(Unit)
            if (turn > NETEASE_SOURCE_SONG_DETAIL_PARALLELISM) askedAgain.countDown()
            // 取消是一批一批通知的，让它卡在已经发出去的这几批上，剩下的有足够的时间钻空子
            if (turn > 1) suspendCancellableCoroutine<Unit> { request ->
                request.invokeOnCancellation { askedAgain.await(200, TimeUnit.MILLISECONDS) }
            }
            firstOnesSent.await()
            """{"code":405,"message":"slow down"}"""
        })

        val result = NeteasePlaylistSourceFetcher(gateway).fetchPlaylist(88L) as PlaylistSourceFetchResult.Updated

        assertEquals(PlaylistSyncSourceStatus.FAILED to true, result.shortfall?.status to result.shortfall?.refused)
        assertFalse(result.complete)
        assertEquals("only the ones already on their way", NETEASE_SOURCE_SONG_DETAIL_PARALLELISM, asked.get())
        assertNull(gateway.savedCache)
    }

    @Test
    fun `songs received before a refused batch are still added and the rest is asked for at the next sync`() = runTest {
        val ids = (1L..1_000L).toList()
        var refusal: String? = """{"code":-462,"message":"blocked"}"""
        val gateway = FakeNeteaseGateway(detailRaw = playlistOf(ids), songDetail = { batch ->
            refusal?.takeIf { 1_000L in batch } ?: songDetailsOf(batch)
        })
        val fetcher = NeteasePlaylistSourceFetcher(gateway)

        val partial = fetcher.fetchPlaylist(88L) as PlaylistSourceFetchResult.Updated
        assertEquals(ids.take(900), partial.songs.map { it.id })
        assertEquals("the others stay if they were synced before", ids.drop(900), partial.unavailableSongs.map { it.id })
        assertFalse(partial.complete)
        assertTrue(partial.shortfall?.refused == true)

        refusal = null
        val recovered = fetcher.fetchPlaylist(88L, partial.snapshotSignature) as PlaylistSourceFetchResult.Updated
        assertEquals(ids, recovered.songs.map { it.id })
        assertTrue(recovered.complete && recovered.shortfall == null)
    }

    @Test
    fun `returns INCOMPLETE when the id list cannot be trusted`() = runTest {
        val unknownSize = FakeNeteaseGateway(detailRaw = """{"code":200,"playlist":{"id":88,"name":"Mix"}}""")
        val track = """{"id":10,"name":"One","dt":1000,"ar":[]}"""
        val otherPlaylist = FakeNeteaseGateway(
            detailRaw = """{"code":200,"playlist":{"id":89,"name":"Mix","trackCount":1,"tracks":[$track],"trackIds":[{"id":10}]}}"""
        )
        listOf(unknownSize, otherPlaylist).forEach { gateway ->
            val result = NeteasePlaylistSourceFetcher(gateway).fetchPlaylist(88L)
            assertEquals(PlaylistSyncSourceStatus.INCOMPLETE, (result as PlaylistSourceFetchResult.Failed).status)
            assertNull(gateway.savedCache)
        }
    }

    @Test
    fun `a zero count without a readable empty track list keeps the synced songs`() = runTest {
        val damaged = listOf(
            "",
            ""","tracks":null,"trackIds":null""",
            ""","tracks":{},"trackIds":"none"""",
            ""","tracks":[],"trackIds":"none"""",
            ""","tracks":[],"trackIds":null""",
            ""","tracks":[],"trackIds":[null,{"id":0},{}]"""
        )
        damaged.forEach { lists ->
            val gateway = FakeNeteaseGateway(
                detailRaw = """{"code":200,"playlist":{"id":88,"name":"Mix","trackCount":0$lists}}"""
            )
            val result = NeteasePlaylistSourceFetcher(gateway).fetchPlaylist(88L)
            assertEquals(lists, PlaylistSyncSourceStatus.INCOMPLETE, (result as PlaylistSourceFetchResult.Failed).status)
            assertNull(gateway.savedCache)
        }
    }

    @Test
    fun `a playlist the user really emptied is a complete empty result`() = runTest {
        val emptied = listOf(""""tracks":[],"trackIds":[]""", """"trackIds":[]""")
        emptied.forEach { lists ->
            val gateway = FakeNeteaseGateway(
                detailRaw = """{"code":200,"playlist":{"id":88,"name":"Mix","trackCount":0,$lists}}"""
            )
            val fetcher = NeteasePlaylistSourceFetcher(gateway)
            val previous = computeNeteaseTrackIdsSignature(1, listOf(10L))
            val updated = fetcher.fetchPlaylist(88L, previous) as PlaylistSourceFetchResult.Updated
            assertTrue(lists, updated.songs.isEmpty() && updated.unavailableSongs.isEmpty())
            assertTrue(lists, updated.complete)
            val unchanged = fetcher.fetchPlaylist(88L, updated.snapshotSignature) as PlaylistSourceFetchResult.Unchanged
            assertTrue(lists, unchanged.complete)
        }
    }

    @Test
    fun `songs listed next to a zero count are added but remove nothing`() = runTest {
        val gateway = FakeNeteaseGateway(
            detailRaw = """{"code":200,"playlist":{"id":88,"name":"Mix","trackCount":0,
                "tracks":[{"id":10,"name":"One","dt":1000,"ar":[]}],"trackIds":[{"id":10}]}}"""
        )
        val fetcher = NeteasePlaylistSourceFetcher(gateway)

        val updated = fetcher.fetchPlaylist(88L) as PlaylistSourceFetchResult.Updated
        assertEquals(listOf(10L), updated.songs.map { it.id })
        assertFalse(updated.complete)
        assertNull(gateway.savedCache)

        val unchanged = fetcher.fetchPlaylist(88L, updated.snapshotSignature) as PlaylistSourceFetchResult.Unchanged
        assertFalse(unchanged.complete)
    }

    @Test
    fun `lists that disagree with each other or with the count remove nothing`() = runTest {
        val track = { id: Long -> """{"id":$id,"name":"Song $id","dt":1000,"ar":[]}""" }
        // 编号里没有 20，详情里却有：说不清它还在不在，已经同步的不能删
        val onlyInDetails = playlistWith(count = 1, tracks = listOf(track(10L), track(20L)), ids = listOf(10L))
        val moreThanCounted = playlistWith(count = 1, tracks = listOf(track(10L)), ids = listOf(10L, 20L))
        val nameless = playlistWith(count = 1, tracks = listOf("""{"id":20,"name":""}"""), ids = listOf(10L))
        val listedTwice = playlistWith(count = 2, tracks = emptyList(), ids = listOf(10L, 20L, 20L))
        val listedTwiceInstead = playlistWith(count = 3, tracks = emptyList(), ids = listOf(10L, 20L, 20L))
        val unreadableEntry = playlistWith(count = 2, tracks = emptyList(), ids = listOf(10L, 20L, -1L))
        val unknownCount = """{"code":200,"playlist":{"id":88,"name":"Mix","tracks":[${track(10L)},${track(20L)}]}}"""
        // 明说一首都没有，又给了详情
        val emptyIds = playlistWith(count = 2, tracks = listOf(track(10L), track(20L)), ids = emptyList())
        val shownTwice = playlistWith(count = 2, tracks = listOf(track(10L), track(10L)), ids = listOf(10L, 20L))
        val unreadableDetails = playlistWith(count = 2, tracks = listOf(track(10L), "null"), ids = listOf(10L, 20L))
        val nameOfNoPlaylist = playlistWith(count = 2, tracks = emptyList(), ids = listOf(10L, 20L)).replace("\"id\":88,", "")
        val damaged = listOf(
            onlyInDetails, moreThanCounted, nameless, listedTwice, listedTwiceInstead, unreadableEntry, unknownCount,
            emptyIds, shownTwice, unreadableDetails, nameOfNoPlaylist
        )
        damaged.forEach { detail ->
            val gateway = FakeNeteaseGateway(detailRaw = detail, songDetail = { songDetailsOf(it) })
            val updated = NeteasePlaylistSourceFetcher(gateway).fetchPlaylist(88L) as PlaylistSourceFetchResult.Updated
            assertFalse(detail, updated.complete)
            assertEquals(detail, setOf(10L, 20L), (updated.songs + updated.unavailableSongs).map { it.id }.toSet())
            assertNull(detail, gateway.savedCache)
        }
        val gateway = FakeNeteaseGateway(detailRaw = onlyInDetails)
        val updated = NeteasePlaylistSourceFetcher(gateway).fetchPlaylist(88L) as PlaylistSourceFetchResult.Updated
        assertEquals("a song only the details mention is not added", listOf(10L), updated.songs.map { it.id })
    }

    @Test
    fun `a playlist whose count does not fit its songs never loses songs, however long it stays that way`() = runTest {
        val odd = playlistWith(count = 1, tracks = emptyList(), ids = listOf(10L, 20L))
        val gateway = FakeNeteaseGateway(detailRaw = odd, songDetail = { songDetailsOf(it) })
        var now = 1_000L
        val fetcher = NeteasePlaylistSourceFetcher(gateway, clock = { now })

        val first = fetcher.fetchPlaylist(88L) as PlaylistSourceFetchResult.Updated
        assertEquals(listOf(10L, 20L), first.songs.map { it.id })
        assertFalse(first.complete)

        now += 10 * NETEASE_UNRESOLVED_RETRY_MS
        assertFalse((fetcher.fetchPlaylist(88L, first.snapshotSignature) as PlaylistSourceFetchResult.Unchanged).complete)
        assertFalse((fetcher.fetchPlaylist(88L, first.snapshotSignature, forceRefresh = true) as PlaylistSourceFetchResult.Updated).complete)
        assertNull("the page cache only takes answers that add up", gateway.savedCache)
        assertFalse((fetcher.listMembers(88L) as PlaylistSourceFetchResult.Updated).complete)
    }

    @Test
    fun `a song only the details mention changes the signature once it is listed`() {
        val mentioned = computeNeteaseTrackIdsSignature(1, listOf(10L), unlistedIds = listOf(20L))
        assertFalse(mentioned == computeNeteaseTrackIdsSignature(1, listOf(10L, 20L)))
        assertFalse(mentioned == computeNeteaseTrackIdsSignature(1, listOf(10L)))
    }

    @Test
    fun `checking the members names every listed song or nobody`() = runTest {
        val detail = playlistWith(count = 2, tracks = emptyList(), ids = listOf(10L, 20L))
        val gateway = FakeNeteaseGateway(detailRaw = detail)
        val check = NeteasePlaylistSourceFetcher(gateway).listMembers(88L) as PlaylistSourceFetchResult.Updated
        assertTrue(check.complete)
        val members = check.unavailableSongs
        assertEquals(listOf(10L, 20L), members.map { it.id })
        val synced = NeteasePlaylistSourceFetcher(FakeNeteaseGateway(detailRaw = detail, songDetail = { songDetailsOf(it) }))
            .fetchPlaylist(88L) as PlaylistSourceFetchResult.Updated
        assertEquals(synced.songs.map { it.channelId to it.audioId }, members.map { it.channelId to it.audioId })
        assertTrue("no song details needed", gateway.songDetailBatches.isEmpty())

        val useless = listOf(
            FakeNeteaseGateway(detailRaw = playlistWith(count = 3, tracks = emptyList(), ids = listOf(10L, 20L))),
            FakeNeteaseGateway(detailRaw = detail.replace("\"id\":88", "\"id\":89")),
            FakeNeteaseGateway(detailRaw = """{"code":405}"""),
            FakeNeteaseGateway(detailRaw = "", detailError = IOException("timeout"))
        )
        for (answer in useless) {
            val nothingProven = NeteasePlaylistSourceFetcher(answer).listMembers(88L)
            assertFalse(nothingProven is PlaylistSourceFetchResult.Updated && nothingProven.complete)
        }
        val short = NeteasePlaylistSourceFetcher(useless.first()).listMembers(88L) as PlaylistSourceFetchResult.Updated
        assertEquals("what it does name is still there", listOf(10L, 20L), short.unavailableSongs.map { it.id })
    }

    @Test
    fun `only answers that turn this device away count as a refusal`() = runTest {
        suspend fun refused(answer: String = "", error: Exception? = null): Boolean =
            (NeteasePlaylistSourceFetcher(FakeNeteaseGateway(detailRaw = answer, detailError = error)).fetchPlaylist(88L) as PlaylistSourceFetchResult.Failed).refused

        for (code in listOf(-462, 405, 406)) assertTrue("$code", refused("""{"code":$code}"""))
        assertTrue(refused(error = IOException("HTTP 429: slow down")))
        // 这个歌单看不了、连不上、答得没头没尾，别的歌单照样值得问
        for (answer in listOf("""{"code":301}""", """{"code":404}""", """{"code":500}""", """{"code":200}""", "{}", "busy")) assertFalse(answer, refused(answer))
        assertFalse(refused(error = IOException("timeout")))
    }

    @Test
    fun `a rejected candidate page is an error, not a shorter list`() = runTest {
        val firstPage = """{"code":200,"more":true,"playlist":[{"id":1,"name":"List 1","trackCount":10}]}"""
        val expired = FakeNeteaseGateway(
            detailRaw = "",
            userPlaylistPages = mapOf(0 to firstPage, 1 to """{"code":301,"message":"login"}""")
        )
        assertTrue(
            runCatching { NeteasePlaylistSourceFetcher(expired).loadUserPlaylistCandidates() }
                .exceptionOrNull() is PlaylistSourceAuthRequiredException
        )
        val rejected = FakeNeteaseGateway(detailRaw = "", userPlaylistPages = mapOf(0 to """{"code":500}"""))
        val error = runCatching { NeteasePlaylistSourceFetcher(rejected).loadUserPlaylistCandidates() }
            .exceptionOrNull()
        assertEquals(500, (error as NeteaseApiException).code)
    }

    @Test
    fun `an expired NetEase login asks to sign in again instead of an unknown error`() = runTest {
        suspend fun failureOf(account: String): Throwable? =
            runCatching { NeteasePlaylistSourceFetcher(FakeNeteaseGateway(detailRaw = "", account = account)).loadUserPlaylistCandidates() }
                .exceptionOrNull()

        val expired = listOf("""{"code":200,"account":null,"profile":null}""", """{"code":200,"profile":{}}""", """{"code":301}""")
        expired.forEach { account ->
            assertTrue(account, failureOf(account) is PlaylistSourceAuthRequiredException)
        }
        assertEquals(500, (failureOf("""{"code":500}""") as NeteaseApiException).code)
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

    @Test
    fun `closing the source picker stops loading further playlist pages`() = runTest {
        val gateway = FakeNeteaseGateway(
            detailRaw = "",
            userPlaylistPages = (0..9).associateWith { """{"code":200,"more":true,"playlist":[{"id":${it + 1},"name":"List"}]}""" }
        )
        launch {
            val picker = this
            gateway.onPlaylistPage = { offset -> if (offset == 1) picker.cancel() }
            NeteasePlaylistSourceFetcher(gateway).loadUserPlaylistCandidates()
        }.join()

        assertEquals(listOf(0, 1), gateway.playlistOffsets)
    }

    @Test
    fun `unchanged legacy source refreshes subtitle metadata exactly once`() = runTest {
        val gateway = FakeNeteaseGateway(
            detailRaw = playlistOf(listOf(10L)),
            cached = legacyCache(),
            songDetailRaw = """{"code":200,"songs":[{"id":10,"name":"Song","tns":["译名"]}]}"""
        )
        val current = computeNeteaseTrackIdsSignature(1, listOf(10L))
        val legacy = current.removePrefix(NETEASE_TRACK_CACHE_PREFIX)
        val fetcher = NeteasePlaylistSourceFetcher(gateway)
        val upgraded = fetcher.fetchPlaylist(88L, legacy) as PlaylistSourceFetchResult.Updated
        assertEquals(current, upgraded.snapshotSignature)
        assertEquals("译名", upgraded.songs.single().subtitle)
        assertEquals("译名", gateway.savedCache?.tracks?.single()?.subtitle)
        assertTrue(fetcher.fetchPlaylist(88L, current) is PlaylistSourceFetchResult.Unchanged)
        assertEquals(1, gateway.songDetailBatches.size)
    }

    @Test
    fun `legacy cache fills omitted details without reviving removed songs or masking fresh subtitles`() = runTest {
        val gateway = FakeNeteaseGateway(
            detailRaw = playlistOf(listOf(20L, 10L, 40L)),
            cached = legacyCache(),
            songDetailRaw = """{"code":200,"songs":[{"id":10,"name":"New","tns":["一"]}]}"""
        )
        val updated = NeteasePlaylistSourceFetcher(gateway).fetchPlaylist(88L) as PlaylistSourceFetchResult.Updated
        assertEquals(listOf("Cached 20", "New"), updated.songs.map { it.name })
        assertEquals(listOf(null, "一"), updated.songs.map { it.subtitle })
        assertEquals(listOf(40L), updated.unavailableSongs.map { it.id })
        assertNull(gateway.savedCache)
    }

    @Test
    fun `a missing songs array keeps legacy details and retries the subtitle at the next sync`() = runTest {
        var response = """{"code":200}"""
        val gateway = FakeNeteaseGateway(
            detailRaw = playlistOf(listOf(10L)),
            cached = legacyCache(),
            songDetail = { response }
        )
        val fetcher = NeteasePlaylistSourceFetcher(gateway)
        val partial = fetcher.fetchPlaylist(88L) as PlaylistSourceFetchResult.Updated
        assertEquals("Cached 10", partial.songs.single().name)
        assertFalse(partial.complete)
        assertNull(gateway.savedCache)

        response = """{"code":200,"songs":[{"id":10,"name":"Song","tns":["译名"]}]}"""
        val retry = fetcher.fetchPlaylist(88L, partial.snapshotSignature) as PlaylistSourceFetchResult.Updated
        assertTrue(retry.complete)
        assertEquals("译名", retry.songs.single().subtitle)
        assertEquals("译名", gateway.savedCache?.tracks?.single()?.subtitle)
    }

    @Test
    fun `empty or failed subtitle refresh keeps legacy songs and allows a later retry`() = runTest {
        for (fails in listOf(false, true)) {
            val gateway = FakeNeteaseGateway(
                detailRaw = playlistOf(listOf(10L)),
                cached = legacyCache(),
                songDetail = {
                    if (fails) throw IOException("timeout")
                    songDetailsOf(emptyList())
                }
            )
            var now = 1_700_000_000_000L
            val fetcher = NeteasePlaylistSourceFetcher(gateway) { now }
            val result = fetcher.fetchPlaylist(88L) as PlaylistSourceFetchResult.Updated
            assertEquals("Cached 10", result.songs.single().name)
            assertTrue(result.unavailableSongs.isEmpty())
            assertEquals(!fails, result.complete)
            assertNull(gateway.savedCache)
            if (!fails) now += NETEASE_UNRESOLVED_RETRY_MS
            assertTrue(fetcher.fetchPlaylist(88L, result.snapshotSignature) is PlaylistSourceFetchResult.Updated)
        }
    }

    private fun legacyCache() = CachedNeteasePlaylistDetail(
        playlistId = 88L,
        header = CachedNeteasePlaylistHeader(88L, "Mix", "", 0L, 3),
        recentTrackSignature = "3#0:10|1:20|2:30|",
        tracks = listOf(10L, 20L, 30L).map { id ->
            CachedNeteasePlaylistTrack(id, "Cached $id", "Artist", "Album", 1L, 1000L, null, id.toString())
        }
    )

    @Test
    fun `sparse playlist details keep an existing subtitle for the same id only`() = runTest {
        val old = legacyCache()
        val cache = old.copy(
            recentTrackSignature = NETEASE_TRACK_CACHE_PREFIX + old.recentTrackSignature,
            tracks = old.tracks.map { it.copy(subtitle = "Title ${it.id}") }
        )
        val gateway = FakeNeteaseGateway(
            cached = cache,
            detailRaw = """{"code":200,"playlist":{"id":88,"trackCount":3,
                "trackIds":[{"id":20},{"id":10},{"id":40}],"tracks":[
                {"id":20,"name":"B"},{"id":10,"name":"A","tns":["New"]},{"id":40,"name":"D"}]}}"""
        )
        val result = NeteasePlaylistSourceFetcher(gateway).fetchPlaylist(88L) as PlaylistSourceFetchResult.Updated
        assertEquals(listOf("Title 20", "New", null), result.songs.map { it.subtitle })
        assertEquals(listOf("B" to "Artist", "A" to "Artist", "D" to ""), result.songs.map { it.name to it.artist })
        assertEquals(listOf(1000L, 1000L, 0L), gateway.savedCache?.tracks?.map { it.durationMs })
        assertEquals(result.songs.map { it.subtitle }, gateway.savedCache?.tracks?.map { it.subtitle })
    }

    @Test
    fun `details that come in part replace only what they name`() = runTest {
        val old = legacyCache()
        val artist = CachedNeteaseArtist(id = 5L, name = "Artist")
        val gateway = FakeNeteaseGateway(
            cached = old.copy(
                recentTrackSignature = NETEASE_TRACK_CACHE_PREFIX + old.recentTrackSignature,
                tracks = old.tracks.map { it.copy(coverUrl = "https://old", artists = listOf(artist)) }
            ),
            detailRaw = """{"code":200,"playlist":{"id":88,"trackCount":3,
                "trackIds":[{"id":10},{"id":20},{"id":30}],"tracks":[
                {"id":10,"name":"A","al":{"id":9,"name":"New album","picUrl":"http://new"}},
                {"id":20,"name":"B","al":{"id":9,"name":"New album"},"dt":2000},
                {"id":30,"name":"C","al":{"id":1},"ar":[{"id":6,"name":"Other"}]}]}}"""
        )
        NeteasePlaylistSourceFetcher(gateway).fetchPlaylist(88L)
        val saved = checkNotNull(gateway.savedCache).tracks
        assertEquals(listOf("${SongSourceTags.NETEASE}New album", "${SongSourceTags.NETEASE}New album", "Album"), saved.map { it.album })
        assertEquals(listOf(9L, 9L, 1L), saved.map { it.albumId })
        assertEquals("the cover of another album is not kept", listOf("https://new", null, "https://old"), saved.map { it.coverUrl })
        assertEquals(listOf(1000L, 2000L, 1000L), saved.map { it.durationMs })
        assertEquals(listOf("Artist", "Artist", "Other"), saved.map { it.artist })
        assertEquals(listOf(5L, 5L, 6L), saved.map { it.artists.single().id })
    }

    @Test
    fun `reuses cached tracks, handles empty playlist, and classifies network and api exceptions`() = runTest {
        val cached = CachedNeteasePlaylistDetail(
            playlistId = 88L,
            header = CachedNeteasePlaylistHeader(88L, "Daily", "https://img/c.jpg", 10L, 1),
            recentTrackSignature = "${NETEASE_TRACK_CACHE_PREFIX}1#0:10|",
            tracks = listOf(
                CachedNeteasePlaylistTrack(
                    id = 10L,
                    name = "Cached One",
                    subtitle = "一",
                    artist = "A1",
                    album = "${SongSourceTags.NETEASE}Alb",
                    albumId = 100L,
                    durationMs = 180000L,
                    coverUrl = "https://img/1.jpg",
                    audioId = "10",
                    artists = listOf(CachedNeteaseArtist(1L, "A1"))
                )
            ),
            savedAtMs = 1000L
        )
        val detailJson = """
            {
              "code": 200,
              "playlist": {
                "id": 88,
                "name": "Daily",
                "coverImgUrl": "",
                "trackCount": 1,
                "tracks": [],
                "trackIds": [{"id": 10}]
              }
            }
        """.trimIndent()
        val cachedGateway = FakeNeteaseGateway(detailRaw = detailJson, cached = cached)
        val cachedResult = NeteasePlaylistSourceFetcher(cachedGateway).fetchPlaylist(88L)
        assertTrue(cachedResult is PlaylistSourceFetchResult.Updated)
        assertEquals(0, cachedGateway.songDetailBatches.size)
        assertEquals(listOf("Cached One"), (cachedResult as PlaylistSourceFetchResult.Updated).songs.map { it.name })
        assertEquals("一", cachedResult.songs.single().subtitle)

        val legacyGateway = FakeNeteaseGateway(
            detailRaw = detailJson,
            cached = cached.copy(recentTrackSignature = "1#0:10|", tracks = cached.tracks.map { it.copy(subtitle = null) }),
            songDetailRaw = """{"code":200,"songs":[{"id":10,"name":"One","tns":["一"]}]}"""
        )
        NeteasePlaylistSourceFetcher(legacyGateway).fetchPlaylist(88L)
        assertEquals(listOf(listOf(10L)), legacyGateway.songDetailBatches)
        assertEquals("一", legacyGateway.savedCache?.tracks?.single()?.subtitle)
        assertEquals(cached.recentTrackSignature, legacyGateway.savedCache?.recentTrackSignature)

        val emptyJson = """{"code":200,"playlist":{"id":88,"name":"Empty","trackCount":0,"tracks":[],"trackIds":[]}}"""
        val emptyResult = NeteasePlaylistSourceFetcher(FakeNeteaseGateway(detailRaw = emptyJson)).fetchPlaylist(88L)
        assertTrue(emptyResult is PlaylistSourceFetchResult.Updated)
        assertTrue((emptyResult as PlaylistSourceFetchResult.Updated).songs.isEmpty())

        val ioResult = NeteasePlaylistSourceFetcher(
            FakeNeteaseGateway(detailRaw = "", detailError = IOException("timeout"))
        ).fetchPlaylist(88L)
        assertEquals(PlaylistSyncSourceStatus.NETWORK_ERROR, (ioResult as PlaylistSourceFetchResult.Failed).status)

        val limited = NeteasePlaylistSourceFetcher(
            FakeNeteaseGateway(detailRaw = "", detailError = IOException("HTTP 429: slow down"))
        ).fetchPlaylist(88L)
        assertEquals("an answer is not a dead network", PlaylistSyncSourceStatus.FAILED, (limited as PlaylistSourceFetchResult.Failed).status)

        val apiAuthResult = NeteasePlaylistSourceFetcher(
            FakeNeteaseGateway(detailRaw = "", detailError = NeteaseApiException(301, "need login"))
        ).fetchPlaylist(88L)
        assertEquals(PlaylistSyncSourceStatus.AUTH_REQUIRED, (apiAuthResult as PlaylistSourceFetchResult.Failed).status)

        val genericResult = NeteasePlaylistSourceFetcher(
            FakeNeteaseGateway(detailRaw = "not-json")
        ).fetchPlaylist(88L)
        assertEquals(PlaylistSyncSourceStatus.FAILED, (genericResult as PlaylistSourceFetchResult.Failed).status)

        val loggedOutFetcher = NeteasePlaylistSourceFetcher(FakeNeteaseGateway(detailRaw = "", loggedIn = false))
        assertFalse(loggedOutFetcher.hasLogin())
        assertTrue(loggedOutFetcher.loadUserPlaylistCandidates().isEmpty())
    }

    @Test
    fun `handles malformed playlist elements, missing album fields, failure payloads, and client gateway login`() = runTest {
        val detailWithEdgeEntries = """
            {
              "code": 200,
              "playlist": {
                "id": 88,
                "name": "Mixed",
                "coverImgUrl": "http://img.example/c.jpg",
                "trackCount": 2,
                "tracks": [
                  null,
                  {"id": 0, "name": "ZeroId"},
                  {"id": 11, "name": ""},
                  {"id": 10, "name": "AlbumFallback", "dt": 1000, "ar": [], "album": {"id": 5, "name": "Fallback", "picUrl": ""}},
                  {"id": 20, "name": "NoAlbum", "dt": 2000, "ar": []}
                ],
                "trackIds": [null, {"id": 0}, {"id": 10}, {"id": 20}]
              }
            }
        """.trimIndent()
        val parsedResult = NeteasePlaylistSourceFetcher(FakeNeteaseGateway(detailRaw = detailWithEdgeEntries)).fetchPlaylist(88L)
        assertTrue(parsedResult is PlaylistSourceFetchResult.Updated)
        assertEquals(listOf(10L, 20L), (parsedResult as PlaylistSourceFetchResult.Updated).songs.map { it.id })

        val missingPlaylistResult = NeteasePlaylistSourceFetcher(
            FakeNeteaseGateway(detailRaw = """{"code":200}""")
        ).fetchPlaylist(88L)
        assertEquals(PlaylistSyncSourceStatus.NOT_FOUND, (missingPlaylistResult as PlaylistSourceFetchResult.Failed).status)

        val noMessageFail = NeteasePlaylistSourceFetcher(
            FakeNeteaseGateway(detailRaw = """{"code":500}""")
        ).fetchPlaylist(88L)
        assertEquals(PlaylistSyncSourceStatus.FAILED, (noMessageFail as PlaylistSourceFetchResult.Failed).status)

        listOf("""{"code":500}""", """{"code":200}""").forEach { raw ->
            assertTrue(
                runCatching { parseNeteaseUserPlaylistCandidatesPage(raw) }.exceptionOrNull() is NeteaseApiException
            )
        }
        val page = parseNeteaseUserPlaylistCandidatesPage(
            """{"code":200,"more":false,"playlist":[null,{"id":0,"name":"Bad"},{"id":5,"name":""},{"id":7,"name":"Good","coverImgUrl":"http://img/g.jpg","trackCount":3}]}"""
        )
        assertEquals(listOf(7L), page.candidates.map { it.remoteId })
        assertEquals("https://img/g.jpg", page.candidates.single().coverUrl)

        val client = mock(NeteaseClient::class.java)
        assertTrue(applyNeteaseCookiesAndHasLogin(client, mapOf("MUSIC_U" to "token")))
        assertFalse(applyNeteaseCookiesAndHasLogin(client, emptyMap()))
        assertFalse(applyNeteaseCookiesAndHasLogin(client, mapOf("MUSIC_U" to "   ")))
    }

    private fun playlistOf(ids: List<Long>): String =
        ids.joinToString(",", """{"code":200,"playlist":{"id":88,"name":"Mix","trackCount":${ids.size},"trackIds":[""", "]}}") {
            """{"id":$it}"""
        }

    private fun playlistWith(count: Int, tracks: List<String>, ids: List<Long>): String =
        """{"code":200,"playlist":{"id":88,"name":"Mix","trackCount":$count,"tracks":$tracks,"trackIds":${ids.map { """{"id":$it}""" }}}}"""

    private fun songDetailsOf(ids: List<Long>): String =
        ids.joinToString(",", """{"code":200,"songs":[""", "]}") { """{"id":$it,"name":"Song $it","dt":1000,"ar":[]}""" }

    private class FakeNeteaseGateway(
        private val detailRaw: String,
        private val songDetailRaw: String = """{"code":200,"songs":[]}""",
        private val songDetail: (suspend (List<Long>) -> String)? = null,
        private val userPlaylistPages: Map<Int, String> = mapOf(0 to """{"code":200,"more":false,"playlist":[]}"""),
        private val cached: CachedNeteasePlaylistDetail? = null,
        private val detailError: Exception? = null,
        private val loggedIn: Boolean = true,
        private val account: String = """{"code":200,"profile":{"userId":1}}"""
    ) : NeteasePlaylistSourceGateway {
        val songDetailBatches = mutableListOf<List<Long>>()
        val playlistOffsets = mutableListOf<Int>()
        var onPlaylistPage: (offset: Int) -> Unit = {}
        var savedCache: CachedNeteasePlaylistDetail? = null

        override fun hasLogin(): Boolean = loggedIn
        override fun syncCookiesAndHasLogin(): Boolean = loggedIn
        override suspend fun getCurrentUserAccount(): String = account
        override suspend fun getUserPlaylists(userId: Long, offset: Int, limit: Int): String {
            playlistOffsets.add(offset)
            onPlaylistPage(offset)
            return userPlaylistPages[offset] ?: """{"code":200,"more":false,"playlist":[]}"""
        }
        override suspend fun getPlaylistDetail(playlistId: Long): String {
            detailError?.let { throw it }
            return detailRaw
        }
        override suspend fun getSongDetail(ids: List<Long>): String {
            songDetail?.let { return it(ids) }
            songDetailBatches.add(ids)
            return songDetailRaw
        }
        override fun readCache(playlistId: Long): CachedNeteasePlaylistDetail? = cached
        override fun saveCache(cache: CachedNeteasePlaylistDetail) {
            savedCache = cache
        }
    }
}
