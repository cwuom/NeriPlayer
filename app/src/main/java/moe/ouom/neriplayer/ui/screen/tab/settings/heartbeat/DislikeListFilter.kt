package moe.ouom.neriplayer.ui.screen.tab.settings.heartbeat

import java.text.CollationKey
import java.text.Collator
import java.util.Locale
import moe.ouom.neriplayer.common.search.SearchTextMatcher
import moe.ouom.neriplayer.common.search.pinyinSortText
import moe.ouom.neriplayer.data.model.heartbeat.DislikeEntry
import moe.ouom.neriplayer.data.model.heartbeat.DislikeKind

/** 名单条目的完整身份：同一段 key 可能同时是歌曲和歌手，必须带上类型。 */
internal typealias DislikeRef = Pair<String, DislikeKind>

internal val DislikeEntry.ref: DislikeRef get() = key to kind

/**
 * 条目当前所处的分组，四组互不重叠。
 *
 * 概览条、筛选芯片和行内徽标共用这一份判定，计数才能和列表对得上；
 * 同时设了次数和天数的条目归到「计次」，行内徽标再把天数一起显示出来。
 */
internal enum class DislikeStatus { PERMANENT, COUNT, DATE, EXPIRED }

internal fun DislikeEntry.statusAt(nowMs: Long): DislikeStatus = when {
    !isBlockingAt(nowMs) -> DislikeStatus.EXPIRED
    permanent -> DislikeStatus.PERMANENT
    suppressCount != null -> DislikeStatus.COUNT
    blockUntilMs != null -> DislikeStatus.DATE
    else -> DislikeStatus.PERMANENT
}

internal enum class DislikeKindFilter {
    ALL,
    SONG,
    ARTIST,
    ;

    fun accepts(kind: DislikeKind): Boolean = when (this) {
        ALL -> true
        SONG -> kind == DislikeKind.SONG
        ARTIST -> kind == DislikeKind.ARTIST
    }
}

internal enum class DislikeSortOrder { RECENT, OLDEST, NAME_ASC, NAME_DESC }

/**
 * 列表行的展示数据。
 *
 * [name] 为空表示条目没有存名字（旧版本标记、元信息还没拉到），由界面换成占位文案。
 */
internal data class DislikeListItem(
    val entry: DislikeEntry,
    val name: String?,
    val subtitle: String?,
    val coverUrl: String?,
    val status: DislikeStatus,
)

internal fun DislikeEntry.toListItem(nowMs: Long): DislikeListItem = DislikeListItem(
    entry = this,
    name = title?.trim()?.takeIf { it.isNotEmpty() } ?: fallbackArtistName(),
    subtitle = subtitle?.trim()?.takeIf { it.isNotEmpty() },
    coverUrl = coverUrl?.takeIf { it.isNotBlank() },
    status = statusAt(nowMs),
)

/** 按名字建的歌手键本身就带着名字，没存标题时直接拿来用。 */
private fun DislikeEntry.fallbackArtistName(): String? {
    if (kind != DislikeKind.ARTIST || !key.startsWith(ARTIST_NAME_KEY_PREFIX)) return null
    return key.removePrefix(ARTIST_NAME_KEY_PREFIX).takeIf { it.isNotBlank() }
}

/** 概览卡的统计：总数按类型拆分，状态分布只算当前类型筛选下的条目。 */
internal data class DislikeOverview(
    val songCount: Int = 0,
    val artistCount: Int = 0,
    val statusCounts: Map<DislikeStatus, Int> = emptyMap(),
) {
    val total: Int get() = songCount + artistCount
    val visibleTotal: Int get() = statusCounts.values.sum()
    val blockingCount: Int get() = visibleTotal - countOf(DislikeStatus.EXPIRED)

    fun countOf(status: DislikeStatus): Int = statusCounts[status] ?: 0
}

internal fun buildOverview(
    items: List<DislikeListItem>,
    kindFilter: DislikeKindFilter,
): DislikeOverview = DislikeOverview(
    songCount = items.count { it.entry.kind == DislikeKind.SONG },
    artistCount = items.count { it.entry.kind == DislikeKind.ARTIST },
    statusCounts = items.filter { kindFilter.accepts(it.entry.kind) }
        .groupingBy { it.status }
        .eachCount(),
)

internal fun searchItems(
    items: List<DislikeListItem>,
    query: String,
): List<DislikeListItem> {
    if (query.isBlank()) return items
    val index = SearchTextMatcher.index(items) { item ->
        listOf(
            SearchTextMatcher.value(item.name.orEmpty(), bias = 2),
            SearchTextMatcher.value(item.subtitle.orEmpty()),
        )
    }
    return index.filterAndRank(query)
}

internal fun buildVisibleItems(
    items: List<DislikeListItem>,
    query: String,
    status: DislikeStatus?,
    kindFilter: DislikeKindFilter,
    sort: DislikeSortOrder,
): List<DislikeListItem> {
    val filtered = items.filter { item ->
        kindFilter.accepts(item.entry.kind) && (status == null || item.status == status)
    }
    // 有搜索词时按匹配度排：用户要找的是「最像的那条」，不是排序规则下的第一条
    return if (query.isBlank()) sortItems(filtered, sort) else searchItems(filtered, query)
}

/**
 * 旧版本只存了键、没有标记时间，迁移时按原顺序补了很小的序号。
 * 这些条目没有真实时间，排序时一律沉底，界面上也不显示日期。
 */
internal fun DislikeEntry.hasKnownMarkTime(): Boolean = createdAtMs >= EARLIEST_REAL_MARK_MS

internal fun sortItems(
    items: List<DislikeListItem>,
    order: DislikeSortOrder,
): List<DislikeListItem> {
    if (items.size < 2) return items
    return when (order) {
        DislikeSortOrder.RECENT -> sortByMarkTime(items, descending = true)
        DislikeSortOrder.OLDEST -> sortByMarkTime(items, descending = false)
        DislikeSortOrder.NAME_ASC -> sortByName(items, descending = false)
        DislikeSortOrder.NAME_DESC -> sortByName(items, descending = true)
    }
}

private fun sortByMarkTime(items: List<DislikeListItem>, descending: Boolean): List<DislikeListItem> {
    val (known, unknown) = items.partition { it.entry.hasKnownMarkTime() }
    val ordered = known.sortedBy { it.entry.createdAtMs }
    // 没有真实时间的条目按迁移时的原顺序接在末尾
    return (if (descending) ordered.asReversed() else ordered) + unknown.sortedBy { it.entry.createdAtMs }
}

private class NameKey(val primary: CollationKey, val tieBreaker: CollationKey)

private fun sortByName(items: List<DislikeListItem>, descending: Boolean): List<DislikeListItem> {
    // 极端环境下拿不到 Collator 时保持原序，不让排序把整个列表打挂
    val collator = runCatching { Collator.getInstance(Locale.getDefault()) }.getOrNull() ?: return items
    val keyed = items.map { item -> item to nameKeyOf(item.name, collator) }
    val (named, unnamed) = keyed.partition { it.second != null }
    val comparator = Comparator<Pair<DislikeListItem, NameKey?>> { (_, left), (_, right) ->
        val l = checkNotNull(left)
        val r = checkNotNull(right)
        l.primary.compareTo(r.primary).takeIf { it != 0 } ?: l.tieBreaker.compareTo(r.tieBreaker)
    }
    val ordered = named.sortedWith(if (descending) comparator.reversed() else comparator)
    // 没有名字的条目无论升降序都沉底，避免占位文案挤在最前面
    return (ordered + unnamed).map { it.first }
}

private fun nameKeyOf(name: String?, collator: Collator): NameKey? {
    val trimmed = name?.trim().orEmpty()
    if (trimmed.isEmpty()) return null
    // 中文按拼音排，和媒体库的名称排序同一口径
    return NameKey(collator.getCollationKey(pinyinSortText(trimmed)), collator.getCollationKey(trimmed))
}

private const val ARTIST_NAME_KEY_PREFIX = "artist:"

/** 2000-01-01：早于它的标记时间都是迁移时补的序号，不是真实时间。 */
internal const val EARLIEST_REAL_MARK_MS = 946_684_800_000L
