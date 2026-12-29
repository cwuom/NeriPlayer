package moe.ouom.neriplayer.platform.bilibili.favorite

import java.io.IOException
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.bilibili.collection.CollectionArchiveItem
import moe.ouom.neriplayer.data.model.bilibili.collection.FavFolder
import moe.ouom.neriplayer.data.model.bilibili.collection.FavResourceId
import moe.ouom.neriplayer.data.model.bilibili.collection.FavResourceItem
import moe.ouom.neriplayer.data.model.bilibili.collection.FavResourcePage
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSourceAuthRequiredException
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSourceFetchResult
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceStatus
import moe.ouom.neriplayer.platform.bilibili.api.client.BiliPagedItems
import moe.ouom.neriplayer.platform.bilibili.playback.resolver.buildBiliSongAlbum
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BiliFavoriteFolderSourceFetcherTest {
    @Test
    fun `returns AUTH_REQUIRED when not signed in`() = runTest {
        val fetcher = BiliFavoriteFolderSourceFetcher(FakeBiliGateway(folder(emptyList()), cookies = emptyMap()))

        val result = fetcher.fetchFolder(mediaId = 100L)

        assertTrue(result is PlaylistSourceFetchResult.Failed)
        assertEquals(PlaylistSyncSourceStatus.AUTH_REQUIRED, (result as PlaylistSourceFetchResult.Failed).status)
    }

    @Test
    fun `maps videos to the same songs as the folder page and reports unchanged afterwards`() = runTest {
        val gateway = FakeBiliGateway(folder(listOf(video(11L), video(12L))))
        val fetcher = BiliFavoriteFolderSourceFetcher(gateway, clock = { gateway.nowMs })

        val updated = fetcher.fetchFolder(FOLDER_ID).updated()
        assertEquals(listOf(11L, 12L), updated.songs.map { it.id })
        assertEquals(buildBiliSongAlbum(bvid = "BV11"), updated.songs.first().album)
        assertEquals("bilibili", updated.songs.first().channelId)
        assertEquals("https://example.com/11.jpg", updated.songs.first().coverUrl)
        assertEquals("https://example.com/cover.jpg", updated.coverUrl)
        assertTrue(updated.complete)
        assertEquals(0, gateway.idLookups)

        // 一页就能看全的收藏夹，首页没变就是没变，多久都不用重抓
        gateway.nowMs += 10 * BILI_COLLECTION_REVALIDATE_MS
        val unchanged = fetcher.fetchFolder(FOLDER_ID, updated.snapshotSignature)
        assertEquals(updated.snapshotSignature, (unchanged as PlaylistSourceFetchResult.Unchanged).snapshotSignature)
        assertTrue(unchanged.complete)
        assertEquals(1, gateway.allPagesCalls)

        fetcher.fetchFolder(FOLDER_ID, updated.snapshotSignature, forceRefresh = true).updated()
        gateway.folder = folder(listOf(video(12L)))
        assertEquals(listOf(12L), fetcher.fetchFolder(FOLDER_ID, updated.snapshotSignature).updated().songs.map { it.id })
    }

    @Test
    fun `fails without touching songs when pages are missing or the response is empty`() = runTest {
        val missingPage = FakeBiliGateway(folder(listOf(video(11L))), missingPages = 1)
        assertEquals(PlaylistSyncSourceStatus.INCOMPLETE, missingPage.fetch().failedStatus())

        val blank = folder(emptyList())
        val noInfo = FakeBiliGateway(blank.copy(info = blank.info.copy(mediaId = 0L)))
        assertEquals(PlaylistSyncSourceStatus.INCOMPLETE, noInfo.fetch().failedStatus())

        val truncated = FakeBiliGateway(folder(emptyList(), count = 10))
        assertEquals(PlaylistSyncSourceStatus.INCOMPLETE, truncated.fetch().failedStatus())
    }

    @Test
    fun `pages lost to a dead network are worth another try, refused ones are not`() = runTest {
        val withCollection = folder(listOf(collection(500L)))
        for ((failure, status) in listOf(
            IOException("timeout") to PlaylistSyncSourceStatus.NETWORK_ERROR,
            IOException("HTTP 412") to PlaylistSyncSourceStatus.INCOMPLETE,
            IOException("code=-101") to PlaylistSyncSourceStatus.INCOMPLETE
        )) {
            val folderPage = FakeBiliGateway(folder(listOf(video(11L))), missingPages = 1, failure = failure)
            assertEquals(failure.message, status, folderPage.fetch().failedStatus())

            val cutShort = BiliCollectionSnapshot(listOf(archive(3L)), expectedTotal = 60, missingPages = 1, failure = failure)
            val collectionPage = FakeBiliGateway(withCollection, collections = mapOf(500L to { cutShort }))
            assertEquals(failure.message, status, collectionPage.fetch().failedStatus())
        }
    }

    @Test
    fun `an emptied folder is a complete empty result`() = runTest {
        val updated = FakeBiliGateway(folder(emptyList())).fetch().updated()
        assertTrue(updated.songs.isEmpty())
        assertTrue(updated.complete)
    }

    @Test
    fun `a folder without a total only counts as empty when the id list agrees`() = runTest {
        val listedOnly = FakeBiliGateway(folder(listOf(video(11L)), count = 0), ids = listOf(FavResourceId(2, 11L)))
        val updated = listedOnly.fetch().updated()
        assertEquals(listOf(11L), updated.songs.map { it.id })
        assertFalse(updated.complete)

        val hiddenOnly = FakeBiliGateway(folder(emptyList()), ids = listOf(FavResourceId(2, 11L))).fetch().updated()
        assertEquals(listOf(11L), hiddenOnly.unavailableSongs.map { it.id })
        assertFalse(hiddenOnly.complete)

        val lookupFailed = FakeBiliGateway(folder(emptyList()), idsError = IOException("timeout"))
        assertEquals(PlaylistSyncSourceStatus.INCOMPLETE, lookupFailed.fetch().failedStatus())

        // 列表里明明有东西，只是认不出是哪个视频
        val unreadable = FakeBiliGateway(folder(listOf(video(0L)), count = 0), ids = emptyList())
        assertEquals(PlaylistSyncSourceStatus.INCOMPLETE, unreadable.fetch().failedStatus())
    }

    @Test
    fun `a folder that could not be read to the end never counts as fully listed`() = runTest {
        // 两页就够了平台说的 2 首，后面其实还有；当成列全了会删掉没读到的那些
        val page = folder(listOf(video(11L)), count = 2).copy(hasMore = true)
        val bothPages = listOf(video(11L), video(12L))
        val ids = listOf(FavResourceId(2, 11L), FavResourceId(2, 12L), FavResourceId(2, 13L))
        val updated = FakeBiliGateway(page, allItems = bothPages, unfinished = true, ids = ids).fetch().updated()
        assertEquals(listOf(11L, 12L), updated.songs.map { it.id })
        assertEquals(listOf(13L), updated.unavailableSongs.map { it.id })
        assertFalse(updated.complete)

        val lookupFailed = FakeBiliGateway(page, allItems = bothPages, unfinished = true, idsError = IOException("timeout"))
        assertFalse(lookupFailed.fetch().updated().complete)
        // 读到头以后，首页那个不准的标志不能让移出收藏夹的歌从此都删不掉
        assertTrue(FakeBiliGateway(page, allItems = bothPages).fetch().updated().complete)
    }

    @Test
    fun `videos the list leaves out are looked up and reported as unavailable`() = runTest {
        val gateway = FakeBiliGateway(
            folder(listOf(video(11L)), count = 3),
            ids = listOf(FavResourceId(2, 11L), FavResourceId(2, 12L), FavResourceId(2, 13L))
        )

        val updated = gateway.fetch().updated()

        assertEquals(listOf(11L), updated.songs.map { it.id })
        assertEquals(listOf(12L, 13L), updated.unavailableSongs.map { it.id })
        assertTrue(updated.complete)
        // 占位的歌要和之前同步进来的那首认作同一首
        val synced = FakeBiliGateway(folder(listOf(video(12L)))).fetch().updated().songs.single()
        val hidden = updated.unavailableSongs.first()
        assertEquals(synced.channelId to synced.audioId, hidden.channelId to hidden.audioId)
    }

    @Test
    fun `folder is incomplete when the hidden items cannot all be named`() = runTest {
        val page = folder(listOf(video(11L)), count = 3)
        val overLimit = FakeBiliGateway(page, ids = listOf(FavResourceId(2, 11L), FavResourceId(2, 12L)))
        val lookupFailed = FakeBiliGateway(page, idsError = IOException("timeout"))
        val hiddenCollection = FakeBiliGateway(
            page,
            ids = listOf(FavResourceId(2, 11L), FavResourceId(2, 12L), FavResourceId(21, 13L))
        )

        listOf(overLimit, lookupFailed, hiddenCollection).forEach { gateway ->
            val updated = gateway.fetch().updated()
            assertFalse(updated.complete)
            assertEquals(listOf(11L), updated.songs.map { it.id })
        }

        val signature = overLimit.fetch().updated().snapshotSignature
        val unchanged = overLimit.fetch(signature) as PlaylistSourceFetchResult.Unchanged
        assertFalse(unchanged.complete)
        overLimit.nowMs += BILI_COLLECTION_REVALIDATE_MS
        overLimit.fetch(signature).updated()
    }

    @Test
    fun `an entry without type or id does not count as a listed video`() = runTest {
        // 两首都还在收藏夹里，其中一首的条目残缺；当成列全了就会把它从本地歌单删掉
        val blank = video(12L)
        for (broken in listOf(blank.copy(type = 0), blank.copy(id = 0L), blank.copy(type = 0, id = 0L, title = "", bvid = ""))) {
            val page = folder(listOf(video(11L), broken))
            val named = FakeBiliGateway(page, ids = listOf(FavResourceId(2, 11L), FavResourceId(2, 12L))).fetch().updated()
            assertEquals(listOf(11L), named.songs.map { it.id })
            assertEquals(listOf(12L), named.unavailableSongs.map { it.id })
            assertTrue(named.complete)

            val unnamed = FakeBiliGateway(page, idsError = IOException("timeout")).fetch().updated()
            assertEquals(listOf(11L), unnamed.songs.map { it.id })
            assertFalse(unnamed.complete)
        }
        val onlyBroken = FakeBiliGateway(folder(listOf(blank.copy(id = 0L))), idsError = IOException("timeout"))
        assertEquals(PlaylistSyncSourceStatus.INCOMPLETE, onlyBroken.fetch().failedStatus())
    }

    @Test
    fun `a collection entry without id leaves the folder incomplete`() = runTest {
        val updated = FakeBiliGateway(
            folder(listOf(collection(500L))),
            collections = mapOf(500L to { BiliCollectionSnapshot(listOf(archive(3L), archive(0L)), expectedTotal = 2) })
        ).fetch().updated()
        assertEquals(listOf(3L), updated.songs.map { it.id })
        assertFalse(updated.complete)
    }

    @Test
    fun `a video saved while a large folder is read does not remove an old one`() = runTest {
        // 编号接口只给最前面的一部分。读第一页之后又收藏了 99，最旧的 5 被挤到没读的页里，列表里没有它
        val before = folder(listOf(video(1L), video(2L)), count = 5).copy(hasMore = true)
        val after = folder(listOf(video(99L), video(1L)), count = 6).copy(hasMore = true)
        val gateway = FakeBiliGateway(
            before,
            allItems = listOf(video(1L), video(2L), video(3L), video(4L)),
            ids = listOf(FavResourceId(2, 99L), FavResourceId(2, 1L), FavResourceId(2, 2L))
        )
        gateway.onAllPages = { gateway.folder = after }
        assertFalse(gateway.fetch().updated().complete)

        // 收藏夹没有变动，只是有一首被列表略过，仍然算列全了，之后移出收藏夹的歌才删得掉
        val unchanged = FakeBiliGateway(
            before,
            allItems = listOf(video(1L), video(2L), video(3L), video(4L)),
            ids = listOf(FavResourceId(2, 1L), FavResourceId(2, 2L), FavResourceId(2, 5L))
        ).fetch().updated()
        assertEquals(listOf(5L), unchanged.unavailableSongs.map { it.id })
        assertTrue(unchanged.complete)
    }

    @Test
    fun `invalid videos are unavailable even though they keep their duration`() = runTest {
        val gateway = FakeBiliGateway(
            folder(listOf(video(1L), video(2L, title = "已失效视频"), video(3L, bvid = ""), video(4L, title = "")))
        )

        val updated = gateway.fetch().updated()

        assertEquals(listOf(1L), updated.songs.map { it.id })
        assertEquals(listOf(2L, 3L, 4L), updated.unavailableSongs.map { it.id })
        assertTrue(updated.complete)
    }

    @Test
    fun `expands collections and drops duplicates`() = runTest {
        val gateway = FakeBiliGateway(
            folder(listOf(video(1L), collection(500L))),
            collections = mapOf(
                500L to { BiliCollectionSnapshot(listOf(archive(1L), archive(3L), archive(4L, title = "已失效视频"))) }
            )
        )

        val updated = gateway.fetch().updated()

        assertEquals(listOf(1L, 3L), updated.songs.map { it.id })
        assertEquals("ColUp", updated.songs.last().artist)
        assertEquals("https://example.com/3.jpg", updated.songs.last().coverUrl)
        assertEquals(listOf(4L), updated.unavailableSongs.map { it.id })
        assertTrue(updated.complete)
    }

    @Test
    fun `a deleted or shortened collection does not block the rest of the folder`() = runTest {
        val page = folder(listOf(video(1L), collection(500L)))
        val deleted = FakeBiliGateway(page, collections = mapOf(500L to { throw IOException("code=-404") }))
        val shortened = FakeBiliGateway(
            page,
            collections = mapOf(500L to { BiliCollectionSnapshot(emptyList(), expectedTotal = 10) })
        )
        val blankResponse = FakeBiliGateway(
            page,
            collections = mapOf(500L to { BiliCollectionSnapshot(emptyList(), expectedTotal = 0) })
        )
        val repeatedVideo = FakeBiliGateway(
            page,
            collections = mapOf(500L to { BiliCollectionSnapshot(listOf(archive(1L), archive(1L)), expectedTotal = 2) })
        )
        listOf(deleted, shortened, blankResponse, repeatedVideo).forEach { gateway ->
            val updated = gateway.fetch().updated()
            assertEquals(listOf(1L), updated.songs.map { it.id })
            assertFalse(updated.complete)
        }

        val offline = FakeBiliGateway(page, collections = mapOf(500L to { throw IOException("timeout") }))
        assertEquals(PlaylistSyncSourceStatus.NETWORK_ERROR, offline.fetch().failedStatus())
        val missingPages = FakeBiliGateway(
            page,
            collections = mapOf(500L to { BiliCollectionSnapshot(listOf(archive(3L)), expectedTotal = 60, missingPages = 1) })
        )
        assertEquals(PlaylistSyncSourceStatus.INCOMPLETE, missingPages.fetch().failedStatus())
    }

    @Test
    fun `collections and multi-page folders are fetched again after a while`() = runTest {
        val withCollection = FakeBiliGateway(
            folder(listOf(video(1L), collection(500L))),
            collections = mapOf(500L to { BiliCollectionSnapshot(listOf(archive(3L))) })
        )
        val multiPage = FakeBiliGateway(
            folder(listOf(video(1L)), count = 2).copy(hasMore = true),
            allItems = listOf(video(1L), video(2L))
        )

        listOf(withCollection, multiPage).forEach { gateway ->
            val signature = gateway.fetch().updated().snapshotSignature
            gateway.nowMs += BILI_COLLECTION_REVALIDATE_MS - 1
            assertTrue(gateway.fetch(signature) is PlaylistSourceFetchResult.Unchanged)
            assertEquals(1, gateway.allPagesCalls)

            gateway.nowMs += 1
            gateway.fetch(signature).updated()
            assertEquals(2, gateway.allPagesCalls)
        }
    }

    @Test
    fun `candidate list reports an expired login instead of an empty list`() = runTest {
        val expired = FakeBiliGateway(folder(emptyList()), cookies = mapOf("SESSDATA" to "token"), loginMid = null)
        val error = runCatching { BiliFavoriteFolderSourceFetcher(expired).loadUserFavoriteFolderCandidates() }
        assertTrue(error.exceptionOrNull() is PlaylistSourceAuthRequiredException)

        val signedOut = FakeBiliGateway(folder(emptyList()), cookies = emptyMap())
        assertTrue(BiliFavoriteFolderSourceFetcher(signedOut).loadUserFavoriteFolderCandidates().isEmpty())

        // 本机还存着账号编号，失效要到读收藏夹时才知道
        for ((message, signInAgain) in listOf("Bili created folders failed: code=-101" to true, "timeout" to false)) {
            val refused = FakeBiliGateway(folder(emptyList()), createdFoldersError = IOException(message))
            val failure = runCatching { BiliFavoriteFolderSourceFetcher(refused).loadUserFavoriteFolderCandidates() }
            assertTrue(message, failure.exceptionOrNull() is IOException)
            assertEquals(message, signInAgain, failure.exceptionOrNull() is PlaylistSourceAuthRequiredException)
        }

        val signedIn = FakeBiliGateway(
            folder(emptyList()),
            createdFolders = listOf(
                folder(emptyList(), count = 7).info,
                folder(emptyList()).info.copy(mediaId = 101L, itemType = 21)
            )
        )
        val candidate = BiliFavoriteFolderSourceFetcher(signedIn).loadUserFavoriteFolderCandidates().single()
        assertEquals(FOLDER_ID, candidate.remoteId)
        assertEquals(7, candidate.trackCount)
        assertEquals("https://example.com/cover.jpg", candidate.coverUrl)
    }

    private suspend fun FakeBiliGateway.fetch(previousSignature: String? = null): PlaylistSourceFetchResult =
        BiliFavoriteFolderSourceFetcher(this, clock = { nowMs }).fetchFolder(FOLDER_ID, previousSignature)

    private fun PlaylistSourceFetchResult.updated() = this as PlaylistSourceFetchResult.Updated

    private fun PlaylistSourceFetchResult.failedStatus() = (this as PlaylistSourceFetchResult.Failed).status

    private fun folder(items: List<FavResourceItem>, count: Int = items.size) = FavResourcePage(
        info = FavFolder(
            mediaId = FOLDER_ID,
            fid = 1L,
            mid = 9L,
            title = "My Bili Music",
            coverUrl = "http://example.com/cover.jpg",
            intro = "",
            count = count,
            likeCount = null,
            playCount = null,
            collectCount = null
        ),
        items = items,
        hasMore = false
    )

    private fun video(id: Long, title: String = "Song $id", bvid: String = "BV$id") = FavResourceItem(
        type = 2,
        id = id,
        bvid = bvid,
        title = title,
        coverUrl = "http://example.com/$id.jpg",
        intro = "",
        durationSec = 180,
        upperMid = 9L,
        upperName = "UP",
        play = null,
        danmaku = null,
        favTime = 1000L
    )

    private fun collection(id: Long) =
        video(id, title = "Collection", bvid = "").copy(type = 21, upperMid = 77L, upperName = "ColUp")

    private fun archive(aid: Long, title: String = "Song $aid") = CollectionArchiveItem(
        aid = aid,
        bvid = "BV$aid",
        title = title,
        coverUrl = "http://example.com/$aid.jpg",
        durationSec = 200,
        pubdate = null,
        play = null
    )

    private class FakeBiliGateway(
        var folder: FavResourcePage,
        private val allItems: List<FavResourceItem>? = null,
        private val missingPages: Int = 0,
        private val failure: IOException? = null,
        private val unfinished: Boolean = false,
        private val ids: List<FavResourceId> = emptyList(),
        private val idsError: IOException? = null,
        private val collections: Map<Long, () -> BiliCollectionSnapshot> = emptyMap(),
        private val cookies: Map<String, String> = mapOf("SESSDATA" to "token", "DedeUserID" to "9"),
        private val loginMid: Long? = 9L,
        private val createdFolders: List<FavFolder> = emptyList(),
        private val createdFoldersError: IOException? = null
    ) : BiliFavoriteSourceGateway {
        var nowMs = 10_000_000L
        var allPagesCalls = 0
        var idLookups = 0
        var onAllPages: () -> Unit = {}

        override fun currentCookies(): Map<String, String> = cookies
        override suspend fun fetchLoginMid(): Long? = loginMid
        override suspend fun getUserCreatedFavFolders(mid: Long): List<FavFolder> =
            createdFoldersError?.let { throw it } ?: createdFolders
        override suspend fun getUserCollectedFavFolders(mid: Long): List<FavFolder> = throw IOException("offline")
        override suspend fun getFavFolderFirstPage(mediaId: Long): FavResourcePage = folder
        override suspend fun getAllFavFolderItems(mediaId: Long, firstPage: FavResourcePage): BiliPagedItems<FavResourceItem> {
            allPagesCalls += 1
            onAllPages()
            return BiliPagedItems(allItems ?: firstPage.items, missingPages, failure, unfinished)
        }
        override suspend fun getFavFolderResourceIds(mediaId: Long): List<FavResourceId> {
            idLookups += 1
            idsError?.let { throw it }
            return ids
        }
        override suspend fun getAllCollectionArchives(upperMid: Long, seasonId: Long): BiliCollectionSnapshot =
            collections.getValue(seasonId)()
    }

    private companion object {
        const val FOLDER_ID = 100L
    }
}
