package moe.ouom.neriplayer.platform.playlistimport.text

import java.util.Locale
import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportEntry
import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportFormat

private val titleHeaders = setOf(
    "track name", "title", "name", "song", "song name", "track", "歌名", "歌曲", "歌曲名", "歌曲名称",
    "曲名", "标题", "名称"
)
private val artistHeaders = setOf(
    "artist name(s)", "artist name", "artist", "artists", "singer", "creator", "author", "歌手",
    "艺术家", "艺人", "演唱者", "作者"
)
private val albumHeaders = setOf("album name", "album", "专辑", "专辑名", "专辑名称")
private val millisecondDurationHeaders = setOf("duration (ms)", "track duration (ms)", "duration_ms", "durationms")
private val durationHeaders = setOf("duration", "length", "time", "时长")
private val markdownDividerRegex = Regex("""^[\s:|-]+$""")
private val tableDelimiters = charArrayOf(',', '\t', ';', '|')

private class TableColumns(val title: Int, val artist: Int?, val album: Int?, val duration: Int?, val durationInMs: Boolean)

/** 带表头的 CSV、TSV 与 Markdown 表格（Exportify、落雪 CSV 等）；没有可识别表头时交回按行解析 */
internal fun parseTablePlaylistText(text: String): ParsedPlaylistText? {
    val lines = text.lineSequence().filter { it.isNotBlank() }.toList()
    if (lines.size < 2) return null
    val headerLine = lines.first()
    val delimiter = tableDelimiters.maxByOrNull { delimiter -> headerLine.count { it == delimiter } }
        ?.takeIf { delimiter -> headerLine.any { it == delimiter } }
        ?: return null
    val columns = tableColumns(splitTableRow(headerLine, delimiter)) ?: return null
    val entries = lines.drop(1)
        .filterNot { markdownDividerRegex.matches(it) }
        .mapNotNull { row -> splitTableRow(row, delimiter).toImportEntry(columns) }
    if (entries.isEmpty()) return null
    return ParsedPlaylistText(format = PlaylistImportFormat.TABLE, entries = entries)
}

private fun tableColumns(headers: List<String>): TableColumns? {
    val normalized = headers.map { it.trim().lowercase(Locale.ROOT) }
    fun indexOf(names: Set<String>) = normalized.indexOfFirst { it in names }.takeIf { it >= 0 }
    val title = indexOf(titleHeaders) ?: return null
    val artist = indexOf(artistHeaders)
    // 只有「名称」一列的表不够判断是歌单，至少还要认出歌手列
    if (artist == null) return null
    val durationMs = indexOf(millisecondDurationHeaders)
    return TableColumns(
        title = title,
        artist = artist,
        album = indexOf(albumHeaders),
        duration = durationMs ?: indexOf(durationHeaders),
        durationInMs = durationMs != null
    )
}

private fun List<String>.toImportEntry(columns: TableColumns): PlaylistImportEntry? {
    val title = getOrNull(columns.title)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val duration = columns.duration?.let(::getOrNull)?.trim().orEmpty()
    return PlaylistImportEntry(
        title = title,
        artist = columns.artist?.let(::getOrNull)?.trim().orEmpty(),
        album = columns.album?.let(::getOrNull)?.trim().orEmpty(),
        durationMs = when {
            duration.isEmpty() -> 0L
            columns.durationInMs -> duration.toDoubleOrNull()?.toLong()?.coerceAtLeast(0L) ?: 0L
            else -> parseFlexibleDurationMs(duration)
        },
        raw = title
    )
}

/** 逗号、分号分隔时按 CSV 规则处理引号；Markdown 表格去掉首尾的竖线 */
internal fun splitTableRow(row: String, delimiter: Char): List<String> {
    val line = if (delimiter == '|') row.trim().removePrefix("|").removeSuffix("|") else row
    val cells = mutableListOf<String>()
    val cell = StringBuilder()
    var quoted = false
    var index = 0
    while (index < line.length) {
        val character = line[index]
        when {
            quoted && character == '"' && line.getOrNull(index + 1) == '"' -> {
                cell.append('"')
                index++
            }
            character == '"' && (quoted || cell.isBlank()) -> quoted = !quoted
            character == delimiter && !quoted -> {
                cells += cell.toString().trim()
                cell.clear()
            }
            else -> cell.append(character)
        }
        index++
    }
    cells += cell.toString().trim()
    return cells
}
