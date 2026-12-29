package moe.ouom.neriplayer.ui.viewmodel.tab

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import moe.ouom.neriplayer.common.coroutines.runCatchingNonCancellation
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.bilibili.collection.FavFolder
import moe.ouom.neriplayer.platform.bilibili.api.client.BiliPagedItems

/**
 * 自建和订阅的收藏夹各读各的，一边被拒绝或没读全时那一边保留 [shown] 里已经显示的
 *
 * 哪一边被拒绝过，这一轮就只用列表里的摘要（[toPlaylists] 的 withDetails），平台限流时不再逐个请求详情
 */
internal suspend fun loadLibraryBiliFolders(
    shown: List<BiliPlaylist>,
    loadCreated: suspend () -> BiliPagedItems<FavFolder>,
    loadCollected: suspend () -> BiliPagedItems<FavFolder>,
    toPlaylists: suspend (folders: List<FavFolder>, kind: BiliPlaylistKind, withDetails: Boolean) -> List<BiliPlaylist>
): LibraryBilibiliLoadResult.Loaded = coroutineScope {
    val createdLoad = async { loadBiliFolders("created", loadCreated) }
    val collectedLoad = async { loadBiliFolders("collected", loadCollected) }
    val created = createdLoad.await()
    val collected = collectedLoad.await()
    val failure = created.failure ?: collected.failure
    val withDetails = failure == null
    val (keptCreated, keptCollected) = foldersToKeep(shown, created, collected)
        .partition { it.kind == BiliPlaylistKind.CREATED_FAVORITE }
    val playlists = toPlaylists(created.items, BiliPlaylistKind.CREATED_FAVORITE, withDetails) + keptCreated +
        toPlaylists(collected.items, BiliPlaylistKind.COLLECTED_FAVORITE, withDetails) + keptCollected
    LibraryBilibiliLoadResult.Loaded(
        playlists = playlists.map { if (withDetails) it else it.withCoverFrom(shown) }.presentable(),
        error = failure?.message
    )
}

/** 没读全的那一边接着显示原来的 */
private fun foldersToKeep(
    shown: List<BiliPlaylist>,
    created: BiliPagedItems<FavFolder>,
    collected: BiliPagedItems<FavFolder>
): List<BiliPlaylist> {
    // 登录失效时订阅接口可能照样给空列表，自建那边也没读到时，不能当成一个都没订阅
    val nothingRead = !created.isComplete && (created.items + collected.items).isEmpty()
    return shown.filter { folder ->
        if (folder.kind == BiliPlaylistKind.CREATED_FAVORITE) !created.isComplete else nothingRead || !collected.isComplete
    }
}

private fun List<BiliPlaylist>.presentable(): List<BiliPlaylist> =
    filter { it.mediaId != 0L && it.title.isNotBlank() }.distinctBy { "${it.kind}:${it.mediaId}" }

/** 列表里的摘要不一定带封面，已经显示着的先接着用 */
private fun BiliPlaylist.withCoverFrom(shown: List<BiliPlaylist>): BiliPlaylist {
    if (coverUrl.isNotBlank()) return this
    return copy(coverUrl = shown.firstOrNull { it.kind == kind && it.mediaId == mediaId }?.coverUrl.orEmpty())
}

/** 链接只给了账号和编号，两边都要找；没找到时，有哪边没读全就把原因抛出来，否则是 null */
internal suspend fun findLinkedBiliFolder(
    folderId: Long,
    loadCreated: suspend () -> BiliPagedItems<FavFolder>,
    loadCollected: suspend () -> BiliPagedItems<FavFolder>
): Pair<FavFolder, BiliPlaylistKind>? {
    val isLinked = { folder: FavFolder -> folder.fid == folderId || folder.mediaId == folderId }
    val created = loadBiliFolders("created", loadCreated)
    created.items.firstOrNull(isLinked)?.let { return it to BiliPlaylistKind.CREATED_FAVORITE }
    val collected = loadBiliFolders("collected", loadCollected)
    collected.items.firstOrNull(isLinked)?.let { return it to BiliPlaylistKind.COLLECTED_FAVORITE }
    (created.failure ?: collected.failure)?.let { throw it }
    return null
}

/** 被拒绝时也给结果：一个都没有，并且没读全 */
private suspend fun loadBiliFolders(side: String, load: suspend () -> BiliPagedItems<FavFolder>): BiliPagedItems<FavFolder> {
    val loaded = runCatchingNonCancellation(load).getOrElse { BiliPagedItems(emptyList<FavFolder>(), missingPages = 1, failure = it) }
    if (!loaded.isComplete) {
        NPLogger.w("BiliFolderLists", "$side Bili folders not fully loaded: read=${loaded.items.size}, missingPages=${loaded.missingPages}", loaded.failure)
    }
    return loaded
}
