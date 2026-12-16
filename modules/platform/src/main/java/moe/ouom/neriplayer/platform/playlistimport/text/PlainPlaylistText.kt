package moe.ouom.neriplayer.platform.playlistimport.text

import java.util.Locale
import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportEntry
import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportFormat
import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportOrder
import moe.ouom.neriplayer.platform.playlistimport.link.PlaylistImportLink
import moe.ouom.neriplayer.platform.playlistimport.link.extractKugouCodes
import moe.ouom.neriplayer.platform.playlistimport.link.extractPlaylistImportUrls
import moe.ouom.neriplayer.platform.playlistimport.link.recognizePlaylistImportLink

private val playlistNameLabelRegex = Regex(
    """^(?:歌单名称?|歌单标题|播放列表|playlist(?:\s*name)?|list\s*name)\s*[:：]\s*(.+)$""",
    RegexOption.IGNORE_CASE
)
private val headingRegex = Regex("""^#{1,6}\s+(.+)$""")
private val quotedNameRegex = Regex("""[「『《“"]([^「」『』《》“”"]{1,60})[」』》”"]""")
private val shareLabelNameRegex = Regex("""(?:歌单|专辑)\s*[|｜:：]\s*(.{1,60})$""")
private val artistListSeparatorRegex = Regex("""[/、]""")
private val titleBracketRegex = Regex("""[(（\[【][^)）\]】]*[)）\]】]""")
private val orderWhitespaceRegex = Regex("""\s+""")

private const val MIN_LINES_WITH_LEADING_TITLE = 3
private const val MAX_LEADING_TITLE_LENGTH = 40

/** 一组两段式文本里，出现下面的把握才认定顺序，否则保留对调读法交给匹配去试 */
private const val ORDER_CERTAIN_MARGIN = 2

internal data class PlaylistOrderDecision(
    val order: PlaylistImportOrder,
    val certain: Boolean,
    /** 用户亲手选的顺序，连默认按列读的宽间隔文本也要跟着改 */
    val explicit: Boolean = false
)

internal fun parsePlainPlaylistText(
    text: String,
    order: PlaylistImportOrder,
    firstLineIsSong: Boolean = false
): ParsedPlaylistText {
    val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
    val stripBareNumbers = hasSequentialBareNumbering(lines)
    val scan = PlainPlaylistScan()
    lines.forEach { line -> scan.accept(line, stripBareNumbers) }
    val leadingTitle = if (firstLineIsSong) null else scan.promoteLeadingTitle(lines.firstOrNull())
    val decision = resolvePlaylistOrder(order, scan.lines.map { it.line })
    return ParsedPlaylistText(
        format = PlaylistImportFormat.PLAIN_TEXT,
        name = scan.name,
        leadingTitle = leadingTitle,
        entries = scan.lines.map { it.toEntry(decision) },
        links = scan.links,
        resolvedOrder = decision.order
    )
}

private class ScannedPlaylistLine(val line: PlainPlaylistLine, val songLink: PlaylistImportLink?) {
    fun toEntry(decision: PlaylistOrderDecision): PlaylistImportEntry {
        val entry = line.toEntry(decision.order, decision.certain, decision.explicit)
        return when (songLink) {
            is PlaylistImportLink.NeteaseSong -> entry.copy(neteaseSongId = songLink.id)
            is PlaylistImportLink.BiliVideo -> entry.copy(biliBvid = songLink.bvid, biliPage = songLink.page)
            is PlaylistImportLink.QQSong -> entry.copy(qqSongMid = songLink.mid)
            else -> entry
        }
    }
}

private class PlainPlaylistScan {
    var name: String? = null
    val links = mutableListOf<PlaylistImportLink>()
    val lines = mutableListOf<ScannedPlaylistLine>()

    fun accept(line: String, stripBareNumbers: Boolean) {
        val urls = extractPlaylistImportUrls(line)
        val recognized = urls.mapNotNull(::recognizePlaylistImportLink)
        val collectionLinks = recognized.filterNot { it.isSong } + extractKugouCodes(line)
        val remainder = urls.fold(line) { text, url -> text.replace(url, " ") }.trim()
        val songLinks = recognized.filter { it.isSong }
        if (collectionLinks.isNotEmpty()) {
            links += collectionLinks
            name = name ?: shareBlurbName(remainder)
            songLinks.forEach { lines += ScannedPlaylistLine(linkOnlyLine(line), it) }
            return
        }
        val label = playlistNameLabelRegex.find(remainder) ?: headingRegex.find(remainder)
        if (label != null) {
            name = name ?: label.groupValues[1].trim()
            return
        }
        if (remainder.startsWith("//") || remainder.startsWith("#")) return
        // 一行里贴了好几条单曲链接时每条都是一首歌；行里的文字只说得清第一首
        val parsed = parsePlainPlaylistLine(remainder, stripBareNumbers)
        val described = songLinks.firstOrNull().takeIf { parsed != null }
        if (parsed != null) lines += ScannedPlaylistLine(songLinkLine(parsed, described), described)
        songLinks.drop(if (parsed != null) 1 else 0).forEach { lines += ScannedPlaylistLine(linkOnlyLine(line), it) }
    }

    private fun linkOnlyLine(raw: String) = PlainPlaylistLine(listOf(""), PlainPlaylistLine.Kind.TITLE_ONLY, raw = raw)

    /**
     * 第一行孤零零一个标题、后面跟着一整份「歌名 - 歌手」时，它是歌单名而不是歌。
     * 带序号的第一行会被剥掉序号，和原文对不上，不会被误认。
     *
     * 这终究是猜的，所以把拿走的那一行返回出去：界面上会告诉用户，并且能一键改回「这是一首歌」。
     */
    fun promoteLeadingTitle(firstLine: String?): String? {
        if (name != null || firstLine == null || lines.size < MIN_LINES_WITH_LEADING_TITLE) return null
        val head = lines.first()
        val title = head.line.parts.singleOrNull() ?: return null
        if (head.songLink != null || head.line.kind != PlainPlaylistLine.Kind.TITLE_ONLY) return null
        if (title != firstLine || title.length > MAX_LEADING_TITLE_LENGTH) return null
        val rest = lines.drop(1)
        val paired = rest.count { it.line.kind != PlainPlaylistLine.Kind.TITLE_ONLY }
        if (paired * 5 < rest.size * 4) return null
        name = title
        lines.removeAt(0)
        return title
    }

    /** 单曲分享语里书名号外的文字是寒暄，不当歌手 */
    private fun songLinkLine(parsed: PlainPlaylistLine, songLink: PlaylistImportLink?): PlainPlaylistLine {
        val fixedOrder = parsed.kind == PlainPlaylistLine.Kind.ORDERED || parsed.kind == PlainPlaylistLine.Kind.COLUMNS
        if (songLink == null || !fixedOrder) return parsed
        return parsed.copy(parts = parsed.parts.take(1), kind = PlainPlaylistLine.Kind.TITLE_ONLY, wholeLine = null)
    }
}

private fun shareBlurbName(text: String): String? {
    quotedNameRegex.find(text)?.let { return it.groupValues[1].trim() }
    return shareLabelNameRegex.find(text.substringBefore('@').trim())?.groupValues?.get(1)?.trim()
}

internal fun resolvePlaylistOrder(
    requested: PlaylistImportOrder,
    lines: List<PlainPlaylistLine>
): PlaylistOrderDecision {
    if (requested != PlaylistImportOrder.AUTO) return PlaylistOrderDecision(requested, certain = true, explicit = true)
    val splits = lines.filter { it.kind == PlainPlaylistLine.Kind.SPLIT }
    val lefts = splits.map { it.parts[0] }
    val rights = splits.map { it.parts[1] }
    // 歌手会在一份歌单里反复出现，歌名很少重复；带括号的多半是歌名，用 / 、 连接的多半是歌手
    val artistOnLeft = (repeatCount(lefts) - repeatCount(rights)) * 2 +
        (lefts.count(::looksLikeArtistList) - rights.count(::looksLikeArtistList)) +
        (rights.count(::looksLikeVersionedTitle) - lefts.count(::looksLikeVersionedTitle))
    return when {
        artistOnLeft > 0 -> PlaylistOrderDecision(
            order = PlaylistImportOrder.ARTIST_FIRST,
            certain = artistOnLeft >= ORDER_CERTAIN_MARGIN
        )
        else -> PlaylistOrderDecision(
            order = PlaylistImportOrder.TITLE_FIRST,
            certain = -artistOnLeft >= ORDER_CERTAIN_MARGIN
        )
    }
}

private fun repeatCount(values: List<String>): Int {
    val normalized = values.map { it.lowercase(Locale.ROOT).replace(orderWhitespaceRegex, " ") }
    return normalized.size - normalized.toSet().size
}

private fun looksLikeArtistList(value: String): Boolean {
    return artistListSeparatorRegex.containsMatchIn(value.replace(titleBracketRegex, ""))
}

private fun looksLikeVersionedTitle(value: String): Boolean = titleBracketRegex.containsMatchIn(value)

private val extInfRegex = Regex("""^#EXTINF:\s*(-?\d+(?:\.\d+)?)[^,]*,(.*)$""", RegexOption.IGNORE_CASE)
private val m3uPlaylistNameRegex = Regex("""^#PLAYLIST:\s*(.+)$""", RegexOption.IGNORE_CASE)

/** M3U 的 EXTINF 约定是「歌手 - 歌名」，没有 EXTINF 的条目退回文件名 */
internal fun parseM3uPlaylistText(text: String): ParsedPlaylistText? {
    if (!text.contains("#EXTM3U", ignoreCase = true) && !text.contains("#EXTINF", ignoreCase = true)) {
        return null
    }
    var name: String? = null
    var pending: PlainPlaylistLine? = null
    val lines = mutableListOf<PlainPlaylistLine>()
    for (line in text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }) {
        val extInf = extInfRegex.find(line)
        when {
            extInf != null -> {
                pending?.let(lines::add)
                val durationMs = (extInf.groupValues[1].toDoubleOrNull() ?: 0.0)
                    .takeIf { it > 0.0 }?.let { (it * 1_000.0).toLong() } ?: 0L
                pending = parsePlainPlaylistLine(extInf.groupValues[2])?.copy(durationMs = durationMs)
            }
            line.startsWith("#") -> m3uPlaylistNameRegex.find(line)?.let { name = it.groupValues[1].trim() }
            else -> {
                lines += pending ?: parsePlainPlaylistLine(m3uFileTitle(line)) ?: continue
                pending = null
            }
        }
    }
    pending?.let(lines::add)
    if (lines.isEmpty()) return null
    val decision = PlaylistOrderDecision(PlaylistImportOrder.ARTIST_FIRST, certain = false)
    return ParsedPlaylistText(
        format = PlaylistImportFormat.M3U,
        name = name,
        entries = lines.map { it.toEntry(decision.order, decision.certain) },
        resolvedOrder = decision.order
    )
}

private fun m3uFileTitle(path: String): String {
    return path.substringBefore('?').trimEnd('/', '\\').substringAfterLast('/').substringAfterLast('\\')
}
