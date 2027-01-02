package moe.ouom.neriplayer.common.search

import com.github.promeg.pinyinhelper.Pinyin
import java.text.Normalizer
import java.util.Locale

object SearchTextMatcher {
    class Value internal constructor(
        val raw: Any?,
        val bias: Int
    )

    fun value(raw: Any?, bias: Int = 0): Value = Value(raw = raw, bias = bias)

    fun matches(query: String, vararg values: Any?): Boolean {
        return score(query, values.asIterable()) != null
    }

    fun matches(query: String, values: Iterable<Any?>): Boolean {
        return score(query, values) != null
    }

    fun score(query: String, values: Iterable<Any?>): Int? {
        val queryTokens = query.searchQueryTokens()
        if (queryTokens.isEmpty()) return 0
        return scoreCandidates(queryTokens, collapseCandidates(values))
    }

    fun tokensOf(value: String): List<String> {
        return value.searchCandidates().map { it.text }.distinct()
    }

    /**
     * keeps the expensive candidate and pinyin generation out of the query path
     */
    class Index<T> internal constructor(
        private val items: List<T>,
        private val candidates: List<List<SearchCandidate>>
    ) {
        fun filterAndRank(query: String): List<T> {
            val normalizedQuery = query.trim()
            if (normalizedQuery.isBlank()) return items

            val queryTokens = normalizedQuery.searchQueryTokens()
            if (queryTokens.isEmpty()) return items

            return items.mapIndexedNotNull { index, item ->
                val score = SearchTextMatcher.scoreCandidates(queryTokens, candidates[index])
                    ?: return@mapIndexedNotNull null
                RankedSearchItem(item = item, score = score, index = index)
            }
                .sortedWith(
                    compareBy<RankedSearchItem<T>> { it.score }
                        .thenBy { it.index }
                )
                .map { it.item }
        }
    }

    fun <T> index(
        items: List<T>,
        tokens: (T) -> Iterable<Any?>
    ): Index<T> {
        val indexedCandidates = items.map { item ->
            collapseCandidates(tokens(item))
        }
        return Index(items = items, candidates = indexedCandidates)
    }

    fun <T> filterAndRank(
        query: String,
        items: List<T>,
        tokens: (T) -> Iterable<Any?>
    ): List<T> {
        val normalizedQuery = query.trim()
        if (normalizedQuery.isBlank()) return items
        val queryTokens = normalizedQuery.searchQueryTokens()
        if (queryTokens.isEmpty()) return items

        return items
            .mapIndexedNotNull { index, item ->
                val score = scoreCandidates(
                    queryTokens = queryTokens,
                    candidates = collapseCandidates(tokens(item))
                ) ?: return@mapIndexedNotNull null
                RankedSearchItem(item = item, score = score, index = index)
            }
            .sortedWith(
                compareBy<RankedSearchItem<T>> { it.score }
                    .thenBy { it.index }
            )
            .map { it.item }
    }

    /**
     * 平台搜出来的一页用：对得上的排到前面，对不上的仍按平台给的先后跟在后面，一首都不丢
     */
    fun <T> rankMatchesFirst(
        query: String,
        items: List<T>,
        tokens: (T) -> Iterable<Any?>
    ): List<T> {
        if (query.isBlank() || items.size <= 1) return items
        val matched = filterAndRank(query, items.indices.toList()) { tokens(items[it]) }
        val isMatched = BooleanArray(items.size)
        matched.forEach { isMatched[it] = true }
        return (matched + items.indices.filterNot { isMatched[it] }).map { items[it] }
    }

    private fun scoreCandidates(
        queryTokens: List<String>,
        candidates: List<SearchCandidate>
    ): Int? {
        if (candidates.isEmpty()) return null

        var totalScore = 0
        for (queryToken in queryTokens) {
            val bestScore = candidates
                .mapNotNull { candidate -> matchScore(queryToken, candidate) }
                .minOrNull()
                ?: return null
            totalScore += bestScore
        }
        return totalScore
    }

    private fun collapseCandidates(values: Iterable<Any?>): List<SearchCandidate> {
        val minimumBiasByText = LinkedHashMap<String, Int>()
        values.forEach { value ->
            value.searchCandidates().forEach { candidate ->
                val previousBias = minimumBiasByText[candidate.text]
                if (previousBias == null || candidate.bias < previousBias) {
                    minimumBiasByText[candidate.text] = candidate.bias
                }
            }
        }
        return minimumBiasByText.map { (text, bias) ->
            SearchCandidate(text = text, bias = bias)
        }
    }
}

/** 给按“原样包含”筛选、不排序的列表用：除了原文，也认全拼和拼音首字母 */
class SearchTextQuery(query: String) {
    private val text = query.trim()
    private val letters = normalizeSearchText(text)
        .replace(SearchSeparatorRegex, "")
        .takeIf { it.isAsciiLetterOrDigitToken() }

    fun matches(value: String?): Boolean {
        if (value.isNullOrBlank()) return false
        return value.contains(text, ignoreCase = true) || letters != null && value.containsPinyin(letters)
    }
}

private data class RankedSearchItem<T>(
    val item: T,
    val score: Int,
    val index: Int
)

internal data class SearchCandidate(
    val text: String,
    val bias: Int
)

private data class PinyinToken(
    val full: String,
    val initials: String
)

private fun Any?.searchCandidates(baseBias: Int = 0): List<SearchCandidate> {
    return when (this) {
        null -> emptyList()
        is SearchTextMatcher.Value -> raw.searchCandidates(baseBias + bias)
        is Iterable<*> -> flatMap { it.searchCandidates(baseBias) }
        else -> toString().candidateTokens(baseBias)
    }
}

private fun String.searchQueryTokens(): List<String> {
    return normalizeSearchText(this)
        .split(SearchSeparatorRegex)
        .filter { it.isNotBlank() }
}

private fun String.candidateTokens(baseBias: Int): List<SearchCandidate> {
    val normalized = normalizeSearchText(this)
    if (normalized.isBlank()) return emptyList()

    val splitTokens = normalizeSearchTextPreservingCase(this)
        .split(SearchSeparatorRegex)
        .filter { it.isNotBlank() }
        .flatMap { splitCamelToken(it) }
    val compact = splitTokens.joinToString("")
    val acronym = splitTokens
        .filter { it.isNotBlank() }
        .joinToString("") { it.first().toString() }

    return buildList {
        add(SearchCandidate(text = normalized, bias = baseBias + WHOLE_TEXT_BIAS))
        splitTokens.forEach { token ->
            addWithPinyin(token, baseBias, SPLIT_TOKEN_BIAS, PINYIN_FULL_BIAS, PINYIN_INITIALS_BIAS)
        }
        if (compact.isNotBlank()) {
            addWithPinyin(compact, baseBias, COMPACT_TOKEN_BIAS, COMPACT_PINYIN_FULL_BIAS, COMPACT_PINYIN_INITIALS_BIAS)
        }
        if (acronym.length > 1) {
            add(SearchCandidate(text = acronym, bias = baseBias + ACRONYM_BIAS))
        }
    }.distinctBy { it.text to it.bias }
}

private fun MutableList<SearchCandidate>.addWithPinyin(
    text: String,
    baseBias: Int,
    textBias: Int,
    pinyinFullBias: Int,
    pinyinInitialsBias: Int
) {
    add(SearchCandidate(text = text, bias = baseBias + textBias))
    val pinyin = text.toPinyinToken() ?: return
    add(SearchCandidate(text = pinyin.full, bias = baseBias + pinyinFullBias))
    if (pinyin.initials.length > 1) {
        add(SearchCandidate(text = pinyin.initials, bias = baseBias + pinyinInitialsBias))
    }
}

private fun matchScore(query: String, candidate: SearchCandidate): Int? {
    val text = candidate.text
    return when {
        query == text -> candidate.bias
        text.startsWith(query) -> {
            PREFIX_MATCH_SCORE + candidate.bias + (text.length - query.length)
        }
        text.contains(query) -> {
            CONTAINS_MATCH_SCORE + candidate.bias + (text.indexOf(query) * 2)
        }
        query.length > 1 -> {
            text.subsequenceGapPenalty(query)?.let { gapPenalty ->
                if (!allowsFuzzySubsequence(query, text, gapPenalty)) return null
                FUZZY_MATCH_SCORE + candidate.bias + gapPenalty * 4 + (text.length - query.length)
            }
        }
        else -> null
    }
}

private fun allowsFuzzySubsequence(query: String, text: String, gapPenalty: Int): Boolean {
    if (!query.isAsciiLetterOrDigitToken() || !text.isAsciiLetterOrDigitToken()) {
        return true
    }
    if (query.firstOrNull() != text.firstOrNull()) {
        return false
    }
    return gapPenalty <= maxOf(1, query.length)
}

private fun String.subsequenceGapPenalty(query: String): Int? {
    var queryIndex = 0
    var startIndex = -1
    var endIndex = -1
    forEachIndexed { index, char ->
        if (queryIndex < query.length && char == query[queryIndex]) {
            if (startIndex < 0) startIndex = index
            endIndex = index
            queryIndex += 1
        }
    }
    if (queryIndex != query.length || startIndex < 0 || endIndex < 0) return null
    return (endIndex - startIndex + 1) - query.length
}

private fun String.isAsciiLetterOrDigitToken(): Boolean {
    return isNotEmpty() && all { it.isAsciiLowercaseOrDigit() }
}

private fun Char.isAsciiLowercaseOrDigit(): Boolean = this in 'a'..'z' || this in '0'..'9'

private fun splitCamelToken(value: String): List<String> {
    if (value.length <= 1) return listOf(value)
    val result = mutableListOf<String>()
    var start = 0
    for (index in 1 until value.length) {
        val previous = value[index - 1]
        val current = value[index]
        if (previous.isLowerCase() && current.isUpperCase()) {
            result += value.substring(start, index).lowercase(Locale.ROOT)
            start = index
        }
    }
    result += value.substring(start).lowercase(Locale.ROOT)
    return result
}

private fun normalizeSearchText(value: String): String {
    return normalizeSearchText(value, lowercase = true)
}

private fun normalizeSearchTextPreservingCase(value: String): String {
    return normalizeSearchText(value, lowercase = false)
}

private fun normalizeSearchText(value: String, lowercase: Boolean): String {
    val folded = Normalizer.normalize(value.trim(), Normalizer.Form.NFKD)
    return buildString(folded.length) {
        folded.forEach { char ->
            when {
                char.category == CharCategory.NON_SPACING_MARK -> Unit
                char == '\u3000' -> append(' ')
                lowercase -> append(char.lowercaseChar())
                else -> append(char)
            }
        }
    }
}

private fun String.toPinyinToken(): PinyinToken? {
    val full = StringBuilder(length * 2)
    val initials = StringBuilder(length)
    var hasChinese = false

    forEach { char ->
        when {
            Pinyin.isChinese(char) -> {
                val token = Pinyin.toPinyin(char).lowercase(Locale.ROOT)
                if (token.isNotBlank()) {
                    full.append(token)
                    initials.append(token.first())
                    hasChinese = true
                }
            }
            char.isLetterOrDigit() -> {
                val normalizedChar = char.lowercaseChar()
                full.append(normalizedChar)
                initials.append(normalizedChar)
            }
        }
    }

    if (!hasChinese || full.isBlank()) return null
    return PinyinToken(full = full.toString(), initials = initials.toString())
}

/**
 * 边输入边筛整个曲库时每首歌都会走到这里，所以逐字比对，不拼出整串拼音
 *
 * 只从某个字或单词的开头算起，否则输一个字母 a 就会命中几乎所有中文
 */
private fun String.containsPinyin(query: String): Boolean = indices.any { start ->
    val startsWord = start == 0 || !this[start - 1].isLetterOrDigit()
    (startsWord || Pinyin.isChinese(this[start])) &&
        (startsWithPinyin(query, start, initialsOnly = false) || startsWithPinyin(query, start, initialsOnly = true))
}

private fun String.startsWithPinyin(query: String, start: Int, initialsOnly: Boolean): Boolean {
    var matched = 0
    var hasChinese = false
    for (index in start until length) {
        val step = this[index].spelledLetters(query, matched, initialsOnly)
        if (step < 0) return false
        matched += step
        hasChinese = hasChinese || Pinyin.isChinese(this[index])
        if (matched == query.length) return hasChinese
    }
    return false
}

/** 这个字对上了 [query] 从 [from] 起的几个字母；标点算 0，对不上是 -1 */
private fun Char.spelledLetters(query: String, from: Int, initialsOnly: Boolean): Int {
    if (!Pinyin.isChinese(this)) {
        if (!isLetterOrDigit()) return 0
        return if (lowercaseChar() == query[from]) 1 else -1
    }
    val spelling = Pinyin.toPinyin(this)
    val wanted = if (initialsOnly) 1 else minOf(spelling.length, query.length - from)
    return if (spelling.regionMatches(0, query, from, wanted, ignoreCase = true)) wanted else -1
}

private val SearchSeparatorRegex = Regex("[^\\p{L}\\p{Nd}]+")

private const val WHOLE_TEXT_BIAS = 0
private const val SPLIT_TOKEN_BIAS = 2
private const val COMPACT_TOKEN_BIAS = 4
private const val PINYIN_FULL_BIAS = 6
private const val COMPACT_PINYIN_FULL_BIAS = 8
private const val ACRONYM_BIAS = 10
private const val PINYIN_INITIALS_BIAS = 12
private const val COMPACT_PINYIN_INITIALS_BIAS = 14

private const val PREFIX_MATCH_SCORE = 16
private const val CONTAINS_MATCH_SCORE = 48
private const val FUZZY_MATCH_SCORE = 96
