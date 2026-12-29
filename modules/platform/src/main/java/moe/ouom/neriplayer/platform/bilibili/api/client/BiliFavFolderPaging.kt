package moe.ouom.neriplayer.platform.bilibili.api.client

import java.io.IOException
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.bilibili.collection.FavResourceItem
import moe.ouom.neriplayer.data.model.bilibili.collection.FavResourcePage

private const val MAX_PAGES_PAST_TOTAL = 5

/**
 * 按总数算出的页都读完了，平台仍说还有下一页时接着往后读
 *
 * 总数和下一页标志都可能不准：读到没有新内容的页，或不再有下一页，就是真的到底了；
 * 多读几页还没到底，或这几页读不出来，只标记 [BiliPagedItems.unfinished]，已读到的照样能用
 */
internal suspend fun List<FavResourcePage>.readPastReportedTotal(
    nextPage: Int,
    loadPage: suspend (Int) -> FavResourcePage
): BiliPagedItems<FavResourceItem> {
    val items = distinctItems().toMutableList()
    val seen = items.mapTo(HashSet()) { it.listingKey() }
    val folder = first().info.mediaId
    var last = last()
    for (page in nextPage until nextPage + MAX_PAGES_PAST_TOTAL) {
        if (!last.hasMore) return BiliPagedItems(items)
        val more = try {
            loadPage(page)
        } catch (error: IOException) {
            NPLogger.w("NERI-BiliClient", "收藏夹没能读到头: mediaId=$folder, page=$page", error)
            return BiliPagedItems(items, unfinished = true)
        }
        // 成功但什么都没给的响应连收藏夹是谁都没说，不能当成到底了
        if (more.info.mediaId != folder) return BiliPagedItems(items, unfinished = true)
        val newItems = more.items.filter { seen.add(it.listingKey()) }
        if (newItems.isEmpty()) return BiliPagedItems(items)
        items += newItems
        last = more
    }
    return BiliPagedItems(items, unfinished = last.hasMore)
}

internal fun List<FavResourcePage>.distinctItems(): List<FavResourceItem> =
    flatMap { it.items }.distinctBy { it.listingKey() }

private fun FavResourceItem.listingKey(): String = "$type:$id:${bvid.orEmpty()}"
