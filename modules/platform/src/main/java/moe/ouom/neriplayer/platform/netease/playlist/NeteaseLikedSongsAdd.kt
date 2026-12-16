package moe.ouom.neriplayer.platform.netease.playlist

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient

/**
 * 把 [songIds] 批量加入当前账号的“我喜欢的音乐”，找不到目标歌单时返回 null。
 * 被拒绝的歌曲会单独列在结果里，不影响同批的其他歌曲；持续被限流时停止提交剩余歌曲。
 * [pause] 用于限流退避；[isSameAccount] 在每次写入前检查是否仍是发起同步的账号，
 * [addToPlaylist] 必须使用该账号的会话提交，参数是歌单 ID 和歌曲 ID。
 */
suspend fun addNeteaseLikedSongIds(
    client: NeteaseClient,
    songIds: List<Long>,
    pause: (Long) -> Unit,
    isSameAccount: () -> Boolean,
    addToPlaylist: (Long, List<Long>) -> String
): NeteasePlaylistBatchAddResult? = withContext(Dispatchers.IO) {
    val playlistId = resolveLikedNeteasePlaylistId(client) ?: return@withContext null
    val likedPlaylist = ParsedNeteasePlaylistId(playlistId, success = true)
    val addSession = NeteasePlaylistAddSession(client, playlistId, pause, likedPlaylist) { ids ->
        addToPlaylist(playlistId, ids)
    }
    addNeteasePlaylistSongIdsInBatches(
        songIds = songIds,
        batchSize = NETEASE_PLAYLIST_ADD_BATCH_SIZE,
        pause = pause,
        stopWhenSongThrottled = true
    ) { ids ->
        // 换号后不再写入，避免把原账号的收藏写进新账号
        if (isSameAccount()) addSession.add(ids) else NeteasePlaylistAddOutcome.Rejected(301, null)
    }
}
