package moe.ouom.neriplayer.platform.netease.mapping

/*
 * NeriPlayer - A unified Android player for streaming music and videos from multiple online platforms.
 * Copyright (C) 2025-2025 NeriPlayer developers
 * https://github.com/cwuom/NeriPlayer
 *
 * This software is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 3 of the License, or
 * (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this software.
 * If not, see <https://www.gnu.org/licenses/>.
 */

import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.SongSourceTags
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherChannels
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastCategory
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastPage
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastProgram
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastRadio
import moe.ouom.neriplayer.data.model.netease.podcast.NETEASE_PODCAST_ALBUM_ID
import moe.ouom.neriplayer.data.model.netease.podcast.neteasePodcastNameOrNull
import moe.ouom.neriplayer.platform.netease.api.client.neteaseApiFailureOrNull
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** 首页卡片和详情页顶部都够用 */
private const val PODCAST_RADIO_COVER_SIZE = 600
private const val PODCAST_COVER_SIZE = 300
private const val PODCAST_LARGE_COVER_SIZE = 1024

/** 歌曲详情里的主播。[userId] 是 0 时是普通歌曲。[episodeNumber] 是上传时的期数，不是每个主播都有 */
internal data class NeteasePodcastHost(val userId: Long, val episodeNumber: Int? = null)

/** 播客各接口响应的解析。业务码不是 200 或缺了该有的列表时抛出，不当成没有内容 */
object NeteasePodcastMapping {

    fun categories(raw: String): List<NeteasePodcastCategory> = root(raw).list("categories").mapObjects { item ->
        val name = item.text("name") ?: return@mapObjects null
        item.positiveLong("id")?.let { NeteasePodcastCategory(it, name) }
    }

    /** 推荐、热门、订阅和搜索的电台列表 */
    fun radios(raw: String, offset: Int = 0): NeteasePodcastPage<NeteasePodcastRadio> {
        val root = root(raw)
        // 搜索没有结果时 result 是空对象
        val result = root.optJSONObject("result")
        val container = result ?: root
        val entries = if (result != null) result.optJSONArray("djRadios") ?: JSONArray() else root.list("djRadios")
        return NeteasePodcastPage(entries.mapObjects(::radio), container.hasMore(offset + entries.length(), "djRadiosCount"))
    }

    fun radioDetail(raw: String): NeteasePodcastRadio =
        root(raw).optJSONObject("djRadio")?.let(::radio) ?: throw JSONException("NetEase podcast detail is empty")

    fun programs(raw: String, offset: Int = 0): NeteasePodcastPage<NeteasePodcastProgram> {
        val root = root(raw)
        val entries = root.list("programs")
        return NeteasePodcastPage(entries.mapObjects(::program), root.hasMore(offset + entries.length(), "count"))
    }

    /** 搜索单集，每条结果的 baseInfo 就是完整的一期 */
    fun searchedPrograms(raw: String): NeteasePodcastPage<NeteasePodcastProgram> {
        val data = root(raw).optJSONObject("data") ?: return NeteasePodcastPage()
        val programs = (data.optJSONArray("resources") ?: JSONArray()).mapObjects { it.optJSONObject("baseInfo")?.let(::program) }
        return NeteasePodcastPage(programs, data.optBoolean("hasMore", false))
    }

    /** 详情里没有这首歌或者没写主播时为 null，这时说不准是不是播客 */
    internal fun songHost(raw: String, songId: Long): NeteasePodcastHost? = root(raw).list("songs").mapObjects { song ->
        (song.opt("djId") as? Number)?.takeIf { song.optLong("id") == songId }?.let { NeteasePodcastHost(it.toLong(), episodeNumber(song)) }
    }.firstOrNull()

    /** 单集的专辑名像“[DJ节目]某某的DJ节目 第3108期” */
    private fun episodeNumber(song: JSONObject): Int? =
        song.nestedText("al", "name").substringAfterLast("第", "").removeSuffix("期").toIntOrNull()

    fun requireSuccess(raw: String) {
        root(raw)
    }

    private fun root(raw: String): JSONObject = JSONObject(raw).also { root -> neteaseApiFailureOrNull(root)?.let { throw it } }

    private fun radio(item: JSONObject): NeteasePodcastRadio? {
        val id = item.positiveLong("id") ?: return null
        return NeteasePodcastRadio(
            id = id,
            name = item.text("name") ?: return null,
            coverUrl = item.image("picUrl")?.let { withNeteaseImageSize(it, PODCAST_RADIO_COVER_SIZE) },
            creatorName = item.nestedText("dj", "nickname"),
            // 列表接口和详情接口里这个字段的大小写不一样
            description = item.textOrEmpty("desc", "rcmdText", "rcmdtext"),
            category = item.textOrEmpty("category"),
            programCount = item.count("programCount").toInt(),
            subCount = item.count("subCount"),
            subscribed = item.optBoolean("subed", false)
        )
    }

    /** 没有音频的一期放不了，也就不列出来 */
    private fun program(item: JSONObject): NeteasePodcastProgram? {
        val song = item.optJSONObject("mainSong") ?: JSONObject()
        val id = item.positiveLong("id") ?: return null
        val songId = songId(item, song) ?: return null
        val name = title(item, song) ?: return null
        return NeteasePodcastProgram(
            id = id,
            songId = songId,
            name = name,
            radioName = radioName(item),
            coverUrl = item.image("coverUrl"),
            durationMs = duration(item, song),
            publishTimeMs = item.count("createTime"),
            listenerCount = item.count("listenerCount")
        )
    }

    private fun songId(item: JSONObject, song: JSONObject): Long? = song.positiveLong("id") ?: item.positiveLong("mainTrackId")

    private fun title(item: JSONObject, song: JSONObject): String? = item.text("name") ?: song.text("name")

    private fun radioName(item: JSONObject): String = item.nestedText("radio", "name").ifEmpty { item.nestedText("dj", "nickname") }

    private fun duration(item: JSONObject, song: JSONObject): Long = item.positiveLong("duration") ?: song.count("duration")

    private fun JSONObject.hasMore(consumed: Int, countKey: String): Boolean = when {
        has("hasMore") -> optBoolean("hasMore", false)
        has("more") -> optBoolean("more", false)
        else -> consumed < optInt(countKey, 0)
    }

    private fun JSONObject.list(key: String): JSONArray =
        optJSONArray(key) ?: throw JSONException("NetEase podcast response has no $key")

    private inline fun <T> JSONArray.mapObjects(transform: (JSONObject) -> T?): List<T> {
        val items = ArrayList<T>(length())
        for (index in 0 until length()) optJSONObject(index)?.let(transform)?.let(items::add)
        return items
    }

    private fun JSONObject.positiveLong(key: String): Long? = optLong(key, 0L).takeIf { it > 0L }

    /** Android 的 optString 会把 JSON null 变成 "null"，这里只接受真正的字符串 */
    private fun JSONObject.text(key: String): String? = (opt(key) as? String)?.trim()?.ifBlank { null }

    /** 按顺序取第一个有内容的 */
    private fun JSONObject.textOrEmpty(vararg keys: String): String {
        for (key in keys) text(key)?.let { return it }
        return ""
    }

    private fun JSONObject.nestedText(parent: String, key: String): String = optJSONObject(parent)?.textOrEmpty(key).orEmpty()

    private fun JSONObject.count(key: String): Long = optLong(key, 0L).coerceAtLeast(0L)

    private fun JSONObject.image(key: String): String? = text(key)?.let(::https)

    private fun https(url: String): String = if (url.startsWith("http://")) "https://" + url.removePrefix("http://") else url
}

/** 播客单集和网易云的歌走同一条播放、下载和统计的路。[albumId] 写播客标记，名字只用于展示和兼容旧记录 */
fun NeteasePodcastProgram.toSongItem(): SongItem = SongItem(
    id = songId,
    name = name,
    artist = radioName,
    album = SongSourceTags.NETEASE + radioName,
    albumId = NETEASE_PODCAST_ALBUM_ID,
    durationMs = durationMs,
    coverUrl = coverUrl?.let { withNeteaseImageSize(it, PODCAST_COVER_SIZE) },
    originalCoverUrl = coverUrl?.let { withNeteaseImageSize(it, PODCAST_LARGE_COVER_SIZE) },
    channelId = ListenTogetherChannels.NETEASE,
    audioId = songId.toString()
)
