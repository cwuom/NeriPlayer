package moe.ouom.neriplayer.data.local.refresh

import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import androidx.core.net.toUri
import java.io.File
import moe.ouom.neriplayer.data.local.audioimport.EXTERNAL_STORAGE_DOCUMENTS_AUTHORITY
import moe.ouom.neriplayer.data.local.audioimport.EXTERNAL_STORAGE_PRIMARY_VOLUME_ID
import moe.ouom.neriplayer.data.model.SongItem

private const val FILE_SCHEME_PREFIX = "file:"
private const val CONTENT_SCHEME_PREFIX = "content://"
private val PRIMARY_STORAGE_ALIASES = listOf("/sdcard", "/mnt/sdcard", "/storage/self/primary")

/** 歌曲文件的规范绝对路径；系统文件选择器给出的文档地址也还原成路径，只有内容地址时返回空 */
internal fun localLibraryFilePath(song: SongItem): String? =
    sequenceOf(song.localFilePath, song.mediaUri).mapNotNull(::referenceFilePath).firstOrNull()

/** 同一个文件在全盘扫描和文件夹扫描里得到同一个键，重名但路径不同的文件得到不同的键 */
internal fun localLibraryFileKey(song: SongItem): String? =
    localLibraryFilePath(song) ?: localLibraryContentReference(song)

internal fun localLibraryContentReference(song: SongItem): String? =
    sequenceOf(song.mediaUri, song.localFilePath).firstNotNullOfOrNull { reference ->
        reference?.trim()?.takeIf { it.startsWith(CONTENT_SCHEME_PREFIX, ignoreCase = true) }
    }

/** 读取标签时直接打开的路径；由文档地址换算出的路径不会被打开，不算在内 */
internal fun localLibraryStoredPath(song: SongItem): String? =
    sequenceOf(song.localFilePath, song.mediaUri)
        .filterNot { it?.trim()?.startsWith(CONTENT_SCHEME_PREFIX, ignoreCase = true) == true }
        .firstNotNullOfOrNull(::referenceFilePath)

internal fun libraryKeysOf(song: SongItem): List<String> =
    listOfNotNull(localLibraryFilePath(song), localLibraryContentReference(song))

/** 记录一个文件用的键：路径之外还记媒体库编号，改名后仍认得出；文档地址随路径变化，有路径时不必再记 */
internal fun libraryRecordKeysOf(song: SongItem): List<String> {
    val path = localLibraryFilePath(song)
    val reference = localLibraryContentReference(song)?.takeIf { path == null || referenceFilePath(it) == null }
    return listOfNotNull(path, reference)
}

/** 文档地址背后的授权：属于某个文件夹时是文件夹地址，单独选取的文件就是它自己 */
internal fun documentGrantOf(reference: String): String {
    val uri = reference.toUri()
    if (!DocumentsContract.isTreeUri(uri)) return reference
    return DocumentsContract.buildTreeDocumentUri(uri.authority, DocumentsContract.getTreeDocumentId(uri)).toString()
}

private fun referenceFilePath(reference: String?): String? {
    val raw = reference?.trim().orEmpty()
    return when {
        raw.startsWith("/") -> normalizeLibraryPath(raw)
        raw.startsWith(FILE_SCHEME_PREFIX, ignoreCase = true) -> raw.toUri().path?.let(::normalizeLibraryPath)
        raw.startsWith("$CONTENT_SCHEME_PREFIX$EXTERNAL_STORAGE_DOCUMENTS_AUTHORITY/", ignoreCase = true) ->
            externalStorageDocumentPath(raw.toUri())
        else -> null
    }
}

private fun externalStorageDocumentPath(uri: Uri): String? {
    val documentId = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull() ?: return null
    val volumeId = documentId.substringBefore(':', missingDelimiterValue = "")
    if (volumeId.isBlank()) return null
    val root = if (volumeId.equals(EXTERNAL_STORAGE_PRIMARY_VOLUME_ID, ignoreCase = true)) {
        primaryStorageRoot()
    } else {
        "/storage/$volumeId"
    }
    return normalizeLibraryPath("$root/${documentId.substringAfter(':')}")
}

private fun normalizeLibraryPath(path: String): String {
    val normalized = File(path).normalize().path
    val alias = PRIMARY_STORAGE_ALIASES.firstOrNull { normalized.startsWith("$it/") } ?: return normalized
    return primaryStorageRoot() + normalized.removePrefix(alias)
}

private fun primaryStorageRoot(): String = Environment.getExternalStorageDirectory().absolutePath
