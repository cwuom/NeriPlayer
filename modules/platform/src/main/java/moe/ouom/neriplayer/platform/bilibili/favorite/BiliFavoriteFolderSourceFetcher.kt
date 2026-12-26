package moe.ouom.neriplayer.platform.bilibili.favorite

import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.bilibili.cache.favorite.BiliFavoriteFolderContentCache
import moe.ouom.neriplayer.data.model.bilibili.cache.favorite.CachedBiliFavoriteVideo
import moe.ouom.neriplayer.data.model.bilibili.collection.CollectionArchiveItem
import moe.ouom.neriplayer.data.model.bilibili.collection.FavFolder
import moe.ouom.neriplayer.data.model.bilibili.collection.FavResourceItem
import moe.ouom.neriplayer.data.model.bilibili.collection.FavResourcePage
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceCandidate
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceStatus
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceType
import moe.ouom.neriplayer.platform.bilibili.api.auth.biliLoginAccountMid
import moe.ouom.neriplayer.platform.bilibili.api.client.BiliClient
import moe.ouom.neriplayer.platform.bilibili.api.client.BiliPagedItems
import moe.ouom.neriplayer.platform.bilibili.auth.BiliCookieRepository
import moe.ouom.neriplayer.platform.bilibili.cache.favorite.BiliFavoriteFolderCacheRepository
import moe.ouom.neriplayer.platform.bilibili.playback.resolver.buildBiliSongAlbum
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSourceFetchResult
import moe.ouom.neriplayer.ui.viewmodel.playlist.BiliVideoItem

private const val TAG = "BiliFavSourceFetcher"
private const val BILI_RESOURCE_TYPE_VIDEO = 2
private const val BILI_RESOURCE_TYPE_COLLECTION = 21
private const val BILI_FAV_PAGE_SIZE = 20
private const val INVALID_VIDEO_TITLE = "已失效视频"
private const val BILI_REVALIDATE_MARKER = "#reval:"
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
    suspend fun getAllCollectionArchives(upperMid: Long, seasonId: Long): BiliPagedItems<CollectionArchiveItem>
    fun readCache(mediaId: Long): BiliFavoriteFolderContentCache?
    fun saveCache(cache: BiliFavoriteFolderContentCache)
}

private class ClientBiliFavoriteSourceGateway(
    private val client: BiliClient,
    private val cookieRepo: BiliCookieRepository,
    private val cacheRepo: BiliFavoriteFolderCacheRepository?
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

    override suspend fun getAllCollectionArchives(
        upperMid: Long,
        seasonId: Long
    ): BiliPagedItems<CollectionArchiveItem> =
        client.getAllCollectionArchivesResult(mid = upperMid, seasonId = seasonId)

    override fun readCache(mediaId: Long): BiliFavoriteFolderContentCache? = cacheRepo?.read(mediaId)

    override fun saveCache(cache: BiliFavoriteFolderContentCache) {
        cacheRepo?.save(cache)
    }
}

class BiliFavoriteFolderSourceFetcher internal constructor(
    private val gateway: BiliFavoriteSourceGateway,
    private val clock: () -> Long = System::currentTimeMillis
) {
    constructor(
        client: BiliClient,
        cookieRepo: BiliCookieRepository,
        cacheRepo: BiliFavoriteFolderCacheRepository? = null
    ) : this(ClientBiliFavoriteSourceGateway(client, cookieRepo, cacheRepo))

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
            val nowMs = clock()
            val firstPage = gateway.getFavFolderFirstPage(mediaId)
            val firstPageSignature = computeBiliFavSignature(firstPage)
            val displayName = firstPage.info.title.takeIf { it.isNotBlank() }
            val coverUrl = firstPage.info.coverUrl
                .replaceFirst("http://", "https://")
                .takeIf { it.isNotBlank() }

            val firstPageHasCollection = firstPage.items.any { it.type == BILI_RESOURCE_TYPE_COLLECTION }
            val hasMoreThanFirstPage = firstPage.hasMore || firstPage.info.count > firstPage.items.size
            val previouslyRequiredRevalidation = previousSignature?.contains(BILI_REVALIDATE_MARKER) == true
            val requiresPeriodicRevalidation =
                firstPageHasCollection || hasMoreThanFirstPage || previouslyRequiredRevalidation

            val cached = gateway.readCache(mediaId)
            val cacheFresh = cached != null &&
                cached.latestPageSignature == firstPageSignature &&
                (!requiresPeriodicRevalidation || isFreshWithinWindow(cached.savedAtMs, nowMs))
            if (!forceRefresh && cacheFresh) {
                val cachedSongs = cached.videos.map { it.toVideoItem().toCanonicalBiliSongItem() }
                // 缓存复用保留缓存本身的完整抓取时间戳，绝不顺延重验期限
                val reusedSignature = if (requiresPeriodicRevalidation) {
                    buildBiliRevalidatedSignature(
                        firstPageSignature = firstPageSignature,
                        videoKeys = cached.videos.map { it.id to it.bvid },
                        fullFetchedAtMs = cached.savedAtMs
                    )
                } else {
                    firstPageSignature
                }
                return@withContext PlaylistSourceFetchResult.Updated(
                    songs = cachedSongs,
                    snapshotSignature = reusedSignature,
                    displayName = displayName,
                    coverUrl = coverUrl,
                    reusedCache = true
                )
            }

            // 缓存已存在但已过期时不得回退到 Unchanged；无缓存时仅依据上次完整抓取时间判断是否在重验窗口内
            val canSkipAsUnchanged = !forceRefresh &&
                (cached == null || !requiresPeriodicRevalidation) &&
                previousSignature != null &&
                matchesFirstPageSignature(previousSignature, firstPageSignature) &&
                (!requiresPeriodicRevalidation || isFreshWithinWindow(extractFullFetchTimeMs(previousSignature), nowMs))
            if (canSkipAsUnchanged) {
                return@withContext PlaylistSourceFetchResult.Unchanged(
                    snapshotSignature = previousSignature,
                    trackCount = firstPage.info.count,
                    displayName = displayName,
                    coverUrl = coverUrl
                )
            }

            val allItems = gateway.getAllFavFolderItems(mediaId, firstPage)
            // 先校验原始分页结果是否达到接口宣称的条目总数，防止空页或截断响应触发后续删歌
            if (allItems.missingPages > 0 || (firstPage.info.count > 0 && allItems.items.size < firstPage.info.count)) {
                NPLogger.w(
                    TAG,
                    "Bili fav folder sync incomplete: mediaId=$mediaId, items=${allItems.items.size}, expected=${firstPage.info.count}, missingPages=${allItems.missingPages}"
                )
                return@withContext PlaylistSourceFetchResult.Failed(
                    status = PlaylistSyncSourceStatus.INCOMPLETE,
                    message = "items=${allItems.items.size}/${firstPage.info.count},missingPages=${allItems.missingPages}"
                )
            }

            val mapped = expandFavoriteItems(allItems.items)
            if (mapped.missingPages > 0) {
                NPLogger.w(
                    TAG,
                    "Bili fav collection expansion incomplete: mediaId=$mediaId, missingPages=${mapped.missingPages}"
                )
                return@withContext PlaylistSourceFetchResult.Failed(
                    status = PlaylistSyncSourceStatus.INCOMPLETE,
                    message = "missingPages=${mapped.missingPages}"
                )
            }

            val hasCollections = allItems.items.any { it.type == BILI_RESOURCE_TYPE_COLLECTION }
            val snapshotSignature = if (hasCollections || requiresPeriodicRevalidation) {
                buildBiliRevalidatedSignature(
                    firstPageSignature = firstPageSignature,
                    videoKeys = mapped.items.map { it.id to it.bvid },
                    fullFetchedAtMs = nowMs
                )
            } else {
                firstPageSignature
            }

            gateway.saveCache(
                BiliFavoriteFolderContentCache(
                    mediaId = mediaId,
                    latestPageSignature = firstPageSignature,
                    totalCount = firstPage.info.count,
                    videos = mapped.items.map { it.toCachedVideo() },
                    savedAtMs = nowMs
                )
            )
            PlaylistSourceFetchResult.Updated(
                songs = mapped.items.map { it.toCanonicalBiliSongItem() },
                snapshotSignature = snapshotSignature,
                displayName = displayName,
                coverUrl = coverUrl,
                reusedCache = false
            )
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            NPLogger.w(TAG, "Fetch Bili fav folder failed: mediaId=$mediaId", error)
            classifyBiliFailure(error)
        }
    }

    suspend fun loadUserFavoriteFolderCandidates(): List<PlaylistSyncSourceCandidate> =
        withContext(Dispatchers.IO) {
            val cookies = gateway.currentCookies()
            if (cookies["SESSDATA"].isNullOrBlank()) return@withContext emptyList()
            val mid = biliLoginAccountMid(cookies) ?: gateway.fetchLoginMid() ?: return@withContext emptyList()
            coroutineScope {
                val created = async { gateway.getUserCreatedFavFolders(mid) }
                val collected = async {
                    runCatching { gateway.getUserCollectedFavFolders(mid) }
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
                        coverUrl = folder.coverUrl.replaceFirst("http://", "https://").takeIf { it.isNotBlank() },
                        trackCount = folder.count,
                        subtitle = folder.upperName
                    )
                }
            }
        }

    private suspend fun expandFavoriteItems(items: List<FavResourceItem>): BiliPagedItems<BiliVideoItem> {
        val videos = ArrayList<BiliVideoItem>(items.size)
        var missingPages = 0
        for (item in items) {
            when (item.type) {
                BILI_RESOURCE_TYPE_VIDEO -> item.toSyncableVideoOrNull()?.let(videos::add)
                BILI_RESOURCE_TYPE_COLLECTION -> {
                    val collection = runCatching {
                        gateway.getAllCollectionArchives(item.upperMid, item.id)
                    }.onFailure { error ->
                        if (error is CancellationException) throw error
                        NPLogger.w(TAG, "Failed to expand Bili collection: seasonId=${item.id}", error)
                    }.getOrDefault(BiliPagedItems(emptyList(), missingPages = 1))
                    missingPages += collection.missingPages
                    val uploader = item.upperName.ifBlank { item.title }
                    collection.items.mapNotNullTo(videos) { archive ->
                        archive.toSyncableVideoOrNull(uploader, item.upperMid)
                    }
                }
            }
        }
        return BiliPagedItems(videos.distinctBy { it.bvid.ifBlank { it.id.toString() } }, missingPages)
    }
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

private fun matchesFirstPageSignature(previousSignature: String?, firstPageSignature: String): Boolean {
    if (previousSignature == null) return false
    return previousSignature == firstPageSignature ||
        previousSignature.startsWith("$firstPageSignature$BILI_REVALIDATE_MARKER")
}

private fun isFreshWithinWindow(timestampMs: Long, nowMs: Long): Boolean =
    timestampMs > 0L && (nowMs - timestampMs) in 0L until BILI_COLLECTION_REVALIDATE_MS

private fun extractFullFetchTimeMs(signature: String?): Long {
    if (signature == null) return 0L
    val markerIdx = signature.indexOf(BILI_REVALIDATE_MARKER)
    if (markerIdx < 0) return 0L
    val atIdx = signature.lastIndexOf('@')
    if (atIdx <= markerIdx) return 0L
    return signature.substring(atIdx + 1).toLongOrNull() ?: 0L
}

private fun buildBiliRevalidatedSignature(
    firstPageSignature: String,
    videoKeys: List<Pair<Long, String>>,
    fullFetchedAtMs: Long
): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val payload = buildString(videoKeys.size * 18) {
        videoKeys.forEach { (id, bvid) ->
            append(id)
            append(':')
            append(bvid)
            append('|')
        }
    }
    val hash = digest.digest(payload.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
    return "$firstPageSignature$BILI_REVALIDATE_MARKER${videoKeys.size}:$hash@$fullFetchedAtMs"
}

private fun FavResourceItem.toSyncableVideoOrNull(): BiliVideoItem? {
    val resolvedBvid = bvid?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (title == INVALID_VIDEO_TITLE && durationSec <= 0) return null
    return BiliVideoItem(
        id = id,
        bvid = resolvedBvid,
        title = title,
        uploader = upperName,
        uploaderMid = upperMid,
        coverUrl = coverUrl.replaceFirst("http://", "https://"),
        durationSec = durationSec
    )
}

private fun CollectionArchiveItem.toSyncableVideoOrNull(
    uploader: String,
    uploaderMid: Long
): BiliVideoItem? {
    val resolvedBvid = bvid.trim().takeIf { it.isNotEmpty() } ?: return null
    if (title == INVALID_VIDEO_TITLE && durationSec <= 0) return null
    return BiliVideoItem(
        id = aid,
        bvid = resolvedBvid,
        title = title,
        uploader = uploader,
        uploaderMid = uploaderMid,
        coverUrl = coverUrl.replaceFirst("http://", "https://"),
        durationSec = durationSec
    )
}

private fun CachedBiliFavoriteVideo.toVideoItem(): BiliVideoItem = BiliVideoItem(
    id = id,
    bvid = bvid,
    title = title,
    uploader = uploader,
    uploaderMid = uploaderMid,
    coverUrl = coverUrl,
    durationSec = durationSec
)

private fun BiliVideoItem.toCachedVideo(): CachedBiliFavoriteVideo = CachedBiliFavoriteVideo(
    id = id,
    bvid = bvid,
    title = title,
    uploader = uploader,
    uploaderMid = uploaderMid,
    coverUrl = coverUrl,
    durationSec = durationSec
)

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
