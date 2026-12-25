package moe.ouom.neriplayer.platform.library

import java.io.IOException
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseApiException
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient
import moe.ouom.neriplayer.platform.netease.api.client.neteaseApiFailureOrNull
import moe.ouom.neriplayer.platform.netease.playlist.resolveLikedNeteasePlaylistId
import org.json.JSONObject

/** “当前环境异常，已取消喜欢”：与登录和网络无关，只对部分歌曲出现，带上网页校验令牌就能写入 */
private const val NETEASE_VERIFICATION_REQUIRED_CODE = 524
private const val NETEASE_SONG_ALREADY_ADDED_CODE = 502

/**
 * 喜欢一首歌，网易云没有接受时抛出异常。
 *
 * 红心接口要求校验时改用网页端的做法，带令牌把歌曲加进“我喜欢的音乐”。红心请求不会重发，
 * 短时间内再试只会被限流；歌单或令牌拿不到时抛出原来的拒绝。
 *
 * 返回 true 表示走了加歌单这条路，云端收藏里还没有确认过这首歌。
 */
suspend fun likeNeteaseSong(
    client: NeteaseClient,
    session: NeteaseClient.FavoriteSession,
    songId: Long,
    once: Boolean = false
): Boolean {
    val rejected = try {
        session.setLiked(songId, true)
        return false
    } catch (error: NeteaseApiException) {
        if (error.code != NETEASE_VERIFICATION_REQUIRED_CODE) throw error
        error
    }
    NPLogger.i("NeteaseSongLike", "Like needs web verification, adding to the liked playlist: song=$songId")
    val playlistId = resolveLikedNeteasePlaylistId(client) ?: throw rejected
    val addVerified = client.createVerifiedPlaylistAdder(playlistId, once) ?: throw rejected
    // 添加请求绑定的是创建它时登录的账号，要确认和这次收藏是同一个
    session.requireCurrent()
    val response = addVerified(listOf(songId)) ?: throw rejected
    // 等待响应时换了账号，歌曲进的是原来的账号，不能当作现在的账号收藏成功
    session.requireCurrent()
    requireAdded(JSONObject(response))
    return true
}

private fun NeteaseClient.FavoriteSession.requireCurrent() = check(isCurrent) { "NetEase account changed" }

private fun requireAdded(response: JSONObject) {
    val code = response.optInt("code")
    if (code == 200 || code == NETEASE_SONG_ALREADY_ADDED_CODE) return
    throw neteaseApiFailureOrNull(response) ?: IOException("NetEase playlist response has no code")
}
