package moe.ouom.neriplayer.data.local.playlist.sort

/*
 * NeriPlayer - A unified Android player for streaming music and videos from multiple online platforms.
 * Copyright (C) 2025-2025 NeriPlayer developers
 * https://github.com/cwuom/NeriPlayer
 *
 * This software is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this software.
 * If not, see <https://www.gnu.org/licenses/>.
 *
 * File: moe.ouom.neriplayer.data.local.playlist.sort/PlaylistOrderImport
 * Updated: 2026/12/02
 */

import moe.ouom.neriplayer.data.identity.identity
import moe.ouom.neriplayer.data.local.media.displayArtist
import moe.ouom.neriplayer.data.local.media.LOCAL_METADATA_PLACEHOLDERS
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.local.playlist.artist.splitLocalArtistNames
import moe.ouom.neriplayer.data.model.SongItem
import java.text.Normalizer

/**
 * 一行自定义顺序。
 *
 * [secondary] 是同一行里的第二个字段。txt 的 `a - b` 不区分「歌名 - 歌手」和「歌手 - 歌名」，
 * 匹配时两种摆法都会尝试；csv 的列含义是固定的（[fixedOrientation]），只按「歌名, 歌手」匹配。
 *
 * [wholeLine] 是 txt 里未剥序号、未拆分的整行：`2001: A Space Odyssey`、`AC | DC`
 * 这类会被序号或分隔符规则切坏的歌名，靠它精确命中。
 *
 * [alternativeSplits] 是一行里有三段及以上时的其它切法：`Wonderwall - Remastered - Oasis`
 * 的歌名本身带分隔符，只按第一个分隔符切会把歌手丢进歌名里。
 */
data class PlaylistOrderEntry(
    val primary: String,
    val secondary: String? = null,
    val fixedOrientation: Boolean = false,
    val wholeLine: String? = null,
    val alternativeSplits: List<Pair<String, String>> = emptyList()
)

data class PlaylistOrderParseResult(
    val entries: List<PlaylistOrderEntry>,
    val skippedLineCount: Int,
    /** 有效行数超过 [MAX_PLAYLIST_ORDER_ENTRIES]，整份文件不解析 */
    val tooManyEntries: Boolean = false
)

/** 注释行：一个或多个 `#` 后面是空白或行尾。`#SELFIE`、`#1 Crush` 是歌名，不能当注释丢掉。 */
private val COMMENT_LINE = Regex("""^#+(?:\s|$)""")

/** 一行最多按这么多段去穷举切法，防止病态长行让候选数爆炸。 */
private const val MAX_SPLIT_FIELDS = 6

/** 有效行数上限：匹配开销是「行数 × 歌曲数」，误选的日志这类大文件不能把计算线程长时间占住。 */
const val MAX_PLAYLIST_ORDER_ENTRIES = 20_000

/**
 * 解析用户从文件导入的自定义顺序。
 *
 * 支持的写法：
 * - 每行一首歌名；
 * - `歌名 - 歌手` / `歌手 - 歌名`（`-` 两侧要有空格，`—`、`–`、`|` 不加空格也认）；
 * - `歌名,歌手` 的 csv，首行表头（如 `歌名,歌手`）会被跳过；
 * - txt 行首序号前缀，如 `1. `、`2、`、`03) `；`12 - 歌名 - 歌手` 这种「序号 + 完整两字段」
 *   也会剥掉序号，但 `1984 - David Bowie` 这类以数字开头的歌名会原样保留。
 *
 * 空行、注释行（`#` 后跟空白，如 `# 备注`；`#SELFIE` 这类歌名不算）和表头行
 * 不计入 [PlaylistOrderParseResult.skippedLineCount]。
 */
fun parsePlaylistOrderText(raw: String): PlaylistOrderParseResult {
    val lines = raw.removePrefix("\uFEFF")
        .lineSequence()
        .map(::collapseWhitespace)
        .filter { it.isNotEmpty() && !COMMENT_LINE.containsMatchIn(it) }
        .take(MAX_PLAYLIST_ORDER_ENTRIES + 1)
        .toList()
    return when {
        lines.isEmpty() -> PlaylistOrderParseResult(emptyList(), 0)
        lines.size > MAX_PLAYLIST_ORDER_ENTRIES ->
            PlaylistOrderParseResult(emptyList(), 0, tooManyEntries = true)
        isCsvHeader(lines.first()) -> parseCsvLines(lines.drop(1), hasHeader = true)
        else -> parseCsvLines(lines, hasHeader = false)
    }
}

/**
 * 把解析结果匹配到当前歌单，返回完整的新顺序。
 *
 * 按证据从强到弱分轮（见 [MatchPass]），每轮里各行按文件顺序占位，避免前面一行凭较弱的证据
 * 抢走后面一行明确点名的歌。行里写了歌手时歌手也要对得上，否则算未匹配。
 *
 * 未匹配到的条目记入 [PlaylistOrderMatch.unmatchedEntries]；文件里没提到的歌曲
 * 按原顺序追加到末尾，保证结果是当前歌单的一个完整排列。
 *
 * 匹配开销是「行数 × 歌曲数」，[checkCancelled] 每处理一行调用一次：调用方在协程里传
 * `ensureActive`，面板关掉后就能及时停下，不让放弃的扫描继续占着计算线程。
 */
fun matchPlaylistOrder(
    songs: List<SongItem>,
    entries: List<PlaylistOrderEntry>,
    checkCancelled: () -> Unit = {}
): PlaylistOrderMatch {
    val source = songs.toList()
    val keys = source.map(::songMatchKey)
    val needles = entries.map(::EntryNeedles)
    val assigned = arrayOfNulls<Int>(entries.size)
    val used = BooleanArray(source.size)
    MatchPass.entries.forEach { pass ->
        needles.forEachIndexed { entryIndex, needle ->
            if (assigned[entryIndex] != null) return@forEachIndexed
            checkCancelled()
            val songIndex = bestMatchIndex(keys, used, needle, pass) ?: return@forEachIndexed
            assigned[entryIndex] = songIndex
            used[songIndex] = true
        }
    }
    val order = ArrayList<Int>(source.size)
    val unmatched = ArrayList<String>()
    entries.forEachIndexed { entryIndex, entry ->
        val songIndex = assigned[entryIndex]
        if (songIndex == null) unmatched += describePlaylistOrderEntry(entry) else order += songIndex
    }
    val matchedCount = order.size
    source.indices.filterTo(order) { !used[it] }
    return PlaylistOrderMatch(source, keys, order, matchedCount, unmatched)
}

/**
 * 导入预览：[orderedSongs] 是按匹配那一刻的歌单快照算出的新顺序。
 *
 * 落盘前要用 [orderFor] 拿当前歌单换算，快照之后歌单被同步或别处改过（哪怕只是换了顺序，
 * 或改了参与匹配的歌名、歌手）预览就不再成立，不能拿旧顺序覆盖新状态。
 */
class PlaylistOrderMatch internal constructor(
    private val sourceSongs: List<SongItem>,
    private val sourceKeys: List<SongMatchKey>,
    private val orderedIndices: List<Int>,
    val matchedCount: Int,
    val unmatchedEntries: List<String>
) {
    val orderedSongs: List<SongItem>
        get() = orderedIndices.map(sourceSongs::get)

    val appendedCount: Int
        get() = orderedIndices.size - matchedCount

    val hasMatch: Boolean
        get() = matchedCount > 0

    /** [current] 与匹配时的快照逐首同一身份、同一位置、同一匹配键时，返回按预览重排后的 [current]；否则返回 null。 */
    fun orderFor(current: List<SongItem>): List<SongItem>? {
        if (current.size != sourceSongs.size) return null
        val unchanged = current.indices.all {
            current[it].identity() == sourceSongs[it].identity() && songMatchKey(current[it]) == sourceKeys[it]
        }
        return if (unchanged) orderedIndices.map(current::get) else null
    }
}

fun describePlaylistOrderEntry(entry: PlaylistOrderEntry): String =
    entry.secondary?.let { "${entry.primary} - $it" } ?: entry.primary

/** `1. `、`2、`、`03) ` 这类明确的序号前缀，`-` 不在其中，见 [DASH_INDEX_PREFIX]。 */
private val INDEX_PREFIX = Regex("""^\d{1,4}\s?[.、．)）:：]\s?""")

/** `12 - 歌名 - 歌手` 的序号形式；只有剩余部分还含分隔符时才算序号。 */
private val DASH_INDEX_PREFIX = Regex("""^\d{1,4}\s?-\s?(.+)""")

/**
 * 字段分隔符。输入行已经过 [collapseWhitespace]，连续空格最多一个（正则里没有 tab），正则不会在长空白上反复回溯。
 *
 * ASCII `-` 必须两侧带空格，否则 `AC-DC`、`B-52's` 这类歌名会被切开；
 * `—`、`–`、`|` 本来就很少出现在歌名里，不加空格也按分隔符处理。
 */
private val DASH_SEPARATOR = Regex("""(?: [-–—] | ?[—–|｜~～] ?)""")

/** 表头判定用精确匹配：`Track 2`、`My Song` 这类真实歌名不能被当成表头丢掉。 */
private val CSV_TITLE_HEADER_LABELS = setOf(
    "歌名", "歌曲", "曲名", "标题", "名称", "title", "name", "song", "track", "songname", "trackname"
)
private val CSV_ARTIST_HEADER_LABELS = setOf(
    "歌手", "艺术家", "艺人", "作者", "artist", "singer", "performer", "artistname"
)
private val CSV_TITLE_ONLY_HEADER_LABELS = setOf("歌名", "歌曲", "曲名", "标题")

/**
 * 把连续空白压成一个并去掉首尾空白；连续空白里有 tab 时只保留其中的 tab 作 tsv 分隔，
 * 个数不变：`Intro<tab><tab>Album` 的第二列是空的歌手，不能合并后让专辑顶上来。手写扫描保证线性。
 */
private fun collapseWhitespace(line: String): String {
    val builder = StringBuilder(line.length)
    var pendingSpace = false
    var pendingTabs = 0
    line.forEach { char ->
        if (char.isWhitespace()) {
            if (char == '\t') pendingTabs++ else pendingSpace = true
            return@forEach
        }
        if (builder.isNotEmpty()) {
            when {
                pendingTabs > 0 -> repeat(pendingTabs) { builder.append('\t') }
                pendingSpace -> builder.append(' ')
            }
        }
        pendingSpace = false
        pendingTabs = 0
        builder.append(char)
    }
    return builder.toString()
}

/** 引号外的 tab 才是 tsv 分隔符，`"Hello<tab>World",Alice` 里的 tab 属于歌名。 */
private fun hasUnquotedTab(line: String): Boolean {
    var inQuotes = false
    line.forEach { char ->
        when {
            char == '"' -> inQuotes = !inQuotes
            char == '\t' && !inQuotes -> return true
        }
    }
    return false
}

private fun isCsvHeader(line: String): Boolean {
    val fields = splitCsvLine(line)
        .map { normalizeMatchKey(it) }
        .filter { it.isNotEmpty() }
    if (fields.isEmpty()) return false
    if (fields.size == 1) return fields[0] in CSV_TITLE_ONLY_HEADER_LABELS
    // 两列都必须是表头词，避免「歌名,歌手」以外的普通数据行被误判
    return fields[0] in CSV_TITLE_HEADER_LABELS && fields[1] in CSV_ARTIST_HEADER_LABELS
}

/**
 * csv 的列位置有含义：不剥序号（`3.14` 是歌名），空的歌名列整行跳过，不能让歌手顶上来当歌名。
 *
 * 没有表头时逐行判断，不按整份文件猜格式：带逗号的行按「歌名,歌手」两列读（只有一行 `Hello,Adele`
 * 或夹在纯歌名行之间的 `Intro,Alice` 都不能丢掉歌手），`Hello, Goodbye` 这类带逗号的歌名再按整行
 * 精确匹配一次；没有逗号、带 `-` 分隔符或引号外有 tab 的行按 txt 规则解析（tab 也只看本行）。
 */
private fun parseCsvLines(rows: List<String>, hasHeader: Boolean): PlaylistOrderParseResult {
    val entries = ArrayList<PlaylistOrderEntry>(rows.size)
    var skipped = 0
    rows.forEach { line ->
        val fields = splitCsvLine(line).map { it.trim() }
        val tabSeparated = hasUnquotedTab(line)
        if (!hasHeader && (tabSeparated || fields.size < 2 || DASH_SEPARATOR.containsMatchIn(line))) {
            // 按逗号猜出来的 csv 里，没有逗号、带 `-` 分隔符或 tab 分隔的行按 txt 解析：
            // `The Beatles - Hello, Goodbye` 不能被逗号切成「The Beatles - Hello」和「Goodbye」。
            // tab 行的逗号属于歌名，不再留逗号切法
            val entry = parseTextLine(line)
            if (entry == null) skipped++ else entries += if (tabSeparated) entry else entry.withCsvSplit(fields)
            return@forEach
        }
        val title = fields.first()
        if (title.isEmpty()) {
            skipped++
        } else {
            entries += PlaylistOrderEntry(
                primary = title,
                secondary = fields.getOrNull(1)?.takeIf { it.isNotEmpty() },
                fixedOrientation = true,
                // 整行候选按 txt 规则剥掉行号：`1. Hello, Goodbye` 是带序号的歌名，不是「1. Hello」和「Goodbye」两列
                wholeLine = if (hasHeader) null else trimQuotes(stripIndexPrefix(line)).takeIf { it != title }
            )
        }
    }
    return PlaylistOrderParseResult(entries, skipped)
}

/** 逗号切出的两列也留作一种切法：`晴天 - Live,周杰伦` 的歌名本身带分隔符，按 txt 切会切坏。 */
private fun PlaylistOrderEntry.withCsvSplit(fields: List<String>): PlaylistOrderEntry {
    val title = fields.getOrNull(0).orEmpty()
    val artist = fields.getOrNull(1).orEmpty()
    if (title.isEmpty() || artist.isEmpty()) return this
    return copy(alternativeSplits = alternativeSplits + (title to artist))
}

private fun parseTextLine(line: String): PlaylistOrderEntry? {
    val whole = trimQuotes(line)
    val stripped = trimQuotes(stripIndexPrefix(line))
    if (stripped.isEmpty()) return null
    // 切分都限定段数：只用前几段，病态长行不能拆出海量字符串
    val tabColumns = stripped.split('\t', limit = 3)
    // tab 分隔的两列是用户明确给出的字段，不再拿整行去猜歌名；
    // 列位置有含义，空的第二列表示没有歌手，第三列起（专辑之类）不参与匹配
    val explicitColumns = tabColumns.size >= 2
    val fields = if (explicitColumns) {
        tabColumns.take(2).map { it.trim() }.filter { it.isNotEmpty() }
    } else {
        stripped.split(DASH_SEPARATOR, limit = MAX_SPLIT_FIELDS + 1).map { it.trim() }.filter { it.isNotEmpty() }
    }
    val primary = fields.firstOrNull() ?: return null
    // 分隔符切出来的多段要保留，不能丢掉歌手
    val dashSegments = if (explicitColumns) emptyList() else fields
    return PlaylistOrderEntry(
        primary = primary,
        secondary = if (dashSegments.size > 2) {
            dashSegments.drop(1).joinToString(" - ")
        } else {
            fields.getOrNull(1)
        },
        wholeLine = whole.takeIf { !explicitColumns && it.isNotEmpty() && it != primary },
        alternativeSplits = alternativeSplits(dashSegments)
    )
}

/** 除第一个分隔符外的每个切点各给一种 (前半, 后半) 切法；段数过多时不穷举。 */
private fun alternativeSplits(segments: List<String>): List<Pair<String, String>> {
    if (segments.size < 3 || segments.size > MAX_SPLIT_FIELDS) return emptyList()
    return (2 until segments.size).map { cut ->
        segments.take(cut).joinToString(" - ") to segments.drop(cut).joinToString(" - ")
    }
}

private fun trimQuotes(value: String): String = value.trim().trim('"', '\'', '“', '”').trim()

private fun stripIndexPrefix(line: String): String {
    val withoutBulletIndex = line.replace(INDEX_PREFIX, "").trim()
    if (withoutBulletIndex != line) return withoutBulletIndex
    // `-` 只在后面还有分隔符时才当序号：`1984 - David Bowie` 的 1984 是歌名，
    // 削掉就只剩 `David Bowie`，匹配不到本该命中的那首。
    val dashIndex = DASH_INDEX_PREFIX.find(line) ?: return line
    val remainder = dashIndex.groupValues[1].trim()
    return if (DASH_SEPARATOR.containsMatchIn(remainder)) remainder else line
}

/** csv 只用得到前两列，多切一列用来判断「至少两列」；其余丢弃，超长的 `a,a,a,…` 行不会拆出海量字符串。 */
private const val MAX_CSV_FIELDS = 3

/** 支持双引号包裹字段和 `""` 转义，逗号在引号内不切分；最多切出 [MAX_CSV_FIELDS] 列。 */
private fun splitCsvLine(line: String): List<String> {
    val fields = ArrayList<String>(2)
    val current = StringBuilder()
    var inQuotes = false
    var index = 0
    while (index < line.length) {
        val char = line[index]
        when {
            char == '"' && inQuotes && index + 1 < line.length && line[index + 1] == '"' -> {
                current.append('"')
                index++
            }
            char == '"' -> inQuotes = !inQuotes
            char == ',' && !inQuotes -> {
                fields += current.toString()
                current.clear()
                if (fields.size == MAX_CSV_FIELDS) return fields
            }
            else -> current.append(char)
        }
        index++
    }
    fields += current.toString()
    return fields
}

/**
 * 匹配轮次，按证据从强到弱排列。行是逐个提交的，只靠分数高低挡不住前面的行先拿走后面的行
 * 点名的歌，所以证据强弱要体现在轮次上；同一轮里的分数只用来在候选歌曲之间挑最像的那首。
 *
 * - 歌名、歌手都对上的最可信：`Intro,` 不能先拿走 `Intro,Alice` 点名的那首；
 *   其中署名完整对上的又先于只重叠一位歌手的：`Intro,Alice` 不能先拿走 `Intro,Alice / Bob` 点名的合唱版；
 * - 去版本后缀的歌名 + 歌手排在整行前面：`晴天,周杰伦` 应命中周杰伦的 `晴天 (Live)`，
 *   而不是标题恰好叫「晴天（周杰伦）」的上传版本；
 * - 整行排在「只对上歌名」前面：`2001: A Space Odyssey` 要命中整名那首，而不是剥掉序号后的 `A Space Odyssey`；
 * - 完整歌名排在去版本后缀前面：`Intro`、`Intro (Live)` 两行要分别落到原版以外的版本和 Live 版。
 */
private enum class MatchPass(val rule: TitleRule, val minArtistScore: Int) {
    TITLE_WITH_FULL_ARTIST(TitleRule.TITLE, minArtistScore = SCORE_ARTIST_EXACT),
    BASE_TITLE_WITH_FULL_ARTIST(TitleRule.BASE_TITLE, minArtistScore = SCORE_ARTIST_EXACT),
    TITLE_WITH_ARTIST(TitleRule.TITLE, minArtistScore = 1),
    BASE_TITLE_WITH_ARTIST(TitleRule.BASE_TITLE, minArtistScore = 1),
    WHOLE_LINE(TitleRule.WHOLE_LINE, minArtistScore = 0),
    TITLE(TitleRule.TITLE, minArtistScore = 0),
    BASE_TITLE(TitleRule.BASE_TITLE, minArtistScore = 0),
    FUZZY(TitleRule.FUZZY, minArtistScore = 0)
}

private enum class TitleRule { TITLE, BASE_TITLE, WHOLE_LINE, FUZZY }

private const val SCORE_TITLE_MATCH = 40
private const val SCORE_TITLE_CONTAINS = 30
private const val SCORE_TITLE_CONTAINED = 20
private const val SCORE_ARTIST_EXACT = 8
private const val SCORE_ARTIST_PARTIAL = 5
private const val SCORE_ARTIST_CONTAINS = 4

/**
 * 歌曲一侧参与匹配的键，只算一次。也用来判断预览之后歌名、歌手有没有被改过。
 *
 * [baseTitle] 是去掉末尾括号版本说明（如 `(Live)`）后的歌名，`光` 这类单字歌名靠它命中 `光 (Live)`；
 * `未知艺术家` 这类占位歌手按没有歌手信息处理，不能拿来否决文件里写的歌手。
 */
internal data class SongMatchKey(
    val title: String,
    val baseTitle: String?,
    val artist: String,
    val artistNames: Set<String>
)

private fun songMatchKey(song: SongItem): SongMatchKey {
    val rawTitle = song.displayName().ifBlank { song.name }
    val rawArtist = song.displayArtist().ifBlank { song.artist }
        .takeUnless { it.trim().lowercase() in LOCAL_METADATA_PLACEHOLDERS }
        .orEmpty()
    val title = normalizeMatchKey(rawTitle)
    return SongMatchKey(
        title = title,
        baseTitle = stripVersionSuffix(rawTitle)?.let(::normalizeMatchKey)?.takeIf { it.isNotEmpty() },
        artist = normalizeMatchKey(rawArtist),
        artistNames = artistNameKeys(rawArtist)
    )
}

/** 末尾一组括号：`光 (Live)`、`晴天（伴奏）`、`Song [Remastered]`。 */
private val TRAILING_BRACKET = Regex("""\s*[(（\[【]([^()（）\[\]【】]*)[)）\]】]$""")

/** 末尾用带空格的破折号隔开的一段：`晴天 - Live`、`Song – 2011 Remaster`。 */
private val TRAILING_DASH_SUFFIX = Regex("""\s+[-–—]\s+([^-–—]+)$""")

/**
 * 能认定为版本说明的括号内容。`I (Who Have Nothing)` 这类括号本身是歌名的一部分，不能剥，
 * 否则 `I` 会命中它；英文按整词认，`(Stayin' Alive)`、`(Against All Odds)` 不算。
 */
private val VERSION_SUFFIX_MARKER = Regex(
    """(?i)\b(?:live|remaster(?:ed)?|acoustic|instrumental|demo|radio edit|karaoke)\b|伴奏|现场|纯音乐|演唱会|原声|钢琴版|重制"""
)

/** 去掉末尾的版本说明后的歌名；末尾不是可识别的版本说明时返回 null。 */
private fun stripVersionSuffix(rawTitle: String): String? {
    val suffix = sequenceOf(TRAILING_BRACKET, TRAILING_DASH_SUFFIX)
        .mapNotNull { it.find(rawTitle) }
        .firstOrNull { VERSION_SUFFIX_MARKER.containsMatchIn(it.groupValues[1]) }
        ?: return null
    return rawTitle.substring(0, suffix.range.first)
}

/** 合作歌手按本地歌手页同一套规则拆开，`A/B` 和 `B/A` 视为同一组歌手。 */
private fun artistNameKeys(rawArtist: String): Set<String> =
    splitLocalArtistNames(rawArtist, unknownArtist = "")
        .map(::normalizeMatchKey)
        .filterTo(HashSet()) { it.isNotEmpty() }

private class ArtistNeedle(raw: String) {
    val key = normalizeMatchKey(raw)
    val names = artistNameKeys(raw)
}

private class Orientation(val title: String, val artist: ArtistNeedle?)

private class EntryNeedles(entry: PlaylistOrderEntry) {
    private val primary = normalizeMatchKey(entry.primary)
    private val secondary = entry.secondary?.takeIf { normalizeMatchKey(it).isNotEmpty() }

    /** (歌名, 歌手) 的候选摆法：每种切法都试「歌名 - 歌手」，txt 再试「歌手 - 歌名」 */
    val orientations: List<Orientation> = buildList {
        if (primary.isNotEmpty()) add(Orientation(primary, secondary?.let(::ArtistNeedle)))
        if (secondary != null && !entry.fixedOrientation) {
            add(Orientation(normalizeMatchKey(secondary), ArtistNeedle(entry.primary).takeIf { primary.isNotEmpty() }))
        }
        entry.alternativeSplits.forEach { (head, tail) ->
            add(Orientation(normalizeMatchKey(head), ArtistNeedle(tail)))
            if (!entry.fixedOrientation) add(Orientation(normalizeMatchKey(tail), ArtistNeedle(head)))
        }
    }.filter { it.title.isNotEmpty() }

    val wholeLine: String? = entry.wholeLine?.let(::normalizeMatchKey)?.takeIf { it.isNotEmpty() }

    /** 剥掉序号但不拆分的整行：`1. Wonderwall - Remastered` 拆开后歌手对不上，带序号的整行也对不上。 */
    val strippedWholeLine: String? = entry.wholeLine
        ?.let { normalizeMatchKey(trimQuotes(stripIndexPrefix(it))) }
        ?.takeIf { it.isNotEmpty() && it != wholeLine }
}

private fun bestMatchIndex(
    keys: List<SongMatchKey>,
    used: BooleanArray,
    needles: EntryNeedles,
    pass: MatchPass
): Int? {
    var bestIndex: Int? = null
    var bestScore = 0
    keys.forEachIndexed { index, key ->
        if (used[index]) return@forEachIndexed
        val score = scoreSong(key, needles, pass)
        // 同分时保留原顺序里更靠前的歌曲，保证结果可预期
        if (score > bestScore) {
            bestScore = score
            bestIndex = index
        }
    }
    return bestIndex
}

/** 未剥序号的整行优先：`2001: A Space Odyssey - Intro` 两种歌名都在时，选原样那首。 */
private fun wholeLineScore(key: SongMatchKey, needles: EntryNeedles): Int = when (key.title) {
    needles.wholeLine -> SCORE_TITLE_MATCH
    needles.strippedWholeLine -> SCORE_TITLE_MATCH - 1
    else -> 0
}

private fun scoreSong(key: SongMatchKey, needles: EntryNeedles, pass: MatchPass): Int {
    // 整行只做精确比较：拿整行做包含匹配，会让 `Intro - B` 这样的行命中别的 `Intro`
    if (pass.rule == TitleRule.WHOLE_LINE) return wholeLineScore(key, needles)
    return needles.orientations.maxOfOrNull { orientation ->
        val titleScore = when (pass.rule) {
            TitleRule.TITLE -> if (key.title == orientation.title) SCORE_TITLE_MATCH else 0
            // `光` 这种单字歌名在模糊轮里不做包含匹配，`光 (Live)` 靠这一轮命中
            TitleRule.BASE_TITLE -> if (key.baseTitle == orientation.title) SCORE_TITLE_MATCH else 0
            else -> fuzzyTitleScore(orientation.title, key.title)
        }
        val artistScore = artistScore(orientation.artist, key)
        when {
            titleScore == 0 || artistScore == null -> 0
            artistScore < pass.minArtistScore -> 0
            else -> titleScore + artistScore
        }
    } ?: 0
}

private fun fuzzyTitleScore(needle: String, title: String): Int = when {
    // 单字做包含匹配会命中一大片歌名
    title.isEmpty() || needle.length < 2 -> 0
    title.contains(needle) -> SCORE_TITLE_CONTAINS
    title.length >= 2 && needle.contains(title) -> SCORE_TITLE_CONTAINED
    else -> 0
}

/** 歌手对不上返回 null；没写歌手或歌曲没有歌手信息时不加分也不扣分。 */
private fun artistScore(needle: ArtistNeedle?, key: SongMatchKey): Int? = when {
    needle == null || needle.key.isEmpty() || key.artist.isEmpty() -> 0
    key.artist == needle.key || (needle.names.isNotEmpty() && needle.names == key.artistNames) ->
        SCORE_ARTIST_EXACT
    // 只对上其中一位歌手的版本要让给署名完整对上的
    needle.names.any { it in key.artistNames } -> SCORE_ARTIST_PARTIAL
    key.artist.contains(needle.key) || needle.key.contains(key.artist) -> SCORE_ARTIST_CONTAINS
    else -> null
}

/**
 * 匹配用的归一化：先做 NFKC（全角转半角，`Cafe\u0301` 与 `Café` 合成同一形式），再忽略大小写、
 * 去掉空格与标点，让 `晴天 (Live)` 和 `晴天（live）` 视为同一首。按码点处理，`𠮷` 这类扩展区汉字不会被丢掉；
 * 没有任何字母或数字的歌名（如 `!`、`❤️`）退回去掉空白和变体选择符的原文，仍可精确匹配：
 * 只剩组合记号时不能算归一化成功，否则 `❤️`、`♾️` 都只剩 U+FE0F，会被当成同一首。
 */
internal fun normalizeMatchKey(raw: String): String {
    val value = Normalizer.normalize(raw, Normalizer.Form.NFKC)
    val builder = StringBuilder(value.length)
    var hasLetterOrDigit = false
    var offset = 0
    while (offset < value.length) {
        val codePoint = value.codePointAt(offset)
        offset += Character.charCount(codePoint)
        val letterOrDigit = Character.isLetterOrDigit(codePoint)
        hasLetterOrDigit = hasLetterOrDigit || letterOrDigit
        // 变体选择符也是组合记号，但只决定字形，`I ❤️ U` 和 `I ❤ U` 必须是同一个键
        if ((letterOrDigit || isCombiningMark(codePoint)) && !isVariationSelector(codePoint)) {
            builder.appendCodePoint(Character.toLowerCase(codePoint))
        }
    }
    if (hasLetterOrDigit) return builder.toString()
    return value.filterNot { it.isWhitespace() || isVariationSelector(it.code) }.lowercase()
}

/** U+FE00..U+FE0F 只决定字形（文字 / 彩色 emoji），`❤` 和 `❤️` 是同一个歌名。 */
private fun isVariationSelector(codePoint: Int): Boolean = codePoint in 0xFE00..0xFE0F

/** 天城文元音符号这类组合记号是字的一部分，去掉会让不同的歌名归一成同一个键。 */
private fun isCombiningMark(codePoint: Int): Boolean = when (Character.getType(codePoint)) {
    Character.NON_SPACING_MARK.toInt(),
    Character.COMBINING_SPACING_MARK.toInt(),
    Character.ENCLOSING_MARK.toInt() -> true
    else -> false
}
