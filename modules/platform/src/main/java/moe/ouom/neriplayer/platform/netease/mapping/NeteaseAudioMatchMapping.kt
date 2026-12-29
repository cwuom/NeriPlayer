package moe.ouom.neriplayer.platform.netease.mapping

import moe.ouom.neriplayer.common.json.mapObjectsNotNull
import moe.ouom.neriplayer.data.model.SongItem
import org.json.JSONObject

/** 听歌识曲认出的一首歌 */
data class NeteaseAudioMatch(
    val song: SongItem,
    /** 送去识别的声音从这首歌的第几毫秒开始；接口没说时为空，不能当成从头开始 */
    val startTimeMs: Long?,
    /** 热度，0 到 100 */
    val popularity: Int
)

/** 按接口给出的先后返回，没听出来时是空列表 */
fun parseNeteaseAudioMatches(raw: String): List<NeteaseAudioMatch> {
    val results = JSONObject(raw).optJSONObject("data")?.optJSONArray("result") ?: return emptyList()
    return results.mapObjectsNotNull { result ->
        val song = result.optJSONObject("song") ?: return@mapObjectsNotNull null
        parseNeteaseSong(song)?.let { parsed ->
            NeteaseAudioMatch(
                // 这个接口用的是旧格式，时长放在 duration 而不是 dt 里
                song = parsed.copy(durationMs = song.optLong("duration", parsed.durationMs)),
                startTimeMs = if (result.has("startTime")) result.optLong("startTime") else null,
                popularity = song.optInt("popularity").coerceIn(0, 100)
            )
        }
    }
}
