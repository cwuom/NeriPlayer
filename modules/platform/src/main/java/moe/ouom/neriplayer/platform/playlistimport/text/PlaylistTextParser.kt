package moe.ouom.neriplayer.platform.playlistimport.text

import java.util.Locale
import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportDraft
import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportEntry
import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportFormat
import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportOrder
import moe.ouom.neriplayer.platform.playlistimport.link.PlaylistImportLink

const val MAX_PLAYLIST_IMPORT_ENTRIES = 2000
private const val MAX_PLAYLIST_IMPORT_TEXT_CHARS = 2_000_000

internal data class ParsedPlaylistText(
    val format: PlaylistImportFormat,
    val name: String? = null,
    val entries: List<PlaylistImportEntry> = emptyList(),
    val links: List<PlaylistImportLink> = emptyList(),
    val resolvedOrder: PlaylistImportOrder = PlaylistImportOrder.TITLE_FIRST,
    /** 被当成歌单名、从歌曲里拿走的第一行 */
    val leadingTitle: String? = null
)

/**
 * 把剪贴板文本解析成待匹配的歌曲列表。
 *
 * 依次尝试 JSON（含落雪导出）、M3U、带表头的表格，最后按行解析纯文本；
 * 文本里的歌单分享链接单独收集，由调用方联网展开。
 *
 * [firstLineIsSong] 为 true 时不再把孤零零的第一行猜成歌单名，它就是一首歌。
 */
fun parsePlaylistImportText(
    rawText: String,
    order: PlaylistImportOrder = PlaylistImportOrder.AUTO,
    firstLineIsSong: Boolean = false
): PlaylistImportDraft {
    val text = rawText.removePrefix("\uFEFF").take(MAX_PLAYLIST_IMPORT_TEXT_CHARS).trim()
    if (text.isEmpty()) return PlaylistImportDraft.Empty
    val parsed = parseJsonPlaylistText(text)
        ?: parseM3uPlaylistText(text)
        ?: parseTablePlaylistText(text)
        ?: parsePlainPlaylistText(text, order, firstLineIsSong)
    return parsed.toDraft()
}

private fun ParsedPlaylistText.toDraft(): PlaylistImportDraft {
    val seen = HashSet<String>()
    val unique = entries.filter { seen.add(it.duplicateKey()) }
    val kept = unique.take(MAX_PLAYLIST_IMPORT_ENTRIES)
    val distinctLinks = links.distinct()
    if (kept.isEmpty() && distinctLinks.isEmpty()) return PlaylistImportDraft.Empty
    return PlaylistImportDraft(
        format = if (kept.isEmpty()) PlaylistImportFormat.SHARE_LINK else format,
        name = name?.trim()?.takeIf { it.isNotEmpty() },
        entries = kept,
        links = distinctLinks,
        duplicateCount = entries.size - unique.size,
        truncatedCount = unique.size - kept.size,
        resolvedOrder = resolvedOrder,
        leadingTitle = leadingTitle
    )
}

/**
 * 把一条条链接展开出来的歌曲并进已有列表：去重，并且总数不超过上限。
 *
 * 被上限挡在外面的歌也记着，后面的链接再带出同一首时不会重复计进 [truncatedCount]。
 */
class PlaylistImportMerger(base: List<PlaylistImportEntry> = emptyList()) {
    private val seen = HashSet<String>()
    private val kept = ArrayList<PlaylistImportEntry>()

    /** 去重之后因为超过上限没能留下的歌曲数 */
    var truncatedCount: Int = 0
        private set

    val entries: List<PlaylistImportEntry> get() = kept.toList()

    init {
        add(base)
    }

    fun add(extra: List<PlaylistImportEntry>) {
        extra.forEach { entry ->
            if (!seen.add(entry.duplicateKey())) return@forEach
            if (kept.size < MAX_PLAYLIST_IMPORT_ENTRIES) kept += entry else truncatedCount++
        }
    }
}

private fun PlaylistImportEntry.duplicateKey(): String {
    neteaseSongId?.let { return "netease:$it" }
    biliBvid?.let { return "bili:$it:${biliPage ?: 1}" }
    qqSongMid?.let { return "qq:$it" }
    return "${title.duplicateText()}\u0000${artist.duplicateText()}"
}

private val duplicateWhitespaceRegex = Regex("\\s+")

private fun String.duplicateText(): String {
    return trim().lowercase(Locale.ROOT).replace(duplicateWhitespaceRegex, " ")
}
