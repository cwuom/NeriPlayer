package moe.ouom.neriplayer.ui.viewmodel.podcast

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.coroutines.runCatchingNonCancellation
import moe.ouom.neriplayer.common.logging.logFailure
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastCategory
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastProgram
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastRadio
import moe.ouom.neriplayer.platform.netease.podcast.NETEASE_PODCAST_RADIO_PAGE_SIZE
import moe.ouom.neriplayer.platform.netease.podcast.NeteasePodcastRepository
import moe.ouom.neriplayer.ui.i18n.UiText
import moe.ouom.neriplayer.ui.i18n.failureReason

private const val TAG = "PodcastDiscoverVM"

/** 停止输入这么久才搜索，不用每个字都发请求 */
private const val SEARCH_DELAY_MS = 400L

data class PodcastDiscoverUiState(
    val categories: List<NeteasePodcastCategory> = emptyList(),
    /** null 是全部 */
    val categoryId: Long? = null,
    val recommended: List<NeteasePodcastRadio> = emptyList()
)

data class PodcastSearchUiState(
    val query: String = "",
    val radios: List<NeteasePodcastRadio> = emptyList(),
    val programs: List<NeteasePodcastProgram> = emptyList(),
    val searching: Boolean = false,
    val error: UiText? = null
)

/** 发现播客：分类、推荐、热门和搜索，都不需要登录 */
class PodcastDiscoverViewModel(
    private val repository: NeteasePodcastRepository = AppContainer.neteasePodcastRepo
) : ViewModel() {
    private val _uiState = MutableStateFlow(PodcastDiscoverUiState())
    val uiState: StateFlow<PodcastDiscoverUiState> = _uiState.asStateFlow()

    private val hotPages = PodcastPages<NeteasePodcastRadio>(viewModelScope, NETEASE_PODCAST_RADIO_PAGE_SIZE) { it.id }
    val hot: StateFlow<PodcastListState<NeteasePodcastRadio>> = hotPages.state

    private val _search = MutableStateFlow(PodcastSearchUiState())
    val search: StateFlow<PodcastSearchUiState> = _search.asStateFlow()

    private var opened = false
    private var browseJob: Job? = null
    private var searchJob: Job? = null

    /** 第一次能联网时取一遍，之后留着，除非用户刷新 */
    fun enter(offlineMode: Boolean) {
        hotPages.offline = offlineMode
        if (offlineMode) stopSearch()
        if (offlineMode || opened) return
        opened = true
        refresh()
    }

    /** 没搜完就离线了，不再往下搜。词也清掉，重新联网时界面传来同一个词才会再搜一次 */
    private fun stopSearch() {
        if (searchJob?.isActive != true) return
        searchJob?.cancel()
        _search.update { it.copy(query = "", searching = false) }
    }

    fun refresh() {
        if (hotPages.offline) return
        browseJob?.cancel()
        browseJob = viewModelScope.launch {
            // 分类和推荐取不到时不占地方，热门的错误足够说明网络有问题
            launch {
                optional("categories") { repository.categories() }?.let { loaded -> _uiState.update { it.copy(categories = loaded) } }
            }
            launch {
                optional("recommended") { repository.recommended() }?.let { loaded ->
                    _uiState.update { state -> state.copy(recommended = loaded.distinctBy { it.id }) }
                }
            }
        }
        openHot(keepItems = true)
    }

    fun selectCategory(id: Long?) {
        if (hotPages.offline || _uiState.value.categoryId == id) return
        _uiState.update { it.copy(categoryId = id) }
        openHot(keepItems = false)
    }

    fun loadMoreHot() = hotPages.loadMore()

    fun retryHot() = hotPages.retry()

    fun search(query: String) {
        val previous = _search.value
        if (hotPages.offline || previous.query == query) return
        searchJob?.cancel()
        val keyword = query.trim()
        if (keyword.isEmpty()) {
            _search.value = PodcastSearchUiState(query = query)
            return
        }
        // 接着输入时先留着上一次的结果，列表不会每敲一个字就闪一下
        _search.value = previous.copy(query = query, searching = true, error = null)
        searchJob = viewModelScope.launch {
            delay(SEARCH_DELAY_MS)
            runSearch(keyword)
        }
    }

    fun retrySearch() {
        val keyword = _search.value.query.trim()
        if (hotPages.offline || keyword.isEmpty()) return
        searchJob?.cancel()
        _search.update { it.copy(searching = true, error = null) }
        searchJob = viewModelScope.launch { runSearch(keyword) }
    }

    /** 播客和单集只要有一边搜到就显示，两边都失败才算出错 */
    private suspend fun runSearch(keyword: String) {
        val (radios, programs) = coroutineScope {
            val radios = async { runCatchingNonCancellation { repository.searchRadios(keyword) } }
            val programs = async { runCatchingNonCancellation { repository.searchPrograms(keyword) } }
            radios.await() to programs.await()
        }
        radios.logFailure(TAG) { "search radios failed" }
        programs.logFailure(TAG) { "search episodes failed" }
        val error = radios.exceptionOrNull()?.takeIf { programs.isFailure }
        _search.update {
            it.copy(
                radios = radios.getOrDefault(emptyList()).distinctBy { radio -> radio.id },
                programs = programs.getOrDefault(emptyList()).distinctBy { program -> program.songId },
                searching = false,
                error = error?.let(::failureReason)
            )
        }
    }

    private fun openHot(keepItems: Boolean) {
        val categoryId = _uiState.value.categoryId
        hotPages.open(keepItems) { offset -> repository.hot(categoryId, offset) }
    }

    private suspend fun <T> optional(what: String, load: suspend () -> T): T? =
        runCatchingNonCancellation(load).logFailure(TAG) { "load $what failed" }.getOrNull()
}
