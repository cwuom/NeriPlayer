package moe.ouom.neriplayer.ui.viewmodel.tab

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import moe.ouom.neriplayer.common.coroutines.runCatchingNonCancellation
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.bilibili.collection.FavFolder

/** 自建和订阅的收藏夹各读各的，一边被拒绝时那一边保留 [shown] 里已经显示的 */
internal suspend fun loadLibraryBiliFolders(
    shown: List<BiliPlaylist>,
    loadCreated: suspend () -> List<FavFolder>,
    loadCollected: suspend () -> List<FavFolder>,
    toPlaylists: suspend (List<FavFolder>, BiliPlaylistKind) -> List<BiliPlaylist>
): LibraryBilibiliLoadResult.Loaded = coroutineScope {
    val createdLoad = async { loadBiliFolders("created", loadCreated) }
    val collectedLoad = async { loadBiliFolders("collected", loadCollected) }
    val created = createdLoad.await()
    val collected = collectedLoad.await()
    val (shownCreated, shownCollected) = shown.partition { it.kind == BiliPlaylistKind.CREATED_FAVORITE }
    val createdPlaylists = created.getOrNull()?.let { toPlaylists(it, BiliPlaylistKind.CREATED_FAVORITE) }
    // 订阅接口被拒绝时只会给空列表，自建那边也没读到时，不能当成一个都没订阅
    val collectedPlaylists = collected.getOrNull()?.takeUnless { it.isEmpty() && created.isFailure }
        ?.let { toPlaylists(it, BiliPlaylistKind.COLLECTED_FAVORITE) }
    LibraryBilibiliLoadResult.Loaded(
        playlists = ((createdPlaylists ?: shownCreated) + (collectedPlaylists ?: shownCollected))
            .filter { it.mediaId != 0L && it.title.isNotBlank() }
            .distinctBy { "${it.kind}:${it.mediaId}" },
        error = (created.exceptionOrNull() ?: collected.exceptionOrNull())?.message
    )
}

/** 链接只给了账号和编号，两边都要找；都没有时，自建那边没读到就把原因抛出来，否则是 null */
internal suspend fun findLinkedBiliFolder(
    folderId: Long,
    loadCreated: suspend () -> List<FavFolder>,
    loadCollected: suspend () -> List<FavFolder>
): Pair<FavFolder, BiliPlaylistKind>? {
    val isLinked = { folder: FavFolder -> folder.fid == folderId || folder.mediaId == folderId }
    val created = loadBiliFolders("created", loadCreated)
    created.getOrNull()?.firstOrNull(isLinked)?.let { return it to BiliPlaylistKind.CREATED_FAVORITE }
    val collected = loadBiliFolders("collected", loadCollected)
    collected.getOrNull()?.firstOrNull(isLinked)?.let { return it to BiliPlaylistKind.COLLECTED_FAVORITE }
    created.exceptionOrNull()?.let { throw it }
    return null
}

private suspend fun loadBiliFolders(side: String, load: suspend () -> List<FavFolder>): Result<List<FavFolder>> =
    runCatchingNonCancellation(load).onFailure { NPLogger.w("BiliFolderLists", "Failed to load $side Bili folders", it) }
