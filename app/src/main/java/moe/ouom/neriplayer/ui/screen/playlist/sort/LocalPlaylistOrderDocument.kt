package moe.ouom.neriplayer.ui.screen.playlist.sort

import android.content.Context
import android.net.Uri
import java.io.ByteArrayOutputStream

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

internal sealed interface PlaylistOrderDocumentResult {
    class Loaded(val text: String) : PlaylistOrderDocumentResult

    /** 空文件、读不到，或解码后没有可用内容。 */
    object Empty : PlaylistOrderDocumentResult

    /** 超过 [MAX_PLAYLIST_ORDER_DOCUMENT_BYTES]，不读进内存。 */
    object TooLarge : PlaylistOrderDocumentResult
}

/**
 * 读取用户选择的顺序文件。utf-8 解码失败时回退 gbk，兼容中文 Windows 下导出的 txt / csv。
 *
 * 边读边计数，超过 [MAX_PLAYLIST_ORDER_DOCUMENT_BYTES] 立即放弃：picker 也接受
 * `application/octet-stream`，误选大文件时一次性 `readBytes()` 会先撑爆堆再报错。
 */
internal fun readPlaylistOrderDocument(context: Context, uri: Uri): PlaylistOrderDocumentResult {
    val bytes = context.contentResolver.openInputStream(uri)?.use { stream ->
        val output = ByteArrayOutputStream()
        val chunk = ByteArray(DEFAULT_BUFFER_SIZE)
        var total = 0
        while (true) {
            val read = stream.read(chunk)
            if (read < 0) break
            total += read
            if (total > MAX_PLAYLIST_ORDER_DOCUMENT_BYTES) return PlaylistOrderDocumentResult.TooLarge
            output.write(chunk, 0, read)
        }
        output.toByteArray()
    } ?: return PlaylistOrderDocumentResult.Empty
    if (bytes.isEmpty()) return PlaylistOrderDocumentResult.Empty
    val utf8 = String(bytes, Charsets.UTF_8)
    val text = if (!utf8.contains('\uFFFD')) {
        utf8
    } else {
        val gbk = runCatching { String(bytes, charset("GBK")) }.getOrNull()
        if (gbk.isNullOrEmpty() || gbk.contains('\uFFFD')) utf8 else gbk
    }
    return if (text.isBlank()) {
        PlaylistOrderDocumentResult.Empty
    } else {
        PlaylistOrderDocumentResult.Loaded(text)
    }
}
