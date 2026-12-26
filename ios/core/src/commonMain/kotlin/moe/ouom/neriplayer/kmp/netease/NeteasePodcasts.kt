package moe.ouom.neriplayer.kmp.netease

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.put
import moe.ouom.neriplayer.kmp.model.CollectionDetail
import moe.ouom.neriplayer.kmp.model.CollectionKind
import moe.ouom.neriplayer.kmp.model.CollectionRef
import moe.ouom.neriplayer.kmp.model.EpisodeFacts
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.SearchPage
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.net.bool
import moe.ouom.neriplayer.kmp.net.get
import moe.ouom.neriplayer.kmp.net.httpsUrl
import moe.ouom.neriplayer.kmp.net.int
import moe.ouom.neriplayer.kmp.net.long
import moe.ouom.neriplayer.kmp.net.string

/** 网易云的播客。一档播客当成一张歌单，每一期当成一首歌，字段的取法和安卓的 NeteasePodcastMapping 一致 */
internal class NeteasePodcasts(private val transport: NeteaseTransport) {
    suspend fun recommended(): List<CollectionRef> =
        transport.api("/djradio/recommend/v1").requireNeteaseOk("recommended podcasts").required("djRadios").mapNotNull { it.toPodcast() }

    // 不分类的 `/djradio/hot` 会回参数错误，只有带 v1 的还能用
    suspend fun hot(): List<CollectionRef> =
        transport.api("/djradio/hot/v1", mapOf("limit" to RADIO_PAGE.toString(), "offset" to "0"))
            .requireNeteaseOk("popular podcasts").required("djRadios").mapNotNull { it.toPodcast() }

    /** 播客自己的介绍和第一页节目 */
    suspend fun detail(ref: CollectionRef): CollectionDetail {
        val radio = transport.api("/djradio/get", mapOf("id" to ref.id)).requireNeteaseOk("podcast")["djRadio"]
        val shown = radio.toPodcast() ?: throw NeriException(ErrorKind.BAD_RESPONSE, "netease sent no podcast")
        val programs = programs(ref.id, 0)
        return CollectionDetail(
            ref = shown,
            description = radio.string("desc").orEmpty().trim(),
            songs = programs.songs,
            next = programs.cursor,
            followers = radio.long("subCount") ?: 0L,
            isSubscribed = radio.bool("subed"),
            episodes = programs.episodes
        )
    }

    /** 从新到旧。没有音频的一期放不了，不列出来，翻页要按服务器给的条数算 */
    suspend fun programs(podcastId: String, offset: Int): SearchPage {
        val root = transport.api(
            "/dj/program/byradio", mapOf("radioId" to podcastId, "limit" to PROGRAM_PAGE.toString(), "offset" to offset.toString(), "asc" to "false")
        ).requireNeteaseOk("episodes")
        val rows = root.required("programs")
        val episodes = rows.mapNotNull { row -> row.toEpisode()?.let { it to row } }
        val end = offset + rows.size
        val hasMore = rows.isNotEmpty() && (root.bool("more") || end < (root.int("count") ?: 0))
        return SearchPage(
            songs = episodes.map { it.first },
            hasMore = hasMore,
            cursor = end.toString().takeIf { hasMore },
            episodes = episodes.associate { (song, row) -> song.key to EpisodeFacts(row.long("createTime") ?: 0L, row.long("listenerCount") ?: 0L) }
        )
    }

    /** 当前账号订阅的，新订阅的在前面。[pinned] 之后换过账号时直接失败，免得把两个人的拼在一起 */
    suspend fun subscriptions(pinned: Any? = null): List<CollectionRef> {
        val found = LinkedHashMap<String, CollectionRef>()
        var offset = 0
        repeat(MAX_SUBSCRIPTION_PAGES) {
            val root = transport.weapi("/djradio/get/subed", pinned) {
                put("limit", SUBSCRIPTION_PAGE.toString())
                put("offset", offset.toString())
                put("total", "true")
            }.requireNeteaseOk("subscribed podcasts")
            val rows = root.required("djRadios")
            rows.mapNotNull { it.toPodcast() }.forEach { found.getOrPut(it.key) { it } }
            offset += rows.size
            if (rows.isEmpty() || !root.bool("hasMore")) return found.values.toList()
        }
        return found.values.toList()
    }

    /** [pinned] 之后换过账号时直接失败，免得改到另一个账号的订阅 */
    suspend fun setSubscribed(podcastId: String, isOn: Boolean, pinned: Any?) {
        val answer = transport.weapi(if (isOn) "/djradio/sub" else "/djradio/unsub", pinned) { put("id", podcastId) }.requireNeteaseOk("podcast subscription")
        // 没说成功就不能当成改好了
        if (answer.int("code") != 200) throw NeriException(ErrorKind.BAD_RESPONSE, "netease did not confirm the podcast subscription")
    }

    private fun JsonElement?.toEpisode(): Song? {
        val song = this["mainSong"]
        val id = song.long("id")?.takeIf { it > 0 } ?: long("mainTrackId")?.takeIf { it > 0 } ?: return null
        val title = (string("name")?.ifBlank { null } ?: song.string("name"))?.trim()?.ifEmpty { null } ?: return null
        val radio = this["radio"].string("name")?.ifBlank { null } ?: this["dj"].string("nickname").orEmpty()
        return Song(
            platform = Platform.NETEASE, id = id.toString(), title = title, artist = radio, album = radio,
            durationMs = long("duration")?.takeIf { it > 0 } ?: song.long("duration") ?: 0L, coverUrl = httpsUrl(string("coverUrl"))
        )
    }

    /** 该有的列表没了，是平台的回答变了样，不能当成没有内容 */
    private fun JsonElement?.required(key: String): List<JsonElement> =
        this[key] as? JsonArray ?: throw NeriException(ErrorKind.BAD_RESPONSE, "netease podcast answer has no $key")

    private companion object {
        const val RADIO_PAGE = 30
        const val PROGRAM_PAGE = 100
        const val SUBSCRIPTION_PAGE = 100
        const val MAX_SUBSCRIPTION_PAGES = 20
    }
}

internal fun JsonElement?.toPodcast(): CollectionRef? {
    val id = long("id")?.takeIf { it > 0 } ?: return null
    return CollectionRef(
        platform = Platform.NETEASE,
        kind = CollectionKind.PODCAST,
        id = id.toString(),
        title = string("name")?.trim()?.ifEmpty { null } ?: return null,
        subtitle = (this["dj"].string("nickname")?.ifBlank { null } ?: string("category")).orEmpty(),
        coverUrl = httpsUrl(string("picUrl")),
        trackCount = int("programCount") ?: 0,
        playCount = long("playCount") ?: 0L
    )
}
