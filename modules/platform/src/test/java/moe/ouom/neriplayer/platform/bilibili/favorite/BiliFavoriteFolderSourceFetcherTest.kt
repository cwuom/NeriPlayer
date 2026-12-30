package moe.ouom.neriplayer.platform.bilibili.favorite

import java.io.IOException
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.bilibili.collection.CollectionArchiveItem
import moe.ouom.neriplayer.data.model.bilibili.collection.CollectionArchivePage
import moe.ouom.neriplayer.data.model.bilibili.collection.CollectionMeta
import moe.ouom.neriplayer.data.model.bilibili.collection.FavFolder
import moe.ouom.neriplayer.data.model.bilibili.collection.FavResourceId
import moe.ouom.neriplayer.data.model.bilibili.collection.FavResourceItem
import moe.ouom.neriplayer.data.model.bilibili.collection.FavResourcePage
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSourceAuthRequiredException
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSourceFetchResult
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceStatus
import moe.ouom.neriplayer.platform.bilibili.api.client.BiliAnsweredPage
import moe.ouom.neriplayer.platform.bilibili.api.client.BiliCollectionAnswer
import moe.ouom.neriplayer.platform.bilibili.api.client.BiliPagedItems
import moe.ouom.neriplayer.platform.bilibili.api.client.asListedIds
import moe.ouom.neriplayer.platform.bilibili.api.client.merged
import moe.ouom.neriplayer.platform.bilibili.api.client.mergedCollection
import moe.ouom.neriplayer.platform.bilibili.playback.resolver.buildBiliSongAlbum
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
        // 读到的照样加，只是不能据此删歌
        val missingPage = FakeBiliGateway(folder(listOf(video(11L))), failure = IOException("HTTP 412")).fetch().updated()
        assertEquals(listOf(11L), missingPage.songs.map { it.id })
        assertFalse(missingPage.complete)
        assertEquals(PlaylistSyncSourceStatus.INCOMPLETE, missingPage.shortfall?.status)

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
            IOException("HTTP 429") to PlaylistSyncSourceStatus.INCOMPLETE,
            IOException("Bili favorite folder contents failed: code=-352") to PlaylistSyncSourceStatus.INCOMPLETE,
            IOException("code=-101") to PlaylistSyncSourceStatus.AUTH_REQUIRED
        )) {
            val folderPage = FakeBiliGateway(folder(listOf(video(11L))), failure = failure).fetch().updated()
            assertEquals(failure.message, listOf(11L) to status, folderPage.songs.map { it.id } to folderPage.shortfall?.status)

            val cutShort = archives(archive(3L), total = 60).copy(missingPages = 1, failure = failure)
            val collectionPage = FakeBiliGateway(withCollection, collections = mapOf(500L to { cutShort })).fetch().updated()
            assertEquals(failure.message, listOf(3L) to status, collectionPage.songs.map { it.id } to collectionPage.shortfall?.status)
            assertFalse(collectionPage.complete)
            // 连上网、登录好了马上就该重读，不等内容有变化
            assertEquals(failure.message, status != PlaylistSyncSourceStatus.INCOMPLETE, collectionPage.snapshotSignature.isEmpty())
        }
        for (message in listOf("HTTP 429", "HTTP 412", "code=-352", "code=-509", "code=-799")) {
            assertEquals(message, PlaylistSyncSourceStatus.INCOMPLETE, classifyBiliFailure(IOException(message)).status)
        }
        for (message in listOf("timeout", "HTTP 502")) {
            assertEquals(message, PlaylistSyncSourceStatus.NETWORK_ERROR, classifyBiliFailure(IOException(message)).status)
        }
    }

    @Test
    fun `nothing else is requested after the hidden videos lookup was refused`() = runTest {
        var expanded = 0
        val gateway = FakeBiliGateway(
            folder(listOf(video(11L), collection(500L)), count = 3),
            idsError = IOException("HTTP 412"),
            collections = mapOf(500L to { expanded += 1; archives(archive(3L)) })
        )
        val updated = gateway.fetch().updated()
        assertEquals(listOf(11L), updated.songs.map { it.id })
        assertEquals(PlaylistSyncSourceStatus.INCOMPLETE to true, updated.shortfall?.status to updated.shortfall?.refused)
        assertEquals(0, expanded)
    }

    @Test
    fun `an answer that turns the user away ends the reading, a broken one does not`() = runTest {
        val page = folder(listOf(video(1L), collection(500L), collection(501L)))
        suspend fun read(failure: Exception): Pair<Boolean, PlaylistSourceFetchResult.Failed?> {
            var askedForNext = false
            val updated = FakeBiliGateway(
                page,
                collections = mapOf(500L to { throw failure }, 501L to { askedForNext = true; archives(archive(3L)) })
            ).fetch().updated()
            assertEquals(failure.message, if (askedForNext) listOf(1L, 3L) else listOf(1L), updated.songs.map { it.id })
            assertFalse(failure.message, updated.complete)
            return askedForNext to updated.shortfall
        }
        for (message in listOf("code=-101", "code=-352", "code=-412", "code=-509", "code=-799", "HTTP 412", "HTTP 429")) {
            val (askedForNext, shortfall) = read(IOException(message))
            assertFalse(message, askedForNext)
            assertTrue("other folders are not worth asking for either: $message", shortfall?.refused == true)
        }
        for (failure in listOf(IOException("Bili collection archives failed: code=-403"), IOException("timeout"))) {
            val (askedForNext, shortfall) = read(failure)
            assertFalse(failure.message, askedForNext)
            assertFalse("only this folder: ${failure.message}", shortfall?.refused == true)
        }
        for (failure in listOf(IOException("code=-500"), IOException("code=-404"), IOException("code=0"), IOException("HTTP 502"), IllegalStateException("not JSON"))) {
            assertTrue(failure.message, read(failure).first)
        }
    }

    @Test
    fun `an extra page that never loads does not keep the listed videos out`() = runTest {
        val updated = FakeBiliGateway(folder(listOf(video(11L))).copy(hasMore = true), failure = IOException("code=-500")).fetch().updated()
        assertEquals(listOf(11L), updated.songs.map { it.id })
        assertFalse(updated.complete)
        assertEquals(PlaylistSyncSourceStatus.INCOMPLETE, updated.shortfall?.status)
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
        assertEquals(PlaylistSyncSourceStatus.NETWORK_ERROR, lookupFailed.fetch().failedStatus())

        // 列表里明明有东西，只是认不出是哪个视频
        val unreadable = FakeBiliGateway(folder(listOf(video(0L)), count = 0), ids = emptyList())
        assertEquals(PlaylistSyncSourceStatus.INCOMPLETE, unreadable.fetch().failedStatus())
    }

    @Test
    fun `a total that contradicts the next page flag never proves the folder is fully listed`() = runTest {
        val page = folder(listOf(video(11L))).copy(hasMore = true)
        val updated = FakeBiliGateway(page, ids = listOf(FavResourceId(2, 11L), FavResourceId(2, 12L))).fetch().updated()
        assertEquals(listOf(11L), updated.songs.map { it.id })
        assertFalse(updated.complete)

        assertFalse(FakeBiliGateway(page, idsError = IOException("timeout")).fetch().updated().complete)
    }

    @Test
    fun `a folder that could not be read to the end never counts as fully listed`() = runTest {
        // 两页就够了平台说的 2 首，后面其实还有；当成列全了会删掉没读到的那些
        val page = folder(listOf(video(11L)), count = 2).copy(hasMore = true)
        val second = folder(listOf(video(12L)), count = 2)
        val updated = FakeBiliGateway(page, morePages = listOf(second.copy(hasMore = true))).fetch().updated()
        assertEquals(listOf(11L, 12L), updated.songs.map { it.id })
        assertFalse(updated.complete)

        assertTrue(FakeBiliGateway(page, morePages = listOf(second)).fetch().updated().complete)
        val grown = FakeBiliGateway(page, morePages = listOf(folder(listOf(video(12L)), count = 3)))
        assertFalse("the largest total counts", grown.fetch().updated().complete)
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
        val tooMany = FakeBiliGateway(page, ids = (11L..14L).map { FavResourceId(2, it) })
        val hiddenCollection = FakeBiliGateway(
            page,
            ids = listOf(FavResourceId(2, 11L), FavResourceId(2, 12L), FavResourceId(21, 13L))
        )
        val repeated = FakeBiliGateway(page, ids = listOf(11L, 12L, 13L, 13L).map { FavResourceId(2, it) })
        // 列表和编号各缺一个，加起来却正好对得上总数
        val eachMissesOne = FakeBiliGateway(page, ids = listOf(FavResourceId(2, 12L), FavResourceId(2, 13L)))

        listOf(overLimit, lookupFailed, tooMany, hiddenCollection, repeated, eachMissesOne).forEach { gateway ->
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
    fun `a video saved while a large folder is read does not remove an old one`() = runTest {
        // 读第一页之后又收藏了 99，最旧的 5 被挤到没读的页里，列表里没有它
        val before = folder(listOf(video(1L), video(2L)), count = 5).copy(hasMore = true)
        val changed = FakeBiliGateway(
            before,
            morePages = listOf(folder(listOf(video(3L), video(4L)), count = 6)),
            ids = listOf(FavResourceId(2, 99L), FavResourceId(2, 1L), FavResourceId(2, 2L))
        )
        assertFalse(changed.fetch().updated().complete)

        // 收藏夹没有变动，只是有一首被列表略过，仍然算列全了，之后移出收藏夹的歌才删得掉
        val unchanged = FakeBiliGateway(
            before,
            morePages = listOf(folder(listOf(video(3L), video(4L)), count = 5)),
            ids = (1L..5L).map { FavResourceId(2, it) }
        ).fetch().updated()
        assertEquals(listOf(5L), unchanged.unavailableSongs.map { it.id })
        assertTrue(unchanged.complete)
    }

    @Test
    fun `an entry without type or id leaves the folder incomplete`() = runTest {
        // 两首都还在收藏夹里，其中一首的条目残缺；当成列全了就会把它从本地歌单删掉
        val blank = video(12L)
        val ids = listOf(FavResourceId(2, 11L), FavResourceId(2, 12L))
        for (broken in listOf(blank.copy(type = 0), blank.copy(id = 0L), blank.copy(type = 0, id = 0L, title = "", bvid = ""))) {
            val gateway = FakeBiliGateway(folder(listOf(video(11L), broken)), ids = ids)
            val updated = gateway.fetch().updated()
            assertEquals(listOf(11L), updated.songs.map { it.id })
            assertTrue(updated.unavailableSongs.isEmpty())
            assertFalse(updated.complete)
            assertEquals("asking for the ids cannot make it add up", 0, gateway.idLookups)
        }
        val onlyBroken = FakeBiliGateway(folder(listOf(blank.copy(id = 0L))), idsError = IOException("timeout"))
        assertEquals(PlaylistSyncSourceStatus.INCOMPLETE, onlyBroken.fetch().failedStatus())
    }

    @Test
    fun `a collection entry without id leaves the folder incomplete`() = runTest {
        val updated = FakeBiliGateway(
            folder(listOf(collection(500L))),
            collections = mapOf(500L to { archives(archive(3L), archive(0L)) })
        ).fetch().updated()
        assertEquals(listOf(3L), updated.songs.map { it.id })
        assertFalse(updated.complete)
    }

    @Test
    fun `a small folder is checked with a single request`() = runTest {
        val gateway = FakeBiliGateway(
            folder(listOf(video(11L), video(12L, title = "已失效视频")), count = 3),
            ids = listOf(FavResourceId(2, 11L), FavResourceId(2, 12L), FavResourceId(2, 13L))
        )
        val read = gateway.fetch().updated()
        gateway.idLookups = 0
        gateway.allPagesCalls = 0

        assertEquals((read.songs + read.unavailableSongs).identities(), gateway.members()?.identities())
        assertEquals(1 to 0, gateway.idLookups to gateway.allPagesCalls)

        assertNull(FakeBiliGateway(folder(listOf(video(11L))), idsError = IOException("HTTP 412")).members())
        assertEquals(emptySet<Any>(), FakeBiliGateway(folder(emptyList())).members()?.identities())
    }

    @Test
    fun `a folder the id list cannot show in full is read again to check it`() = runTest {
        val ids = listOf(FavResourceId(2, 1L), FavResourceId(21, 500L))
        val collections = mapOf(500L to { archives(archive(3L)) })
        val withCollection = FakeBiliGateway(folder(listOf(video(1L), collection(500L))), ids = ids, collections = collections)
        assertEquals(setOf("1", "3"), withCollection.members()?.map { it.audioId }?.toSet())
        // 编号里有、列表里却没有，两边对不上
        val changed = FakeBiliGateway(folder(listOf(video(1L), collection(500L))), ids = ids + FavResourceId(2, 9L), collections = collections)
        assertNull(changed.members())

        val named = (1L..1000L).map { FavResourceId(2, it) }
        val large = folder((1L..1002L).map { video(it) })
        assertEquals(1002, FakeBiliGateway(large, ids = named).members()?.size)
        assertNull("one of them was not shown", FakeBiliGateway(folder(large.items, count = 1003), ids = named).members())
    }

    @Test
    fun `a check that proves nothing still says which videos it saw`() = runTest {
        val repeated = FakeBiliGateway(folder(emptyList()), ids = listOf(11L, 12L, 12L).map { FavResourceId(2, it) }).check().updated()
        assertFalse(repeated.complete)
        assertEquals(listOf(11L, 12L), repeated.unavailableSongs.map { it.id })

        // 编号里有合集，还要重新读一遍，结果没读成
        val ids = listOf(FavResourceId(2, 11L), FavResourceId(21, 500L))
        val otherFolder = folder(listOf(video(11L))).let { it.copy(info = it.info.copy(mediaId = 7L)) }
        val notReadAgain = FakeBiliGateway(otherFolder, ids = ids).check().updated()
        assertFalse(notReadAgain.complete)
        assertEquals(listOf(11L), notReadAgain.unavailableSongs.map { it.id })
        assertEquals(PlaylistSyncSourceStatus.INCOMPLETE, notReadAgain.shortfall?.status)

        val refused = FakeBiliGateway(folder(emptyList()), idsError = IOException("HTTP 412")).check() as PlaylistSourceFetchResult.Failed
        assertTrue(refused.refused)
    }

    @Test
    fun `the first page saying more follows is not the same content as before`() {
        val page = folder(listOf(video(11L)))
        assertFalse(computeBiliFavSignature(page) == computeBiliFavSignature(page.copy(hasMore = true)))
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
                500L to { archives(archive(1L), archive(3L), archive(4L, title = "已失效视频")) }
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
            collections = mapOf(500L to { archives(total = 10) })
        )
        val blankResponse = FakeBiliGateway(
            page,
            collections = mapOf(500L to { archives() })
        )
        val repeatedVideo = FakeBiliGateway(
            page,
            collections = mapOf(500L to { archives(archive(1L), archive(1L)) })
        )
        listOf(deleted, shortened, blankResponse, repeatedVideo).forEach { gateway ->
            val updated = gateway.fetch().updated()
            assertEquals(listOf(1L), updated.songs.map { it.id })
            assertFalse(updated.complete)
        }

        val halfListed = FakeBiliGateway(page, collections = mapOf(500L to { archives(archive(3L), total = 60) })).fetch().updated()
        assertEquals("what the collection did list is still added", listOf(1L, 3L), halfListed.songs.map { it.id })
        assertFalse(halfListed.complete)

        val offline = FakeBiliGateway(page, collections = mapOf(500L to { throw IOException("timeout") })).fetch().updated()
        assertEquals(listOf(1L), offline.songs.map { it.id })
        assertEquals(PlaylistSyncSourceStatus.NETWORK_ERROR, offline.shortfall?.status)
    }

    @Test
    fun `collections and multi-page folders are fetched again after a while`() = runTest {
        val withCollection = FakeBiliGateway(
            folder(listOf(video(1L), collection(500L))),
            collections = mapOf(500L to { archives(archive(3L)) })
        )
        val multiPage = FakeBiliGateway(
            folder(listOf(video(1L)), count = 2).copy(hasMore = true),
            morePages = listOf(folder(listOf(video(2L)), count = 2))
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

    /** 核对时说得通的那份，否则是 null */
    private suspend fun FakeBiliGateway.members(): List<SongItem>? =
        (check() as? PlaylistSourceFetchResult.Updated)?.takeIf { it.complete }?.let { it.songs + it.unavailableSongs }

    private suspend fun FakeBiliGateway.check(): PlaylistSourceFetchResult = BiliFavoriteFolderSourceFetcher(this).listMembers(FOLDER_ID)

    private fun List<SongItem>.identities() = map { it.channelId to it.audioId }.toSet()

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

    /** 只有一页的合集，说不说得通由真正的客户端代码判断 */
    private fun archives(vararg items: CollectionArchiveItem, total: Int = items.size): BiliPagedItems<CollectionArchiveItem> {
        val shown = CollectionArchivePage(CollectionMeta(500L, 77L, "Collection", "", "", total), items.toList(), hasMore = false)
        val answered = BiliAnsweredPage(500L, listOf(total, total), items.map { FavResourceId(2, it.aid) }, hasMore = false)
        return listOf(BiliCollectionAnswer(shown, answered)).mergedCollection(500L, missingPages = 0, failure = null)
    }

    private class FakeBiliGateway(
        var folder: FavResourcePage,
        private val morePages: List<FavResourcePage> = emptyList(),
        private val failure: IOException? = null,
        private val ids: List<FavResourceId> = emptyList(),
        private val idsError: IOException? = null,
        private val collections: Map<Long, () -> BiliPagedItems<CollectionArchiveItem>> = emptyMap(),
        private val cookies: Map<String, String> = mapOf("SESSDATA" to "token", "DedeUserID" to "9"),
        private val loginMid: Long? = 9L,
        private val createdFolders: List<FavFolder> = emptyList(),
        private val createdFoldersError: IOException? = null
    ) : BiliFavoriteSourceGateway {
        var nowMs = 10_000_000L
        var allPagesCalls = 0
        var idLookups = 0

        override fun currentCookies(): Map<String, String> = cookies
        override suspend fun fetchLoginMid(): Long? = loginMid
        override suspend fun getUserCreatedFavFolders(mid: Long): List<FavFolder> =
            createdFoldersError?.let { throw it } ?: createdFolders
        override suspend fun getUserCollectedFavFolders(mid: Long): List<FavFolder> = throw IOException("offline")
        override suspend fun getFavFolderFirstPage(mediaId: Long): FavResourcePage = folder
        override suspend fun getAllFavFolderItems(mediaId: Long, firstPage: FavResourcePage): BiliPagedItems<FavResourceItem> {
            allPagesCalls += 1
            return (listOf(firstPage) + morePages).merged(mediaId, missingPages = if (failure == null) 0 else 1, failure)
        }
        override suspend fun getFavFolderResourceIds(mediaId: Long): BiliPagedItems<FavResourceId> {
            idLookups += 1
            idsError?.let { throw it }
            return ids.asListedIds(mediaId)
        }
        override suspend fun getAllCollectionArchives(upperMid: Long, seasonId: Long): BiliPagedItems<CollectionArchiveItem> =
            collections.getValue(seasonId)()
    }

    private companion object {
        const val FOLDER_ID = 100L
    }
}
