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
import moe.ouom.neriplayer.platform.netease.api.client.neteaseApiFailureOrNull
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** 首页卡片和详情页顶部都够用 */
private const val PODCAST_RADIO_COVER_SIZE = 600
private const val PODCAST_COVER_SIZE = 300
private const val PODCAST_LARGE_COVER_SIZE = 1024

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

    fun requireSuccess(raw: String) {
        root(raw)
    }

    private fun root(raw: String): JSONObject = JSONObject(raw).also { root -> neteaseApiFailureOrNull(root)?.let { throw it } }

    private fun radio(item: JSONObject): NeteasePodcastRadio? {
        val id = item.positiveLong("id") ?: return null
        return NeteasePodcastRadio(
            id = id,
            name = item.text("name") ?: return null,
            coverUrl = item.text("picUrl")?.let { withNeteaseImageSize(https(it), PODCAST_RADIO_COVER_SIZE) },
            creatorName = item.optJSONObject("dj")?.text("nickname").orEmpty(),
            // 列表接口和详情接口里这个字段的大小写不一样
            description = item.text("desc") ?: item.text("rcmdText") ?: item.text("rcmdtext").orEmpty(),
            category = item.text("category").orEmpty(),
            programCount = item.optInt("programCount", 0).coerceAtLeast(0),
            subCount = item.optLong("subCount", 0L).coerceAtLeast(0L),
            subscribed = item.optBoolean("subed", false)
        )
    }

    /** 没有音频的一期放不了，也就不列出来 */
    private fun program(item: JSONObject): NeteasePodcastProgram? {
        val song = item.optJSONObject("mainSong")
        val songId = song?.positiveLong("id") ?: item.positiveLong("mainTrackId") ?: return null
        return NeteasePodcastProgram(
            id = item.positiveLong("id") ?: return null,
            songId = songId,
            name = item.text("name") ?: song?.text("name") ?: return null,
            radioName = item.optJSONObject("radio")?.text("name") ?: item.optJSONObject("dj")?.text("nickname").orEmpty(),
            coverUrl = item.text("coverUrl")?.let(::https),
            durationMs = item.positiveLong("duration") ?: song?.positiveLong("duration") ?: 0L,
            publishTimeMs = item.positiveLong("createTime") ?: 0L,
            listenerCount = item.optLong("listenerCount", 0L).coerceAtLeast(0L)
        )
    }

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

    private fun https(url: String): String = if (url.startsWith("http://")) "https://" + url.removePrefix("http://") else url
}

/** 播客单集和网易云的歌走同一条播放、下载和统计的路 */
fun NeteasePodcastProgram.toSongItem(): SongItem = SongItem(
    id = songId,
    name = name,
    artist = radioName,
    album = SongSourceTags.NETEASE + radioName,
    albumId = 0L,
    durationMs = durationMs,
    coverUrl = coverUrl?.let { withNeteaseImageSize(it, PODCAST_COVER_SIZE) },
    originalCoverUrl = coverUrl?.let { withNeteaseImageSize(it, PODCAST_LARGE_COVER_SIZE) },
    channelId = ListenTogetherChannels.NETEASE,
    audioId = songId.toString()
)
