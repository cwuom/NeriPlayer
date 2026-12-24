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
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.local.podcast.PodcastReadStateRepository
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastProgram
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastRadio
import moe.ouom.neriplayer.platform.netease.podcast.NeteasePodcastRepository

private const val DETAIL_PAGE_SIZE = 30

data class NeteasePodcastDetailUiState(
    val radio: NeteasePodcastRadio? = null,
    val programs: List<NeteasePodcastProgram> = emptyList(),
    val loading: Boolean = true,
    val loadingMore: Boolean = false,
    val hasMore: Boolean = false,
    val subscribed: Boolean = false,
    val subscribing: Boolean = false,
    val offlineMode: Boolean = false,
    val error: String? = null
)

/** 播客电台详情与节目分页。 */
class NeteasePodcastDetailViewModel(
    application: Application,
    private val repo: NeteasePodcastRepository = AppContainer.neteasePodcastRepo
) : AndroidViewModel(application) {

    private val readStateRepo = PodcastReadStateRepository.getInstance(application)
    private val _uiState = MutableStateFlow(NeteasePodcastDetailUiState())
    val uiState: StateFlow<NeteasePodcastDetailUiState> = _uiState

    private var loadJob: Job? = null
    private var moreJob: Job? = null
    private var playAllJob: Job? = null
    private var startedRadioId: Long = 0L
    private var startedSession: String? = null
    private var nextOffset = 0

    private fun currentSession(): String? = AppContainer.neteaseCookieRepo.getCookiesOnce()["MUSIC_U"]
        ?.takeIf { it.isNotBlank() }

    private fun isCurrent(radioId: Long): Boolean =
        startedRadioId == radioId && startedSession == currentSession()

    init {
        viewModelScope.launch {
            repo.subscriptionChanges.collect {
                val radioId = startedRadioId
                val session = startedSession
                if (radioId == 0L || session == null || session != currentSession() ||
                    _uiState.value.offlineMode
                ) return@collect
                val subscribed = runCatching { repo.subscribedAll().any { it.id == radioId } }
                    .getOrNull() ?: return@collect
                if (isCurrent(radioId)) {
                    _uiState.update { state ->
                        if (state.radio?.id == radioId) state.copy(subscribed = subscribed) else state
                    }
                }
            }
        }
    }

    fun start(radio: NeteasePodcastRadio, offlineMode: Boolean) {
        val session = currentSession()
        if (startedRadioId == radio.id &&
            startedSession == session &&
            _uiState.value.offlineMode == offlineMode &&
            (_uiState.value.radio?.programCount ?: 0) >= radio.programCount
        ) return
        startedRadioId = radio.id
        startedSession = session
        nextOffset = 0
        readStateRepo.selectAccount(session)
        _uiState.value = NeteasePodcastDetailUiState(
            radio = radio,
            loading = !offlineMode,
            offlineMode = offlineMode
        )
        loadJob?.cancel()
        moreJob?.cancel()
        cancelPlayAll()
        if (offlineMode) return
        loadJob = viewModelScope.launch {
            try {
                val detail = runCatching { repo.radioDetail(radio.id) }.getOrNull()
                val firstPage = repo.programs(radio.id, offset = 0, limit = DETAIL_PAGE_SIZE)
                val subscribed = if (repo.isLoggedIn()) {
                    runCatching { repo.subscribedAll().any { it.id == radio.id } }
                        .getOrDefault(false)
                } else {
                    false
                }
                if (!isCurrent(radio.id)) return@launch
                val resolvedRadio = detail ?: radio
                nextOffset = firstPage.items.size
                _uiState.update {
                    it.copy(
                        radio = resolvedRadio,
                        programs = firstPage.items,
                        hasMore = firstPage.hasMore,
                        subscribed = subscribed,
                        loading = false,
                        error = null
                    )
                }
                if (subscribed) {
                    readStateRepo.markRead(resolvedRadio, firstPage.items.map { it.id })
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (isCurrent(radio.id)) {
                    NPLogger.w("NERI-PodcastDetail", "load failed for radio ${radio.id}", error)
                    _uiState.update { it.copy(loading = false, error = error.message) }
                }
            }
        }
    }

    fun loadMore() {
        val state = _uiState.value
        val radioId = state.radio?.id ?: return
        if (state.loading || state.loadingMore || !state.hasMore || state.offlineMode || !isCurrent(radioId)) return
        val requestedOffset = nextOffset
        moreJob?.cancel()
        moreJob = viewModelScope.launch {
            _uiState.update { it.copy(loadingMore = true, error = null) }
            try {
                val page = repo.programs(radioId, offset = requestedOffset, limit = DETAIL_PAGE_SIZE)
                if (!isCurrent(radioId) || _uiState.value.radio?.id != radioId || nextOffset != requestedOffset) {
                    return@launch
                }
                val knownIds = _uiState.value.programs.mapTo(HashSet()) { it.id }
                val newItems = page.items.filter { knownIds.add(it.id) }
                // 分页游标按服务端消费的条目数推进，与去重后的列表长度无关。
                nextOffset += page.items.size
                _uiState.update {
                    it.copy(
                        loadingMore = false,
                        programs = it.programs + newItems,
                        hasMore = page.hasMore && page.items.isNotEmpty()
                    )
                }
                val currentRadio = _uiState.value.radio ?: return@launch
                if (_uiState.value.subscribed) {
                    readStateRepo.markRead(currentRadio, newItems.map { it.id })
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (isCurrent(radioId) && _uiState.value.radio?.id == radioId) {
                    _uiState.update { it.copy(loadingMore = false, error = error.message) }
                }
            }
        }
    }

    /** 播放全部前补齐剩余分页，避免队列只包含首屏节目。 */
    fun loadAllPrograms(onComplete: (List<NeteasePodcastProgram>) -> Unit) {
        val state = _uiState.value
        val radioId = state.radio?.id ?: return
        if (state.loading || state.offlineMode || !isCurrent(radioId)) return
        if (!state.hasMore) {
            onComplete(state.programs)
            return
        }
        moreJob?.cancel()
        cancelPlayAll()
        playAllJob = viewModelScope.launch {
            _uiState.update { it.copy(loadingMore = true, error = null) }
            try {
                while (true) {
                    val requestedOffset = nextOffset
                    val page = repo.programs(radioId, offset = requestedOffset, limit = DETAIL_PAGE_SIZE)
                    if (!isCurrent(radioId) || _uiState.value.radio?.id != radioId || nextOffset != requestedOffset) {
                        return@launch
                    }
                    val knownIds = _uiState.value.programs.mapTo(HashSet()) { it.id }
                    val newItems = page.items.filter { knownIds.add(it.id) }
                    val hasMore = page.hasMore && page.items.isNotEmpty()
                    nextOffset += page.items.size
                    // 每页成功后同步提交列表与游标，失败后重试才能从正确位置继续。
                    _uiState.update {
                        it.copy(
                            programs = it.programs + newItems,
                            hasMore = hasMore,
                            loadingMore = hasMore
                        )
                    }
                    val currentRadio = _uiState.value.radio
                    if (currentRadio != null && _uiState.value.subscribed && newItems.isNotEmpty()) {
                        readStateRepo.markRead(currentRadio, newItems.map { it.id })
                    }
                    if (!hasMore) break
                }
                onComplete(_uiState.value.programs)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (isCurrent(radioId) && _uiState.value.radio?.id == radioId) {
                    NPLogger.w("NERI-PodcastDetail", "load all failed for radio $radioId", error)
                    _uiState.update { it.copy(loadingMore = false, error = error.message) }
                }
            }
        }
    }

    /** 用户改选单集时取消仍在补齐队列的播放全部任务。 */
    fun cancelPlayAll() {
        playAllJob?.cancel()
        playAllJob = null
    }

    fun setSubscribed(subscribed: Boolean) {
        val state = _uiState.value
        if (state.offlineMode || state.subscribing) return
        val radio = state.radio ?: return
        if (!isCurrent(radio.id)) return
        val previous = state.subscribed
        _uiState.update { it.copy(subscribing = true, subscribed = subscribed) }
        viewModelScope.launch {
            val success = repo.setSubscribed(radio.id, subscribed)
            if (!isCurrent(radio.id)) return@launch
            if (success) {
                if (subscribed) {
                    readStateRepo.markAllRead(listOf(radio))
                } else {
                    readStateRepo.remove(radio.id)
                }
            }
            _uiState.update {
                it.copy(subscribing = false, subscribed = if (success) subscribed else previous)
            }
        }
    }

    fun retry() {
        val radio = _uiState.value.radio ?: return
        startedRadioId = 0L
        start(radio, _uiState.value.offlineMode)
    }
}
