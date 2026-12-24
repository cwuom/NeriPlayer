package moe.ouom.neriplayer.kmp.netease

import kotlinx.serialization.json.JsonElement
import moe.ouom.neriplayer.kmp.net.get
import moe.ouom.neriplayer.kmp.net.int
import moe.ouom.neriplayer.kmp.net.list
import moe.ouom.neriplayer.kmp.net.long
import moe.ouom.neriplayer.kmp.net.string

/** 平台标注的一首歌的曲风、标签和速度；都没有时为空 */
internal class SongFacts(val genres: List<String>, val tags: List<String>, val bpm: Int?)

/** 起止毫秒 */
internal typealias ChorusTimes = Pair<Long, Long>

/** 高潮位置和音乐百科。都不用登录；没收录时返回空，请求失败抛出，两者不能混为一谈 */
internal class NeteaseSongFacts(private val transport: NeteaseTransport) {
    suspend fun chorus(songId: String): List<ChorusTimes> {
        val root = transport.api("/song/chorus", mapOf("ids" to "[$songId]")).requireNeteaseOk("chorus")
        return (root.list("chorus").ifEmpty { root.list("data") })
            .filter { (it.string("id") ?: songId) == songId }
            .mapNotNull { item ->
                val start = item.long("startTime") ?: return@mapNotNull null
                val end = item.long("endTime") ?: return@mapNotNull null
                (start to end).takeIf { start >= 0 && end > start }
            }
    }

    suspend fun facts(songId: String): SongFacts? {
        val root = transport.api("/song/play/about/block/page", mapOf("songId" to songId)).requireNeteaseOk("song facts")
        val basic = root["data"].list("blocks").firstOrNull { it.string("code") == "SONG_PLAY_ABOUT_SONG_BASIC" } ?: return null
        val creatives = basic.list("creatives")
        fun titles(type: String) = creatives.filter { it.string("creativeType") == type }
            .flatMap { it.list("resources") }.mapNotNull { it["uiElement"]["mainTitle"].string("title") }
        val bpm = creatives.firstOrNull { it.string("creativeType") == "bpm" }?.let { it["uiElement"].list("textLinks") }
            ?.firstNotNullOfOrNull { link: JsonElement -> link.int("text") }?.takeIf { it > 0 }
        return SongFacts(genres = titles("songTag"), tags = titles("songBizTag"), bpm = bpm)
    }
}
