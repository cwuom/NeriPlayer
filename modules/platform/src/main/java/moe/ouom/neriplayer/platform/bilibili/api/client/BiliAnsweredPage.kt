package moe.ouom.neriplayer.platform.bilibili.api.client

import moe.ouom.neriplayer.data.model.bilibili.collection.CollectionArchiveItem
import moe.ouom.neriplayer.data.model.bilibili.collection.CollectionArchivePage
import moe.ouom.neriplayer.data.model.bilibili.collection.FavResourceId
import moe.ouom.neriplayer.data.model.bilibili.collection.FavResourcePage
import org.json.JSONObject

private const val RESOURCE_TYPE_VIDEO = 2

/** 平台回的一页原来的样子，还没有去重，读不懂的条目也占着一条 */
internal class BiliAnsweredPage(
    val ownerId: Long,
    val totals: List<Int>,
    val entries: List<FavResourceId>,
    val hasMore: Boolean
)

/**
 * 各页合在一起说不说得通；说不通的只能拿来加歌，不能拿来断定少了什么
 *
 * 每一页都写明属于 [ownerId]、报的总数全都一样，条目都读得懂、没有重复、不比总数多，
 * 而且只有最后一页说后面没有了
 */
internal fun List<BiliAnsweredPage>.fitTogether(ownerId: Long): Boolean {
    val entries = flatMap { it.entries }
    val total = flatMap { it.totals }.distinct().singleOrNull() ?: return false
    return all { it.ownerId == ownerId } &&
        entries.all { it.type > 0 && it.id > 0L } &&
        entries.distinct().size == entries.size && entries.size <= total &&
        indexOfFirst { !it.hasMore } == lastIndex
}

/** 编号接口一次给出的全部编号，读得懂的留下 */
internal fun List<FavResourceId>.asListedIds(mediaId: Long): BiliPagedItems<FavResourceId> = BiliPagedItems(
    items = filter { it.type > 0 && it.id > 0L }.distinct(),
    total = size,
    addsUp = listOf(BiliAnsweredPage(mediaId, listOf(size), this, hasMore = false)).fitTogether(mediaId)
)

/** 没写属于谁的照样能用，写明是别的收藏夹或合集的不能 */
internal fun belongsTo(ownerId: Long, answered: Long): Boolean = answered == ownerId || answered <= 0L

internal fun FavResourcePage.answered(): BiliAnsweredPage = BiliAnsweredPage(
    ownerId = info.mediaId,
    totals = listOf(if (saysTotal) info.count else -1),
    entries = items.map { FavResourceId(it.type, it.id) },
    hasMore = hasMore
)

/** 合集的一页，[shown] 是给界面用的，[answered] 是原来的样子 */
internal class BiliCollectionAnswer(val shown: CollectionArchivePage, val answered: BiliAnsweredPage)

/** 总数在两处各写了一遍，少了哪一处都说不通 */
internal fun JSONObject.answeredCollectionPage(page: Int, pageSize: Int): BiliAnsweredPage {
    val meta = optJSONObject("meta") ?: JSONObject()
    val total = meta.optInt("total", -1)
    val archives = optJSONArray("archives")
    return BiliAnsweredPage(
        ownerId = meta.optLong("season_id"),
        totals = listOf(total, optJSONObject("page")?.optInt("total", -1) ?: -1),
        entries = List(archives?.length() ?: 0) { FavResourceId(RESOURCE_TYPE_VIDEO, archives?.optJSONObject(it)?.optLong("aid") ?: 0L) },
        hasMore = page * pageSize < total
    )
}

internal fun List<BiliCollectionAnswer>.mergedCollection(
    seasonId: Long,
    missingPages: Int,
    failure: Throwable?
): BiliPagedItems<CollectionArchiveItem> {
    val own = filter { belongsTo(seasonId, it.answered.ownerId) }
    return BiliPagedItems(
        items = own.flatMap { it.shown.items }.distinctBy { it.bvid.ifBlank { it.aid.toString() } },
        missingPages = missingPages + size - own.size,
        failure = failure,
        total = own.maxOfOrNull { it.shown.meta.total } ?: 0,
        addsUp = missingPages == 0 && map { it.answered }.fitTogether(seasonId)
    )
}
