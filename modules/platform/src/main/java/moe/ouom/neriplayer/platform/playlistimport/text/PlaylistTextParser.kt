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
    val resolvedOrder: PlaylistImportOrder = PlaylistImportOrder.TITLE_FIRST
)

/**
 * 把剪贴板文本解析成待匹配的歌曲列表。
 *
 * 依次尝试 JSON（含落雪导出）、M3U、带表头的表格，最后按行解析纯文本；
 * 文本里的歌单分享链接单独收集，由调用方联网展开。
 */
fun parsePlaylistImportText(
    rawText: String,
    order: PlaylistImportOrder = PlaylistImportOrder.AUTO
): PlaylistImportDraft {
    val text = rawText.removePrefix("﻿").take(MAX_PLAYLIST_IMPORT_TEXT_CHARS).trim()
    if (text.isEmpty()) return PlaylistImportDraft.Empty
    val parsed = parseJsonPlaylistText(text)
        ?: parseM3uPlaylistText(text)
        ?: parseTablePlaylistText(text)
        ?: parsePlainPlaylistText(text, order)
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
        resolvedOrder = resolvedOrder
    )
}

/** [truncatedCount] 是去重之后因为超过上限被丢掉的歌曲数 */
data class PlaylistImportMerge(
    val entries: List<PlaylistImportEntry>,
    val truncatedCount: Int = 0
)

/** 把链接展开出来的歌曲并进已有列表：去重，并且总数不超过上限 */
fun mergePlaylistImportEntries(
    base: List<PlaylistImportEntry>,
    extra: List<PlaylistImportEntry>
): PlaylistImportMerge {
    val seen = HashSet<String>()
    val unique = (base + extra).filter { seen.add(it.duplicateKey()) }
    val kept = unique.take(MAX_PLAYLIST_IMPORT_ENTRIES)
    return PlaylistImportMerge(kept, unique.size - kept.size)
}

private fun PlaylistImportEntry.duplicateKey(): String {
    neteaseSongId?.let { return "netease:$it" }
    biliBvid?.let { return "bili:$it" }
    qqSongMid?.let { return "qq:$it" }
    return "${title.duplicateText()}\u0000${artist.duplicateText()}"
}

private val duplicateWhitespaceRegex = Regex("\\s+")

private fun String.duplicateText(): String {
    return trim().lowercase(Locale.ROOT).replace(duplicateWhitespaceRegex, " ")
}
