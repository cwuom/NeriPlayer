package moe.ouom.neriplayer.ui.screen.tab.settings.heartbeat

import java.text.CollationKey
import java.text.Collator
import java.util.Locale
import moe.ouom.neriplayer.common.search.SearchTextMatcher
import moe.ouom.neriplayer.common.search.pinyinSortText
import moe.ouom.neriplayer.data.model.heartbeat.DislikeEntry
import moe.ouom.neriplayer.data.model.heartbeat.DislikeKind

/** 列表分类筛选，与下拉菜单五项一一对应。 */
internal enum class DislikeFilter {
    /** 永久拉黑 + 抑制中 + 日期生效中；不含失效 */
    ALL,
    PERMANENT,
    SUPPRESS,
    DATE,
    /** 已失效但仍在宽限期内，等待手动或自动清理 */
    EXPIRED,
}

/**
 * 条目类型筛选。
 *
 * 为什么单开一维而不并进排序：歌曲与歌手的名称不是同一维度
 * （歌曲是歌名、歌手是歌手名），混在一起排序没有任何可解释的顺序。
 * 拆成独立筛选后，用户先决定看哪一类，再决定类内怎么排，语义清楚。
 */
internal enum class DislikeKindFilter {
    SONG,
    ARTIST,
    ;

    /** 是否包含该类型的条目。 */
    fun accepts(kind: DislikeKind): Boolean = when (this) {
        SONG -> kind == DislikeKind.SONG
        ARTIST -> kind == DislikeKind.ARTIST
    }
}

/**
 * 排序依据。
 *
 * 只保留「名称」与「加入时间」两项：类型筛选已把两类条目分开，
 * 原先的「歌手」字段对歌手条目全是常量「歌手」，没有排序意义；
 * 「抑制次数」属于策略维度而非查看顺序，一并移除。
 */
internal enum class DislikeSortField {
    NAME,
    CREATED_TIME,
}

/** 排序方式：字段 + 升降序。 */
internal data class DislikeSortOrder(
    val field: DislikeSortField,
    val descending: Boolean,
)

/**
 * 列表里的一行。
 *
 * 为什么不是裸 [DislikeEntry]：条目只存身份键，歌名、歌手与封面要在运行时解析。
 * 把解析结果与条目装在一起，排序与搜索才有可比较的文本，
 * 同时不必把展示字段写进存储结构——那些字段会随曲库变化，存下来只会过期。
 */
internal data class DislikeListItem(
    val entry: DislikeEntry,
    val name: String,
    val subtitle: String,
    val coverUrl: String?,
)

/**
 * 分类筛选。
 *
 * 失效条目只出现在 [DislikeFilter.EXPIRED]，不再进入前四类：
 * 用户已经看不到它的拦截效果，混在「全部」里只会让列表充满无效条目。
 *
 * @param nowMs 当前时刻，用于判定日期与抑制是否已失效
 * @param defaultSuppressCount 全局默认抑制次数，老条目没有显式次数时按它判定
 */
internal fun applyFilter(
    items: List<DislikeListItem>,
    filter: DislikeFilter,
    nowMs: Long,
    defaultSuppressCount: Int,
): List<DislikeListItem> {
    fun DislikeListItem.isExpired(): Boolean =
        entry.isExhaustedAt(nowMs, defaultSuppressCount)

    return when (filter) {
        DislikeFilter.ALL -> items.filter { !it.isExpired() }
        DislikeFilter.PERMANENT -> items.filter { it.entry.permanent }
        // A4：null 表示跟随全局默认，按 effectiveSuppressCount 判断，
        // 否则迁移来的老条目会漏出「抑制」分类。纯日期条目不算抑制。
        DislikeFilter.SUPPRESS -> items.filter { item ->
            val entry = item.entry
            val followsDefault = entry.suppressCount == null && entry.blockUntilMs == null
            (entry.suppressCount != null || followsDefault) &&
                entry.effectiveSuppressCount(defaultSuppressCount) != null &&
                !entry.permanent && !item.isExpired()
        }
        DislikeFilter.DATE -> items.filter {
            it.entry.blockUntilMs != null && !it.entry.permanent && !it.isExpired()
        }
        DislikeFilter.EXPIRED -> items.filter { it.isExpired() }
    }
}

/**
 * 类型筛选。
 *
 * 单独成函数而不是塞进 [applyFilter] 的 when：两者维度正交，
 * 合在一个 when 里会让分支数相乘，CRAP 复杂度直接翻倍。
 * 拆开后各是一次线性过滤，复杂度都是 1。
 */
internal fun applyKindFilter(
    items: List<DislikeListItem>,
    kindFilter: DislikeKindFilter,
): List<DislikeListItem> = items.filter { kindFilter.accepts(it.entry.kind) }

/**
 * 搜索：匹配名称或副标题，使用仓库统一的 [SearchTextMatcher]。
 *
 * 空查询直接返回原列表，不走匹配器：避免每帧都做一次无意义的
 * 归一化与打分，也保证清空搜索框时列表瞬间复原。
 */
internal fun searchItems(
    items: List<DislikeListItem>,
    query: String,
): List<DislikeListItem> {
    if (query.isBlank()) return items
    val index = SearchTextMatcher.index(items) { item ->
        listOf(SearchTextMatcher.value(item.name, bias = 2), SearchTextMatcher.value(item.subtitle))
    }
    return index.filterAndRank(query)
}

/**
 * 排序键。
 *
 * 与媒体库歌单页同一套口径：先比拼音形式让中英文穿插，
 * 拼音相同再比原文，避免同音字顺序随机。
 */
private sealed interface SortKey {
    /** 缺失值（空文本、无标记时间）无论升降序都排在末尾 */
    val missing: Boolean

    class Text(val key: CollationKey?, val tieBreaker: CollationKey?) : SortKey {
        override val missing: Boolean get() = key == null
    }

    data class Number(val value: Long, override val missing: Boolean = false) : SortKey
}

/**
 * 排序：稳定排序，取值相同的条目保持原顺序。
 *
 * 中文按拼音排列，与歌单页同一套 [Collator] 与 [pinyinSortText] 口径：
 * 系统排序器会把汉字整体排在拉丁字母之后，不转拼音则中英文歌名分成两段，
 * 看起来就是「乱序」。缺失值（空名称、标记时间为 0）无论升降序都沉底。
 */
internal fun sortItems(
    items: List<DislikeListItem>,
    order: DislikeSortOrder,
): List<DislikeListItem> {
    if (items.size < 2) return items
    val collator = runCatching { Collator.getInstance(Locale.getDefault()) }.getOrNull()
    val keyed = items.map { item -> item to sortKeyOf(item, order.field, collator) }
    val comparator = Comparator<Pair<DislikeListItem, SortKey>> { (_, left), (_, right) ->
        when {
            left.missing != right.missing -> if (left.missing) 1 else -1
            left.missing -> 0
            else -> {
                val compared = when {
                    left is SortKey.Text && right is SortKey.Text ->
                        checkNotNull(left.key).compareTo(right.key).takeIf { it != 0 }
                            ?: checkNotNull(left.tieBreaker).compareTo(right.tieBreaker)
                    left is SortKey.Number && right is SortKey.Number ->
                        left.value.compareTo(right.value)
                    else -> 0
                }
                if (order.descending) -compared else compared
            }
        }
    }
    return keyed.sortedWith(comparator).map { it.first }
}

private fun sortKeyOf(
    item: DislikeListItem,
    field: DislikeSortField,
    collator: Collator?,
): SortKey = when (field) {
    DislikeSortField.NAME -> textKey(item.name, collator)
    // 迁移来的老条目没有标记时间，按 0 视为缺失沉底，而不是当成 1970 年参与排序
    DislikeSortField.CREATED_TIME -> item.entry.createdAtMs.let {
        SortKey.Number(it, missing = it <= 0L)
    }
}

private fun textKey(value: String, collator: Collator?): SortKey.Text {
    val trimmed = value.trim()
    if (trimmed.isEmpty()) return SortKey.Text(null, null)
    // 极端环境下拿不到 Collator 时退化为缺失键：宁可全部保持原序，
    // 也不让排序抛异常把整个列表打挂
    if (collator == null) return SortKey.Text(null, null)
    return SortKey.Text(
        collator.getCollationKey(pinyinSortText(trimmed)),
        collator.getCollationKey(trimmed),
    )
}

/**
 * 完整管线：分类筛选 → 类型筛选 → 搜索 → 排序。
 *
 * 抽成一个函数是为了让 ViewModel 与测试走同一条路径：
 * 四步的顺序会影响结果（前三步可互换，但排序必须最后），
 * 固化成一处就不会出现两个调用点顺序不同。
 */
internal fun buildVisibleItems(
    items: List<DislikeListItem>,
    query: String,
    filter: DislikeFilter,
    kindFilter: DislikeKindFilter,
    sort: DislikeSortOrder,
    nowMs: Long,
    defaultSuppressCount: Int,
): List<DislikeListItem> =
    sortItems(
        searchItems(
            applyKindFilter(
                applyFilter(items, filter, nowMs, defaultSuppressCount),
                kindFilter,
            ),
            query,
        ),
        sort,
    )