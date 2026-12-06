package moe.ouom.neriplayer.ui.screen.tab.settings.heartbeat

import java.text.Collator
import java.util.Locale
import moe.ouom.neriplayer.common.search.SearchTextMatcher
import moe.ouom.neriplayer.data.model.heartbeat.DislikeEntry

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

/** 排序依据。 */
internal enum class DislikeSortField {
    NAME,
    SUBTITLE,
    CREATED_TIME,
    SUPPRESS_COUNT,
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
 * 排序：稳定排序，取值相同的条目保持原顺序。
 *
 * 中文按拼音排列（与歌单页同一套 [Collator] 口径），未设置次数的条目
 * 无论升降序都排在末尾——把「没设置」当成 0 参与升序会让它们挤到最前，
 * 与用户「按抑制次数看谁管得最狠」的意图相反。
 */
internal fun sortItems(
    items: List<DislikeListItem>,
    order: DislikeSortOrder,
): List<DislikeListItem> {
    if (items.size < 2) return items
    val collator = runCatching { Collator.getInstance(Locale.getDefault()) }.getOrNull()
    val comparator = when (order.field) {
        DislikeSortField.NAME -> compareByText(collator) { it.name }
        DislikeSortField.SUBTITLE -> compareByText(collator) { it.subtitle }
        DislikeSortField.CREATED_TIME -> compareBy { it.entry.createdAtMs }
        // C2：SUPPRESS_COUNT 不用 comparator.reversed()——那会把 null 翻到最前。
        // 单独写 descending 比较器：只反转数值部分，null 永远排最后。
        DislikeSortField.SUPPRESS_COUNT -> compareSuppressCount(order.descending)
    }
    return items.sortedWith(if (order.descending && order.field != DislikeSortField.SUPPRESS_COUNT) comparator.reversed() else comparator)
}

/**
 * C2：抑制次数专用比较器。
 *
 * null（跟随全局默认、未显式设置次数）无论升降序都排最后：
 * 直接对升序比较器取 reversed() 会把 null 翻到最前，与用户意图相反。
 */
private fun compareSuppressCount(descending: Boolean): Comparator<DislikeListItem> =
    Comparator { left, right ->
        val leftCount = left.entry.suppressCount
        val rightCount = right.entry.suppressCount
        when {
            leftCount == null && rightCount == null -> 0
            leftCount == null -> 1
            rightCount == null -> -1
            else -> if (descending) rightCount.compareTo(leftCount) else leftCount.compareTo(rightCount)
        }
    }

/** 文本比较：Collator 缺席时退回默认字符串比较，不让排序因环境差异崩溃。 */
private fun compareByText(
    collator: Collator?,
    selector: (DislikeListItem) -> String,
): Comparator<DislikeListItem> = Comparator { left, right ->
    val leftText = selector(left)
    val rightText = selector(right)
    if (collator != null) collator.compare(leftText, rightText) else leftText.compareTo(rightText)
}

/**
 * 完整管线：筛选 → 搜索 → 排序。
 *
 * 抽成一个函数是为了让 ViewModel 与测试走同一条路径：
 * 三步的顺序会影响结果（筛选与搜索可互换，但排序必须最后），
 * 固化成一处就不会出现两个调用点顺序不同。
 */
internal fun buildVisibleItems(
    items: List<DislikeListItem>,
    query: String,
    filter: DislikeFilter,
    sort: DislikeSortOrder,
    nowMs: Long,
    defaultSuppressCount: Int,
): List<DislikeListItem> =
    sortItems(
        searchItems(applyFilter(items, filter, nowMs, defaultSuppressCount), query),
        sort,
    )