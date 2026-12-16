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

internal fun isLibraryPathKey(key: String): Boolean = key.startsWith("/")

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
