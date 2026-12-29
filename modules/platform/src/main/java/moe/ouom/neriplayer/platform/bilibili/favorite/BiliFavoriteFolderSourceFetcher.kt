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

/** 编号接口最多给这么多个，给满时后面可能还有 */
private const val BILI_FAV_ID_LIMIT = 1000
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

internal interface BiliFavoriteSourceGateway {
    fun currentCookies(): Map<String, String>
    suspend fun fetchLoginMid(): Long?
    suspend fun getUserCreatedFavFolders(mid: Long): List<FavFolder>
    suspend fun getUserCollectedFavFolders(mid: Long): List<FavFolder>
    suspend fun getFavFolderFirstPage(mediaId: Long): FavResourcePage
    suspend fun getAllFavFolderItems(mediaId: Long, firstPage: FavResourcePage): BiliPagedItems<FavResourceItem>
    suspend fun getFavFolderResourceIds(mediaId: Long): List<FavResourceId>
    suspend fun getAllCollectionArchives(upperMid: Long, seasonId: Long): BiliPagedItems<CollectionArchiveItem>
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
    ): BiliPagedItems<CollectionArchiveItem> = client.getAllCollectionArchivesResult(mid = upperMid, seasonId = seasonId)
}

class BiliFavoriteFolderSourceFetcher internal constructor(
    private val gateway: BiliFavoriteSourceGateway,
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    constructor(
        client: BiliClient,
        cookieRepo: BiliCookieRepository,
        clock: () -> Long = { System.currentTimeMillis() }
    ) : this(ClientBiliFavoriteSourceGateway(client, cookieRepo), clock)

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

    /**
     * 真要删歌之前再核对一次：收藏夹里现在有哪些视频，没问到或列不全时是 null
     *
     * 编号接口一次就能列完的不用再翻页；有合集或编号给满了就重新读一遍，并且一定和这些编号对得上
     */
    suspend fun listMembers(mediaId: Long): List<SongItem>? = withContext(Dispatchers.IO) {
        runCatchingNonCancellation {
            val ids = gateway.getFavFolderResourceIds(mediaId)
            if (ids.size < BILI_FAV_ID_LIMIT && ids.none { it.type == BILI_RESOURCE_TYPE_COLLECTION }) {
                ids.videoPlaceholders()
            } else {
                val again = fetchFolderAttempt(mediaId, previousSignature = null, forceRefresh = true, knownIds = ids)
                (again as? PlaylistSourceFetchResult.Updated)?.takeIf { it.complete }?.let { it.songs + it.unavailableSongs }
            }
        }.onFailure { NPLogger.w(TAG, "Failed to check the Bili fav folder again: mediaId=$mediaId", it) }
            .getOrNull()
    }

    private suspend fun fetchFolderAttempt(
        mediaId: Long,
        previousSignature: String?,
        forceRefresh: Boolean,
        knownIds: List<FavResourceId>? = null
    ): PlaylistSourceFetchResult {
        val nowMs = clock()
        val firstPage = gateway.getFavFolderFirstPage(mediaId)
        // 平台偶尔回一个成功但没有内容的响应，当成空收藏夹会删光已同步的歌
        if (firstPage.info.mediaId != mediaId) return incomplete(mediaId, "folder info missing")
        if (!forceRefresh) unchangedOrNull(firstPage, previousSignature, nowMs)?.let { return it }

        val listing = gateway.getAllFavFolderItems(mediaId, firstPage)
        listing.failure?.let { return cutShort(mediaId, "missingPages=${listing.missingPages}", it) }
        val hidden = findHiddenItems(mediaId, listing, knownIds)
        if (listing.items.isEmpty() && hidden.songs.isEmpty() && !hidden.accountsForAll) {
            return incomplete(mediaId, "items=0/${listing.total}")
        }
        val collections = expandCollections(listing.items)
        collections.failure?.let { return cutShort(mediaId, "missing collection pages", it) }

        val (playable, broken) = listedVideos(listing.items, collections).partition { it.isPlayable() }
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
    private fun cutShort(mediaId: Long, reason: String, failure: Throwable): PlaylistSourceFetchResult.Failed {
        val result = incomplete(mediaId, reason)
        val offline = classifyBiliFailure(failure).status == PlaylistSyncSourceStatus.NETWORK_ERROR
        return if (offline) result.copy(status = PlaylistSyncSourceStatus.NETWORK_ERROR) else result
    }

    /**
     * 列表会略过一部分失效视频，数量对不上时查出略过了哪些
     *
     * 列出的加上查到的和平台报的总数一个不差，才算都弄清楚了
     */
    private suspend fun findHiddenItems(
        mediaId: Long,
        listing: BiliPagedItems<FavResourceItem>,
        knownIds: List<FavResourceId>?
    ): BiliHiddenItems {
        if (!listing.isComplete) return BiliHiddenItems(emptyList(), accountsForAll = false)
        val listedIds = listing.items.mapTo(HashSet()) { FavResourceId(it.type, it.id) }
        // 总数是 0 时平台也可能只是没给，编号接口同样说没有才算真的空了
        if (knownIds == null && listing.total > 0 && listedIds.size == listing.total) {
            return BiliHiddenItems(emptyList(), accountsForAll = true)
        }
        val allIds = knownIds ?: lookUpIds(mediaId)
        val hiddenIds = allIds.orEmpty().filterTo(LinkedHashSet()) { it !in listedIds }
        return BiliHiddenItems(
            songs = hiddenIds.videoPlaceholders(),
            accountsForAll = allIds != null && listedIds.size + hiddenIds.size == listing.total &&
                hiddenIds.none { it.type == BILI_RESOURCE_TYPE_COLLECTION }
        )
    }

    /** 没查到时是 null；被限流就直接抛出，后面的合集也不用再问 */
    private suspend fun lookUpIds(mediaId: Long): List<FavResourceId>? =
        runCatchingNonCancellation { gateway.getFavFolderResourceIds(mediaId) }
            .onFailure { error ->
                if (classifyBiliFailure(error).status == PlaylistSyncSourceStatus.INCOMPLETE) throw error
                NPLogger.w(TAG, "Failed to look up hidden Bili fav items: mediaId=$mediaId", error)
            }
            .getOrNull()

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
            collection?.failure?.let { return BiliExpandedCollections(archivesBySeason, complete = false, failure = it) }
            // 平台偶尔回一个成功但没有内容的合集，不能当成合集已经清空
            val total = collection?.total ?: 0
            if (total <= 0 || archives.distinctBy { it.aid }.size != total) complete = false
            archivesBySeason[item.id] = archives
        }
        return BiliExpandedCollections(archivesBySeason, complete)
    }
}

private class BiliHiddenItems(val songs: List<SongItem>, val accountsForAll: Boolean)

private class BiliExpandedCollections(
    val archivesBySeason: Map<Long, List<CollectionArchiveItem>>,
    val complete: Boolean,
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

/** 只用来认身份，内容不会写进歌单 */
private fun Collection<FavResourceId>.videoPlaceholders(): List<SongItem> =
    filter { it.type == BILI_RESOURCE_TYPE_VIDEO }.map { video ->
        BiliVideoItem(
            id = video.id,
            bvid = "",
            title = "",
            uploader = "",
            uploaderMid = 0L,
            coverUrl = "",
            durationSec = 0
        ).toCanonicalBiliSongItem()
    }

/** 平台给了答复，只是不肯给内容：限流、风控或别的业务错误，马上再拉也是一样 */
private val BILI_REFUSAL = Regex("code=-?\\d+|HTTP 4\\d\\d")

internal fun classifyBiliFailure(error: Throwable): PlaylistSourceFetchResult.Failed {
    val msg = error.message.orEmpty()
    val status = when {
        msg.contains("-101") || msg.contains("-403") || msg.contains("not signed in", ignoreCase = true) ->
            PlaylistSyncSourceStatus.AUTH_REQUIRED
        msg.contains("-400") || msg.contains("-404") || msg.contains("11005") || msg.contains("不存在") ->
            PlaylistSyncSourceStatus.NOT_FOUND
        BILI_REFUSAL.containsMatchIn(msg) -> PlaylistSyncSourceStatus.INCOMPLETE
        error is IOException -> PlaylistSyncSourceStatus.NETWORK_ERROR
        else -> PlaylistSyncSourceStatus.FAILED
    }
    return PlaylistSourceFetchResult.Failed(status = status, message = error.message)
}
