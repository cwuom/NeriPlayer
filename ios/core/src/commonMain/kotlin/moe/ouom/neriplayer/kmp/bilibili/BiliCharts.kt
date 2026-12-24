package moe.ouom.neriplayer.kmp.bilibili

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import moe.ouom.neriplayer.kmp.model.ArtistRef
import moe.ouom.neriplayer.kmp.model.CollectionDetail
import moe.ouom.neriplayer.kmp.model.CollectionKind
import moe.ouom.neriplayer.kmp.model.CollectionRef
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.appendQuery
import moe.ouom.neriplayer.kmp.net.get
import moe.ouom.neriplayer.kmp.net.httpsUrl
import moe.ouom.neriplayer.kmp.net.int
import moe.ouom.neriplayer.kmp.net.list
import moe.ouom.neriplayer.kmp.net.long
import moe.ouom.neriplayer.kmp.net.string
import moe.ouom.neriplayer.kmp.netease.runCatchingApi

/** B 站的版权音乐榜，每周一期 */
internal class BiliCharts(private val api: BiliApi) {
    /** 首页卡片，连同前三名；取不到的那张不显示 */
    suspend fun all(): List<CollectionRef> = coroutineScope {
        listOf(HOT, ORIGINAL).map { chart -> async { runCatchingApi { detail(chart).ref } } }.awaitAll().filterNotNull()
    }

    suspend fun detail(chart: CollectionRef): CollectionDetail {
        val issue = latest(chart.id) ?: return CollectionDetail(chart)
        val rows = api.get(appendQuery("$BASE/music_list", mapOf("list_id" to issue.id.toString())))
            .requireBiliOk("music chart")["data"].list("list")
        val songs = rows.mapNotNull { it.toSong() }.distinctBy { it.key }
        return CollectionDetail(
            chart.copy(
                coverUrl = songs.firstOrNull()?.coverUrl, trackCount = songs.size, subtitle = issue.number.takeIf { it > 0 }?.toString().orEmpty(),
                highlights = songs.take(3).map { "${it.title} - ${it.artist}" }
            ),
            songs = songs
        )
    }

    private class Issue(val id: Long, val number: Int, val time: Long)

    /** 期数按年份分组返回，挑发布时间最晚的 */
    private suspend fun latest(type: String): Issue? {
        val years = api.get(appendQuery("$BASE/all_period", mapOf("list_type" to type))).requireBiliOk("music chart issues")["data"]["list"] as? JsonObject
        return years.orEmpty().keys.flatMap { years.list(it) }.mapNotNull { item ->
            Issue(item.long("ID")?.takeIf { it > 0 } ?: return@mapNotNull null, item.int("priod") ?: 0, item.long("publish_time") ?: 0L)
        }.maxByOrNull { it.time }
    }

    /** 优先放官方 MV，没有就放榜单关联的投稿 */
    private fun JsonElement.toSong(): Song? {
        val official = string("mv_bvid")?.trim()?.ifEmpty { null }
        val upload = string("creation_bvid")?.trim()?.ifEmpty { null } ?: long("creation_aid")?.takeIf { it > 0 }?.let(BiliVideoId::fromAid)
        val uploader = plainText(string("creation_nickname"))
        val singer = string("singer")?.trim().orEmpty().ifEmpty { uploader }
        return Song(
            platform = Platform.BILIBILI,
            id = official ?: upload ?: return null,
            title = plainText(string("music_title")).ifEmpty { plainText(string("creation_title")) }.ifEmpty { return null },
            artist = singer,
            artists = if (official == null) listOf(ArtistRef((long("creation_up") ?: 0L).toString(), singer)) else emptyList(),
            durationMs = if (official == null) (long("creation_duration") ?: 0L) * 1000L else 0L,
            coverUrl = httpsUrl(string("mv_cover")) ?: httpsUrl(string("creation_cover"))
        )
    }

    companion object {
        private const val BASE = "https://api.bilibili.com/x/copyright-music-publicity/toplist"
        val HOT = CollectionRef(Platform.BILIBILI, CollectionKind.CHART, "1", "热门榜")
        val ORIGINAL = CollectionRef(Platform.BILIBILI, CollectionKind.CHART, "2", "原创榜")
    }
}
