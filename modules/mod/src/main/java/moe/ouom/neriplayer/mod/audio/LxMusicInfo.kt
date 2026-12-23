package moe.ouom.neriplayer.mod.audio

import java.util.Locale
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import moe.ouom.neriplayer.data.model.SongItem

/** 洛雪交给脚本的歌曲信息用的是旧版平铺结构，字段名、有哪些字段、是数字还是文字都必须一致 */
internal object LxMusicInfo {
    fun netease(song: SongItem) = LxSongId(song.audioId ?: song.id.toString(), song.albumId.toString())

    fun build(platform: LxPlatform, song: SongItem, id: LxSongId, qualities: List<String>): JsonObject = buildJsonObject {
        val described = ModSongs.describe(song)
        put("name", song.name)
        put("singer", song.artist.replace(" / ", "、").replace("/", "、"))
        put("source", platform.id)
        put("songmid", number(id.songmid))
        put("interval", interval(song.durationMs))
        put("albumName", described["album"] ?: JsonNull)
        put("img", described["coverUrl"]?.takeIf { it != JsonNull } ?: JsonPrimitive(""))
        putJsonObject("typeUrl") {}
        put("albumId", if (platform == LxPlatform.NetEase) number(id.albumId) else JsonPrimitive(id.albumId))
        putJsonArray("types") {
            qualities.forEach { quality ->
                addJsonObject {
                    put("type", quality)
                    file(id, quality)
                }
            }
        }
        putJsonObject("_types") { qualities.forEach { quality -> putJsonObject(quality) { file(id, quality) } } }
        when (platform) {
            LxPlatform.QQMusic -> {
                put("strMediaMid", id.mediaMid ?: id.songmid)
                put("albumMid", id.albumMid.orEmpty())
                id.songId?.let { put("songId", number(it)) }
            }
            LxPlatform.Kugou -> {
                put("hash", id.hash)
                id.albumAudioId?.let { put("albumAudioId", number(it)) }
            }
            LxPlatform.NetEase -> Unit
        }
    }

    private fun JsonObjectBuilder.file(id: LxSongId, quality: String) {
        put("size", JsonNull)
        (id.hashes[quality] ?: id.hash)?.let { put("hash", it) }
    }

    /** 平台给的是数字编号时，洛雪交给脚本的也是数字 */
    private fun number(id: String): JsonPrimitive =
        id.toLongOrNull()?.takeIf { it.toString() == id }?.let(::JsonPrimitive) ?: JsonPrimitive(id)

    fun interval(durationMs: Long): String {
        val seconds = (durationMs / 1000).coerceAtLeast(0)
        return "%02d:%02d".format(Locale.ROOT, seconds / 60, seconds % 60)
    }
}
