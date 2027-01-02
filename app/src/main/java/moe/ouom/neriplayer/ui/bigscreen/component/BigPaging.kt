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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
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

/**
 * 新内容不一定接在末尾的列表，重试以后靠它找新来的在哪
 *
 * [keys] 是现在的每一项，[topRow] 是眼前最上面那一行，原来的都不在了就是人已经滚到别处。
 * 前面插进新的以后每一行会错开，所以不能只认那一行的第一项
 */
internal class BigArrivals(val keys: () -> List<Any>, val topRow: () -> List<Any>, val scrollTo: suspend (Int) -> Unit)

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
    private var place: List<Any> = emptyList()
    private var pressedWithKeys = false

    /** 新内容只会接在末尾的列表不用管 */
    var arrivals: BigArrivals? = null

    /** 焦点是不是在重试按钮上 */
    var onButton = false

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
        place = arrivals?.topRow?.invoke().orEmpty()
        pressedWithKeys = onButton
        grownPage = more.page ?: 0
        ask(count, more.load)
    }

    /** 平台说失败了就是没取到。说不出页数的平台不一定报告失败，取完以后还是这么多条也算 */
    fun settle(count: Int, more: BigMore) {
        failed = more.error != null
        if (failed) askedAt = count
        waiting = failed || if (more.page == null) askedAt == count else blankPages(count, more.page) >= MaxBlankPages
        stalled = waiting || if (arrivals == null) landingIndex == count else landingIndex >= 0
    }

    /** 焦点接走以前按钮不能先消失，不然分不清是人走开了还是按钮没了 */
    fun showsButton(more: BigMore) = stalled && (more.available || arrivals != null && landingIndex >= 0)

    /** 已经连着几页没有能显示的。页数往回走是换了一次搜索，重新数 */
    private fun blankPages(count: Int, page: Int): Int {
        if (count != grownTo || page < grownPage) {
            grownTo = count
            grownPage = page
        }
        return page - grownPage
    }

    suspend fun land(count: Int, more: BigMore, nearEnd: () -> Boolean) {
        val list = arrivals
        if (list != null) return landOnArrival(list, count, more, nearEnd)
        if (landingIndex !in 0..<count) return
        landing.requestWhenLaidOut()
        landingIndex = -1
    }

    private suspend fun landOnArrival(list: BigArrivals, count: Int, more: BigMore, nearEnd: () -> Boolean) {
        if (landingIndex < 0) return
        // 一次重试会取好几样，先等到齐再挑；有一样迟迟不来，就先落到已经来了的上面
        if (more.loading) delay(ArrivalPatienceMillis)
        val first = list.keys().indexOfFirst { it !in known }
        if (first < 0 && more.available) return
        if (stillWaiting(list, nearEnd)) {
            // 插到前面的在屏幕外，要先滚过去
            if (first in 0..<known.size) list.scrollTo(first)
            place = list.topRow()
            // 什么新的都没有，按钮也要消失了，就落到它旁边的最后一项
            landingIndex = if (first < 0) count - 1 else first
            landing.requestWhenLaidOut()
        }
        landingIndex = -1
        stalled = waiting
    }

    /** 等的时候焦点已经走开，或者已经滚到别处，就不把人拉走 */
    private fun stillWaiting(list: BigArrivals, nearEnd: () -> Boolean) =
        (onButton || !pressedWithKeys) && (nearEnd() || list.topRow().any { it in place })

    fun Modifier.landing(index: Int): Modifier = if (index == landingIndex) focusRequester(landing) else this
}

/** [key] 换了就是另一份内容，重新算 */
@Composable
internal fun rememberBigPaging(key: Any?, count: Int, more: BigMore, nearEnd: () -> Boolean): BigPaging {
    val paging = remember(key) { BigPaging() }
    val load by rememberUpdatedState(more.load)
    val failed = more.error != null
    LaunchedEffect(paging, more.available, more.loading, count, failed, more.page, paging.retries) {
        if (!more.loading) paging.settle(count, more)
        paging.land(count, more, nearEnd)
        if (!more.available || more.loading || paging.waiting) return@LaunchedEffect
        snapshotFlow(nearEnd).first { it }
        paging.ask(count, load)
    }
    return paging
}

@Composable
internal fun BigRetryMore(paging: BigPaging, count: Int, more: BigMore, modifier: Modifier = Modifier) = Row(
    modifier = modifier.onFocusChanged { paging.onButton = it.hasFocus }.padding(start = 10.dp, top = 6.dp),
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
private const val ArrivalPatienceMillis = 2_000L
