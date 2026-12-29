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
    suspend fun getFavFolderResourceIds(mediaId: Long): BiliPagedItems<FavResourceId>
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

    override suspend fun getFavFolderResourceIds(mediaId: Long): BiliPagedItems<FavResourceId> =
        client.getFavFolderResourceIdsResult(mediaId)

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
        answerOrFailure(mediaId) { readFolder(mediaId, previousSignature, forceRefresh) }
    }

    /**
     * 真要删歌之前再核对一次：收藏夹里现在有哪些视频，只用来认身份
     *
     * 编号接口一次就能列完的不用再翻页；有合集或编号给满了就重新读一遍，并且一定和这些编号对得上
     */
    suspend fun listMembers(mediaId: Long): PlaylistSourceFetchResult = withContext(Dispatchers.IO) {
        answerOrFailure(mediaId) {
            val ids = gateway.getFavFolderResourceIds(mediaId)
            val named = PlaylistSourceFetchResult.Updated(
                songs = emptyList(),
                snapshotSignature = "",
                unavailableSongs = ids.items.videoPlaceholders(),
                complete = ids.addsUp
            )
            if (ids.items.size < BILI_FAV_ID_LIMIT && ids.items.none { it.type == BILI_RESOURCE_TYPE_COLLECTION }) {
                named
            } else {
                val again = answerOrFailure(mediaId) { readFolder(mediaId, previousSignature = null, forceRefresh = true, knownIds = ids) }
                if (again is PlaylistSourceFetchResult.Failed) named.copy(complete = false, shortfall = again) else again
            }
        }
    }

    private suspend fun answerOrFailure(mediaId: Long, read: suspend () -> PlaylistSourceFetchResult): PlaylistSourceFetchResult =
        runCatchingNonCancellation { read() }.getOrElse { error ->
            NPLogger.w(TAG, "Read Bili fav folder failed: mediaId=$mediaId", error)
            classifyBiliFailure(error)
        }

    private suspend fun readFolder(
        mediaId: Long,
        previousSignature: String?,
        forceRefresh: Boolean,
        knownIds: BiliPagedItems<FavResourceId>? = null
    ): PlaylistSourceFetchResult {
        val nowMs = clock()
        val firstPage = gateway.getFavFolderFirstPage(mediaId)
        val answeredId = firstPage.info.mediaId
        if (answeredId != mediaId && answeredId > 0L) return incomplete(mediaId, "got=$answeredId")
        if (!forceRefresh) unchangedOrNull(firstPage, previousSignature, nowMs)?.let { return it }

        val reading = BiliFolderReading(mediaId)
        val listing = readListing(reading, firstPage, knownIds)
        val collections = expandCollections(reading, listing.pages.items)
        // 平台偶尔回一个成功但没有内容的响应，当成空收藏夹会删光已同步的歌
        if (listing.saysNothing) return reading.shortfall ?: incomplete(mediaId, "items=0/${listing.pages.total}")

        val complete = listing.complete && collections.complete
        val (playable, broken) = listedVideos(listing.pages.items, collections).partition { it.isPlayable() }
        return PlaylistSourceFetchResult.Updated(
            songs = playable.map { it.toCanonicalBiliSongItem() },
            snapshotSignature = if (reading.worthAnotherTry) "" else snapshotSignature(firstPage, complete, nowMs),
            displayName = firstPage.info.displayName(),
            coverUrl = firstPage.info.httpsCoverUrl(),
            unavailableSongs = listing.hidden.videoPlaceholders() + broken.map { it.toCanonicalBiliSongItem() },
            complete = complete,
            shortfall = reading.shortfall
        )
    }

    private fun incomplete(mediaId: Long, reason: String): PlaylistSourceFetchResult.Failed {
        NPLogger.w(TAG, "Bili fav folder sync incomplete: mediaId=$mediaId, $reason")
        return PlaylistSourceFetchResult.Failed(PlaylistSyncSourceStatus.INCOMPLETE, reason)
    }

    /** 列表会略过一部分失效视频，各页说得通、只是数量对不上时，再问编号接口略过了哪些 */
    private suspend fun readListing(
        reading: BiliFolderReading,
        firstPage: FavResourcePage,
        knownIds: BiliPagedItems<FavResourceId>?
    ): BiliFolderListing {
        val pages = gateway.getAllFavFolderItems(reading.mediaId, firstPage)
        pages.failure?.let { reading.missed(it) }
        if (knownIds != null || !pages.addsUp || pages.listsAll) return BiliFolderListing(pages, knownIds)
        return BiliFolderListing(pages, reading.ask { gateway.getFavFolderResourceIds(reading.mediaId) })
    }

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

    private suspend fun expandCollections(reading: BiliFolderReading, items: List<FavResourceItem>): BiliExpandedCollections {
        val archivesBySeason = LinkedHashMap<Long, List<CollectionArchiveItem>>()
        var complete = true
        for (item in items) {
            if (item.type != BILI_RESOURCE_TYPE_COLLECTION) continue
            val collection = reading.ask { gateway.getAllCollectionArchives(item.upperMid, item.id) }
            collection?.failure?.let { reading.missed(it) }
            if (collection?.listsAll != true) complete = false
            archivesBySeason[item.id] = collection?.items.orEmpty().filter { it.aid > 0L }
        }
        return BiliExpandedCollections(archivesBySeason, complete)
    }
}

/** [ids] 是空的就是不用问，或者没问到 */
private class BiliFolderListing(val pages: BiliPagedItems<FavResourceItem>, private val ids: BiliPagedItems<FavResourceId>?) {
    /** 列表里没有、只在编号里的 */
    val hidden: List<FavResourceId> = ids?.items.orEmpty() - pages.items.mapTo(HashSet()) { FavResourceId(it.type, it.id) }

    val complete: Boolean = if (ids == null) pages.listsAll else pages.addsUp && ids.accountsForAll()

    val saysNothing: Boolean = !complete && pages.items.isEmpty() && hidden.isEmpty()

    /** 列出的加上只有编号的，和报的总数一个不差，编号自己也没少，才算都弄清楚了；总数是 0 时编号里也得没有 */
    private fun BiliPagedItems<FavResourceId>.accountsForAll(): Boolean =
        addsUp && items.size >= minOf(pages.total, BILI_FAV_ID_LIMIT) && pages.items.size + hidden.size == pages.total &&
            hidden.none { it.type == BILI_RESOURCE_TYPE_COLLECTION }
}

/**
 * 读一个收藏夹要问好几处，有一处没读到时别的照样读，前面读到的也留着
 *
 * 平台明确不让再读，或者根本连不上时，后面的都不再问
 */
private class BiliFolderReading(val mediaId: Long) {
    var shortfall: PlaylistSourceFetchResult.Failed? = null
        private set
    private var stopped = false

    /** 连不上、登录失效的，一解决就能读到，不用等内容有变化 */
    val worthAnotherTry: Boolean
        get() = shortfall?.status == PlaylistSyncSourceStatus.NETWORK_ERROR || shortfall?.status == PlaylistSyncSourceStatus.AUTH_REQUIRED

    suspend fun <T> ask(request: suspend () -> T): T? =
        if (stopped) null else runCatchingNonCancellation { request() }.onFailure { missed(it) }.getOrNull()

    fun missed(error: Throwable) {
        NPLogger.w(TAG, "Part of the Bili fav folder was not read: mediaId=$mediaId", error)
        val failure = classifyBiliFailure(error)
        val stops = failure.refused || failure.status == PlaylistSyncSourceStatus.AUTH_REQUIRED || error.neverReached()
        if (shortfall == null || (stops && !stopped)) shortfall = failure
        stopped = stopped || stops
    }
}

private class BiliExpandedCollections(val archivesBySeason: Map<Long, List<CollectionArchiveItem>>, val complete: Boolean)

private fun snapshotSignature(firstPage: FavResourcePage, complete: Boolean, fetchedAtMs: Long): String =
    computeBiliFavSignature(firstPage) + (if (complete) FULL_FETCH_MARKER else PARTIAL_FETCH_MARKER) + fetchedAtMs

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

/** 首页说后面还有时另起一种写法：条目一样，一个说还有、一个说没有了，不是同一份内容 */
internal fun computeBiliFavSignature(page: FavResourcePage): String = buildString {
    append(page.info.count)
    append(if (page.hasMore) '+' else '#')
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
private val BILI_REJECTION = Regex("code=-?\\d+|HTTP 4\\d\\d")

/** 其中这些是不想再答这台设备的话，换个收藏夹问也是一样 */
private val BILI_PLATFORM_REFUSAL = Regex("code=-(101|352|412|509|799)\\b|HTTP (412|429)\\b")

/** 请求没送到平台，或者没等到它答话 */
private fun Throwable.neverReached(): Boolean =
    this is IOException && !BILI_REJECTION.containsMatchIn(message.orEmpty()) && !message.orEmpty().contains("HTTP 5")

internal fun classifyBiliFailure(error: Throwable): PlaylistSourceFetchResult.Failed {
    val msg = error.message.orEmpty()
    val status = when {
        msg.contains("-101") || msg.contains("-403") || msg.contains("not signed in", ignoreCase = true) ->
            PlaylistSyncSourceStatus.AUTH_REQUIRED
        msg.contains("-400") || msg.contains("-404") || msg.contains("11005") || msg.contains("不存在") ->
            PlaylistSyncSourceStatus.NOT_FOUND
        BILI_REJECTION.containsMatchIn(msg) -> PlaylistSyncSourceStatus.INCOMPLETE
        error is IOException -> PlaylistSyncSourceStatus.NETWORK_ERROR
        else -> PlaylistSyncSourceStatus.FAILED
    }
    return PlaylistSourceFetchResult.Failed(status = status, message = error.message, refused = BILI_PLATFORM_REFUSAL.containsMatchIn(msg))
}
