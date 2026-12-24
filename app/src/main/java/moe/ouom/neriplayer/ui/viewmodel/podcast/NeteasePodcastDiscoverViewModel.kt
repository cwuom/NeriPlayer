package moe.ouom.neriplayer.ui.viewmodel.podcast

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

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastCategory
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastPage
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastProgram
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastRadio
import moe.ouom.neriplayer.platform.netease.podcast.NeteasePodcastRepository

private const val PAGE_SIZE = 30

data class NeteasePodcastDiscoverUiState(
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val offlineMode: Boolean = false,
    val categories: List<NeteasePodcastCategory> = emptyList(),
    val selectedCategory: String? = null,
    val recommended: List<NeteasePodcastRadio> = emptyList(),
    val hotRadios: List<NeteasePodcastRadio> = emptyList(),
    val subscribed: List<NeteasePodcastRadio> = emptyList(),
    val searchQuery: String = "",
    val searchRadios: List<NeteasePodcastRadio> = emptyList(),
    val searchPrograms: List<NeteasePodcastProgram> = emptyList(),
    val searching: Boolean = false,
    val hasMore: Boolean = false,
    val error: String? = null,
    val searchError: String? = null
)

/** 播客发现页：分类、推荐、热门、订阅状态与搜索。 */
class NeteasePodcastDiscoverViewModel(
    application: Application,
    private val repo: NeteasePodcastRepository = AppContainer.neteasePodcastRepo
) : AndroidViewModel(application) {

    private val _uiState = MutableStateFlow(NeteasePodcastDiscoverUiState())
    val uiState: StateFlow<NeteasePodcastDiscoverUiState> = _uiState

    private var loadJob: Job? = null
    private var moreJob: Job? = null
    private var searchJob: Job? = null
    private var categoryJob: Job? = null
    private var started = false
    private var activeSession: String? = null
    private var nextHotOffset = 0

    private fun currentSession(): String? =
        AppContainer.neteaseCookieRepo.getCookiesOnce()["MUSIC_U"]?.takeIf { it.isNotBlank() }

    init {
        viewModelScope.launch {
            repo.subscriptionChanges.collect {
                if (_uiState.value.offlineMode) return@collect
                val session = currentSession()
                val subscribed = runCatching { repo.subscribedAll() }.getOrNull() ?: return@collect
                if (session != activeSession || session != currentSession()) return@collect
                _uiState.update { it.copy(subscribed = subscribed) }
            }
        }
        viewModelScope.launch {
            var observedSession: String? = null
            AppContainer.neteaseCookieRepo.cookieFlow
                .map { cookies -> cookies["MUSIC_U"]?.takeIf { it.isNotBlank() } }
                .distinctUntilChanged()
                .collect { session ->
                    val changed = observedSession != null && observedSession != session
                    observedSession = session
                    if (!changed) return@collect
                    activeSession = session
                    if (started) {
                        _uiState.update { it.copy(subscribed = emptyList()) }
                        if (!_uiState.value.offlineMode) refresh()
                    }
                }
        }
    }

    fun start(offlineMode: Boolean) {
        if (started && _uiState.value.offlineMode == offlineMode) return
        started = true
        activeSession = currentSession()
        _uiState.update { it.copy(offlineMode = offlineMode) }
        if (offlineMode) {
            _uiState.update { it.copy(loading = false, error = null) }
        } else {
            refresh()
        }
    }

    fun refresh() {
        if (_uiState.value.offlineMode) return
        loadJob?.cancel()
        categoryJob?.cancel()
        moreJob?.cancel()
        nextHotOffset = 0
        val session = currentSession()
        loadJob = viewModelScope.launch {
            _uiState.update { it.copy(loading = true, loadingMore = false, error = null) }
            try {
                val categories = runCatching { repo.categories() }.getOrDefault(emptyList())
                val recommended = runCatching { repo.recommended() }.getOrDefault(emptyList())
                val subscribed = runCatching { repo.subscribedAll() }.getOrNull()
                val selected = _uiState.value.selectedCategory
                val hot = repo.hot(category = selected, offset = 0, limit = PAGE_SIZE)
                if (session != currentSession()) return@launch
                if (_uiState.value.selectedCategory == selected) nextHotOffset = hot.items.size
                _uiState.update { state ->
                    state.copy(
                        loading = false,
                        categories = categories,
                        recommended = recommended,
                        subscribed = subscribed ?: state.subscribed,
                        hotRadios = if (state.selectedCategory == selected) hot.items else state.hotRadios,
                        hasMore = if (state.selectedCategory == selected) hot.hasMore else state.hasMore,
                        error = null
                    )
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (session != currentSession()) return@launch
                NPLogger.w("NERI-PodcastDiscover", "load failed", error)
                _uiState.update { it.copy(loading = false, error = error.message) }
            }
        }
    }

    fun selectCategory(category: String?) {
        if (_uiState.value.selectedCategory == category || _uiState.value.offlineMode) return
        categoryJob?.cancel()
        moreJob?.cancel()
        loadJob?.cancel()
        _uiState.update {
            it.copy(
                loading = false,
                selectedCategory = category,
                hotRadios = emptyList(),
                hasMore = false,
                loadingMore = true,
                error = null
            )
        }
        val session = currentSession()
        categoryJob = viewModelScope.launch {
            try {
                val hot = repo.hot(category = category, offset = 0, limit = PAGE_SIZE)
                if (session != currentSession() || _uiState.value.selectedCategory != category) return@launch
                nextHotOffset = hot.items.size
                _uiState.update {
                    it.copy(loadingMore = false, hotRadios = hot.items, hasMore = hot.hasMore)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (session == currentSession() && _uiState.value.selectedCategory == category) {
                    _uiState.update { it.copy(loadingMore = false, error = error.message) }
                }
            }
        }
    }

    fun loadMore() {
        val state = _uiState.value
        if (state.loading || state.loadingMore || !state.hasMore || state.offlineMode) return
        val category = state.selectedCategory
        val session = currentSession()
        val requestedOffset = nextHotOffset
        moreJob?.cancel()
        moreJob = viewModelScope.launch {
            _uiState.update { it.copy(loadingMore = true, error = null) }
            try {
                val page = repo.hot(category = category, offset = requestedOffset, limit = PAGE_SIZE)
                if (session != currentSession() || _uiState.value.selectedCategory != category ||
                    nextHotOffset != requestedOffset
                ) return@launch
                val knownIds = _uiState.value.hotRadios.mapTo(HashSet()) { it.id }
                val newItems = page.items.filter { knownIds.add(it.id) }
                nextHotOffset += page.items.size
                _uiState.update {
                    it.copy(
                        loadingMore = false,
                        hotRadios = it.hotRadios + newItems,
                        hasMore = page.hasMore && page.items.isNotEmpty()
                    )
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (session == currentSession() && _uiState.value.selectedCategory == category) {
                    _uiState.update { it.copy(loadingMore = false, error = error.message) }
                }
            }
        }
    }

    fun search(query: String) {
        _uiState.update { it.copy(searchQuery = query, searchError = null) }
        searchJob?.cancel()
        val keyword = query.trim()
        if (keyword.isEmpty() || _uiState.value.offlineMode) {
            _uiState.update {
                it.copy(
                    searching = false,
                    searchError = null,
                    searchRadios = emptyList(),
                    searchPrograms = emptyList()
                )
            }
            return
        }
        searchJob = viewModelScope.launch {
            _uiState.update { it.copy(searching = true, error = null, searchError = null) }
            try {
                val radios = runCatching { repo.searchRadios(keyword, limit = PAGE_SIZE) }
                val programs = runCatching { repo.searchPrograms(keyword, limit = PAGE_SIZE) }
                if (_uiState.value.searchQuery.trim() != keyword) return@launch
                val failure = radios.exceptionOrNull() ?: programs.exceptionOrNull()
                if (failure != null) NPLogger.w("NERI-PodcastDiscover", "search failed", failure)
                _uiState.update {
                    it.copy(
                        searching = false,
                        searchRadios = radios.getOrDefault(NeteasePodcastPage()).items,
                        searchPrograms = programs.getOrDefault(NeteasePodcastPage()).items,
                        searchError = failure?.message
                    )
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                NPLogger.w("NERI-PodcastDiscover", "search failed", error)
                _uiState.update { it.copy(searching = false, searchError = error.message) }
            }
        }
    }

    /** 订阅状态变更后同步本地列表，避免返回时仍显示旧状态。 */
    suspend fun setSubscribed(radio: NeteasePodcastRadio, subscribed: Boolean): Boolean {
        val success = repo.setSubscribed(radio.id, subscribed)
        if (success) {
            _uiState.update { state ->
                val next = state.subscribed.toMutableList()
                if (subscribed) {
                    if (next.none { it.id == radio.id }) next.add(0, radio)
                } else {
                    next.removeAll { it.id == radio.id }
                }
                state.copy(subscribed = next)
            }
        }
        return success
    }
}
