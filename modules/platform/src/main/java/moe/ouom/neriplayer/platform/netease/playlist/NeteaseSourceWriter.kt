package moe.ouom.neriplayer.platform.netease.playlist

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.coroutines.runCatchingNonCancellation
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient
import moe.ouom.neriplayer.platform.netease.auth.NeteaseCookieRepository
import org.json.JSONObject

/** 收藏别人的歌单也能读取，写入前要单独确认创建者和当前账号 */
class NeteaseSourceWriter(
    private val client: NeteaseClient,
    private val cookieRepo: NeteaseCookieRepository
) {
    suspend fun ownerId(playlistId: Long): Long? = withContext(Dispatchers.IO) {
        verifyOwner(playlistId)?.id
    }

    /** 只返回网易云明确接受的歌曲，没收到答复的留给下次拉取核对 */
    suspend fun add(
        playlistId: Long,
        ownerId: Long,
        ids: List<Long>,
        stillWanted: () -> Boolean
    ): Set<Long> = withContext(Dispatchers.IO) {
        if (ownerId <= 0L || ids.none { it > 0L } || !stillWanted()) return@withContext emptySet()
        val owner = verifyOwner(playlistId) ?: return@withContext emptySet()
        if (owner.id != ownerId) return@withContext emptySet()
        // 取令牌、刷新会话和切换喜欢接口都可能等很久，每次实际写入前再核对一次
        val beforeWrite = { check(stillWanted() && owner.isCurrent()) { "NetEase source write no longer authorized" } }
        val adder = NeteasePlaylistAddSession(client, playlistId, pause = {}, once = true, beforeWrite = beforeWrite) {
            owner.session.addToPlaylist(playlistId, it, beforeWrite)
        }
        addNeteasePlaylistSongIdsInBatches(
            songIds = ids,
            batchSize = NETEASE_PLAYLIST_ADD_BATCH_SIZE,
            pause = {},
            stopWhenSongThrottled = true,
            maxRetries = 0
        ) { batch ->
            // 中途解绑或换号时，连拆分出来的小批次也不能继续发
            if (stillWanted() && owner.isCurrent()) adder.add(batch)
            else NeteasePlaylistAddOutcome.Transient(-1, null)
        }.addedIds
    }

    private suspend fun verifyOwner(playlistId: Long): Owner? {
        if (playlistId <= 0L) return null
        return runCatchingNonCancellation {
            val login = cookieRepo.withCurrentCookies { cookies ->
                if (!applyNeteaseCookiesAndHasLogin(client, cookies)) return@withCurrentCookies null
                client.openFavoriteSession(once = true)?.let { it to cookies.getValue("MUSIC_U") }
            } ?: return@runCatchingNonCancellation null
            val (session, credential) = login
            val accountId = session.accountId()
            val raw = client.getPlaylistDetailCancellable(playlistId, n = 1, s = 0)
            val response = JSONObject(raw)
            if (response.optInt("code") != 200) return@runCatchingNonCancellation null
            val playlist = response.getJSONObject("playlist")
            if (playlist.optLong("id") != playlistId || playlist.getJSONObject("creator").optLong("userId") != accountId) {
                return@runCatchingNonCancellation null
            }
            Owner(accountId, session, credential).takeIf { it.isCurrent() }
        }.getOrNull()
    }

    private inner class Owner(
        val id: Long,
        val session: NeteaseClient.FavoriteSession,
        private val credential: String
    ) {
        fun isCurrent(): Boolean = session.isCurrent && cookieRepo.getCookiesOnce()["MUSIC_U"] == credential
    }
}
