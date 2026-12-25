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

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastCategory
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastPage
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastProgram
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastRadio
import moe.ouom.neriplayer.platform.netease.mapping.NeteasePodcastMapping

/** 发现页、搜索和首页每页取的电台数 */
const val NETEASE_PODCAST_RADIO_PAGE_SIZE = 30

/** 一期的响应有十几 KB，一页太多会超过客户端的响应大小上限 */
const val NETEASE_PODCAST_PROGRAM_PAGE_SIZE = 100
private const val SUBSCRIPTION_PAGE_SIZE = 100

/** 服务端一直说还有下一页时到这里为止，免得没完没了地取 */
private const val MAX_SUBSCRIPTION_PAGES = 20

/** 网易云播客：浏览、搜索和当前账号的订阅。请求失败时都抛出，由界面说明原因 */
class NeteasePodcastRepository(
    private val requests: NeteasePodcastRequests,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    private val loadedSubscriptions = MutableStateFlow<List<NeteasePodcastRadio>?>(null)

    /** 当前账号订阅的播客，新订阅的在前面。没登录或还没取到时为 null */
    val subscriptions: StateFlow<List<NeteasePodcastRadio>?> = loadedSubscriptions.asStateFlow()

    /** [subscriptions] 是哪个账号的 */
    @Volatile
    private var owner: String? = null

    // 刷新和订阅排队进行，刷新晚回来时不会把刚订阅的盖掉
    private val subscriptionLock = Mutex()

    /** 登录身份的指纹，没登录时为 null */
    val account: String? get() = requests.account

    val signedIn: Boolean get() = account != null

    suspend fun categories(): List<NeteasePodcastCategory> = io { NeteasePodcastMapping.categories(requests.categories()) }

    suspend fun recommended(): List<NeteasePodcastRadio> = io { NeteasePodcastMapping.radios(requests.recommended()).items }

    /** [categoryId] 为 null 时不分类 */
    suspend fun hot(
        categoryId: Long? = null,
        offset: Int = 0,
        limit: Int = NETEASE_PODCAST_RADIO_PAGE_SIZE
    ): NeteasePodcastPage<NeteasePodcastRadio> = io { NeteasePodcastMapping.radios(requests.hot(categoryId, limit, offset), offset) }

    suspend fun radio(radioId: Long): NeteasePodcastRadio = io { NeteasePodcastMapping.radioDetail(requests.radio(radioId)) }

    suspend fun programs(
        radioId: Long,
        offset: Int = 0,
        oldestFirst: Boolean = false
    ): NeteasePodcastPage<NeteasePodcastProgram> = io {
        NeteasePodcastMapping.programs(requests.programs(radioId, NETEASE_PODCAST_PROGRAM_PAGE_SIZE, offset, oldestFirst), offset)
    }

    suspend fun searchRadios(keyword: String): List<NeteasePodcastRadio> = io {
        NeteasePodcastMapping.radios(requests.searchRadios(keyword, NETEASE_PODCAST_RADIO_PAGE_SIZE)).items
    }

    suspend fun searchPrograms(keyword: String): List<NeteasePodcastProgram> = io {
        NeteasePodcastMapping.searchedPrograms(requests.searchPrograms(keyword, NETEASE_PODCAST_RADIO_PAGE_SIZE)).items
    }

    /** 重新取全部订阅。中途换了账号时结果作废，没登录时清空 */
    suspend fun refreshSubscriptions() = subscriptionLock.withLock {
        val account = requests.account
        val radios = if (account == null) null else allSubscriptions()
        if (requests.account == account) {
            owner = account
            loadedSubscriptions.value = radios
        }
    }

    /** 每一页单独切换线程，页与页之间才能取消。离线或换了账号以后不再取剩下的 */
    private suspend fun allSubscriptions(): List<NeteasePodcastRadio> {
        val radios = LinkedHashMap<Long, NeteasePodcastRadio>()
        repeat(MAX_SUBSCRIPTION_PAGES) { page ->
            val offset = page * SUBSCRIPTION_PAGE_SIZE
            val result = io { NeteasePodcastMapping.radios(requests.subscriptions(SUBSCRIPTION_PAGE_SIZE, offset), offset) }
            result.items.forEach { radios.putIfAbsent(it.id, it) }
            if (!result.hasMore || result.items.isEmpty()) return radios.values.toList()
        }
        return radios.values.toList()
    }

    /** 退出登录或换了账号时先清空，免得还看到上一个账号的订阅 */
    fun forgetOtherAccount() {
        if (requests.account != owner) loadedSubscriptions.value = null
    }

    /** 排队时换了账号就不再发出去，免得改到新账号的订阅 */
    suspend fun setSubscribed(radio: NeteasePodcastRadio, subscribed: Boolean) {
        val account = requests.account
        subscriptionLock.withLock {
            io {
                check(requests.account == account) { "登录的账号已经换了，没有更改订阅" }
                NeteasePodcastMapping.requireSuccess(requests.setSubscribed(radio.id, subscribed))
            }
            loadedSubscriptions.update { radios ->
                val others = radios?.filterNot { it.id == radio.id }
                if (subscribed) others?.let { listOf(radio) + it } else others
            }
        }
    }

    private suspend fun <T> io(block: suspend () -> T): T = withContext(dispatcher) { block() }
}
