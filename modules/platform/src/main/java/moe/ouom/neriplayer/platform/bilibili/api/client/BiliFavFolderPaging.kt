package moe.ouom.neriplayer.platform.bilibili.api.client

import java.io.IOException
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.bilibili.collection.FavResourceItem
import moe.ouom.neriplayer.data.model.bilibili.collection.FavResourcePage

private const val MAX_PAGES_PAST_TOTAL = 5

/**
 * 按总数算出的页都读完了，平台仍说还有下一页时接着往后读几页，只为多拿到几个视频
 *
 * 没有新内容就停。停下时平台还说后面有，或哪一页读不出来，都算缺了一页
 */
internal suspend fun List<FavResourcePage>.readPastReportedTotal(
    nextPage: Int,
    loadPage: suspend (Int) -> FavResourcePage
): BiliPagedItems<FavResourceItem> {
    val pages = toMutableList()
    var read = pages.merged()
    for (page in nextPage until nextPage + MAX_PAGES_PAST_TOTAL) {
        if (!pages.last().hasMore) break
        try {
            pages += loadPage(page)
        } catch (error: IOException) {
            NPLogger.w("NERI-BiliClient", "收藏夹没能读到头: mediaId=${pages.first().info.mediaId}, page=$page", error)
            return pages.merged(missingPages = 1, failure = error)
        }
        val before = read.items.size
        read = pages.merged()
        if (read.items.size == before) break
    }
    return read
}

/**
 * 把各页合成一份，有一处对不上就算缺了一页：每页都是这个收藏夹、条目都认得出也没有重复、
 * 空页后面没有别的内容、最后一页说没有了
 */
internal fun List<FavResourcePage>.merged(
    missingPages: Int = 0,
    failure: Throwable? = null
): BiliPagedItems<FavResourceItem> {
    val own = filter { it.info.mediaId == first().info.mediaId }
    val entries = own.flatMap { it.items }
    val items = entries.filter { it.type > 0 && it.id > 0L }.distinctBy { it.type to it.id }
    val consistent = own.size == size && items.size == entries.size && !last().hasMore &&
        own.zipWithNext().none { (page, next) -> page.items.isEmpty() && next.items.isNotEmpty() }
    return BiliPagedItems(
        items = items,
        missingPages = if (consistent) missingPages else maxOf(missingPages, 1),
        failure = failure,
        total = own.fold(0) { most, page -> maxOf(most, page.info.count) }
    )
}
