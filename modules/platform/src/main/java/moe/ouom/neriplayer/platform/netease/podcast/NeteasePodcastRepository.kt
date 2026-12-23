package moe.ouom.neriplayer.platform.netease.podcast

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

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastCategory
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastPage
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastProgram
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastRadio
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient
import moe.ouom.neriplayer.platform.netease.mapping.NeteasePodcastMapping
import org.json.JSONObject

private const val TAG = "NERI-NeteasePodcast"

/** 网易云播客数据仓库：统一封装请求、解析与登录态约定。 */
class NeteasePodcastRepository(
    private val client: NeteaseClient
) {
    fun isLoggedIn(): Boolean = client.hasLogin()

    suspend fun categories(): List<NeteasePodcastCategory> = withContext(Dispatchers.IO) {
        NeteasePodcastMapping.parseCategories(client.getPodcastCategories())
    }

    suspend fun recommended(): List<NeteasePodcastRadio> = withContext(Dispatchers.IO) {
        NeteasePodcastMapping.parseRadioPage(client.getRecommendedPodcasts()).items
    }

    suspend fun hot(
        category: String? = null,
        offset: Int = 0,
        limit: Int = 30
    ): NeteasePodcastPage<NeteasePodcastRadio> = withContext(Dispatchers.IO) {
        val raw = client.getHotPodcasts(category = category, limit = limit, offset = offset)
        NeteasePodcastMapping.parseRadioPage(raw, offset)
    }

    suspend fun radioDetail(radioId: Long): NeteasePodcastRadio? = withContext(Dispatchers.IO) {
        NeteasePodcastMapping.parseRadioDetail(client.getPodcastRadioDetail(radioId))
    }

    suspend fun programs(
        radioId: Long,
        offset: Int = 0,
        limit: Int = 30,
        asc: Boolean = false
    ): NeteasePodcastPage<NeteasePodcastProgram> = withContext(Dispatchers.IO) {
        val raw = client.getPodcastProgramsCancellable(radioId, limit, offset, asc)
        NeteasePodcastMapping.parseProgramPage(raw, offset)
    }

    suspend fun programDetail(programId: Long): NeteasePodcastProgram? = withContext(Dispatchers.IO) {
        NeteasePodcastMapping.parseProgramDetail(client.getPodcastProgramDetail(programId))
    }

    /** 订阅列表需要登录；未登录或会话失效返回空页。 */
    suspend fun subscribed(
        offset: Int = 0,
        limit: Int = 30
    ): NeteasePodcastPage<NeteasePodcastRadio> {
        if (!client.hasLogin()) return NeteasePodcastPage()
        return withContext(Dispatchers.IO) {
            val raw = client.getSubscribedPodcastsCancellable(offset, limit)
            val code = runCatching { JSONObject(raw).optInt("code", -1) }.getOrDefault(-1)
            if (code == 301) {
                NPLogger.w(TAG, "subscribed podcasts requires a valid session")
                return@withContext NeteasePodcastPage()
            }
            NeteasePodcastMapping.parseRadioPage(raw, offset)
        }
    }

    /** 订阅 / 取消订阅，返回是否成功。 */
    suspend fun setSubscribed(radioId: Long, subscribed: Boolean): Boolean {
        if (!client.hasLogin()) return false
        return withContext(Dispatchers.IO) {
            val raw = client.setPodcastSubscribedCancellable(radioId, subscribed)
            runCatching { JSONObject(raw).optInt("code", -1) == 200 }
                .getOrDefault(false)
                .also { success ->
                    if (!success) NPLogger.w(TAG, "setSubscribed($radioId, $subscribed) rejected")
                }
        }
    }

    /** 搜索播客电台（type=1009）。 */
    suspend fun searchRadios(
        keyword: String,
        offset: Int = 0,
        limit: Int = 30
    ): NeteasePodcastPage<NeteasePodcastRadio> = withContext(Dispatchers.IO) {
        val raw = client.searchPodcastsCancellable(keyword, limit, offset, type = 1009)
        NeteasePodcastMapping.parseRadioPage(raw, offset)
    }

    /** 搜索播客单集（type=1008）。 */
    suspend fun searchPrograms(
        keyword: String,
        offset: Int = 0,
        limit: Int = 30
    ): NeteasePodcastPage<NeteasePodcastProgram> = withContext(Dispatchers.IO) {
        val raw = client.searchPodcastsCancellable(keyword, limit, offset, type = 1008)
        NeteasePodcastMapping.parseProgramPage(raw, offset)
    }
}
