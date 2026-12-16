package moe.ouom.neriplayer.platform.netease.recommend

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
 * File: moe.ouom.neriplayer.platform.netease.recommend/NeteaseRecommendApi
 * Created: 2026/12/16
 */

import java.io.IOException
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient

/** 私人漫游单次请求的歌曲数；服务端可能给得更少，未登录时实测每次只回 1 首 */
const val NETEASE_ROAMING_BATCH_SIZE = 3

/**
 * 历史日推可选的日期列表（`yyyy-MM-dd`）。
 *
 * NeteaseCloudMusicApi 的文档说这是黑胶会员功能；拿不到日期时返回空 `dates`，调用方据此隐藏入口，不当作错误。
 */
@Throws(IOException::class)
fun NeteaseClient.getDailyRecommendHistoryDates(): String =
    callWeApi("/discovery/recommend/songs/history/recent", emptyMap())

/** 某一天的历史日推，[date] 必须来自 [getDailyRecommendHistoryDates] */
@Throws(IOException::class)
fun NeteaseClient.getDailyRecommendHistorySongs(date: String): String =
    callWeApi("/discovery/recommend/songs/history/detail", buildMap<String, Any> { put("date", date) })

/**
 * 私人漫游：按 [mode] / [subMode] 取下一批歌。
 *
 * 与经典私人 FM 是同一个接口，多了模式参数。带模式的请求走 eapi，做法参考 NeteaseCloudMusicApi 的 personal_fm_mode。
 * 服务端按账号记录漫游进度，每调用一次就往后推进一批。
 */
@Throws(IOException::class)
fun NeteaseClient.getRoamingSongs(
    mode: NeteaseRoamingMode,
    limit: Int = NETEASE_ROAMING_BATCH_SIZE
): String {
    val params = buildMap<String, Any> {
        put("mode", mode.mode)
        mode.subMode?.let { put("subMode", it) }
        put("limit", limit.toString())
    }
    return callEApi("/v1/radio/get", params, retryHttp1OnStreamReset = true)
}
