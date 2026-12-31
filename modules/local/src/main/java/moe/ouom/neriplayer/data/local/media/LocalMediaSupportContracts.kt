package moe.ouom.neriplayer.data.local.media

/*
 * NeriPlayer - A unified Android player for streaming music and videos from multiple online platforms.
 * Copyright (C) 2025-2025 NeriPlayer developers
 * https://github.com/cwuom/NeriPlayer
 *
 * This software is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 3 of the License, or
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
 * File: moe.ouom.neriplayer.data.local.media/LocalMediaSupport
 * Updated: 2026/3/23
 */

import moe.ouom.neriplayer.common.locale.LocalizedPlaceholders
import moe.ouom.neriplayer.data.local.media.cover.EmbeddedCoverCache
import moe.ouom.neriplayer.data.local.media.inspection.resolveLocalFile
import moe.ouom.neriplayer.data.local.media.inspection.stableKey
import android.content.Intent
import java.io.IOException
import moe.ouom.neriplayer.common.io.isFileInsideDirectory
import moe.ouom.neriplayer.data.local.media.source.LocalMediaHostAccess
import moe.ouom.neriplayer.data.local.media.source.ResolvedLocalMediaSource
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeContentLabel
import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.core.download.storage.metadata.MAX_COVER_PIXELS
import moe.ouom.neriplayer.core.download.storage.metadata.MAX_SOURCE_COVER_BYTES
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.common.logging.NPLogger
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import java.util.Locale
import androidx.core.net.toUri

internal const val LOCAL_MEDIA_SHARE_TAG = "LocalMediaSupport"
internal const val MEDIA_STORE_AUTHORITY = "media"
internal const val MAX_CONTAINER_METADATA_BYTES = 4L * 1024L * 1024L
internal const val MAX_LOCAL_LYRIC_BYTES = 512L * 1024L
internal const val NUL_CHAR = '\u0000'
internal const val BOM_CHAR = '\uFEFF'
internal const val REPLACEMENT_CHAR = '\uFFFD'
internal const val SHARED_LOCAL_MEDIA_DIR = "shared_media_exports"
internal const val LOCAL_COVER_LOOKUP_CACHE_LIMIT = 768
internal const val NEARBY_COVER_LOOKUP_CACHE_LIMIT = 2048
internal const val DIRECTORY_COVER_LOOKUP_CACHE_LIMIT = 256
internal const val DIRECTORY_FILE_INDEX_CACHE_LIMIT = 256
internal const val DIRECTORY_FILE_INDEX_CACHE_TTL_MS = 1_000L
internal const val DIRECTORY_FILE_INDEX_MAX_CHILDREN = 8_192
internal const val LOCAL_LYRICS_LOOKUP_CACHE_LIMIT = 768
internal const val LOCAL_LYRICS_CACHE_TTL_MS = 750L
internal const val DOCUMENT_CHILDREN_CACHE_LIMIT = 256
internal const val DOCUMENT_CHILDREN_CACHE_TTL_MS = 750L
internal const val DOCUMENT_CHILDREN_INCOMPLETE_CACHE_TTL_MS = 5_000L
internal const val DOCUMENT_CHILDREN_CACHE_MAX_CHILDREN = 8_192
internal const val DOCUMENT_CHILDREN_CACHE_MAX_TOTAL_CHILDREN = 65_536
internal const val EMPTY_DOCUMENT_REFRESH_CONFIRMATION_COUNT = 2
internal const val SAF_CHILDREN_QUERY_RETRY_COUNT = 3
internal const val SAF_WRITE_READBACK_RETRY_COUNT = 3
internal const val DOCUMENT_NAVIGATION_CACHE_LIMIT = 512
internal const val LOCAL_LYRICS_PERF_LOG_LIMIT = 96
internal const val MAX_MEDIASTORE_DURATION_QUERY_IDS = 400
internal const val MAX_EDITABLE_COVER_BYTES = MAX_SOURCE_COVER_BYTES

/** 16 MiB 的压缩封面可能解出上亿像素，解码前按这个像素预算降采样，避免一次性分配数百 MB */
internal const val MAX_EDITABLE_COVER_DECODE_PIXELS = MAX_COVER_PIXELS
internal const val MAX_EMBEDDED_COVER_CACHE_BYTES = 1024 * 1024
internal const val MAX_EMBEDDED_COVER_CACHE_DIMENSION_PX = 512
internal const val FRONT_COVER_PICTURE_TYPE = "Front Cover"
internal val ROLELESS_COVER_PICTURE_EXTENSIONS = setOf(
    "3g2", "m4a", "m4b", "m4p", "m4r", "m4v", "mp4"
)
internal val MP4_SUPPORTED_COVER_MIME_TYPES = setOf(
    "image/jpeg", "image/png"
)
internal val EDITABLE_COVER_JPEG_QUALITIES = intArrayOf(95, 90, 85, 80, 75, 70, 65, 60)
internal const val EDITABLE_METADATA_WRITE_BUDGET_MS = 3_000L
internal const val LOCAL_METADATA_IO_BUFFER_BYTES = 128 * 1024
internal val SAF_WRITE_READBACK_DELAYS_MS = longArrayOf(0L, 8L, 24L)
internal const val LOCAL_METADATA_SUFFIX = ".npmeta.json"
internal const val LEGACY_DOWNLOAD_ROOT = "/storage/emulated/0/neriplayer-download"

internal fun isDocumentChildrenCacheSizeAllowed(childCount: Int): Boolean {
    return childCount in 0..DOCUMENT_CHILDREN_CACHE_MAX_CHILDREN
}

internal fun isDocumentChildrenCacheTotalWithinBudget(totalChildren: Int): Boolean {
    return totalChildren in 0..DOCUMENT_CHILDREN_CACHE_MAX_TOTAL_CHILDREN
}

internal fun logEditableMetadataFailure(
    stage: String,
    sourceUri: Uri,
    error: Throwable,
    metrics: String? = null
) {
    val causes = buildList {
        var current: Throwable? = error
        var depth = 0
        while (current != null && depth < 6) {
            add(
                "${current.javaClass.simpleName}:" +
                    (current.message?.take(240) ?: "<no-message>")
            )
            current = current.cause
            depth++
        }
    }.joinToString(" <- ")
    val metricSuffix = metrics?.let { ", $it" }.orEmpty()
    NPLogger.w(
        LOCAL_MEDIA_SHARE_TAG,
        "本地音频元数据回写失败: stage=$stage, uri=$sourceUri, " +
            "causes=$causes$metricSuffix",
        error
    )
}

internal fun redactCoverReference(reference: String): String {
    val uri = runCatching { reference.toUri() }.getOrNull()
    val scheme = uri?.scheme?.lowercase(Locale.ROOT) ?: "path"
    val authorityHash = uri?.authority
        ?.let { Integer.toHexString(it.hashCode()) }
        ?: "-"
    val referenceHash = Integer.toHexString(reference.hashCode())
    return "$scheme/$authorityHash#$referenceHash"
}

internal fun redactCoverError(error: Throwable): String {
    val message = error.message
        ?.replace(Regex("(?:content|file|https?)://\\S+"), "<uri>")
        ?.replace(Regex("/(?:storage|sdcard|data)/\\S+"), "<path>")
        ?.take(160)
        ?: "<no-message>"
    return "${error.javaClass.simpleName}:$message"
}

internal fun logEditableCoverReadFailure(
    stage: String,
    reference: String,
    error: Throwable
) {
    NPLogger.w(
        LOCAL_MEDIA_SHARE_TAG,
        "本地封面读取失败: stage=$stage, ref=${redactCoverReference(reference)}, " +
            "error=${redactCoverError(error)}"
    )
}

internal val LOCAL_METADATA_PLACEHOLDERS = setOf(
    "<unknown>",
    "<unknown artist>",
    "<unknown album>",
    "unknown",
    "unknown artist",
    "unknown album",
    "未知",
    "未知歌手",
    "未知艺术家",
    "未知专辑"
) + LocalizedPlaceholders.unknownArtists.map { it.lowercase(Locale.ROOT) }

internal data class NearbyLyricFiles(
    val original: File?,
    val translated: File?,
    val romanized: File? = null,
    val lookupComplete: Boolean = false
)

data class NearbyLyricReferences(
    val original: String?,
    val translated: String?,
    val romanized: String?,
    val lookupComplete: Boolean = false
)

data class LocalKnownSidecarReferences(
    val lyrics: NearbyLyricReferences,
    val metadata: String? = null,
    val cover: String? = null
)

data class LocalLyricsScanMetadata(
    val lyric: String?,
    val translatedLyric: String?,
    val romanizedLyric: String?,
    val hasOriginalSidecar: Boolean = false,
    val hasTranslatedSidecar: Boolean = false,
    val hasRomanizedSidecar: Boolean = false,
    val embeddedLyric: String? = null,
    val embeddedTranslatedLyric: String? = null,
    val embeddedRomanizedLyric: String? = null,
    val sourceResolved: Boolean = false,
    val embeddedSourceResolved: Boolean = false,
    val originalLyricBaseline: String? = null,
    val translatedLyricBaseline: String? = null,
    val romanizedLyricBaseline: String? = null
)

internal fun originalLocalLyricBaseline(
    sidecarLyric: String?,
    sidecarSourceResolved: Boolean,
    embeddedLyric: String?,
    embeddedSourceResolved: Boolean
): String? {
    if (sidecarLyric != null) return sidecarLyric
    if (!sidecarSourceResolved) return null
    return embeddedLyric ?: "".takeIf { embeddedSourceResolved }
}

internal data class EmbeddedLyricsReadOptions(
    val includeEmbeddedAssets: Boolean,
    val includeEmbeddedLyrics: Boolean,
    val includeAudioProperties: Boolean
)

internal val embeddedLyricsReadOptions = EmbeddedLyricsReadOptions(
    includeEmbeddedAssets = false,
    includeEmbeddedLyrics = true,
    includeAudioProperties = false
)

internal fun isLocalLyricsSourceResolved(
    scannedSource: Boolean,
    embeddedSource: Boolean
): Boolean = scannedSource || embeddedSource

internal data class DirectLocalLyricsInspection(
    val original: String?,
    val translated: String?,
    val romanized: String?,
    val metadataOriginal: String?,
    val metadataTranslated: String?,
    val metadataRomanized: String?,
    val hasOriginalSidecar: Boolean,
    val hasTranslatedSidecar: Boolean,
    val hasRomanizedSidecar: Boolean,
    val originalSidecarResolved: Boolean = hasOriginalSidecar,
    val translatedSidecarResolved: Boolean = hasTranslatedSidecar,
    val romanizedSidecarResolved: Boolean = hasRomanizedSidecar
)

data class LocalMetadataSidecar(
    val reference: String,
    val sourceModifiedAtMs: Long? = null,
    val name: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val customName: String? = null,
    val customArtist: String? = null,
    val originalName: String? = null,
    val originalArtist: String? = null,
    val stableKey: String? = null,
    val songId: Long? = null,
    val channelId: String? = null,
    val audioId: String? = null,
    val subAudioId: String? = null,
    val playlistContextId: String? = null,
    val coverPath: String? = null,
    val coverUrl: String? = null,
    val originalCoverUrl: String? = null,
    val customCoverUrl: String? = null,
    val durationMs: Long = 0L,
    val hasLyricOverride: Boolean,
    val hasTranslatedLyricOverride: Boolean,
    val hasRomanizedLyricOverride: Boolean,
    val matchedLyric: String?,
    val matchedTranslatedLyric: String?,
    val originalLyric: String?,
    val originalTranslatedLyric: String?,
    val matchedRomanizedLyric: String?,
    val originalRomanizedLyric: String?,
    val youtubeContentLabel: YouTubeContentLabel? = null
) {
    val lyric: String?
        get() = matchedLyric ?: originalLyric

    val translatedLyric: String?
        get() = matchedTranslatedLyric ?: originalTranslatedLyric

    val romanizedLyric: String?
        get() = matchedRomanizedLyric ?: originalRomanizedLyric
}

data class LocalDocumentNavigation(
    val baseUri: Uri,
    val treeUri: Uri?,
    val parentDocumentId: String?
)

internal enum class EditableCoverMutation {
    UNCHANGED,
    CLEAR,
    REPLACE
}

enum class LocalMediaMetadataWriteOutcome {
    SUCCESS,
    SIDECAR_ONLY,
    NOT_WRITABLE,
    UNSUPPORTED_OR_UNREADABLE,
    UNSUPPORTED_EMBEDDED_COVER,
    FAILED
}

internal fun combineEditableMetadataWriteOutcome(
    directOutcome: LocalMediaMetadataWriteOutcome,
    lyricsSidecarWritten: Boolean,
    coverSidecarWritten: Boolean,
    allowSidecarAuthoritativeFallback: Boolean = false
): LocalMediaMetadataWriteOutcome {
    if (!lyricsSidecarWritten || !coverSidecarWritten) {
        return LocalMediaMetadataWriteOutcome.FAILED
    }
    if (allowSidecarAuthoritativeFallback &&
        directOutcome in setOf(
            LocalMediaMetadataWriteOutcome.FAILED,
            LocalMediaMetadataWriteOutcome.UNSUPPORTED_OR_UNREADABLE,
            LocalMediaMetadataWriteOutcome.UNSUPPORTED_EMBEDDED_COVER
        )
    ) {
        // 部分 WAV 等容器不能由 TagLib 回写，但完整侧载已经通过读回校验。
        // 本地播放器以后以侧载为准，此时保存动作不应被不可用的嵌入路径否决。
        return LocalMediaMetadataWriteOutcome.SIDECAR_ONLY
    }
    return directOutcome
}

fun SongItem.isLocalSong(): Boolean = LocalSongSupport.isLocalSong(this)

internal fun Uri.isSupportedLocalMediaUri(): Boolean {
    return when {
        scheme.equals("file", ignoreCase = true) -> true
        scheme.equals("content", ignoreCase = true) -> true
        scheme.isNullOrBlank() && path?.startsWith("/") == true -> true
        else -> false
    }
}

internal fun isMediaStoreAuthority(authority: String?): Boolean {
    return authority.equals("media", ignoreCase = true) ||
        authority.equals("com.android.providers.media.documents", ignoreCase = true)
}

internal fun isMediaStoreUri(uri: Uri): Boolean {
    return uri.scheme?.equals("content", ignoreCase = true) == true &&
        isMediaStoreAuthority(uri.authority)
}

internal fun isMediaStoreSidecarReference(reference: String?): Boolean {
    val normalized = reference?.trim()?.lowercase(Locale.ROOT) ?: return false
    return normalized.startsWith("content://media/") ||
        normalized.startsWith("content://com.android.providers.media.documents/")
}

internal fun isExternalStorageDocumentUri(uri: Uri): Boolean {
    return uri.scheme?.equals("content", ignoreCase = true) == true &&
        uri.authority?.equals("com.android.externalstorage.documents", ignoreCase = true) == true
}

internal fun shouldUseDocumentSidecarMutation(uri: Uri): Boolean {
    return uri.scheme?.equals("content", ignoreCase = true) == true &&
        (isExternalStorageDocumentUri(uri) || isMediaStoreUri(uri))
}

fun isMediaStoreCoverReference(reference: String): Boolean {
    val normalized = reference.trim().lowercase(Locale.ROOT)
    val prefix = "content://media/"
    if (!normalized.startsWith(prefix)) return false
    val segments = normalized.removePrefix(prefix).split('/', limit = 4)
    return segments.size == 4 && segments[0].isNotBlank() &&
        segments[1] == "audio" && segments[2] == "albumart"
}

internal enum class CoverReferenceValidation {
    USABLE,
    INVALID,
    UNAVAILABLE
}

/**
 * 检查本地封面引用是否仍然指向可读取的图片数据
 */
fun isUsableCoverReference(context: Context, reference: String): Boolean {
    return validateCoverReference(context, reference) == CoverReferenceValidation.USABLE
}

internal fun isUsableCoverReference(
    context: Context,
    reference: String,
    embeddedCoverCache: EmbeddedCoverCache
): Boolean = validateCoverReference(context, reference, embeddedCoverCache::retainEmbeddedCoverReference) ==
    CoverReferenceValidation.USABLE

internal fun validateCoverReference(
    context: Context,
    reference: String
): CoverReferenceValidation = validateCoverReference(context, reference, LocalMediaSupport::retainEmbeddedCoverReference)

private fun validateCoverReference(
    context: Context,
    reference: String,
    retainEmbeddedCover: (Context, String) -> String?
): CoverReferenceValidation {
    // 专辑图片可能来自另一首歌，可读取也不能证明它属于当前音频
    if (isMediaStoreCoverReference(reference)) return CoverReferenceValidation.INVALID
    val uri = runCatching { reference.trim().toUri() }.getOrNull()
        ?: return CoverReferenceValidation.INVALID
    return validateCoverReference(context, uri, retainEmbeddedCover)
}

internal fun validateCoverReference(
    context: Context,
    uri: Uri
): CoverReferenceValidation = validateCoverReference(context, uri, LocalMediaSupport::retainEmbeddedCoverReference)

private fun validateCoverReference(
    context: Context,
    uri: Uri,
    retainEmbeddedCover: (Context, String) -> String?
): CoverReferenceValidation {
    val normalized = uri.toString().trim()
    return when {
        normalized.isEmpty() || isMediaStoreCoverReference(normalized) -> CoverReferenceValidation.INVALID
        isRemoteCoverReference(normalized) -> CoverReferenceValidation.USABLE
        else -> validateLocalCoverReference(context, uri, retainEmbeddedCover)
    }
}

private fun isRemoteCoverReference(reference: String): Boolean =
    reference.startsWith("http://", ignoreCase = true) || reference.startsWith("https://", ignoreCase = true)

private fun validateLocalCoverReference(
    context: Context,
    uri: Uri,
    retainEmbeddedCover: (Context, String) -> String?
): CoverReferenceValidation = when {
    uri.scheme.equals("file", ignoreCase = true) -> validateCoverFilePath(context, uri.path, retainEmbeddedCover)
    uri.scheme.equals("content", ignoreCase = true) -> validateContentCoverReference(context, uri)
    uri.scheme.isNullOrBlank() -> validateCoverFilePath(context, absolutePathOrNull(uri.path), retainEmbeddedCover)
    else -> CoverReferenceValidation.USABLE
}

private fun absolutePathOrNull(path: String?): String? = path?.takeIf { it.startsWith("/") }

private fun validateCoverFilePath(
    context: Context,
    path: String?,
    retainEmbeddedCover: (Context, String) -> String?
): CoverReferenceValidation =
    if (path?.let(::File)?.let(::isUsableCoverFile) == true && retainEmbeddedCover(context, path) != null) {
        CoverReferenceValidation.USABLE
    } else {
        CoverReferenceValidation.INVALID
    }

internal fun validateContentCoverReference(
    context: Context,
    uri: Uri
): CoverReferenceValidation {
    return try {
        val stream = context.contentResolver.openInputStream(uri)
        if (stream != null) {
            stream.use { input ->
                if (hasDecodableImage(input)) {
                    CoverReferenceValidation.USABLE
                } else {
                    CoverReferenceValidation.INVALID
                }
            }
        } else {
            validateContentCoverDescriptor(context, uri)
        }
    } catch (_: SecurityException) {
        CoverReferenceValidation.UNAVAILABLE
    } catch (_: FileNotFoundException) {
        CoverReferenceValidation.INVALID
    } catch (_: Exception) {
        validateContentCoverDescriptor(context, uri)
    }
}

internal fun validateContentCoverDescriptor(
    context: Context,
    uri: Uri
): CoverReferenceValidation {
    return try {
        val descriptor = context.contentResolver.openFileDescriptor(uri, "r")
            ?: return CoverReferenceValidation.INVALID
        ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { input ->
            if (hasDecodableImage(input)) {
                CoverReferenceValidation.USABLE
            } else {
                CoverReferenceValidation.INVALID
            }
        }
    } catch (_: SecurityException) {
        CoverReferenceValidation.UNAVAILABLE
    } catch (_: FileNotFoundException) {
        CoverReferenceValidation.INVALID
    } catch (_: Exception) {
        CoverReferenceValidation.UNAVAILABLE
    }
}

internal fun isUsableCoverFile(file: File): Boolean {
    if (!file.isFile || file.length() <= 0L) return false
    return runCatching {
        file.inputStream().use(::hasDecodableImage)
    }.getOrDefault(false)
}

internal fun hasDecodableImage(input: InputStream): Boolean {
    val options = BitmapFactory.Options().apply {
        inJustDecodeBounds = true
    }
    BitmapFactory.decodeStream(input, null, options)
    return options.outWidth > 0 && options.outHeight > 0
}

fun isReadableLocalFile(file: File): Boolean {
    if (!file.isFile) return false
    return runCatching {
        file.inputStream().use { }
        true
    }.getOrDefault(false)
}

fun preferredLocalMediaReference(
    localFilePath: String?,
    mediaUri: String?
): String? {
    val normalizedMediaUri = nonBlankReferenceOrNull(mediaUri)
    return normalizedMediaUri.takeIf { it.isContentLocalMediaReference() }
        ?: nonBlankReferenceOrNull(localFilePath)
        ?: normalizedMediaUri
}

private fun nonBlankReferenceOrNull(reference: String?): String? = reference?.takeIf { it.isNotBlank() }

fun SongItem.localMediaUri(): Uri? {
    return localMediaUriCandidates().firstOrNull()
}

/** 会查询媒体库，仅供后台读取，不能用作写入授权 */
fun SongItem.localMediaReadUri(context: Context): Uri? = localMediaUriCandidates(context).firstOrNull()

/** 旧编号可能已经属于另一首歌，读标签和播放必须核对同一个文件 */
internal fun SongItem.localMediaUriCandidates(context: Context?): List<Uri> {
    val resolved = context?.let { ResolvedLocalMediaSource.resolveMediaStoreRead(it, this) }
        ?: return localMediaUriCandidates()
    if (resolved.hasSourceConflict) return emptyList()
    return listOfNotNull(localMediaUriOf(resolved.reference))
}

internal fun SongItem.localMediaUriCandidates(): List<Uri> {
    val preferredSource = preferredLocalMediaReference(
        localFilePath = localFilePath,
        mediaUri = mediaUri
    )
    return listOfNotNull(preferredSource, localFilePath, mediaUri)
        .mapNotNull(::localMediaUriOf)
        .distinctBy { it.toString() }
}

private fun localMediaUriOf(source: String): Uri? {
    val uri = if (source.startsWith("/")) Uri.fromFile(File(source)) else runCatching { source.toUri() }.getOrNull()
    return uri?.takeIf { it.isSupportedLocalMediaUri() }
}

internal fun resolveContentShareFallbackUri(localUri: Uri?, mediaUri: String?): Uri? {
    return resolveContentShareFallbackReference(localUri?.toString(), mediaUri)
        ?.toUri()
        ?.takeIf { it.isSupportedLocalMediaUri() }
}

internal fun resolveContentShareFallbackReference(
    localUri: String?,
    mediaUri: String?
): String? {
    if (mediaUri.isContentLocalMediaReference()) {
        return mediaUri
    }
    if (localUri.isContentLocalMediaReference()) {
        return localUri
    }
    return null
}

internal fun String?.isContentLocalMediaReference(): Boolean {
    if (this.isNullOrBlank()) {
        return false
    }
    return startsWith("content://", ignoreCase = true)
}

internal fun SongItem.resolveShareableLocalUri(context: Context): Uri? {
    val candidates = localMediaUriCandidates(context)
    val localUri = candidates.firstOrNull() ?: return null
    val contentFallbackUri = resolveContentShareFallbackUri(localUri, mediaUri)
        ?.takeIf { it in candidates }
    val resolvedFile = runCatching {
        resolveLocalFile(context, localUri)
    }.getOrNull()
    if (resolvedFile != null) {
        return buildShareableFileUri(context, resolvedFile)
            ?: contentFallbackUri?.takeUnless {
                localUri.scheme.equals("content", ignoreCase = true)
            }
    }

    if (localUri.scheme.equals("content", ignoreCase = true)) {
        val stagedFile = prepareShareableContentFileImpl(
            context = context,
            sourceUri = localUri,
            suggestedName = localFileName ?: name
        ) ?: return null
        return buildShareableFileUri(context, stagedFile)
    }

    val path = when {
        localUri.scheme.equals("file", ignoreCase = true) -> localUri.path
        localUri.scheme.isNullOrBlank() -> mediaUri
        else -> null
    } ?: return null

    val file = File(path)
    if (!file.exists()) return contentFallbackUri
    return buildShareableFileUri(context, file) ?: contentFallbackUri
}

suspend fun SongItem.toShareableLocalUri(context: Context): Uri? = withContext(Dispatchers.IO) {
    resolveShareableLocalUri(context)
}

internal fun buildShareableFileUri(context: Context, sourceFile: File): Uri? {
    val authority = "${context.packageName}.fileprovider"
    runCatching {
        FileProvider.getUriForFile(context, authority, sourceFile)
    }.getOrNull()?.let { return it }

    val stagedFile = runCatching {
        prepareShareableFile(context, sourceFile)
    }.getOrElse {
        NPLogger.w(
            LOCAL_MEDIA_SHARE_TAG,
            "Failed to stage share file for ${sourceFile.absolutePath}",
            it
        )
        return null
    }
    return runCatching {
        FileProvider.getUriForFile(context, authority, stagedFile)
    }.getOrElse {
        NPLogger.w(
            LOCAL_MEDIA_SHARE_TAG,
            "FileProvider failed for staged share file ${stagedFile.absolutePath}",
            it
        )
        null
    }
}

internal fun downloadDirectory(context: Context): File {
    return LocalMediaHostAccess.downloads.defaultRootDirectory(context)
}

// 优先直接分享受控目录中的文件，无法直出时再复制到缓存 staging 后分享
internal fun prepareShareableFile(context: Context, sourceFile: File): File {
    return prepareShareableFileInDirectoryImpl(
        sourceFile = sourceFile,
        shareDir = File(context.cacheDir, SHARED_LOCAL_MEDIA_DIR)
    )
}

internal fun shareableStageFileName(sourceFile: File): String {
    val extension = sourceFile.extension
        .takeIf { it.isNotBlank() }
        ?.let { ".$it" }
        .orEmpty()
    return "${stableKey("${sourceFile.absolutePath}|${sourceFile.length()}|${sourceFile.lastModified()}")}$extension"
}

internal fun shouldRestageShareCopy(stagedFile: File, sourceFile: File): Boolean {
    return !stagedFile.exists() ||
        stagedFile.length() != sourceFile.length() ||
        stagedFile.lastModified() < sourceFile.lastModified()
}

internal suspend fun shareSongFileImpl(context: Context, song: SongItem): Boolean {
    val uri = song.toShareableLocalUri(context) ?: return false
    val shareLabel = song.localFileName
        ?.takeIf { it.isNotBlank() }
        ?: song.localFilePath?.let(::File)?.name
        ?: song.name
    val sendIntent = Intent(Intent.ACTION_SEND).apply {
        type = when {
            song.localMediaUri()?.scheme.equals("content", ignoreCase = true) -> {
                context.contentResolver.getType(uri) ?: "audio/*"
            }
            else -> "audio/*"
        }
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_TITLE, shareLabel)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        clipData = android.content.ClipData.newUri(context.contentResolver, shareLabel, uri)
    }
    return withContext(Dispatchers.Main.immediate) {
        context.startActivity(
            Intent.createChooser(sendIntent, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        true
    }
}

internal fun prepareShareableContentFileImpl(
    context: Context,
    sourceUri: Uri,
    suggestedName: String
): File? {
    val shareDir = File(context.cacheDir, SHARED_LOCAL_MEDIA_DIR).apply { mkdirs() }
    val extension = suggestedName.substringAfterLast('.', "")
        .takeIf { it.length in 1..10 && it.all(Char::isLetterOrDigit) }
        ?.let { ".${it.lowercase()}" }
        .orEmpty()
    val target = File(
        shareDir,
        "content-${stableKey(sourceUri.toString())}$extension"
    )
    val partial = File(shareDir, ".${target.name}.partial")
    partial.delete()
    return runCatching {
        val input = context.contentResolver.openInputStream(sourceUri)
            ?: throw IOException("Unable to open content URI for sharing: $sourceUri")
        input.use { source ->
            partial.outputStream().use { output ->
                source.copyTo(output)
            }
        }
        if (target.exists() && !target.delete()) {
            throw IOException("Unable to replace staged share file: ${target.name}")
        }
        if (!partial.renameTo(target)) {
            throw IOException("Unable to commit staged share file: ${target.name}")
        }
        target
    }.onFailure { error ->
        partial.delete()
        NPLogger.w(
            LOCAL_MEDIA_SHARE_TAG,
            "Failed to stage content URI for sharing: $sourceUri",
            error
        )
    }.getOrNull()
}

internal fun prepareShareableFileInDirectoryImpl(sourceFile: File, shareDir: File): File {
    require(sourceFile.exists()) { "Source file does not exist: ${sourceFile.absolutePath}" }
    require(sourceFile.isFile) { "Source file is not a regular file: ${sourceFile.absolutePath}" }
    shareDir.mkdirs()
    if (isFileInsideDirectory(sourceFile, shareDir)) {
        return sourceFile
    }
    val stagedFile = File(shareDir, shareableStageFileName(sourceFile))
    if (shouldRestageShareCopy(stagedFile, sourceFile)) {
        sourceFile.inputStream().use { input ->
            stagedFile.outputStream().use { output ->
                input.copyTo(output)
            }
        }
        stagedFile.setLastModified(sourceFile.lastModified())
    }
    return stagedFile
}
