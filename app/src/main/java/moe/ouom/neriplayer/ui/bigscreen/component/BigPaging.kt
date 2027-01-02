package moe.ouom.neriplayer.ui.bigscreen.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.first
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.ui.component.focus.requestWhenLaidOut
import moe.ouom.neriplayer.ui.i18n.UiText
import moe.ouom.neriplayer.ui.i18n.asString

/**
 * 一个列表的翻页情况；[loading] 指正在取，不管取的是哪一页。[error] 是没取到的原因，有的平台不给
 *
 * [page] 是取到了第几页。搜索结果会被模组拿掉，一整页都没有能显示的也算取到了，后面还要接着翻。
 * 给了它就说明没取到时一定有 [error]
 */
internal class BigMore(
    val available: Boolean, val loading: Boolean, val load: () -> Unit, val error: UiText? = null, val page: Int? = null
)

/** 新内容不一定接在末尾的列表，给出每一项的 key 和滚过去的办法，重试以后才找得到新来的在哪 */
internal class BigArrivals(val keys: () -> List<Any>, val scrollTo: suspend (Int) -> Unit)

/**
 * 滚到底自动取下一页，没取到就停下来等人按重试
 *
 * 各个平台失败后都还说有下一页，自动再取的话断网时会一直请求
 */
@Stable
internal class BigPaging {
    private var askedAt = -1
    private var grownTo = -1
    private var grownPage = 0
    private var landingIndex by mutableIntStateOf(-1)
    private val landing = FocusRequester()
    private var known: Set<Any> = emptySet()

    var arrivals: BigArrivals? = null

    var retries by mutableIntStateOf(0)
        private set

    /** 不再自己往后取，等人去按 */
    var waiting by mutableStateOf(false)
        private set

    /** 最后一行的按钮要不要显示。按过以后来的几页都没有能显示的，还在接着取，这时按钮留着，焦点才不会丢 */
    var stalled by mutableStateOf(false)
        private set

    var failed by mutableStateOf(false)
        private set

    fun ask(count: Int, load: () -> Unit) {
        // 重试可能在下一帧前就以相同的错误结束，仍要重新判断是否等待
        if (waiting) retries++
        waiting = false
        askedAt = count
        load()
    }

    /** 重试按钮在取到新内容后会消失，焦点要接到新来的第一项上 */
    fun retry(count: Int, more: BigMore) {
        landingIndex = count
        known = arrivals?.keys?.invoke().orEmpty().toSet()
        grownPage = more.page ?: 0
        ask(count, more.load)
    }

    /** 平台说失败了就是没取到。说不出页数的平台不一定报告失败，取完以后还是这么多条也算 */
    fun settle(count: Int, more: BigMore) {
        failed = more.error != null
        if (failed) askedAt = count
        waiting = failed || if (more.page == null) askedAt == count else blankPages(count, more.page) >= MaxBlankPages
        stalled = waiting || landingIndex == count
    }

    /** 已经连着几页没有能显示的。页数往回走是换了一次搜索，重新数 */
    private fun blankPages(count: Int, page: Int): Int {
        if (count != grownTo || page < grownPage) {
            grownTo = count
            grownPage = page
        }
        return page - grownPage
    }

    suspend fun land(count: Int, nearEnd: () -> Boolean) {
        if (landingIndex !in 0..<count) return
        // 插到前面的在屏幕外，要先滚过去；等的时候已经翻到别处了，就不把人拉走
        if (reachArrival(nearEnd)) landing.requestWhenLaidOut()
        landingIndex = -1
    }

    private suspend fun reachArrival(nearEnd: () -> Boolean): Boolean {
        val shown = arrivals ?: return true
        val first = shown.keys().indexOfFirst { it !in known }
        if (first !in 0..<known.size || first == landingIndex) return true
        if (!nearEnd()) return false
        shown.scrollTo(first)
        landingIndex = first
        return true
    }

    fun Modifier.landing(index: Int): Modifier = if (index == landingIndex) focusRequester(landing) else this
}

/** [key] 换了就是另一份内容，重新算 */
@Composable
internal fun rememberBigPaging(key: Any?, count: Int, more: BigMore, arrivals: BigArrivals? = null, nearEnd: () -> Boolean): BigPaging {
    val paging = remember(key) { BigPaging() }
    SideEffect { paging.arrivals = arrivals }
    val load by rememberUpdatedState(more.load)
    val failed = more.error != null
    LaunchedEffect(paging, more.available, more.loading, count, failed, more.page, paging.retries) {
        if (!more.loading) paging.settle(count, more)
        paging.land(count, nearEnd)
        if (!more.available || more.loading || paging.waiting) return@LaunchedEffect
        snapshotFlow(nearEnd).first { it }
        paging.ask(count, load)
    }
    return paging
}

@Composable
internal fun BigRetryMore(paging: BigPaging, count: Int, more: BigMore, modifier: Modifier = Modifier) = Row(
    modifier = modifier.padding(start = 10.dp, top = 6.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(16.dp)
) {
    BigLoadMoreButton(paging, count, more)
    if (more.error != null) BigLine(more.error.asString(), BigText.label, alpha = 0.7f)
}

/** 没取到时是“重试”；都取到了、只是连着几页没有能显示的，就是“加载更多” */
@Composable
internal fun BigLoadMoreButton(paging: BigPaging, count: Int, more: BigMore) {
    val retrying = paging.failed || more.page == null
    BigButton(
        text = stringResource(if (retrying) AppR.string.home_feed_retry else CoreCommonR.string.artist_load_more),
        onClick = { paging.retry(count, more) },
        icon = if (retrying) Icons.Rounded.Refresh else null,
        focusKey = "retry_more"
    )
}

internal fun LazyListState.nearEnd(): Boolean = layoutInfo.let { info ->
    info.totalItemsCount > 0 && (info.visibleItemsInfo.lastOrNull()?.index ?: 0) >= info.totalItemsCount - LoadMoreDistance
}

internal fun LazyGridState.nearEnd(): Boolean = layoutInfo.let { info ->
    info.totalItemsCount > 0 && (info.visibleItemsInfo.lastOrNull()?.index ?: 0) >= info.totalItemsCount - LoadMoreCells
}

private const val LoadMoreDistance = 8
private const val MaxBlankPages = 5
private const val LoadMoreCells = 12
