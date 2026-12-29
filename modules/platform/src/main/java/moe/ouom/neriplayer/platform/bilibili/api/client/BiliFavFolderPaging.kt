package moe.ouom.neriplayer.platform.bilibili.api.client

import moe.ouom.neriplayer.data.model.bilibili.collection.FavResourceItem
import moe.ouom.neriplayer.data.model.bilibili.collection.FavResourcePage

private const val MAX_PAGES_PAST_TOTAL = 5

/**
 * 按总数算出的页都读完了，平台仍说还有下一页时接着往后读几页，只为多拿到几个视频
 *
 * 没有新内容或有一页读不出来就停，前面读到的都留着
 */
internal suspend fun List<FavResourcePage>.readPastReportedTotal(
    mediaId: Long,
    nextPage: Int,
    loadPage: suspend (Int) -> Result<FavResourcePage>
): BiliPagedItems<FavResourceItem> {
    var pages = this
    for (page in nextPage until nextPage + MAX_PAGES_PAST_TOTAL) {
        if (!pages.last().hasMore) break
        val loaded = loadPage(page)
        val next = loaded.getOrNull() ?: return pages.merged(mediaId, failure = loaded.exceptionOrNull())
        val before = pages.merged(mediaId).items.size
        pages = pages + next
        if (pages.merged(mediaId).items.size == before) break
    }
    return pages.merged(mediaId)
}

/** 把各页合成一份，读得懂的都留下；和第一页写明是两个收藏夹的那几页不要，算没拿到 */
internal fun List<FavResourcePage>.merged(
    mediaId: Long,
    missingPages: Int = 0,
    failure: Throwable? = null
): BiliPagedItems<FavResourceItem> {
    val shownId = first().info.mediaId.takeIf { it > 0L } ?: mediaId
    val own = filter { belongsTo(shownId, it.info.mediaId) }
    return BiliPagedItems(
        items = own.flatMap { it.items }.filter { it.type > 0 && it.id > 0L }.distinctBy { it.type to it.id },
        missingPages = missingPages + size - own.size,
        failure = failure,
        total = own.maxOfOrNull { it.info.count } ?: 0,
        addsUp = missingPages == 0 && failure == null && map { it.answered() }.fitTogether(mediaId)
    )
}
