package moe.ouom.neriplayer.ui.component.common

import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import java.io.IOException
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.first
import moe.ouom.neriplayer.common.logging.NPLogger

/** 保存标签顺序，返回是否成功；失败时标签栏要退回原来的顺序 */
internal suspend fun saveTabOrder(tag: String, save: suspend () -> Unit): Boolean = try {
    save()
    true
} catch (error: IOException) {
    NPLogger.e(tag, "保存标签顺序失败", error)
    false
}

/** 等用户自己翻一次页，返回停下来时是哪一页 */
internal suspend fun PagerState.awaitNextPage(): Int {
    snapshotFlow { isScrollInProgress }.dropWhile { !it }.first { !it }
    return currentPage
}

/**
 * 顺序变化（拖动排序保存、国际化切换）时，在同一次组合里把分页挪到原来那个标签上，
 * 否则旧页码会先对上别的标签，闪一下错误的页面和选中态。返回当前显示的标签。
 * 还没选过标签（[holdTab] 为 false）时不保持：启动时顺序陆续读出来，应该停在新的第一个标签上。
 */
@Composable
internal fun <T : Any> keepPagerOnTabAcrossReorder(
    pagerState: PagerState,
    orderedTabs: List<T>,
    holdTab: Boolean
): T? {
    val previousOrder = remember { arrayOf(orderedTabs) }
    if (previousOrder[0] == orderedTabs) return orderedTabs.getOrNull(pagerState.currentPage)
    val shownTab = previousOrder[0].getOrNull(pagerState.currentPage)
    previousOrder[0] = orderedTabs
    if (!holdTab) return orderedTabs.getOrNull(pagerState.currentPage)
    val targetPage = orderedTabs.indexOf(shownTab)
    if (targetPage >= 0 && targetPage != pagerState.currentPage) pagerState.requestScrollToPage(targetPage)
    return shownTab?.takeIf { targetPage >= 0 } ?: orderedTabs.getOrNull(pagerState.currentPage)
}
