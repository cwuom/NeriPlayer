package moe.ouom.neriplayer.ui.viewmodel.playlist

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
 *
 * File: moe.ouom.neriplayer.ui.viewmodel.playlist/NeteaseCloudViewModel
 */

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.PlaylistLoadFailure
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient
import moe.ouom.neriplayer.platform.netease.api.client.mergeNeteaseSessionCookies
import moe.ouom.neriplayer.platform.netease.auth.NeteaseCookieRepository
import moe.ouom.neriplayer.platform.netease.mapping.NeteaseCloudAuthRequiredException
import moe.ouom.neriplayer.platform.netease.mapping.parseNeteaseCloudPage
import moe.ouom.neriplayer.ui.component.playlist.playlistLoadFailure

private const val TAG_CLOUD = "NERI-NeteaseCloudVM"
private const val CLOUD_PAGE_SIZE = 200

/** 云盘页面状态；[tracks] 仅包含已加载曲目，翻页完成后才是完整列表。 */
data class NeteaseCloudUiState(
    val loading: Boolean = true,
    val loadingMore: Boolean = false,
    /** 当前 [tracks] 是否可能只是前缀（翻页未完成或中途失败），此时不能入队。 */
    val incomplete: Boolean = false,
    val refreshing: Boolean = false,
    val loginRequired: Boolean = false,
    val error: PlaylistLoadFailure? = null,
    val tracks: List<SongItem> = emptyList(),
    val totalCount: Int = 0,
    val usedBytes: Long = 0L,
    val maxBytes: Long = 0L
) {
    /** 刷新时先留着旧列表，新上传的歌还没在里面 */
    val hasEveryTrack: Boolean get() = !incomplete && !loading && !refreshing
}

/**
 * 网易云云盘列表状态：分页拉取、容量/总数、登录与离线处理。
 * 离开页面时通过 [stop] 释放已加载的 [SongItem] 列表。
 */
class NeteaseCloudViewModel internal constructor(
    application: Application,
    private val client: NeteaseClient,
    private val cookieRepo: NeteaseCookieRepository
) : AndroidViewModel(application) {
    constructor(application: Application) : this(
        application,
        AppContainer.neteaseClient,
        AppContainer.neteaseCookieRepo
    )

    val uiState: StateFlow<NeteaseCloudUiState>
        field = MutableStateFlow(NeteaseCloudUiState())

    private var loadJob: Job? = null
    private var loadGeneration = 0L
    private var currentOwner: Any? = null
    private var currentOfflineMode: Boolean = false

    /** 绑定页面并开始加载；同一 owner 重复调用不会重复请求。 */
    fun start(owner: Any, offlineMode: Boolean = false) {
        if (currentOwner === owner) return
        currentOwner = owner
        currentOfflineMode = offlineMode
        reload()
    }

    /** 重新拉取当前列表。 */
    fun refresh(owner: Any) {
        if (currentOwner !== owner) return
        reload()
    }

    /** 加载失败后重试。 */
    fun retry(owner: Any) {
        if (currentOwner !== owner) return
        reload()
    }

    /** 页面切换脱机模式时更新加载状态。 */
    fun updateOfflineMode(owner: Any, offlineMode: Boolean) {
        if (currentOwner !== owner || currentOfflineMode == offlineMode) return
        currentOfflineMode = offlineMode
        if (offlineMode) {
            cancelLoad()
            uiState.value = uiState.value.copy(
                loading = false,
                loadingMore = false,
                refreshing = false,
                error = PlaylistLoadFailure.Offline
            )
        } else {
            reload()
        }
    }

    /** 页面销毁时停止请求并释放列表。 */
    fun stop(owner: Any) {
        if (currentOwner !== owner) return
        cancelLoad()
        currentOwner = null
        // 云盘可能有上千首，离开页面后不保留整份 SongItem 列表
        uiState.value = NeteaseCloudUiState(loading = false)
    }

    private fun cancelLoad() {
        loadGeneration += 1L
        loadJob?.cancel()
        loadJob = null
    }

    /** 取消旧请求并从头加载；已有列表时以刷新态保留旧数据。 */
    private fun reload() {
        loadJob?.cancel()
        loadGeneration += 1L
        val generation = loadGeneration
        val hasTracks = uiState.value.tracks.isNotEmpty()
        uiState.value = uiState.value.copy(
            loading = !hasTracks,
            loadingMore = false,
            refreshing = hasTracks,
            loginRequired = false,
            error = null
        )
        loadJob = viewModelScope.launch {
            if (currentOfflineMode) {
                uiState.value = uiState.value.copy(
                    loading = false,
                    refreshing = false,
                    error = PlaylistLoadFailure.Offline
                )
                return@launch
            }
            try {
                withContext(Dispatchers.IO) {
                    cookieRepo.withCurrentCookies { cookies ->
                        client.setPersistedCookies(cookies)
                    }
                }
                if (!isCurrent(generation)) return@launch
                if (!client.hasLogin()) {
                    uiState.value = NeteaseCloudUiState(
                        loading = false,
                        loginRequired = true
                    )
                    return@launch
                }
                loadAllPages(generation)
            } catch (e: CancellationException) {
                throw e
            } catch (e: NeteaseCloudAuthRequiredException) {
                if (!isCurrent(generation)) return@launch
                NPLogger.w(TAG_CLOUD, "NetEase cloud session rejected by server")
                uiState.value = NeteaseCloudUiState(
                    loading = false,
                    loginRequired = true
                )
            } catch (e: IOException) {
                if (!isCurrent(generation)) return@launch
                NPLogger.e(TAG_CLOUD, "NetEase cloud request failed", e)
                failLoad(e, generation)
            } catch (e: Exception) {
                if (!isCurrent(generation)) return@launch
                NPLogger.e(TAG_CLOUD, "NetEase cloud parse failed", e)
                failLoad(e, generation)
            }
        }
    }

    /** 顺序拉完所有分页；每页先上屏，同时防止重复页/计数异常导致死循环。 */
    private suspend fun loadAllPages(generation: Long) {
        var offset = 0
        var previousRawPage: String? = null
        var completed = false
        val loaded = mutableListOf<SongItem>()
        val seenIds = mutableSetOf<Long>()
        while (true) {
            val raw = withContext(Dispatchers.IO) {
                client.getCloudSongsCancellable(offset, CLOUD_PAGE_SIZE)
            }
            if (!isCurrent(generation)) return
            // 服务端忽略 offset 时会原样重复同一页；按原始响应判断，不能按“无新增歌曲”判断
            if (raw == previousRawPage) {
                NPLogger.w(TAG_CLOUD, "repeated cloud page at offset=$offset, stop paging")
                uiState.value = uiState.value.copy(
                    loadingMore = false,
                    incomplete = true,
                    error = PlaylistLoadFailure.Unknown
                )
                break
            }
            previousRawPage = raw
            val page = withContext(Dispatchers.Default) {
                parseNeteaseCloudPage(raw, offset)
            }
            if (!isCurrent(generation)) return
            NPLogger.d(
                TAG_CLOUD,
                "page offset=$offset, songs=${page.songs.size}, consumed=${page.consumed}, " +
                    "total=${page.totalCount}, hasMore=${page.hasMore}"
            )
            page.songs.forEach { song ->
                if (seenIds.add(song.id)) loaded.add(song)
            }
            uiState.value = NeteaseCloudUiState(
                loading = false,
                loadingMore = page.hasMore,
                incomplete = page.hasMore,
                refreshing = false,
                loginRequired = false,
                error = null,
                tracks = loaded.toList(),
                totalCount = maxOf(page.totalCount, loaded.size),
                usedBytes = page.usedBytes,
                maxBytes = page.maxBytes
            )
            if (!page.hasMore || page.consumed <= 0) {
                // 只有服务端明确没有下一页才算完整；空页只是停止循环，列表仍可能是前缀
                completed = !page.hasMore
                break
            }
            val nextOffset = offset + page.consumed
            // count 只是停止循环的上限；hasMore 仍为 true 时列表可能不完整
            if (page.totalCount > 0 && nextOffset >= page.totalCount) {
                break
            }
            offset = nextOffset
        }
        uiState.value = uiState.value.copy(
            loadingMore = false,
            incomplete = if (completed) false else uiState.value.incomplete
        )
        withContext(Dispatchers.IO) { persistSessionCookies() }
    }

    private fun failLoad(error: Throwable, generation: Long) {
        if (!isCurrent(generation)) return
        uiState.value = uiState.value.copy(
            loading = false,
            loadingMore = false,
            refreshing = false,
            error = playlistLoadFailure(error)
        )
    }

    private fun isCurrent(generation: Long): Boolean {
        return currentOwner != null && loadGeneration == generation
    }

    private suspend fun persistSessionCookies() {
        val persisted = cookieRepo.getCookiesOnce()
        val updated = mergeNeteaseSessionCookies(
            persistedCookies = persisted,
            runtimeCookies = client.getNeteaseRequestCookies()
        )
        if (updated != persisted) {
            cookieRepo.saveCookiesIfCurrent(
                expectedCookies = persisted,
                cookies = updated
            )
        }
    }
}

/** 只有列表完整加载后才能把当前 tracks 入队，避免只入队前缀。 */
internal fun canQueueNeteaseCloudTracks(hasTracks: Boolean, incomplete: Boolean): Boolean =
    hasTracks && !incomplete
