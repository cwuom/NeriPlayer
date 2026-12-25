package moe.ouom.neriplayer.platform.bilibili.favorite

import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.bilibili.cache.favorite.BiliFavoriteFolderContentCache
import moe.ouom.neriplayer.data.model.bilibili.cache.favorite.CachedBiliFavoriteVideo
import moe.ouom.neriplayer.data.model.bilibili.collection.CollectionArchiveItem
import moe.ouom.neriplayer.data.model.bilibili.collection.FavFolder
import moe.ouom.neriplayer.data.model.bilibili.collection.FavResourceItem
import moe.ouom.neriplayer.data.model.bilibili.collection.FavResourcePage
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceStatus
import moe.ouom.neriplayer.platform.bilibili.api.client.BiliPagedItems
import moe.ouom.neriplayer.platform.bilibili.playback.resolver.buildBiliSongAlbum
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSourceFetchResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BiliFavoriteFolderSourceFetcherTest {
    @Test
    fun `returns AUTH_REQUIRED when not signed in`() = runTest {
        val fetcher = BiliFavoriteFolderSourceFetcher(FakeBiliGateway(cookies = emptyMap()))

        val result = fetcher.fetchFolder(mediaId = 100L)

        assertTrue(result is PlaylistSourceFetchResult.Failed)
        assertEquals(PlaylistSyncSourceStatus.AUTH_REQUIRED, (result as PlaylistSourceFetchResult.Failed).status)
    }

    @Test
    fun `reuses cache when first page signature matches and not forceRefresh`() = runTest {
        val firstPage = samplePage(
            items = listOf(sampleVideoItem(id = 11L, bvid = "BV1xx411c7mD", title = "Song A"))
        )
        val signature = computeBiliFavSignature(firstPage)
        val gateway = FakeBiliGateway(
            firstPage = firstPage,
            cached = BiliFavoriteFolderContentCache(
                mediaId = 100L,
                latestPageSignature = signature,
                totalCount = 1,
                videos = listOf(
                    CachedBiliFavoriteVideo(
                        id = 11L,
                        bvid = "BV1xx411c7mD",
                        title = "Song A",
                        uploader = "UP",
                        uploaderMid = 9L,
                        coverUrl = "https://example.com/a.jpg",
                        durationSec = 180
                    )
                )
            )
        )
        val fetcher = BiliFavoriteFolderSourceFetcher(gateway)

        val result = fetcher.fetchFolder(mediaId = 100L, forceRefresh = false)

        assertTrue(result is PlaylistSourceFetchResult.Updated)
        val updated = result as PlaylistSourceFetchResult.Updated
        assertTrue(updated.reusedCache)
        assertEquals(0, gateway.allPagesCalls)
        assertEquals(1, updated.songs.size)
        assertEquals(buildBiliSongAlbum(bvid = "BV1xx411c7mD"), updated.songs.single().album)
        assertEquals("bilibili", updated.songs.single().channelId)
    }

    @Test
    fun `returns INCOMPLETE and does not overwrite cache when pages are missing`() = runTest {
        val firstPage = samplePage(
            items = listOf(sampleVideoItem(id = 11L, bvid = "BV1xx411c7mD", title = "Song A"))
        )
        val gateway = FakeBiliGateway(
            firstPage = firstPage,
            allItems = BiliPagedItems(firstPage.items, missingPages = 1)
        )
        val fetcher = BiliFavoriteFolderSourceFetcher(gateway)

        val result = fetcher.fetchFolder(mediaId = 100L, forceRefresh = true)

        assertTrue(result is PlaylistSourceFetchResult.Failed)
        assertEquals(PlaylistSyncSourceStatus.INCOMPLETE, (result as PlaylistSourceFetchResult.Failed).status)
        assertNull(gateway.savedCache)
    }

    @Test
    fun `expands collections and filters invalid videos`() = runTest {
        val items = listOf(
            sampleVideoItem(id = 1L, bvid = "BV1valid00001", title = "Normal"),
            sampleVideoItem(id = 2L, bvid = "", title = "已失效视频", durationSec = 0),
            FavResourceItem(
                type = 21,
                id = 500L,
                bvid = null,
                title = "Collection",
                coverUrl = "http://example.com/c.jpg",
                intro = "",
                durationSec = 0,
                upperMid = 77L,
                upperName = "ColUp",
                play = null,
                danmaku = null,
                favTime = 1L
            )
        )
        val firstPage = samplePage(items = items)
        val gateway = FakeBiliGateway(
            firstPage = firstPage,
            allItems = BiliPagedItems(items, missingPages = 0),
            collections = mapOf(
                (77L to 500L) to BiliPagedItems(
                    listOf(
                        CollectionArchiveItem(
                            aid = 3L,
                            bvid = "BV1col0000003",
                            title = "Col Song",
                            coverUrl = "http://example.com/3.jpg",
                            durationSec = 200,
                            pubdate = null,
                            play = null
                        )
                    ),
                    missingPages = 0
                )
            )
        )
        val fetcher = BiliFavoriteFolderSourceFetcher(gateway)

        val result = fetcher.fetchFolder(mediaId = 100L, forceRefresh = true)

        assertTrue(result is PlaylistSourceFetchResult.Updated)
        val updated = result as PlaylistSourceFetchResult.Updated
        assertFalse(updated.reusedCache)
        assertEquals(listOf(1L, 3L), updated.songs.map { it.id })
        assertEquals("https://example.com/3.jpg", updated.songs[1].coverUrl)
        assertEquals(2, gateway.savedCache?.videos?.size)
    }

    private fun samplePage(items: List<FavResourceItem>): FavResourcePage = FavResourcePage(
        info = FavFolder(
            mediaId = 100L,
            fid = 1L,
            mid = 9L,
            title = "My Bili Music",
            coverUrl = "http://example.com/cover.jpg",
            intro = "",
            count = items.size,
            likeCount = null,
            playCount = null,
            collectCount = null
        ),
        items = items,
        hasMore = false
    )

    private fun sampleVideoItem(
        id: Long,
        bvid: String,
        title: String,
        durationSec: Int = 180
    ): FavResourceItem = FavResourceItem(
        type = 2,
        id = id,
        bvid = bvid,
        title = title,
        coverUrl = "http://example.com/$id.jpg",
        intro = "",
        durationSec = durationSec,
        upperMid = 9L,
        upperName = "UP",
        play = null,
        danmaku = null,
        favTime = 1000L
    )

    private class FakeBiliGateway(
        private val cookies: Map<String, String> = mapOf("SESSDATA" to "token", "DedeUserID" to "9"),
        private val firstPage: FavResourcePage? = null,
        private val allItems: BiliPagedItems<FavResourceItem> = BiliPagedItems(emptyList(), 0),
        private val collections: Map<Pair<Long, Long>, BiliPagedItems<CollectionArchiveItem>> = emptyMap(),
        private val cached: BiliFavoriteFolderContentCache? = null
    ) : BiliFavoriteSourceGateway {
        var allPagesCalls = 0
        var savedCache: BiliFavoriteFolderContentCache? = null

        override fun currentCookies(): Map<String, String> = cookies
        override suspend fun fetchLoginMid(): Long = 9L
        override suspend fun getUserCreatedFavFolders(mid: Long): List<FavFolder> = emptyList()
        override suspend fun getUserCollectedFavFolders(mid: Long): List<FavFolder> = emptyList()
        override suspend fun getFavFolderFirstPage(mediaId: Long): FavResourcePage = requireNotNull(firstPage)
        override suspend fun getAllFavFolderItems(mediaId: Long, firstPage: FavResourcePage): BiliPagedItems<FavResourceItem> {
            allPagesCalls += 1
            return allItems
        }
        override suspend fun getAllCollectionArchives(upperMid: Long, seasonId: Long): BiliPagedItems<CollectionArchiveItem> =
            collections[upperMid to seasonId] ?: BiliPagedItems(emptyList(), 0)
        override fun readCache(mediaId: Long): BiliFavoriteFolderContentCache? = cached
        override fun saveCache(cache: BiliFavoriteFolderContentCache) {
            savedCache = cache
        }
    }
}
