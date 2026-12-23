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

import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastCategory
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastPage
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastProgram
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastRadio
import org.json.JSONArray
import org.json.JSONObject

/** 网易云播客（djradio）各接口响应解析。字段口径经匿名接口实测确认。 */
object NeteasePodcastMapping {

    fun parseCategories(raw: String): List<NeteasePodcastCategory> {
        val root = safeRoot(raw) ?: return emptyList()
        return root.optJSONArray("categories").mapObjects { item ->
            val id = item.optLong("id", 0L)
            val name = item.stringOrNull("name") ?: return@mapObjects null
            if (id <= 0L) return@mapObjects null
            NeteasePodcastCategory(
                id = id,
                name = name,
                coverUrl = httpsUrl(item.stringOrNull("pic96x96Url") ?: item.stringOrNull("pic56x56Url"))
            )
        }
    }

    /** 推荐 / 分类热门 / 订阅电台 / 搜索电台列表通用解析。 */
    fun parseRadioPage(raw: String, offset: Int = 0): NeteasePodcastPage<NeteasePodcastRadio> {
        val root = safeRoot(raw) ?: return NeteasePodcastPage()
        val container = root.optJSONObject("result") ?: root
        val items = container.optJSONArray("djRadios").mapObjects(::parseRadio)
        val hasMore = resolveHasMore(container, offset, items.size)
        return NeteasePodcastPage(items = items, hasMore = hasMore && items.isNotEmpty())
    }

    /** 列表接口必须返回成功业务码和 djRadios 数组，避免把错误响应当成空列表。 */
    fun parseValidatedRadioPage(raw: String, offset: Int = 0): NeteasePodcastPage<NeteasePodcastRadio> {
        val root = JSONObject(raw)
        val code = root.optInt("code", -1)
        if (code != 200) {
            throw org.json.JSONException("podcast radios failed: code=$code")
        }
        val container = root.optJSONObject("result") ?: root
        if (container.optJSONArray("djRadios") == null) {
            throw org.json.JSONException("podcast radios response is missing djRadios")
        }
        return parseRadioPage(raw, offset)
    }

    fun parseRadioDetail(raw: String): NeteasePodcastRadio? {
        val root = safeRoot(raw) ?: return null
        return root.optJSONObject("djRadio")?.let(::parseRadio)
    }

    fun parseProgramPage(raw: String, offset: Int = 0): NeteasePodcastPage<NeteasePodcastProgram> {
        val root = safeRoot(raw) ?: return NeteasePodcastPage()
        val container = root.optJSONObject("result") ?: root
        val items = container.optJSONArray("programs").mapObjects(::parseProgram)
        val hasMore = resolveHasMore(container, offset, items.size)
        return NeteasePodcastPage(items = items, hasMore = hasMore && items.isNotEmpty())
    }

    fun parseProgramDetail(raw: String): NeteasePodcastProgram? {
        val root = safeRoot(raw) ?: return null
        return root.optJSONObject("program")?.let(::parseProgram)
    }

    private fun safeRoot(raw: String): JSONObject? = runCatching { JSONObject(raw) }.getOrNull()

    private fun resolveHasMore(root: JSONObject, offset: Int, consumed: Int): Boolean = when {
        root.has("hasMore") -> root.optBoolean("hasMore", false)
        root.has("more") -> root.optBoolean("more", false)
        root.has("count") -> offset + consumed < root.optInt("count", 0)
        else -> false
    }

    private inline fun <T> JSONArray?.mapObjects(transform: (JSONObject) -> T?): List<T> {
        if (this == null) return emptyList()
        val result = ArrayList<T>()
        for (index in 0 until length()) {
            val item = optJSONObject(index) ?: continue
            transform(item)?.let(result::add)
        }
        return result
    }

    private fun parseRadio(item: JSONObject): NeteasePodcastRadio? {
        val id = item.optLong("id", 0L)
        val name = item.stringOrNull("name") ?: return null
        if (id <= 0L) return null
        val dj = item.optJSONObject("dj")
        return NeteasePodcastRadio(
            id = id,
            name = name,
            coverUrl = httpsUrl(item.stringOrNull("picUrl")),
            creatorName = dj?.stringOrNull("nickname").orEmpty(),
            description = item.stringOrNull("desc") ?: item.stringOrNull("rcmdtext"),
            category = item.stringOrNull("category"),
            programCount = item.optInt("programCount", 0),
            subCount = item.optLong("subCount", 0L),
            playCount = item.optLong("playCount", 0L),
            rcmdText = item.stringOrNull("rcmdtext")
        )
    }

    private fun parseProgram(item: JSONObject): NeteasePodcastProgram? {
        val id = item.optLong("id", 0L)
        val mainSong = item.optJSONObject("mainSong")
        val songId = mainSong?.optLong("id", 0L) ?: item.optLong("mainTrackId", 0L)
        val name = item.stringOrNull("name") ?: mainSong?.stringOrNull("name") ?: return null
        if (id <= 0L) return null
        val radio = item.optJSONObject("radio")
        val dj = item.optJSONObject("dj")
        return NeteasePodcastProgram(
            id = id,
            songId = songId,
            name = name,
            radioName = radio?.stringOrNull("name") ?: dj?.stringOrNull("nickname").orEmpty(),
            coverUrl = httpsUrl(
                item.stringOrNull("coverUrl") ?: mainSong?.optJSONObject("album")?.stringOrNull("picUrl")
            ),
            description = item.stringOrNull("description") ?: item.stringOrNull("programDesc"),
            durationMs = parseDurationMs(item, mainSong),
            publishTimeMs = parsePublishTimeMs(item),
            listenerCount = item.optLong("listenerCount", 0L),
            commentCount = item.optLong("commentCount", 0L),
            albumId = mainSong?.optJSONObject("album")?.optLong("id", 0L)
                ?: mainSong?.optJSONObject("al")?.optLong("id", 0L) ?: 0L,
            radioId = radio?.optLong("id", 0L) ?: 0L
        )
    }

    private fun parseDurationMs(item: JSONObject, mainSong: JSONObject?): Long {
        val programDuration = item.optLong("duration", 0L)
        if (programDuration > 0L) return programDuration
        return mainSong?.optLong("duration", 0L) ?: mainSong?.optLong("dt", 0L) ?: 0L
    }

    /** 接口里的 createTime 是 Unix 秒，UI 展示统一用毫秒。 */
    private fun parsePublishTimeMs(item: JSONObject): Long {
        val seconds = item.optLong("createTime", 0L)
        return if (seconds > 0L) seconds * 1000L else 0L
    }

    private fun httpsUrl(raw: String?): String? {
        val value = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return value.replaceFirst(Regex("^http://"), "https://")
    }

    /** Android 的 optString 会把 JSON null 变成 "null"，这里只接受真正的字符串。 */
    private fun JSONObject.stringOrNull(key: String): String? {
        if (isNull(key)) return null
        val value = opt(key) as? String ?: return null
        return value.trim().ifBlank { null }
    }
}
