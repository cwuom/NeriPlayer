package moe.ouom.neriplayer.ui.viewmodel.podcast

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.coroutines.runCatchingNonCancellation
import moe.ouom.neriplayer.common.logging.logFailure
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastPage
import moe.ouom.neriplayer.ui.i18n.UiText
import moe.ouom.neriplayer.ui.i18n.failureReason

private const val TAG = "PodcastPages"

/** 连着几页都没有新内容就算到底了 */
private const val MAX_EMPTY_PAGES = 3

/** 隔这么久再打开同一页就重新取，新的内容才会出现 */
internal const val PODCAST_STALE_MS = 5 * 60 * 1000L

/** 翻页列表的状态。[hasMore] 为 true 时滚到底部可以接着取 */
data class PodcastListState<T>(
    val items: List<T> = emptyList(),
    val loading: Boolean = false,
    /** 正在从头取，旧内容可能还在 */
    val refreshing: Boolean = false,
    val hasMore: Boolean = false,
    val error: UiText? = null
)

/**
 * 一页一页往下取的列表。
 *
 * 位移按请求的条数 [pageSize] 推进，服务端给少了也不会重复取；重复的按 [key] 去掉。
 * 换了来源就取消还没回来的请求，晚到的结果不会盖住新的
 */
internal class PodcastPages<T>(
    private val scope: CoroutineScope,
    private val pageSize: Int,
    private val key: (T) -> Any
) {
    private val list = MutableStateFlow(PodcastListState<T>())
    val state: StateFlow<PodcastListState<T>> = list.asStateFlow()

    /** 离线时不再往下取，也不重试 */
    var offline = false

    private var fetch: (suspend (offset: Int) -> NeteasePodcastPage<T>)? = null
    private var offset = 0

    /** 从头取还没有结果。取回来的要换掉屏幕上的旧内容，中间跳过几页或重试都一样 */
    private var replacing = false
    private var job: Job? = null

    /** 从头取。[keepItems] 为 true 时，新的一页回来之前先留着旧内容 */
    fun open(keepItems: Boolean = false, source: suspend (offset: Int) -> NeteasePodcastPage<T>) {
        job?.cancel()
        fetch = source
        offset = 0
        replacing = true
        list.value = PodcastListState(items = if (keepItems) list.value.items else emptyList())
        load()
    }

    /** 第一页已经取过了，直接换上，往后翻时才用 [source] 接着取。没取到的话 [retry] 会从头再取 */
    fun show(first: Result<NeteasePodcastPage<T>>, source: suspend (offset: Int) -> NeteasePodcastPage<T>) {
        job?.cancel()
        fetch = source
        replacing = first.isFailure
        offset = if (replacing) 0 else pageSize
        list.value = first.fold(
            { page -> PodcastListState(page.items.distinctBy(key), hasMore = page.hasMore) },
            { error -> PodcastListState(error = failureReason(error)) }
        )
        // 这一页全是不能播的，列表是空的，不会有人滑到底去触发加载
        if (list.value.items.isEmpty()) loadMore()
    }

    /** 内容先留着，不再往下取，也不重试 */
    fun freeze() {
        job?.cancel()
        fetch = null
        list.update { PodcastListState(it.items) }
    }

    /** 清空，等着 [show] 给第一页 */
    fun showLoading() {
        freeze()
        list.value = PodcastListState(loading = true)
    }

    fun loadMore() {
        if (idle && list.value.hasMore) load()
    }

    /** 重试没取到的那一页 */
    fun retry() {
        if (idle && list.value.error != null) load()
    }

    private val idle: Boolean get() = !offline && job?.isActive != true

    private fun load() {
        val source = fetch ?: return
        list.update { it.copy(loading = true, refreshing = replacing, error = null) }
        job = scope.launch {
            val known = if (replacing) emptyList() else list.value.items
            runCatchingNonCancellation { nextPage(source, known) }
                .logFailure(TAG) { "load podcast page failed: offset=$offset" }
                .onSuccess { page ->
                    replacing = false
                    list.value = PodcastListState(known + page.items, hasMore = page.hasMore)
                }
                .onFailure { error ->
                    // 换了来源以后，旧请求晚到的网络错误不能写到新列表上
                    ensureActive()
                    list.update { it.copy(loading = false, refreshing = false, hasMore = false, error = failureReason(error)) }
                }
        }
    }

    /** 整页都是见过的内容时接着往下取，不然列表没有变长，就不会再触发加载。等的时候离线了就先停下，剩下的联网以后再取 */
    private suspend fun nextPage(source: suspend (Int) -> NeteasePodcastPage<T>, known: List<T>): NeteasePodcastPage<T> {
        val seen = known.mapTo(HashSet(), key)
        repeat(MAX_EMPTY_PAGES) {
            val page = source(offset)
            // 换了来源以后才回来的不算数，新列表的位移不能跟着动
            currentCoroutineContext().ensureActive()
            offset += pageSize
            val fresh = page.items.filter { seen.add(key(it)) }
            if (fresh.isNotEmpty() || !page.hasMore || offline) return NeteasePodcastPage(fresh, page.hasMore)
        }
        return NeteasePodcastPage()
    }
}
