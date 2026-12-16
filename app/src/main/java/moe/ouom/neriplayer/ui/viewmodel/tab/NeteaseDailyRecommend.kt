package moe.ouom.neriplayer.ui.viewmodel.tab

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
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the GNU
 * General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this software.  If not, see <https://www.gnu.org/licenses/>.
 *
 * File: moe.ouom.neriplayer.ui.viewmodel.tab/NeteaseDailyRecommend
 * Created: 2026/12/16
 */

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient
import moe.ouom.neriplayer.platform.netease.recommend.getDailyRecommendHistoryDates
import moe.ouom.neriplayer.platform.netease.recommend.getDailyRecommendHistorySongs
import org.json.JSONObject

/** 一天的日推：歌曲和每首歌的推荐理由（没有理由的歌不在表里） */
internal data class NeteaseDailyRecommendPage(
    val songs: List<SongItem>,
    val reasons: Map<Long, String> = emptyMap()
)

/**
 * 取出日推里每首歌的推荐理由。
 *
 * 理由有两处来源：`data.recommendReasons` 按 `songId` 给出，部分账号只在歌曲对象上带
 * `reason` / `recommendReason`。前者优先，后者补缺。
 */
internal fun parseNeteaseDailyRecommendReasons(raw: String): Map<Long, String> {
    val data = JSONObject(raw).optJSONObject("data") ?: return emptyMap()
    val reasons = LinkedHashMap<Long, String>()
    data.optJSONArray("recommendReasons")?.let { array ->
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: continue
            putDailyReason(reasons, item.optLong("songId", 0L), item.optString("reason", ""))
        }
    }
    val songs = data.optJSONArray("dailySongs") ?: data.optJSONArray("songs")
    if (songs != null) {
        for (index in 0 until songs.length()) {
            val song = songs.optJSONObject(index) ?: continue
            val reason = song.optString("reason", "").ifBlank { song.optString("recommendReason", "") }
            putDailyReason(reasons, song.optLong("id", 0L), reason)
        }
    }
    return reasons
}

private fun putDailyReason(target: MutableMap<Long, String>, songId: Long, reason: String) {
    val text = reason.trim()
    // org.json 把 JSON null 读成字符串 "null"
    if (songId <= 0L || text.isEmpty() || text == "null" || songId in target) return
    target[songId] = text
}

/**
 * 历史日推的可选日期，新的在前。
 *
 * 非会员账号这个接口不回 200，这里当作「没有历史」而不是错误：入口直接不显示。
 */
internal fun parseNeteaseDailyHistoryDates(raw: String): List<String> {
    val root = JSONObject(raw)
    if (root.optInt("code", -1) != 200) return emptyList()
    val dates = root.optJSONObject("data")?.optJSONArray("dates") ?: return emptyList()
    return buildList(dates.length()) {
        for (index in 0 until dates.length()) {
            dates.optString(index, "").trim().takeIf(NeteaseDailyDatePattern::matches)?.let(::add)
        }
    }.distinct().sortedDescending()
}

private val NeteaseDailyDatePattern = Regex("""\d{4}-\d{2}-\d{2}""")

/** 日推二级页的数据来源：今天的日推、历史日期、某一天的历史日推 */
internal interface NeteaseDailyRecommendPages {
    suspend fun loadToday(): NeteaseDailyRecommendPage
    suspend fun loadHistoryDates(): List<String>
    suspend fun loadHistory(date: String): NeteaseDailyRecommendPage
}

internal class NeteaseDailyRecommendLoader(
    private val client: NeteaseClient = AppContainer.neteaseClient
) : NeteaseDailyRecommendPages {
    override suspend fun loadToday(): NeteaseDailyRecommendPage = withContext(Dispatchers.IO) {
        parsePage(client.getDailyRecommendedSongs(afresh = true))
    }

    override suspend fun loadHistoryDates(): List<String> = withContext(Dispatchers.IO) {
        parseNeteaseDailyHistoryDates(client.getDailyRecommendHistoryDates())
    }

    override suspend fun loadHistory(date: String): NeteaseDailyRecommendPage = withContext(Dispatchers.IO) {
        parsePage(client.getDailyRecommendHistorySongs(date))
    }

    private fun parsePage(raw: String) = NeteaseDailyRecommendPage(
        songs = parseNeteaseHomeSongs(raw),
        reasons = parseNeteaseDailyRecommendReasons(raw)
    )
}
