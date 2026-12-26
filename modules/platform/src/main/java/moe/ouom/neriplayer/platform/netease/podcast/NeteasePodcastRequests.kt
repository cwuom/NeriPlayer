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
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the GNU
 * General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this software.  If not, see <https://www.gnu.org/licenses/>.
 *
 * File: moe.ouom.neriplayer.platform.netease.podcast/NeteasePodcastRequests
 * Created: 2026/12/25
 */

import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient
import moe.ouom.neriplayer.data.model.netease.crypto.CryptoMode

private const val PODCAST_API = "https://music.163.com/api"
private const val SEARCH_TYPE_RADIO = 1009

/** 播客用到的网络请求，返回原始响应。都在调用方的线程上执行，测试里换成假的 */
interface NeteasePodcastRequests {
    /** 登录身份的指纹，没登录时为 null，换了账号就不同 */
    val account: String?

    fun categories(): String
    fun recommended(): String
    fun hot(categoryId: Long?, limit: Int, offset: Int): String
    fun radio(radioId: Long): String
    fun programs(radioId: Long, limit: Int, offset: Int, oldestFirst: Boolean): String
    suspend fun searchRadios(keyword: String, limit: Int): String
    fun searchPrograms(keyword: String, limit: Int): String
    suspend fun subscriptions(limit: Int, offset: Int): String
    fun setSubscribed(radioId: Long, subscribed: Boolean): String
}

/** 除了订阅都不需要登录 */
class NeteaseClientPodcastRequests(private val client: NeteaseClient) : NeteasePodcastRequests {
    override val account: String? get() = client.commentCacheSessionKey()

    override fun categories(): String = api("/djradio/category/get")

    override fun recommended(): String = api("/djradio/recommend/v1")

    // 旧接口不带 cateId 就回参数错误，`v1` 又会忽略分类，两个都要用
    override fun hot(categoryId: Long?, limit: Int, offset: Int): String =
        if (categoryId == null) api("/djradio/hot/v1", page(limit, offset))
        else api("/djradio/hot", page(limit, offset) + ("cateId" to categoryId.toString()))

    override fun radio(radioId: Long): String = api("/djradio/get", mapOf("id" to radioId.toString()))

    override fun programs(radioId: Long, limit: Int, offset: Int, oldestFirst: Boolean): String =
        api("/dj/program/byradio", page(limit, offset) + mapOf("radioId" to radioId.toString(), "asc" to oldestFirst.toString()))

    override suspend fun searchRadios(keyword: String, limit: Int): String =
        client.searchSongsCancellable(keyword, limit, offset = 0, type = SEARCH_TYPE_RADIO)

    // cloudsearch 的单集类型（1008）现在总是返回空结果，官方客户端用的是这个
    override fun searchPrograms(keyword: String, limit: Int): String =
        api("/search/voice/get", page(limit, 0) + mapOf("keyword" to keyword, "scene" to "normal"))

    override suspend fun subscriptions(limit: Int, offset: Int): String =
        client.callWeApi("/djradio/get/subed", page(limit, offset) + ("total" to "true"))

    override fun setSubscribed(radioId: Long, subscribed: Boolean): String =
        client.callWeApi(if (subscribed) "/djradio/sub" else "/djradio/unsub", mapOf("id" to radioId.toString()))

    private fun api(path: String, params: Map<String, String> = emptyMap()): String =
        client.request(PODCAST_API + path, params, CryptoMode.API)

    private fun page(limit: Int, offset: Int) = mapOf("limit" to limit.toString(), "offset" to offset.toString())
}
