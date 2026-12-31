package moe.ouom.neriplayer.data.local.library

import android.content.Context
import android.net.Uri
import java.io.File
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.local.media.inspection.inspectTagLibMetadata
import moe.ouom.neriplayer.data.local.media.inspection.readRetrieverTextMetadata
import moe.ouom.neriplayer.data.local.media.inspection.resolveInspectableLocalMedia
import moe.ouom.neriplayer.data.local.media.isSupportedLocalMediaUri
import moe.ouom.neriplayer.data.local.media.localMediaUriCandidates
import moe.ouom.neriplayer.data.local.media.tags.parseContainerMetadata
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.library.LocalTrackTags

private const val TAG = "LocalTrackTagReader"

/** 文件修改时间，用来判断缓存的标签是否过期；引用不带可读路径时返回 null，不做过期判断 */
internal fun localSongModifiedAt(song: SongItem): Long? =
    sequenceOf(song.localFilePath, song.mediaUri)
        .firstNotNullOfOrNull(::localReferenceFilePath)
        ?.let { path -> runCatching { File(path).lastModified() }.getOrNull() }
        ?.takeIf { it > 0L }

/**
 * 只读专辑整理需要的几个标签，不碰封面、歌词和音频参数，比完整的元数据检查快得多
 *
 * 返回 null 表示这次没能打开文件（比如 SD 卡没挂载），调用方不应把它当成“没有标签”记下来
 */
internal fun readLocalTrackTagRecord(context: Context, song: SongItem): LocalTrackTagRecord? {
    for (uri in song.localMediaUriCandidates(context)) {
        if (!uri.isSupportedLocalMediaUri()) continue
        val tags = runCatching { readLocalTrackTags(context, uri) }
            .onFailure { NPLogger.d(TAG, "read track tags failed for $uri: ${it.message}") }
            .getOrNull()
        if (tags != null) return LocalTrackTagRecord(tags, localSongModifiedAt(song))
    }
    return null
}

private fun readLocalTrackTags(context: Context, uri: Uri): LocalTrackTags? {
    val resolved = resolveInspectableLocalMedia(context = context, uri = uri, allowDescriptorFallback = true)
    val file = resolved.file
    val container = file?.let(::parseContainerMetadata)
    val tagLib = inspectTagLibMetadata(
        context = context,
        uri = resolved.playableUri,
        file = file,
        includeEmbeddedAssets = false,
        includeEmbeddedLyrics = false,
        includeAudioProperties = false
    )
    // 系统解码器最慢，只在前两种方式都读不出东西时才用
    val retriever = if (tagLib == null && container == null) {
        readRetrieverTextMetadata(context, resolved.playableUri)
    } else {
        null
    }
    val parsed = tagLib != null || container != null || retriever?.durationMs != null
    // 都没解析出来时，只有文件确实能打开才算“没有标签”；没权限的文件照样能查到修改时间，记下来就再也不会重读
    if (!parsed && file?.let(::canOpenForReading) != true) return null
    val filePath = file?.absolutePath ?: resolved.resolvedPath ?: resolved.queried.filePath
    return LocalTrackTags(
        trackNumber = (tagLib?.trackNumber ?: container?.trackNumber ?: retriever?.trackNumber)?.takeIf { it > 0 },
        discNumber = (tagLib?.discNumber ?: container?.discNumber ?: retriever?.discNumber)?.takeIf { it > 0 },
        year = tagLib?.year ?: container?.year ?: retriever?.year,
        albumArtist = (tagLib?.albumArtist ?: container?.albumArtist ?: retriever?.albumArtist)
            ?.trim()
            ?.takeIf { it.isNotEmpty() },
        directory = filePath?.let(::parentDirectory)?.let { normalizeDirectoryPath(it) }
            ?: relativeDirectory(resolved.queried.relativePath),
        // 文件确实被解析过（哪怕只由系统解码器读出了时长）才敢说“没有专辑”，打不开的不算
        albumMissing = parsed && (tagLib?.album ?: container?.album ?: retriever?.album).isNullOrBlank()
    )
}

internal fun canOpenForReading(file: File): Boolean =
    runCatching { file.inputStream().use { it.read() } }.isSuccess

/** MediaStore 的 RELATIVE_PATH 相对主存储根，形如 `Music/Album/` */
private fun relativeDirectory(relativePath: String?): String? {
    val relative = relativePath?.trim('/')?.takeIf { it.isNotEmpty() } ?: return null
    return "$primaryStorageRoot/$relative"
}
