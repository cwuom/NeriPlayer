package moe.ouom.neriplayer.ui.viewmodel.podcast

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.coroutines.runCatchingNonCancellation
import moe.ouom.neriplayer.common.logging.logFailure
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastCategory
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastPage
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastProgram
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastRadio
import moe.ouom.neriplayer.platform.netease.podcast.NETEASE_PODCAST_FOUND_PAGE_SIZE
import moe.ouom.neriplayer.platform.netease.podcast.NETEASE_PODCAST_RADIO_PAGE_SIZE
import moe.ouom.neriplayer.platform.netease.podcast.NeteasePodcastRepository
import moe.ouom.neriplayer.ui.i18n.UiText
import moe.ouom.neriplayer.ui.i18n.failureReason

private const val TAG = "PodcastDiscoverVM"

/** 停止输入这么久才搜索，不用每个字都发请求 */
private const val SEARCH_DELAY_MS = 400L

data class PodcastDiscoverUiState(
    /** 已经去取过一次。在这之前空着的列表不能说成没有内容 */
    val opened: Boolean = false,
    val categories: List<NeteasePodcastCategory> = emptyList(),
    /** null 是全部 */
    val categoryId: Long? = null,
    val recommended: List<NeteasePodcastRadio> = emptyList()
)

data class PodcastSearchUiState(
    val query: String = "",
    /** 现在显示的是哪个词的结果。接着输入时先留着上一次的，和 [query] 不一定相同 */
    val found: String = "",
    val radios: List<NeteasePodcastRadio> = emptyList(),
    val searching: Boolean = false,
    /** 播客没搜成。单集那边的错误在 [PodcastDiscoverViewModel.foundPrograms] 里 */
    val error: UiText? = null
)

/** 发现播客：分类、推荐、热门和搜索，都不需要登录 */
class PodcastDiscoverViewModel(
    private val repository: NeteasePodcastRepository = AppContainer.neteasePodcastRepo,
    remembered: Flow<(SongItem) -> Long> = rememberedPositions,
    background: CoroutineDispatcher = Dispatchers.Default
) : ViewModel() {
    val uiState: StateFlow<PodcastDiscoverUiState>
        field = MutableStateFlow(PodcastDiscoverUiState())

    private val hotPages = PodcastPages<NeteasePodcastRadio>(viewModelScope, NETEASE_PODCAST_RADIO_PAGE_SIZE) { it.id }
    val hot: StateFlow<PodcastListState<NeteasePodcastRadio>> = hotPages.state

    private val programPages = PodcastPages<NeteasePodcastProgram>(viewModelScope, NETEASE_PODCAST_FOUND_PAGE_SIZE) { it.songId }

    /** 搜到的单集，可以一直往后翻。搜到的播客只有几档，在 [search] 里 */
    val foundPrograms: StateFlow<PodcastListState<NeteasePodcastProgram>> = programPages.state

    /** 搜到的单集里没听完的几期上次听到哪，键是音频编号 */
    val resumePositions: StateFlow<Map<Long, Long>> =
        foundPrograms.resumePositions(remembered, background).stateIn(viewModelScope, whileShown, emptyMap())

    val search: StateFlow<PodcastSearchUiState>
        field = MutableStateFlow(PodcastSearchUiState())

    private var browseJob: Job? = null
    private var searchJob: Job? = null

    /** 每次露出来时调用。只取一遍，之后留着，除非用户刷新；上次没取成的接着再试 */
    fun enter() {
        if (uiState.value.opened) return retryHot()
        uiState.update { it.copy(opened = true) }
        refresh()
    }

    fun refresh() {
        browseJob?.cancel()
        browseJob = viewModelScope.launch {
            // 分类和推荐取不到时不占地方，热门的错误足够说明网络有问题
            launch {
                optional("categories") { repository.categories() }?.let { loaded -> uiState.update { it.copy(categories = loaded) } }
            }
            launch {
                optional("recommended") { repository.recommended() }?.let { loaded ->
                    uiState.update { state -> state.copy(recommended = loaded.distinctBy { it.id }) }
                }
            }
        }
        openHot(keepItems = true)
    }

    fun selectCategory(id: Long?) {
        if (uiState.value.categoryId == id) return
        uiState.update { it.copy(categoryId = id) }
        openHot(keepItems = false)
    }

    fun loadMoreHot() = hotPages.loadMore()

    fun retryHot() = hotPages.retry()

    /** 同一个词只搜一次，除非上次没搜成：断网回来、切走再切回来时自己再搜一遍 */
    fun search(query: String) {
        val previous = search.value
        if (previous.query == query) return retryFailed()
        searchJob?.cancel()
        val keyword = query.trim()
        if (keyword.isEmpty()) {
            search.value = PodcastSearchUiState(query = query)
            showPrograms(keyword, Result.success(NeteasePodcastPage()))
            return
        }
        // 接着输入时先留着上一次的结果，列表不会每敲一个字就闪一下
        search.value = previous.copy(query = query, searching = true, error = null)
        searchJob = viewModelScope.launch {
            delay(SEARCH_DELAY_MS)
            runSearch(keyword)
        }
    }

    private fun retryFailed() {
        if (search.value.searching) return
        if (search.value.error != null) retrySearch() else retryFoundPrograms()
    }

    fun retrySearch() {
        val keyword = search.value.query.trim()
        if (keyword.isEmpty()) return
        searchJob?.cancel()
        search.update { it.copy(searching = true, error = null) }
        searchJob = viewModelScope.launch { runSearch(keyword) }
    }

    /** 播客和单集一起换上，列表不会先跳出一半。有一边失败时另一边照常显示，失败的那边可以单独再试 */
    private suspend fun runSearch(keyword: String) {
        val (radios, programs) = coroutineScope {
            val radios = async { runCatchingNonCancellation { repository.searchRadios(keyword) } }
            val programs = async { runCatchingNonCancellation { repository.searchPrograms(keyword) } }
            radios.await() to programs.await()
        }
        radios.logFailure(TAG) { "search radios failed" }
        programs.logFailure(TAG) { "search episodes failed" }
        showPrograms(keyword, programs)
        search.update {
            it.copy(
                found = keyword,
                radios = radios.getOrDefault(emptyList()).distinctBy { radio -> radio.id },
                searching = false,
                error = radios.exceptionOrNull()?.let(::failureReason)
            )
        }
    }

    private fun showPrograms(keyword: String, first: Result<NeteasePodcastPage<NeteasePodcastProgram>>) =
        programPages.show(first) { offset -> repository.searchPrograms(keyword, offset) }

    fun loadMoreFoundPrograms() = programPages.loadMore()

    fun retryFoundPrograms() = programPages.retry()

    private fun openHot(keepItems: Boolean) {
        val categoryId = uiState.value.categoryId
        hotPages.open(keepItems) { offset -> repository.hot(categoryId, offset) }
    }

    private suspend fun <T> optional(what: String, load: suspend () -> T): T? =
        runCatchingNonCancellation(load).logFailure(TAG) { "load $what failed" }.getOrNull()
}
