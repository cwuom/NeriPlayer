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

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastCategory
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastPage
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastProgram
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastRadio
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient
import moe.ouom.neriplayer.platform.netease.mapping.NeteasePodcastMapping
import org.json.JSONObject
import java.io.IOException

private const val TAG = "NERI-NeteasePodcast"

/** 网易云播客数据仓库：统一封装请求、解析与登录态约定。 */
class NeteasePodcastRepository(
    private val client: NeteaseClient
) {
    private val _subscriptionChanges = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val subscriptionChanges: SharedFlow<Unit> = _subscriptionChanges.asSharedFlow()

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
        val root = JSONObject(raw)
        val code = root.optInt("code", -1)
        if (code != 200) {
            throw IOException("podcast programs failed: code=$code")
        }
        val container = root.optJSONObject("result") ?: root
        if (container.optJSONArray("programs") == null) {
            throw IOException("podcast programs response is missing programs")
        }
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
            val root = JSONObject(raw)
            val code = root.optInt("code", -1)
            if (code != 200) {
                throw IOException("subscribed podcasts failed: code=$code")
            }
            val container = root.optJSONObject("result") ?: root
            if (container.optJSONArray("djRadios") == null) {
                throw IOException("subscribed podcasts response is missing djRadios")
            }
            NeteasePodcastMapping.parseRadioPage(raw, offset)
        }
    }

    /** 加载完整订阅列表，避免默认第一页截断媒体库内容。 */
    suspend fun subscribedAll(limit: Int = 100): List<NeteasePodcastRadio> {
        val radios = mutableListOf<NeteasePodcastRadio>()
        var offset = 0
        while (true) {
            val page = subscribed(offset = offset, limit = limit)
            if (page.items.isEmpty()) break
            radios.addAll(page.items)
            if (!page.hasMore) break
            offset += page.items.size
        }
        return radios.distinctBy { it.id }
    }

    /** 订阅 / 取消订阅，返回是否成功；网络异常按失败处理并通知界面回滚。 */
    suspend fun setSubscribed(radioId: Long, subscribed: Boolean): Boolean {
        if (!client.hasLogin()) return false
        val success = withContext(Dispatchers.IO) {
            try {
                val raw = client.setPodcastSubscribedCancellable(radioId, subscribed)
                JSONObject(raw).optInt("code", -1) == 200
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                NPLogger.w(TAG, "setSubscribed($radioId, $subscribed) failed", error)
                false
            }
        }
        if (!success) {
            NPLogger.w(TAG, "setSubscribed($radioId, $subscribed) rejected")
        } else {
            _subscriptionChanges.emit(Unit)
        }
        return success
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
