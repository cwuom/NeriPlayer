package moe.ouom.neriplayer.platform.bilibili.favorite

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.coroutines.runCatchingNonCancellation
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.bilibili.collection.CollectionArchiveItem
import moe.ouom.neriplayer.data.model.bilibili.collection.CollectionArchivePage
import moe.ouom.neriplayer.data.model.bilibili.collection.CollectionMeta
import moe.ouom.neriplayer.data.model.bilibili.collection.FavFolder
import moe.ouom.neriplayer.data.model.bilibili.collection.FavResourceId
import moe.ouom.neriplayer.data.model.bilibili.collection.FavResourceItem
import moe.ouom.neriplayer.data.model.bilibili.collection.FavResourcePage
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSourceAuthRequiredException
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceCandidate
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceStatus
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceType
import moe.ouom.neriplayer.platform.bilibili.api.auth.biliLoginAccountMid
import moe.ouom.neriplayer.platform.bilibili.api.client.BiliClient
import moe.ouom.neriplayer.platform.bilibili.api.client.BiliPagedItems
import moe.ouom.neriplayer.platform.bilibili.auth.BiliCookieRepository
import moe.ouom.neriplayer.platform.bilibili.playback.resolver.buildBiliSongAlbum
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSourceFetchResult
import moe.ouom.neriplayer.ui.viewmodel.playlist.BiliVideoItem

private const val TAG = "BiliFavSourceFetcher"
private const val BILI_RESOURCE_TYPE_VIDEO = 2
private const val BILI_RESOURCE_TYPE_COLLECTION = 21
private const val BILI_FAV_PAGE_SIZE = 20
private const val INVALID_VIDEO_TITLE = "已失效视频"
private const val FULL_FETCH_MARKER = "#full@"
private const val PARTIAL_FETCH_MARKER = "#partial@"
internal const val BILI_COLLECTION_REVALIDATE_MS = 60L * 60L * 1000L

/** 规范的 B 站视频 → SongItem 映射，确保与收藏夹详情页手动添加的身份一致。 */
fun BiliVideoItem.toCanonicalBiliSongItem(): SongItem = SongItem(
    id = id,
    name = title,
    artist = uploader,
    album = buildBiliSongAlbum(bvid = bvid),
    albumId = 0L,
    durationMs = durationSec * 1000L,
    coverUrl = coverUrl,
    channelId = "bilibili",
    audioId = id.toString()
)

internal data class BiliCollectionSnapshot(
    val items: List<CollectionArchiveItem>,
    val expectedTotal: Int = items.size,
    val missingPages: Int = 0,
    val failure: Throwable? = null
)

internal interface BiliFavoriteSourceGateway {
    fun currentCookies(): Map<String, String>
    suspend fun fetchLoginMid(): Long?
    suspend fun getUserCreatedFavFolders(mid: Long): List<FavFolder>
    suspend fun getUserCollectedFavFolders(mid: Long): List<FavFolder>
    suspend fun getFavFolderFirstPage(mediaId: Long): FavResourcePage
    suspend fun getAllFavFolderItems(mediaId: Long, firstPage: FavResourcePage): BiliPagedItems<FavResourceItem>
    suspend fun getFavFolderResourceIds(mediaId: Long): List<FavResourceId>
    suspend fun getAllCollectionArchives(upperMid: Long, seasonId: Long): BiliCollectionSnapshot
}

private class ClientBiliFavoriteSourceGateway(
    private val client: BiliClient,
    private val cookieRepo: BiliCookieRepository
) : BiliFavoriteSourceGateway {
    override fun currentCookies(): Map<String, String> = cookieRepo.getCookiesOnce()

    override suspend fun fetchLoginMid(): Long? = client.fetchLoginMid()

    override suspend fun getUserCreatedFavFolders(mid: Long): List<FavFolder> =
        client.getUserCreatedFavFolders(mid)

    override suspend fun getUserCollectedFavFolders(mid: Long): List<FavFolder> =
        client.getUserCollectedFavFolders(mid)

    override suspend fun getFavFolderFirstPage(mediaId: Long): FavResourcePage =
        client.getFavFolderContents(mediaId = mediaId, page = 1, pageSize = BILI_FAV_PAGE_SIZE)

    override suspend fun getAllFavFolderItems(
        mediaId: Long,
        firstPage: FavResourcePage
    ): BiliPagedItems<FavResourceItem> = client.getAllFavFolderItemsResult(mediaId, firstPage)

    override suspend fun getFavFolderResourceIds(mediaId: Long): List<FavResourceId> =
        client.getFavFolderResourceIds(mediaId)

    override suspend fun getAllCollectionArchives(
        upperMid: Long,
        seasonId: Long
    ): BiliCollectionSnapshot {
        val firstPage: CollectionArchivePage = client.getCollectionArchives(mid = upperMid, seasonId = seasonId, page = 1)
        val meta: CollectionMeta = firstPage.meta
        val paged = client.getAllCollectionArchivesResult(mid = upperMid, seasonId = seasonId, firstPage = firstPage)
        return BiliCollectionSnapshot(
            items = paged.items,
            expectedTotal = meta.total,
            missingPages = paged.missingPages,
            failure = paged.failure
        )
    }
}

class BiliFavoriteFolderSourceFetcher internal constructor(
    private val gateway: BiliFavoriteSourceGateway,
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    constructor(
        client: BiliClient,
        cookieRepo: BiliCookieRepository
    ) : this(ClientBiliFavoriteSourceGateway(client, cookieRepo))

    fun hasLogin(): Boolean = !gateway.currentCookies()["SESSDATA"].isNullOrBlank()

    suspend fun fetchFolder(
        mediaId: Long,
        previousSignature: String? = null,
        forceRefresh: Boolean = false
    ): PlaylistSourceFetchResult = withContext(Dispatchers.IO) {
        if (!hasLogin()) {
            return@withContext PlaylistSourceFetchResult.Failed(
                status = PlaylistSyncSourceStatus.AUTH_REQUIRED,
                message = "Bilibili login required"
            )
        }
        try {
            fetchFolderAttempt(mediaId, previousSignature, forceRefresh)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            NPLogger.w(TAG, "Fetch Bili fav folder failed: mediaId=$mediaId", error)
            classifyBiliFailure(error)
        }
    }

    private suspend fun fetchFolderAttempt(
        mediaId: Long,
        previousSignature: String?,
        forceRefresh: Boolean
    ): PlaylistSourceFetchResult {
        val nowMs = clock()
        val firstPage = gateway.getFavFolderFirstPage(mediaId)
        // 平台偶尔回一个成功但没有内容的响应，当成空收藏夹会删光已同步的歌
        if (firstPage.info.mediaId != mediaId) return incomplete(mediaId, "folder info missing")
        if (!forceRefresh) unchangedOrNull(firstPage, previousSignature, nowMs)?.let { return it }

        val listing = gateway.getAllFavFolderItems(mediaId, firstPage)
        if (listing.missingPages > 0) return cutShort(mediaId, "missingPages=${listing.missingPages}", listing.failure)
        // 缺类型或编号的条目认不出是哪个视频，不能算进已列出的数量，交给编号接口去查
        val listed = listing.items.filter { it.type > 0 && it.id > 0L }
        val hidden = findHiddenItems(mediaId, firstPage, listing, listed)
        if (listed.isEmpty() && hidden.songs.isEmpty() && !hidden.accountsForAll) {
            return incomplete(mediaId, "items=0/${firstPage.info.count}")
        }
        val collections = expandCollections(listed)
        if (collections.missingPages > 0) {
            return cutShort(mediaId, "missingCollectionPages=${collections.missingPages}", collections.failure)
        }

        val (playable, broken) = listedVideos(listed, collections).partition { it.isPlayable() }
        val complete = hidden.accountsForAll && collections.complete
        val marker = if (complete) FULL_FETCH_MARKER else PARTIAL_FETCH_MARKER
        return PlaylistSourceFetchResult.Updated(
            songs = playable.map { it.toCanonicalBiliSongItem() },
            snapshotSignature = "${computeBiliFavSignature(firstPage)}$marker$nowMs",
            displayName = firstPage.info.displayName(),
            coverUrl = firstPage.info.httpsCoverUrl(),
            unavailableSongs = hidden.songs + broken.map { it.toCanonicalBiliSongItem() },
            complete = complete
        )
    }

    private fun incomplete(mediaId: Long, reason: String): PlaylistSourceFetchResult.Failed {
        NPLogger.w(TAG, "Bili fav folder sync incomplete: mediaId=$mediaId, $reason")
        return PlaylistSourceFetchResult.Failed(PlaylistSyncSourceStatus.INCOMPLETE, reason)
    }

    /** 有几页没拿到；只是没连上的后台过一会儿会再试，被限流的不能马上再拉 */
    private fun cutShort(mediaId: Long, reason: String, failure: Throwable?): PlaylistSourceFetchResult.Failed {
        val result = incomplete(mediaId, reason)
        if (failure !is Exception || classifyBiliFailure(failure).status != PlaylistSyncSourceStatus.NETWORK_ERROR) return result
        return result.copy(status = PlaylistSyncSourceStatus.NETWORK_ERROR)
    }

    /** 列表会略过一部分失效视频，数量对不上时查出略过了哪些，免得把它们当成已移出收藏夹 */
    private suspend fun findHiddenItems(
        mediaId: Long,
        firstPage: FavResourcePage,
        listing: BiliPagedItems<FavResourceItem>,
        listed: List<FavResourceItem>
    ): BiliHiddenItems {
        val expectedCount = firstPage.info.count
        val listedIds = listed.mapTo(HashSet()) { FavResourceId(it.type, it.id) }
        // 平台说后面还有、又没能读到头时，总数不可信；编号接口最多给 1000 个，也证明不了已经列全
        if (expectedCount > 0 && !listing.unfinished && listedIds.size >= expectedCount) {
            return BiliHiddenItems(emptyList(), accountsForAll = true)
        }
        val allIds = runCatchingNonCancellation { gateway.getFavFolderResourceIds(mediaId) }
            .onFailure { NPLogger.w(TAG, "Failed to look up hidden Bili fav items: mediaId=$mediaId", it) }
            .getOrNull()
        val hiddenIds = allIds.orEmpty().filterTo(LinkedHashSet()) { it !in listedIds }
        val coversExpected = when {
            allIds == null || listing.unfinished -> false
            expectedCount > 0 -> listedIds.size + hiddenIds.size >= expectedCount &&
                (allIds.size >= expectedCount || firstPageStillMatches(mediaId, firstPage))
            // 平台没给总数时也是 0，两个接口都说没有才算真的空了；列表里有认不出的条目就不是空的
            else -> allIds.isEmpty() && listing.items.isEmpty()
        }
        return BiliHiddenItems(
            songs = hiddenIds.filter { it.type == BILI_RESOURCE_TYPE_VIDEO }.map { biliPlaceholderSong(it.id) },
            accountsForAll = coversExpected && hiddenIds.none { it.type == BILI_RESOURCE_TYPE_COLLECTION }
        )
    }

    /**
     * 编号接口给不全大收藏夹时只能靠数量推断；翻页期间刚收藏了一个视频，旧视频会被挤到没读的那一页，
     * 新视频又正好补上数量，所以要再看一眼首页有没有变
     */
    private suspend fun firstPageStillMatches(mediaId: Long, firstPage: FavResourcePage): Boolean =
        runCatchingNonCancellation {
            computeBiliFavSignature(gateway.getFavFolderFirstPage(mediaId)) == computeBiliFavSignature(firstPage)
        }.onFailure { NPLogger.w(TAG, "Failed to check the Bili fav folder again: mediaId=$mediaId", it) }
            .getOrDefault(false)

    suspend fun loadUserFavoriteFolderCandidates(): List<PlaylistSyncSourceCandidate> =
        withContext(Dispatchers.IO) {
            val cookies = gateway.currentCookies()
            if (cookies["SESSDATA"].isNullOrBlank()) return@withContext emptyList()
            val mid = biliLoginAccountMid(cookies) ?: gateway.fetchLoginMid()
                ?: throw PlaylistSourceAuthRequiredException()
            try {
                collectFolderCandidates(mid)
            } catch (error: IOException) {
                if (classifyBiliFailure(error).status != PlaylistSyncSourceStatus.AUTH_REQUIRED) throw error
                throw PlaylistSourceAuthRequiredException(error)
            }
        }

    private suspend fun collectFolderCandidates(mid: Long): List<PlaylistSyncSourceCandidate> = coroutineScope {
        val created = async { gateway.getUserCreatedFavFolders(mid) }
        val collected = async {
            runCatchingNonCancellation { gateway.getUserCollectedFavFolders(mid) }
                .onFailure { NPLogger.w(TAG, "Failed to load collected Bili fav folders", it) }
                .getOrDefault(emptyList())
        }
        val folders = (created.await() + collected.await())
            .filter { it.state == 0 && it.mediaId > 0L && it.title.isNotBlank() && it.itemType != BILI_RESOURCE_TYPE_COLLECTION }
            .distinctBy { it.mediaId }
        folders.map { folder ->
            PlaylistSyncSourceCandidate(
                sourceType = PlaylistSyncSourceType.BILIBILI_FAVORITE_FOLDER,
                remoteId = folder.mediaId,
                remoteSubId = folder.mid,
                displayName = folder.title,
                coverUrl = folder.httpsCoverUrl(),
                trackCount = folder.count,
                subtitle = folder.upperName
            )
        }
    }

    private suspend fun expandCollections(items: List<FavResourceItem>): BiliExpandedCollections {
        val archivesBySeason = LinkedHashMap<Long, List<CollectionArchiveItem>>()
        var complete = true
        for (item in items) {
            if (item.type != BILI_RESOURCE_TYPE_COLLECTION) continue
            val collection = try {
                gateway.getAllCollectionArchives(item.upperMid, item.id)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                // 合集已被删除时其余内容照常同步，只是不能据此删歌
                if (classifyBiliFailure(error).status != PlaylistSyncSourceStatus.NOT_FOUND) throw error
                NPLogger.w(TAG, "Bili collection is gone: seasonId=${item.id}", error)
                null
            }
            val archives = collection?.items.orEmpty().filter { it.aid > 0L }
            // 少了几页就不能用了，剩下的合集不用再拉
            if (collection != null && collection.missingPages > 0) {
                return BiliExpandedCollections(archivesBySeason, complete = false, collection.missingPages, collection.failure)
            }
            // 平台偶尔回一个成功但没有内容的合集，不能当成合集已经清空
            val expectedTotal = collection?.expectedTotal ?: 0
            if (expectedTotal <= 0 || archives.distinctBy { it.aid }.size < expectedTotal) complete = false
            archivesBySeason[item.id] = archives
        }
        return BiliExpandedCollections(archivesBySeason, complete)
    }
}

private class BiliHiddenItems(val songs: List<SongItem>, val accountsForAll: Boolean)

private class BiliExpandedCollections(
    val archivesBySeason: Map<Long, List<CollectionArchiveItem>>,
    val complete: Boolean,
    val missingPages: Int = 0,
    val failure: Throwable? = null
)

private fun listedVideos(items: List<FavResourceItem>, collections: BiliExpandedCollections): List<BiliVideoItem> =
    items.flatMap { item ->
        when (item.type) {
            BILI_RESOURCE_TYPE_VIDEO -> listOf(item.toBiliVideoItem())
            BILI_RESOURCE_TYPE_COLLECTION -> collections.archivesBySeason[item.id].orEmpty().map { archive ->
                archive.toBiliVideoItem(item.upperName.ifBlank { item.title }, item.upperMid)
            }
            else -> emptyList()
        }
    }.distinctBy { it.id }

private fun FavFolder.displayName(): String? = title.takeIf { it.isNotBlank() }

private fun FavFolder.httpsCoverUrl(): String? =
    coverUrl.replaceFirst("http://", "https://").takeIf { it.isNotBlank() }

/** 首页没变就不用全部重抓；首页看不到全部内容时，隔一段时间仍要重抓一次 */
private fun unchangedOrNull(
    firstPage: FavResourcePage,
    previousSignature: String?,
    nowMs: Long
): PlaylistSourceFetchResult.Unchanged? {
    val firstPageSignature = computeBiliFavSignature(firstPage)
    if (previousSignature == null || !previousSignature.startsWith(firstPageSignature)) return null
    val marker = previousSignature.removePrefix(firstPageSignature)
    val complete = marker.startsWith(FULL_FETCH_MARKER)
    if (!complete && !marker.startsWith(PARTIAL_FETCH_MARKER)) return null
    val firstPageShowsAll = complete && !firstPage.hasMore && firstPage.info.count <= firstPage.items.size &&
        firstPage.items.none { it.type == BILI_RESOURCE_TYPE_COLLECTION }
    val fetchedAtMs = marker.substringAfter('@').toLongOrNull() ?: return null
    if (!firstPageShowsAll && nowMs - fetchedAtMs !in 0L until BILI_COLLECTION_REVALIDATE_MS) return null
    return PlaylistSourceFetchResult.Unchanged(
        snapshotSignature = previousSignature,
        displayName = firstPage.info.displayName(),
        coverUrl = firstPage.info.httpsCoverUrl(),
        complete = complete
    )
}

internal fun computeBiliFavSignature(page: FavResourcePage): String = buildString {
    append(page.info.count)
    append('#')
    page.items.forEach { item ->
        append(item.type)
        append(':')
        append(item.id)
        append(':')
        append(item.bvid.orEmpty())
        append(':')
        append(item.favTime ?: 0L)
        append(':')
        append(item.durationSec)
        append(':')
        append(item.title)
        append('|')
    }
}

/** 失效视频仍留着原来的时长，只能靠标题认；没给标题的也先不加 */
private fun BiliVideoItem.isPlayable(): Boolean =
    bvid.isNotBlank() && title.isNotBlank() && title != INVALID_VIDEO_TITLE

private fun FavResourceItem.toBiliVideoItem(): BiliVideoItem = BiliVideoItem(
    id = id,
    bvid = bvid.orEmpty().trim(),
    title = title,
    uploader = upperName,
    uploaderMid = upperMid,
    coverUrl = coverUrl.replaceFirst("http://", "https://"),
    durationSec = durationSec
)

private fun CollectionArchiveItem.toBiliVideoItem(uploader: String, uploaderMid: Long): BiliVideoItem = BiliVideoItem(
    id = aid,
    bvid = bvid.trim(),
    title = title,
    uploader = uploader,
    uploaderMid = uploaderMid,
    coverUrl = coverUrl.replaceFirst("http://", "https://"),
    durationSec = durationSec
)

private fun biliPlaceholderSong(id: Long): SongItem = BiliVideoItem(
    id = id,
    bvid = "",
    title = "",
    uploader = "",
    uploaderMid = 0L,
    coverUrl = "",
    durationSec = 0
).toCanonicalBiliSongItem()

internal fun classifyBiliFailure(error: Exception): PlaylistSourceFetchResult.Failed {
    val msg = error.message.orEmpty()
    val status = when {
        msg.contains("-101") || msg.contains("-403") || msg.contains("not signed in", ignoreCase = true) ->
            PlaylistSyncSourceStatus.AUTH_REQUIRED
        msg.contains("412") -> PlaylistSyncSourceStatus.INCOMPLETE
        msg.contains("-400") || msg.contains("-404") || msg.contains("11005") || msg.contains("不存在") ->
            PlaylistSyncSourceStatus.NOT_FOUND
        error is IOException -> PlaylistSyncSourceStatus.NETWORK_ERROR
        else -> PlaylistSyncSourceStatus.FAILED
    }
    return PlaylistSourceFetchResult.Failed(status = status, message = error.message)
}
