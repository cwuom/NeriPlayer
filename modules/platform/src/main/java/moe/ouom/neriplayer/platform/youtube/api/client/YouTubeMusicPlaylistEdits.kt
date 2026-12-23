package moe.ouom.neriplayer.platform.youtube.api.client

import java.io.IOException
import moe.ouom.neriplayer.platform.youtube.api.parser.YouTubeMusicParser
import org.json.JSONArray
import org.json.JSONObject

/** “喜欢的音乐”的编号，加进去和拿出来都要走点赞 */
internal const val YOUTUBE_MUSIC_LIKED_PLAYLIST = "LM"

/** 歌单里的一行。同一首歌加过两遍时 [videoId] 相同，删除要靠 [rowId] */
internal class YouTubeMusicPlaylistRow(val videoId: String, val rowId: String)

/** 改自己的歌单，一次修改用一个。[request] 用登录账号发一次请求，不重试 */
internal class YouTubeMusicPlaylistEdits(private val request: suspend (endpoint: String, payload: JSONObject) -> JSONObject) {
    /** 新歌单只有自己看得到 */
    suspend fun create(title: String): String {
        val payload = JSONObject().put("title", title).put("privacyStatus", "PRIVATE")
        return request("playlist/create", payload).optString("playlistId").ifBlank {
            throw IOException("YouTube Music did not say which playlist was created")
        }
    }

    /** 一次最多 [MAX_ACTIONS] 首 */
    suspend fun add(playlistId: String, videoIds: List<String>) = edit(playlistId, videoIds) {
        JSONObject().put("action", "ACTION_ADD_VIDEO").put("addedVideoId", it).put("dedupeOption", "DEDUPE_OPTION_SKIP")
    }

    /** 一次最多 [MAX_ACTIONS] 行 */
    suspend fun remove(playlistId: String, rows: List<YouTubeMusicPlaylistRow>) = edit(playlistId, rows) {
        JSONObject().put("action", "ACTION_REMOVE_VIDEO").put("setVideoId", it.rowId).put("removedVideoId", it.videoId)
    }

    suspend fun setLiked(videoId: String, liked: Boolean) {
        request(if (liked) "like/like" else "like/removelike", JSONObject().put("target", JSONObject().put("videoId", videoId)))
    }

    private suspend fun <T> edit(playlistId: String, items: List<T>, action: (T) -> JSONObject) {
        val payload = JSONObject().put("playlistId", playlistId).put("actions", JSONArray(items.map(action)))
        val status = request("browse/edit_playlist", payload).optString("status")
        if (status != "STATUS_SUCCEEDED") throw IOException("YouTube Music refused to change the playlist: $status")
    }

    /** 少读一页就可能加重复或者漏删，所以读不完整算失败 */
    suspend fun rows(playlistId: String): List<YouTubeMusicPlaylistRow> {
        val rows = ArrayList<YouTubeMusicPlaylistRow>()
        var payload = JSONObject().put("browseId", "VL$playlistId")
        repeat(MAX_PAGES) {
            val root = request("browse", payload)
            if (CONTENT.none(root::has)) throw IOException("the playlist $playlistId could not be read, try again later")
            rows += YouTubeMusicParser.parsePlaylistRows(root)
            val next = YouTubeMusicParser.extractPlaylistContinuation(root)?.takeIf(String::isNotBlank) ?: return rows
            payload = JSONObject().put("continuation", next)
        }
        throw IOException("the playlist is too long to be changed")
    }

    companion object {
        const val MAX_ACTIONS = 100
        private const val MAX_PAGES = 60

        /** 有时回答只是个空壳，一样都没有。空歌单也会有其中一样，两者不能混为一谈 */
        private val CONTENT = listOf("contents", "continuationContents", "onResponseReceivedActions")
    }
}
