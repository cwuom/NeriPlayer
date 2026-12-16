package moe.ouom.neriplayer.ui.screen.playlist.sort

import android.content.Context
import android.net.Uri
import androidx.annotation.StringRes
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.logging.logFailure
import moe.ouom.neriplayer.data.local.playlist.sort.MAX_PLAYLIST_ORDER_ENTRIES
import moe.ouom.neriplayer.data.local.playlist.sort.PlaylistOrderMatch
import moe.ouom.neriplayer.data.local.playlist.sort.matchPlaylistOrder
import moe.ouom.neriplayer.data.local.playlist.sort.parsePlaylistOrderText
import moe.ouom.neriplayer.data.model.SongItem

/** 自定义顺序文件的大小上限：正常歌单文件远小于 1 MB，2 MB 足够且不会撑爆堆。 */
internal const val MAX_PLAYLIST_ORDER_DOCUMENT_BYTES = 2 * 1024 * 1024

/** 文件 picker 接受的类型：不同文件管理器对 txt / csv 的 MIME 判定不一致，这里放宽一些。 */
internal val PLAYLIST_ORDER_DOCUMENT_MIME_TYPES = arrayOf(
    "text/*",
    "text/csv",
    "text/comma-separated-values",
    "application/csv",
    "application/vnd.ms-excel",
    "application/octet-stream"
)

/** 匹配结果里最多展示几个未匹配条目、每条最多几个字符，避免把面板撑爆。 */
private const val UNMATCHED_PREVIEW_LIMIT = 3
internal const val UNMATCHED_PREVIEW_MAX_CHARS = 40

/**
 * 面板摘要里展示的未匹配条目：条数和每条长度都有上限。只限条数不够，
 * 一行上百万字符的未匹配条目会让摘要 `Text` 在主线程排版整段文字。
 */
internal fun previewUnmatchedEntries(entries: List<String>): List<String> =
    entries.take(UNMATCHED_PREVIEW_LIMIT).map(::ellipsize)

private fun ellipsize(value: String): String {
    if (value.length <= UNMATCHED_PREVIEW_MAX_CHARS) return value
    // 不能把代理对从中间截断，否则会留下半个 emoji
    val end = UNMATCHED_PREVIEW_MAX_CHARS - if (value[UNMATCHED_PREVIEW_MAX_CHARS - 1].isHighSurrogate()) 1 else 0
    return value.substring(0, end) + "\u2026"
}

/** 「从文件导入顺序」的四态：未开始 / 读取中 / 失败 / 已匹配待应用。 */
internal sealed interface PlaylistOrderImportState {
    data object Idle : PlaylistOrderImportState
    data object Loading : PlaylistOrderImportState
    class Failed(@StringRes val messageRes: Int, val formatArg: Int? = null) : PlaylistOrderImportState
    class Matched(val match: PlaylistOrderMatch) : PlaylistOrderImportState
}

internal sealed interface PlaylistOrderDocumentResult {
    class Loaded(val text: String) : PlaylistOrderDocumentResult

    /** 空文件，或解码后只有空白。 */
    data object Empty : PlaylistOrderDocumentResult

    /** 超过 [MAX_PLAYLIST_ORDER_DOCUMENT_BYTES]，不读进内存。 */
    data object TooLarge : PlaylistOrderDocumentResult

    /** 打不开，或不是 utf-8 / utf-16 / gbk 文本。 */
    data object Unreadable : PlaylistOrderDocumentResult
}

/**
 * 读文件、解析并匹配到 [songs]，返回面板要显示的状态。
 *
 * [songs] 必须是调用方在主线程取好的不可变快照：后台线程直接读界面上的
 * `SnapshotStateList` 时，同步可能在匹配途中清空重填列表。
 */
internal suspend fun loadPlaylistOrderImport(
    context: Context,
    uri: Uri,
    songs: List<SongItem>
): PlaylistOrderImportState {
    val document = withContext(Dispatchers.IO) {
        runCatching { readPlaylistOrderDocument(context, uri) }
            .logFailure("PlaylistOrderImport") { "Read order document failed" }
            .getOrDefault(PlaylistOrderDocumentResult.Unreadable)
    }
    val text = when (document) {
        is PlaylistOrderDocumentResult.Loaded -> document.text
        PlaylistOrderDocumentResult.Empty ->
            return PlaylistOrderImportState.Failed(AppR.string.playlist_sort_import_empty)
        PlaylistOrderDocumentResult.TooLarge ->
            return PlaylistOrderImportState.Failed(AppR.string.playlist_sort_import_too_large)
        PlaylistOrderDocumentResult.Unreadable ->
            return PlaylistOrderImportState.Failed(AppR.string.playlist_sort_import_unreadable)
    }
    return withContext(Dispatchers.Default) {
        val parsed = parsePlaylistOrderText(text)
        if (parsed.tooManyEntries) {
            return@withContext PlaylistOrderImportState.Failed(
                AppR.string.playlist_sort_import_too_many_rows,
                MAX_PLAYLIST_ORDER_ENTRIES
            )
        }
        val match = matchPlaylistOrder(songs, parsed.entries) { ensureActive() }
        NPLogger.d("PlaylistOrderImport", "Order document parsed: entries=${parsed.entries.size}, songs=${songs.size}, matched=${match.hasMatch}")
        if (match.hasMatch) {
            PlaylistOrderImportState.Matched(match)
        } else {
            PlaylistOrderImportState.Failed(AppR.string.playlist_sort_import_empty)
        }
    }
}

private fun readPlaylistOrderDocument(context: Context, uri: Uri): PlaylistOrderDocumentResult {
    val stream = context.contentResolver.openInputStream(uri)
        ?: return PlaylistOrderDocumentResult.Unreadable
    val bytes = stream.use { readBoundedBytes(it, MAX_PLAYLIST_ORDER_DOCUMENT_BYTES) }
        ?: return PlaylistOrderDocumentResult.TooLarge
    return decodePlaylistOrderDocument(bytes)
}

/**
 * 边读边计数，超过 [limit] 立即放弃并返回 null：picker 也接受 `application/octet-stream`，
 * 误选大文件时一次性 `readBytes()` 会先撑爆堆再报错。
 */
internal fun readBoundedBytes(stream: InputStream, limit: Int): ByteArray? {
    val output = ByteArrayOutputStream()
    val chunk = ByteArray(DEFAULT_BUFFER_SIZE)
    var total = 0
    while (true) {
        val read = stream.read(chunk)
        if (read < 0) return output.toByteArray()
        total += read
        if (total > limit) return null
        output.write(chunk, 0, read)
    }
}

/**
 * 严格解码：带 BOM 的 utf-16（记事本「Unicode」）→ utf-8 → gbk（中文 Windows 导出的 txt / csv）。
 * 每一步都在遇到非法字节时失败，不用替换字符硬解，避免乱码被归一化掉后误命中别的歌。
 */
internal fun decodePlaylistOrderDocument(bytes: ByteArray): PlaylistOrderDocumentResult {
    if (bytes.isEmpty()) return PlaylistOrderDocumentResult.Empty
    val utf16 = when {
        bytes.startsWith(0xFF, 0xFE) -> Charsets.UTF_16LE
        bytes.startsWith(0xFE, 0xFF) -> Charsets.UTF_16BE
        else -> null
    }
    val text = if (utf16 != null) {
        decodeStrictly(bytes, offset = 2, charset = utf16)
    } else {
        decodeStrictly(bytes, offset = 0, charset = Charsets.UTF_8)
            ?: gbkCharset()?.let { decodeStrictly(bytes, offset = 0, charset = it) }
    }
    return when {
        text == null -> PlaylistOrderDocumentResult.Unreadable
        text.isBlank() -> PlaylistOrderDocumentResult.Empty
        else -> PlaylistOrderDocumentResult.Loaded(text)
    }
}

private fun ByteArray.startsWith(first: Int, second: Int): Boolean =
    size >= 2 && this[0] == first.toByte() && this[1] == second.toByte()

private fun gbkCharset(): Charset? = runCatching { Charset.forName("GBK") }.getOrNull()

private fun decodeStrictly(bytes: ByteArray, offset: Int, charset: Charset): String? = try {
    charset.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
        .decode(ByteBuffer.wrap(bytes, offset, bytes.size - offset))
        .toString()
} catch (_: CharacterCodingException) {
    null
}
