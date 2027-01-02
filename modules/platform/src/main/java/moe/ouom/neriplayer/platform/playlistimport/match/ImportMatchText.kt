package moe.ouom.neriplayer.platform.playlistimport.match

import moe.ouom.neriplayer.platform.lyrics.matching.normalizeLyricMatchText

private val bracketRegex = Regex("""[(（\[【][^)）\]】]*[)）\]】]""")
private val dashSuffixRegex = Regex("""\s+[-–—]\s+.*$""")
private val featuringTailRegex = Regex("""\s+(?:feat\.?|ft\.?|featuring)\s.*$""", RegexOption.IGNORE_CASE)
private val artistSeparatorRegex = Regex(
    """[/、,，;；&+|]|\s+(?:feat\.?|ft\.?|featuring|with|vs\.?|x|×)\s+""",
    RegexOption.IGNORE_CASE
)

/**
 * 版本标记：一边有一边没有，就不是同一个版本（原唱 / 现场 / 伴奏 / 翻唱…）。
 * 同一行里的写法归为一类，比较时按类别对齐。
 */
private val versionMarkerGroups = listOf(
    listOf("live", "现场", "演唱会", "concert", "音乐节"),
    listOf("remix", "mix", "dj", "混音", "bootleg", "mashup"),
    listOf("伴奏", "instrumental", "inst", "karaoke", "off vocal", "纯音乐", "ktv"),
    listOf("翻唱", "cover", "翻自", "原唱"),
    listOf("acoustic", "不插电", "unplugged"),
    listOf("demo", "试听"),
    listOf("sped up", "speed up", "nightcore", "加速", "slowed", "降调", "升调", "变调", "reverb"),
    listOf("女声", "男声", "童声", "女版", "男版", "戏腔", "烟嗓"),
    listOf("piano", "钢琴", "吉他", "guitar", "八音盒", "交响", "orchestra"),
    listOf("铃声", "片段", "cut", "tv size", "short ver")
)
/** 这些「版」和原曲是同一份录音，不算另一个版本 */
private val neutralEditions = listOf(
    "完整版", "原版", "正式版", "专辑版", "录音室版", "单曲版", "重制版", "新版", "标准版", "豪华版",
    "纪念版", "精选版", "高清版", "无损版", "电影版", "电视剧版", "剧场版", "动画版", "游戏版", "原声版"
)
private val versionMarkerRegexes = versionMarkerGroups.map { group ->
    Regex(group.joinToString("|") { marker ->
        // 英文标记要整词匹配，否则 mix 会命中 mixtape，live 会命中 alive
        if (marker.all { it.code < 128 }) """(?<![a-z0-9])${Regex.escape(marker)}(?![a-z0-9])""" else Regex.escape(marker)
    })
}

/** 这样结尾的，整段都是在说版本 */
private val versionNoteRegex = Regex("""版$|(?<![a-z0-9])(?:version|ver|edition|edit|(?:re)?mix)$""")

/** 全文归一：简繁合并、全半角合并、去标点、小写 */
internal fun normalizeImportText(value: String): String = normalizeLyricMatchText(value)

/** 去掉括号内容、「 - xxx 版」尾巴和 feat 后缀，只留歌名主体 */
internal fun importTitleCore(value: String): String =
    normalizeImportText(importTitleWithoutNotes(value)).ifEmpty { normalizeImportText(value) }

/** 同 [importTitleCore]，但不归一，留着原来的写法 */
internal fun importTitleWithoutNotes(value: String): String = value.replace(bracketRegex, " ")
    .replace(dashSuffixRegex, " ")
    .replace(featuringTailRegex, " ")

/** 文本里出现了哪几类版本标记 */
internal fun importVersionMarkers(value: String): Set<Int> {
    val normalized = normalizeImportText(value)
    val markers = versionMarkerRegexes.indices.filterTo(HashSet()) { versionMarkerRegexes[it].containsMatchIn(normalized) }
    // 上面没列到的「抖音版」「治愈版」之类统一算一类，免得把改编版当成原曲
    if (markers.isEmpty() && hasVariantEdition(value)) markers += versionMarkerRegexes.size
    return markers
}

/** 整段话只是版本说明，比如「Live」「完整版」「feat. 某人」；「钢琴人」里虽然有钢琴，却是歌名 */
internal fun isImportVersionNote(value: String): Boolean {
    val text = normalizeImportText(value)
    if (versionNoteRegex.containsMatchIn(text) || featuringTailRegex.matchesAt(" $value", 0)) return true
    val rest = versionMarkerRegexes.fold(text) { left, marker -> marker.replace(left, " ") }
    return rest != text && rest.none(Char::isLetter)
}

/**
 * 用户想要的版本：歌名里的标记都算；歌手那一栏只看括号里的说明（「周杰伦 (Live)」），
 * 名字本身不算，否则「DJ Snake」会被当成点名要 DJ 版。
 */
internal fun importWantedVersionMarkers(title: String, artist: String): Set<Int> {
    val artistNotes = bracketRegex.findAll(artist).joinToString(" ") { it.value }
    return importVersionMarkers(title) + importVersionMarkers(artistNotes)
}

/** 括号里或「 - 」后面以「版」结尾、又不是完整版 / 专辑版这类同一录音的说明 */
private fun hasVariantEdition(value: String): Boolean {
    val notes = bracketRegex.findAll(value).map { it.value } + listOfNotNull(dashSuffixRegex.find(value)?.value)
    return notes.any { note ->
        val text = normalizeImportText(note).compact()
        text.endsWith("版") && neutralEditions.none(text::endsWith)
    }
}

internal fun splitImportArtists(value: String): List<String> {
    return value.replace(bracketRegex, " ")
        .split(artistSeparatorRegex)
        .map(::normalizeImportText)
        .filter { it.isNotEmpty() }
        .distinct()
}

internal fun String.compact(): String = replace(" ", "")

/** 两段文本按二元组重合度算相似度，范围 0..1；对错别字和多一两个字比较宽容 */
internal fun bigramSimilarity(left: String, right: String): Double {
    val a = left.compact()
    val b = right.compact()
    if (a.isEmpty() || b.isEmpty()) return 0.0
    if (a == b) return 1.0
    if (a.length < 2 || b.length < 2) return 0.0
    val leftGrams = a.windowed(2).groupingBy { it }.eachCount()
    val rightGrams = b.windowed(2).groupingBy { it }.eachCount()
    val shared = leftGrams.entries.sumOf { (gram, count) -> minOf(count, rightGrams[gram] ?: 0) }
    return 2.0 * shared / (a.length - 1 + b.length - 1)
}
