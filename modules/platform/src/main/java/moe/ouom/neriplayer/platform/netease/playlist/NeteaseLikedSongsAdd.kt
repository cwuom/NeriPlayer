package moe.ouom.neriplayer.platform.netease.playlist

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient

/**
 * 把 [songIds] 批量加入 [session] 账号的“我喜欢的音乐”，找不到目标歌单时返回 null。
 * 被拒绝的歌曲会单独列在结果里，不影响同批的其他歌曲。
 */
suspend fun addNeteaseLikedSongIds(
    client: NeteaseClient,
    session: NeteaseClient.FavoriteSession,
    songIds: List<Long>,
    pause: (Long) -> Unit = { Thread.sleep(it) }
): NeteasePlaylistBatchAddResult? = withContext(Dispatchers.IO) {
    val playlistId = resolveLikedNeteasePlaylistId(client) ?: return@withContext null
    val addSession = NeteasePlaylistAddSession(client, playlistId, pause)
    addNeteasePlaylistSongIdsInBatches(
        songIds = songIds,
        batchSize = NETEASE_PLAYLIST_ADD_BATCH_SIZE,
        pause = pause
    ) { ids ->
        // 换号后不再写入，避免把原账号的收藏写进新账号
        if (session.isCurrent) addSession.add(ids) else NeteasePlaylistAddOutcome.Rejected(301, null)
    }
}
