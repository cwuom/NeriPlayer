package moe.ouom.neriplayer.platform.bilibili.favorite

import java.io.IOException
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
    private val gateway: BiliFavoriteSourceGateway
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
            val firstPage = gateway.getFavFolderFirstPage(mediaId)
            val signature = computeBiliFavSignature(firstPage)
            val displayName = firstPage.info.title.takeIf { it.isNotBlank() }
            val coverUrl = firstPage.info.coverUrl
                .replaceFirst("http://", "https://")
                .takeIf { it.isNotBlank() }

            val cached = gateway.readCache(mediaId)
            if (!forceRefresh && cached != null && cached.latestPageSignature == signature) {
                val cachedSongs = cached.videos.map { it.toVideoItem().toCanonicalBiliSongItem() }
                return@withContext PlaylistSourceFetchResult.Updated(
                    songs = cachedSongs,
                    snapshotSignature = signature,
                    displayName = displayName,
                    coverUrl = coverUrl,
                    reusedCache = true
                )
            }
            if (!forceRefresh && previousSignature != null && previousSignature == signature) {
                return@withContext PlaylistSourceFetchResult.Unchanged(
                    snapshotSignature = signature,
                    trackCount = firstPage.info.count,
                    displayName = displayName,
                    coverUrl = coverUrl
                )
            }

            val allItems = gateway.getAllFavFolderItems(mediaId, firstPage)
            val mapped = expandFavoriteItems(allItems.items)
            val totalMissingPages = allItems.missingPages + mapped.missingPages
            if (totalMissingPages > 0) {
                NPLogger.w(
                    TAG,
                    "Bili fav folder sync incomplete: mediaId=$mediaId, missingPages=$totalMissingPages"
                )
                return@withContext PlaylistSourceFetchResult.Failed(
                    status = PlaylistSyncSourceStatus.INCOMPLETE,
                    message = "missingPages=$totalMissingPages"
                )
            }

            gateway.saveCache(
                BiliFavoriteFolderContentCache(
                    mediaId = mediaId,
                    latestPageSignature = signature,
                    totalCount = firstPage.info.count,
                    videos = mapped.items.map { it.toCachedVideo() }
                )
            )
            PlaylistSourceFetchResult.Updated(
                songs = mapped.items.map { it.toCanonicalBiliSongItem() },
                snapshotSignature = signature,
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
