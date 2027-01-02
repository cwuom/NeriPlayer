package moe.ouom.neriplayer.data.search

import moe.ouom.neriplayer.common.search.SearchTextMatcher
import java.util.Locale

internal const val DEFAULT_EXPLORE_SEARCH_HISTORY_LIMIT = 15

fun exploreSearchHistoryForDisplay(
    enabled: Boolean,
    history: List<String>
): List<String> {
    return if (enabled) history else emptyList()
}

internal fun shouldRecordExploreSearchHistory(
    query: String,
    enabled: Boolean
): Boolean {
    return enabled && query.trim().isNotBlank()
}

fun exploreSearchHistoryRecordKeyword(
    query: String,
    enabled: Boolean,
    history: List<String>
): String? {
    val normalizedQuery = query.trim()
    if (!shouldRecordExploreSearchHistory(normalizedQuery, enabled)) {
        return null
    }
    return resolveExploreSearchKeyword(
        query = normalizedQuery,
        history = exploreSearchHistoryForDisplay(enabled, history)
    )
}

internal fun updatedExploreSearchHistory(
    current: List<String>,
    query: String,
    limit: Int = DEFAULT_EXPLORE_SEARCH_HISTORY_LIMIT
): List<String> {
    val normalizedQuery = query.trim()
    if (normalizedQuery.isBlank() || limit <= 0) {
        return current.take(limit.coerceAtLeast(0))
    }

    return buildList {
        add(normalizedQuery)
        current.forEach { item ->
            val normalizedItem = item.trim()
            if (
                normalizedItem.isNotBlank() &&
                !normalizedItem.equals(normalizedQuery, ignoreCase = true) &&
                none { it.equals(normalizedItem, ignoreCase = true) }
            ) {
                add(normalizedItem)
            }
        }
    }.take(limit)
}

/** 打的字母正好是某条记录的全拼或首字母时换成那条记录，其余情况照用户打的搜 */
fun resolveExploreSearchKeyword(
    query: String,
    history: List<String>
): String {
    val typed = query.trim()
    if (typed.length < 2) return typed

    val records = history.map(String::trim)
    // 以前就按这几个字母搜过，说明要的就是它们本身
    val typedText = foldedText(typed)
    if (records.any { foldedText(it).hasWordOrBeginning(typedText) }) return typed

    val letters = searchSpellings(typed).firstOrNull() ?: return typed
    val spellings = records.map { it to pinyinSpellings(it) }
    val match = spellings.firstOrNull { (_, pinyin) -> pinyin.firstOrNull() == letters }
        ?: spellings.firstOrNull { (_, pinyin) -> letters in pinyin }
    return match?.first ?: typed
}

private fun String.hasWordOrBeginning(typed: String): Boolean {
    return startsWith(typed) || typed in split(HistoryWordSeparator)
}

/** 统一全角半角和大小写后的原文，空格和标点还在 */
private fun foldedText(text: String): String = SearchTextMatcher.tokensOf(text).firstOrNull().orEmpty()

/** 整条记录的全拼和首字母，没有汉字时为空 */
private fun pinyinSpellings(record: String): List<String> = searchSpellings(record).drop(1)

/** 去掉空格和标点后连成一个词，依次是原文、全拼、首字母 */
private fun searchSpellings(text: String): List<String> {
    return SearchTextMatcher.tokensOf(text.filter(Char::isLetterOrDigit).lowercase(Locale.ROOT))
}

private val HistoryWordSeparator = Regex("[^\\p{L}\\p{Nd}]+")
