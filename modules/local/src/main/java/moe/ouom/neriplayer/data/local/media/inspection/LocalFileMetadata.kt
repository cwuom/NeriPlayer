package moe.ouom.neriplayer.data.local.media.inspection

import moe.ouom.neriplayer.data.local.media.BOM_CHAR
import moe.ouom.neriplayer.data.local.audioimport.LOCAL_AUDIO_FILE_EXTENSIONS
import moe.ouom.neriplayer.data.local.media.MAX_MEDIASTORE_DURATION_QUERY_IDS
import moe.ouom.neriplayer.data.local.media.NUL_CHAR
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.local.media.document.LOCAL_MEDIA_TAG
import moe.ouom.neriplayer.data.local.media.isMediaStoreUri
import moe.ouom.neriplayer.data.local.media.isNeteaseManagedSourceStableKey
import moe.ouom.neriplayer.data.local.media.isSupportedLocalMediaUri
import moe.ouom.neriplayer.data.local.media.normalizeLocalAlbumIdentity
import moe.ouom.neriplayer.data.local.media.preferredLocalMediaReference
import moe.ouom.neriplayer.data.local.media.tags.TagLibMetadata
import moe.ouom.neriplayer.data.local.media.tags.extractYear
import moe.ouom.neriplayer.data.local.media.tags.neteaseSongIdFromClientKey
import moe.ouom.neriplayer.data.local.media.tags.takeMeaningfulLocalMetadata
import android.content.ContentResolver
import android.content.Context
import android.database.Cursor
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.system.Os
import com.kyant.taglib.PropertyMap
import com.kyant.taglib.TagLib
import java.io.File
import java.security.MessageDigest
import kotlin.math.max
import kotlinx.coroutines.CancellationException
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.local.LocalMediaDetails
import moe.ouom.neriplayer.lyrics.embedded.NERI_ORIGINAL_LYRICS_METADATA_KEY
import moe.ouom.neriplayer.lyrics.embedded.NERI_ROMANIZED_LYRICS_METADATA_KEY
import moe.ouom.neriplayer.lyrics.embedded.translatedLyricsMetadataKeys
import org.json.JSONObject

internal fun resolveLocalFile(context: Context, uri: Uri): File? {
    if (!uri.isSupportedLocalMediaUri()) return null
    val resolvedPath = directFilePath(uri)
        ?: queryContentInfo(context, uri).filePath
        ?: resolvePathFromDescriptor(context, uri)
    return resolvedPath?.let(::File)?.takeIf(File::exists)
}

internal fun Uri.mediaStoreAudioCollectionUri(): Uri? {
    val path = path ?: return null
    val collectionPath = path.substringBeforeLast('/', missingDelimiterValue = "")
    if (collectionPath.isBlank()) return null
    return buildUpon().path(collectionPath).build()
}

internal fun android.database.Cursor.getOptionalString(columnName: String): String? {
    val index = getColumnIndex(columnName)
    if (index == -1 || isNull(index)) return null
    return getString(index)
}

internal fun android.database.Cursor.getOptionalLong(columnName: String): Long? {
    val index = getColumnIndex(columnName)
    if (index == -1 || isNull(index)) return null
    return getLong(index)
}

internal fun MediaMetadataRetriever.extractNonBlankMetadata(keyCode: Int): String? {
    return extractMetadata(keyCode)
        ?.trim()
        ?.takeIf { it.isNotBlank() }
}

internal fun Map<String, Array<String>>?.readFirstValue(vararg keys: String): String? {
    val propertyMap = this ?: return null
    return keys.firstNotNullOfOrNull { key -> cleanTagValue(propertyMap.firstValueIgnoringKeyCase(key)) }
}

private fun Map<String, Array<String>>.firstValueIgnoringKeyCase(key: String): String? {
    val values = entries.firstOrNull { (entryKey, _) -> entryKey.equals(key, ignoreCase = true) }?.value
    return values?.firstOrNull()
}

/** 官方客户端把标识写在备注里，MP3 是 COMMENT，FLAC 是 DESCRIPTION */
private fun Map<String, Array<String>>?.readNeteaseClientSongId(): Long? {
    val propertyMap = this ?: return null
    return propertyMap.entries.asSequence()
        .filter { (key, _) -> NETEASE_CLIENT_KEY_TAGS.any { key.startsWith(it, ignoreCase = true) } }
        .flatMap { (_, values) -> values.asSequence() }
        .firstNotNullOfOrNull(::neteaseSongIdFromClientKey)
}

private val NETEASE_CLIENT_KEY_TAGS = listOf("COMMENT", "DESCRIPTION")

private fun cleanTagValue(raw: String?): String? {
    return raw?.replace(BOM_CHAR.toString(), "")?.trim(NUL_CHAR, ' ')?.takeIf { it.isNotBlank() }
}

internal fun Map<String, Array<String>>?.readNeriSourceStableKey(): String? {
    readFirstValue("NERI_STABLE_KEY", "NERI STABLE KEY")
        ?.let { return it }
    readNeteaseClientSongId()?.let { return "$it|netease|" }

    return readFirstValue("COMMENT")?.let { comment ->
        runCatching {
            JSONObject(comment).optString("stableKey")
                .trim()
                .takeIf { it.isNotBlank() }
        }.getOrNull()
    }
}

internal fun MediaFormat.getOptionalInt(key: String): Int? {
    if (!containsKey(key)) return null
    return runCatching { getInteger(key) }.getOrNull()
}

internal fun MediaFormat.getOptionalString(key: String): String? {
    if (!containsKey(key)) return null
    return runCatching { getString(key) }.getOrNull()
}

internal fun parseIndexedMetadata(value: String?): Int? {
    val raw = value?.substringBefore('/')?.trim().orEmpty()
    return raw.toIntOrNull()
}

internal fun pickReadableLocalTitle(
    sourceUri: Uri,
    fallbackTitle: String,
    vararg candidates: String?
): String? {
    return candidates.firstNotNullOfOrNull { candidate -> readableLocalTitleOrNull(candidate, sourceUri, fallbackTitle) }
}

private fun readableLocalTitleOrNull(candidate: String?, sourceUri: Uri, fallbackTitle: String): String? {
    val trimmed = candidate.takeMeaningfulLocalMetadata() ?: return null
    return trimmed.takeIf {
        isReadableLocalTitleCandidate(it, sourceUri, fallbackTitle)
    }
}

internal fun isReadableLocalTitleCandidate(
    candidate: String,
    sourceUri: Uri,
    fallbackTitle: String
): Boolean {
    val normalized = candidate.trim()
    if (normalized.isBlank()) return false
    if (normalized.startsWith("content://", ignoreCase = true)) return false
    if (normalized.startsWith("file://", ignoreCase = true)) return false
    return normalized != sourceUri.lastPathSegment || normalized == fallbackTitle
}

internal fun computeStableSongId(source: String): Long {
    return stableKey(source).take(16).toULong(16).toLong()
}

internal fun stableKey(value: String): String {
    return MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray())
        .joinToString("") { "%02x".format(it) }
}

internal fun directFilePath(uri: Uri): String? {
    val path = uri.path?.takeIf { uri.isDirectFilePath(it) } ?: return null
    return path.takeIf { File(it).exists() }
}

internal fun Uri.isDirectFilePath(path: String): Boolean {
    return scheme.equals("file", ignoreCase = true) || scheme.isNullOrBlank() && path.startsWith("/")
}

internal fun selectQuickLocalMetadataImpl(
    title: String,
    queriedArtist: String?,
    queriedAlbum: String?,
    queriedDurationMs: Long?,
    unknownArtistLabel: String,
    defaultAlbumLabel: String
): QuickLocalMetadataSelection {
    val artist = queriedArtist
        .takeMeaningfulLocalMetadata()
        ?: unknownArtistLabel
    val album = queriedAlbum
        .takeMeaningfulLocalMetadata()
    val resolvedAlbum = album ?: defaultAlbumLabel
    return QuickLocalMetadataSelection(
        title = title,
        artist = artist,
        album = resolvedAlbum,
        usesFallbackAlbum = album == null,
        durationMs = queriedDurationMs?.coerceAtLeast(0L) ?: 0L
    )
}

internal fun inspectQuickImpl(
    context: Context,
    uri: Uri,
    includeAudioTrackInfo: Boolean = false
): LocalMediaDetails {
    val resolved = resolveInspectableLocalMedia(
        context = context,
        uri = uri,
        allowDescriptorFallback = true
    )
    val audioTrackTechInfo = if (includeAudioTrackInfo) {
        inspectAudioTrackInfo(context, resolved.playableUri)
    } else {
        null
    }
    return buildQuickLocalMediaDetails(
        context = context,
        sourceUri = uri,
        resolved = resolved,
        audioTrackTechInfo = audioTrackTechInfo
    )
}

internal fun resolveDurationFastImpl(context: Context, uri: Uri): Long {
    val queriedDuration = runCatching {
        queryContentInfo(context, uri).durationMs
    }.getOrNull()?.takeIf { it > 0L }
    if (queriedDuration != null) {
        return queriedDuration
    }
    return runCatching {
        inspectAudioTrackInfo(context, uri)?.durationMs ?: 0L
    }.getOrDefault(0L)
}

internal fun resolveMediaStoreDurationsFastImpl(
    context: Context,
    sources: List<Uri>
): Map<String, Long> = buildMap {
    for ((source, duration) in queryMediaStoreDurationRows(context, sources, emptyMap())) {
        if (duration != null && duration > 0L) put(source, duration)
    }
}

/** 冲突的行保留 null，避免再次按旧编号查询；唯一匹配但缺时长的行保留 0，允许探测音轨 */
internal fun queryMediaStoreDurationRows(
    context: Context,
    sources: List<Uri>,
    expectedPaths: Map<String, String>
): Map<String, Long?> {
    val sourcesByCollection = groupMediaStoreSourcesByCollection(sources)
    if (sourcesByCollection.isEmpty()) return emptyMap()

    val result = HashMap<String, Long?>(sourcesByCollection.values.sumOf { it.size })
    sourcesByCollection.forEach { (audioUri, sourceById) ->
        sourceById.keys.chunked(MAX_MEDIASTORE_DURATION_QUERY_IDS).forEach { ids ->
            runCatching {
                collectMediaStoreDurations(context, audioUri, ids, sourceById, expectedPaths, result)
            }.onFailure { error ->
                if (error is CancellationException) throw error
                NPLogger.d(
                    LOCAL_MEDIA_TAG,
                    "bulk MediaStore duration query unavailable for $audioUri: " +
                        error.message
                )
            }
        }
    }
    return result
}

private fun groupMediaStoreSourcesByCollection(sources: List<Uri>): Map<Uri, Map<Long, String>> {
    return sources.asSequence()
        .filter(::isMediaStoreUri)
        .mapNotNull { source -> mediaStoreDurationSource(source) }
        .groupBy({ it.first }, { it.second })
        .mapValues { (_, entries) -> entries.toMap() }
}

private fun mediaStoreDurationSource(source: Uri): Pair<Uri, Pair<Long, String>>? {
    val id = source.lastPathSegment?.toLongOrNull()?.takeIf { it > 0L } ?: return null
    val collectionUri = source.mediaStoreAudioCollectionUri() ?: return null
    return collectionUri to (id to source.toString())
}

private fun collectMediaStoreDurations(
    context: Context,
    audioUri: Uri,
    ids: List<Long>,
    sourceById: Map<Long, String>,
    expectedPaths: Map<String, String>,
    result: MutableMap<String, Long?>
) {
    val placeholders = ids.joinToString(",") { "?" }
    val projection = arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.DURATION)
    val verifyPaths = ids.any { sourceById[it] in expectedPaths }
    context.contentResolver.query(
        audioUri,
        if (verifyPaths) projection + "_data" else projection,
        "${MediaStore.Audio.Media._ID} IN ($placeholders)",
        ids.map(Long::toString).toTypedArray(),
        null
    )?.use { cursor -> result.putAll(readMediaStoreDurationRows(cursor, sourceById, expectedPaths)) }
}

private fun readMediaStoreDurationRows(
    cursor: Cursor,
    sourceById: Map<Long, String>,
    expectedPaths: Map<String, String>
): Map<String, Long?> = buildMap {
    val idIndex = cursor.getColumnIndex(MediaStore.Audio.Media._ID)
    val durationIndex = cursor.getColumnIndex(MediaStore.Audio.Media.DURATION)
    if (idIndex < 0 || durationIndex < 0) return@buildMap
    while (cursor.moveToNext()) {
        val source = sourceById[cursor.getLong(idIndex)] ?: continue
        val path = expectedPaths[source]
        this[source] = when {
            source in this -> null
            path != null && cursor.getOptionalString("_data") != path -> null
            else -> cursor.getLong(durationIndex).coerceAtLeast(0L)
        }
    }
}

internal fun toSongItemImpl(details: LocalMediaDetails): SongItem {
    val stableSource = details.filePath?.takeIf { it.isNotBlank() } ?: details.sourceUri.toString()
    val playbackSource = preferredLocalMediaReference(
        localFilePath = details.filePath,
        mediaUri = details.sourceUri.toString()
    ) ?: stableSource
    val stableId = computeStableSongId(stableSource)
    return SongItem(
        id = stableId,
        name = details.title,
        artist = details.artist,
        album = normalizeLocalAlbumIdentity(
            album = details.album,
            usesFallbackAlbum = details.usesFallbackAlbum,
            stripManagedSourcePrefix = isNeteaseManagedSourceStableKey(details.sourceStableKey)
        ),
        albumId = 0L,
        durationMs = details.durationMs,
        coverUrl = details.coverUri,
        mediaUri = playbackSource,
        matchedLyric = details.lyricContent,
        matchedTranslatedLyric = details.translatedLyricContent,
        matchedRomanizedLyric = details.romanizedLyricContent,
        originalLyric = details.lyricContent,
        originalTranslatedLyric = details.translatedLyricContent,
        originalRomanizedLyric = details.romanizedLyricContent,
        originalName = details.originalTitle ?: details.title,
        originalArtist = details.originalArtist ?: details.artist,
        originalCoverUrl = details.coverUri,
        localFileName = details.displayName,
        localFilePath = details.filePath,
        channelId = "local",
        audioId = stableId.toString(),
        sourceStableKey = details.sourceStableKey
    )
}

internal fun resolveInspectableLocalMedia(
    context: Context,
    uri: Uri,
    allowDescriptorFallback: Boolean = true
): ResolvedInspectableLocalMedia {
    require(uri.isSupportedLocalMediaUri()) { "Unsupported local media uri: $uri" }
    val queried = queryContentInfo(context, uri)
    val resolvedPath = resolveInspectablePath(context, uri, queried, allowDescriptorFallback)
    val file = existingFileOrNull(resolvedPath)
    val playableUri = inspectablePlayableUri(uri, file)
    val displayName = listOfNotNull(
        file?.name,
        queried.displayName,
        resolvedPath?.substringAfterLast(File.separatorChar),
        playableUri.lastPathSegment
    ).firstOrNull() ?: uri.toString()
    val fallbackTitle = displayName.substringBeforeLast('.').ifBlank {
        context.getString(CoreCommonR.string.local_files)
    }
    return ResolvedInspectableLocalMedia(
        queried = queried,
        resolvedPath = resolvedPath,
        file = file,
        playableUri = playableUri,
        displayName = displayName,
        fallbackTitle = fallbackTitle,
        fileExtension = inspectableFileExtension(file, displayName)
    )
}

private fun resolveInspectablePath(
    context: Context,
    uri: Uri,
    queried: QueriedContentInfo,
    allowDescriptorFallback: Boolean
): String? {
    return directFilePath(uri)
        ?: queried.filePath
        ?: if (allowDescriptorFallback) resolvePathFromDescriptor(context, uri) else null
}

private fun existingFileOrNull(path: String?): File? = path?.let(::File)?.takeIf(File::exists)

private fun inspectablePlayableUri(uri: Uri, file: File?): Uri {
    val keepsSourceUri = uri.scheme.equals("content", ignoreCase = true) ||
        uri.scheme.equals("android.resource", ignoreCase = true)
    if (keepsSourceUri) return uri
    return file?.let(Uri::fromFile) ?: uri
}

internal fun inspectableFileExtension(file: File?, displayName: String): String? {
    return listOfNotNull(file?.extension, displayName.substringAfterLast('.', "")).firstOrNull(String::isNotBlank)
}

internal fun buildQuickLocalMediaDetails(
    context: Context,
    sourceUri: Uri,
    resolved: ResolvedInspectableLocalMedia,
    audioTrackTechInfo: AudioTrackTechInfo?
): LocalMediaDetails {
    val selectedMetadata = selectQuickLocalMetadataImpl(
        title = pickReadableLocalTitle(
            sourceUri = sourceUri,
            fallbackTitle = resolved.fallbackTitle,
            resolved.queried.title
        ) ?: resolved.fallbackTitle,
        queriedArtist = resolved.queried.artist,
        queriedAlbum = resolved.queried.album,
        queriedDurationMs = resolved.queried.durationMs,
        unknownArtistLabel = context.getString(CoreCommonR.string.music_unknown_artist),
        defaultAlbumLabel = context.getString(CoreCommonR.string.local_files)
    )
    val techInfo = audioTrackTechInfo ?: UNKNOWN_AUDIO_TRACK_TECH_INFO
    return LocalMediaDetails(
        sourceUri = sourceUri,
        displayName = resolved.displayName,
        title = selectedMetadata.title,
        artist = selectedMetadata.artist,
        album = normalizeLocalAlbumIdentity(
            selectedMetadata.album,
            selectedMetadata.usesFallbackAlbum
        ),
        usesFallbackAlbum = selectedMetadata.usesFallbackAlbum,
        albumArtist = null,
        composer = null,
        genre = null,
        year = null,
        trackNumber = null,
        discNumber = null,
        durationMs = quickDurationMs(selectedMetadata.durationMs, techInfo.durationMs),
        fileExtension = resolved.fileExtension,
        mimeType = resolved.queried.mimeType,
        audioMimeType = techInfo.audioMimeType,
        bitrateKbps = techInfo.bitrateKbps,
        sampleRateHz = techInfo.sampleRateHz,
        channelCount = techInfo.channelCount,
        bitsPerSample = null,
        sizeBytes = resolved.knownSizeBytes(),
        lastModifiedMs = resolved.knownLastModifiedMs(),
        filePath = resolved.file?.absolutePath,
        coverUri = null,
        coverSource = null,
        lyricContent = null,
        lyricPath = null,
        lyricSource = null,
        originalTitle = selectedMetadata.title,
        originalArtist = selectedMetadata.artist,
        embeddedCover = false,
        romanizedLyricContent = null
    )
}

private val UNKNOWN_AUDIO_TRACK_TECH_INFO = AudioTrackTechInfo(null, null, null, null, null)

private fun quickDurationMs(selectedDurationMs: Long, trackDurationMs: Long?): Long {
    return selectedDurationMs.takeIf { it > 0L } ?: trackDurationMs ?: 0L
}

private fun ResolvedInspectableLocalMedia.knownSizeBytes(): Long? = queried.sizeBytes ?: file?.length()

private fun ResolvedInspectableLocalMedia.knownLastModifiedMs(): Long? = queried.lastModifiedMs ?: file?.lastModified()

fun sidecarContentFileName(context: Context, uri: Uri): String? {
    if (uri.scheme != ContentResolver.SCHEME_CONTENT) return null
    // 普通下载提供方可直接使用文件名，媒体行号和文档 ID 不能当作文件名
    val name = when {
        isMediaStoreUri(uri) -> queryContentInfo(context, uri).displayName
        uri.pathSegments.firstOrNull() in setOf("tree", "document") -> null
        else -> uri.lastPathSegment?.takeIf {
            ':' !in it && it.substringAfterLast('.', "").lowercase() in LOCAL_AUDIO_FILE_EXTENSIONS
        }
    }
    return name?.takeIf {
        it.isNotBlank() && it != "." && it != ".." && '/' !in it && '\\' !in it && NUL_CHAR !in it
    }
}

internal fun queryContentInfo(context: Context, uri: Uri): QueriedContentInfo {
    val resolver = context.contentResolver
    directFilePath(uri)?.let { filePath -> return directFileContentInfo(resolver, File(filePath)) }
    return try {
        queryProviderContentInfo(resolver, uri)
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (error: Exception) {
        NPLogger.w(LOCAL_MEDIA_TAG, "queryContentInfo failed for $uri: ${error.message}")
        null
    }
        ?: unknownContentInfo(resolver.getType(uri))
}

private fun directFileContentInfo(resolver: ContentResolver, file: File): QueriedContentInfo {
    val info = unknownContentInfo(resolver.getType(Uri.fromFile(file))).copy(displayName = file.name)
    if (!file.exists()) return info
    return info.copy(sizeBytes = file.length(), lastModifiedMs = file.lastModified(), filePath = file.absolutePath)
}

private fun unknownContentInfo(mimeType: String?) = QueriedContentInfo(
    displayName = null,
    sizeBytes = null,
    mimeType = mimeType,
    lastModifiedMs = null,
    filePath = null,
    relativePath = null,
    title = null,
    artist = null,
    album = null,
    durationMs = null
)

private fun queryProviderContentInfo(resolver: ContentResolver, uri: Uri): QueriedContentInfo? {
    val includeRelativePath = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
    val mediaStore = uri.authority == MediaStore.AUTHORITY
    val projection = contentInfoProjection(includeRelativePath, mediaStore)
    return resolver.query(uri, projection, null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) contentInfoAtCursor(cursor, includeRelativePath, mediaStore) else null
    }
}

private fun contentInfoProjection(includeRelativePath: Boolean, mediaStore: Boolean): Array<String> = buildList {
    add(OpenableColumns.DISPLAY_NAME)
    add(OpenableColumns.SIZE)
    add(MediaStore.MediaColumns.MIME_TYPE)
    add(MediaStore.MediaColumns.DATE_MODIFIED)
    if (includeRelativePath) {
        add(MediaStore.MediaColumns.RELATIVE_PATH)
        if (mediaStore) add(MediaStore.MediaColumns.VOLUME_NAME)
    }
    add("_data")
    add(MediaStore.Audio.Media.TITLE)
    add(MediaStore.Audio.Media.ARTIST)
    add(MediaStore.Audio.Media.ALBUM)
    add(MediaStore.Audio.Media.DURATION)
}.toTypedArray()

private fun contentInfoAtCursor(cursor: Cursor, includeRelativePath: Boolean, mediaStore: Boolean): QueriedContentInfo {
    val displayName = cursor.getOptionalString(OpenableColumns.DISPLAY_NAME)
    val relativePath = if (includeRelativePath) {
        cursor.getOptionalString(MediaStore.MediaColumns.RELATIVE_PATH)
    } else {
        null
    }
    val volumeName = if (includeRelativePath) cursor.getOptionalString(MediaStore.MediaColumns.VOLUME_NAME) else null
    // external 聚合多个存储卷，同名相对路径不能直接指向主存储
    val allowPrimaryPath = !mediaStore || isPrimaryMediaStoreVolume(volumeName)
    return QueriedContentInfo(
        displayName = displayName,
        sizeBytes = cursor.getOptionalLong(OpenableColumns.SIZE),
        mimeType = cursor.getOptionalString(MediaStore.MediaColumns.MIME_TYPE),
        lastModifiedMs = cursor.getOptionalLong(MediaStore.MediaColumns.DATE_MODIFIED)?.times(1000),
        filePath = resolveQueryFilePath(
            rawPath = cursor.getOptionalString("_data"),
            relativePath = relativePath.takeIf { allowPrimaryPath },
            displayName = displayName
        ),
        relativePath = relativePath,
        title = cursor.getOptionalString(MediaStore.Audio.Media.TITLE),
        artist = cursor.getOptionalString(MediaStore.Audio.Media.ARTIST),
        album = cursor.getOptionalString(MediaStore.Audio.Media.ALBUM),
        durationMs = cursor.getOptionalLong(MediaStore.Audio.Media.DURATION),
        volumeName = volumeName
    )
}

internal fun resolvePathFromDescriptor(context: Context, uri: Uri): String? {
    if (!uri.isSupportedLocalMediaUri()) {
        return null
    }
    directFilePath(uri)?.let { return it }
    return runCatching {
        context.contentResolver.openFileDescriptor(uri, "r")?.use { descriptor ->
            Os.readlink("/proc/self/fd/${descriptor.fd}")
                .substringBefore(" (deleted)")
                .takeIf { it.startsWith("/") && File(it).exists() }
        }
    }.getOrElse {
        NPLogger.w(LOCAL_MEDIA_TAG, "resolvePathFromDescriptor failed for $uri: ${it.message}")
        null
    }
}

internal fun isPrimaryMediaStoreVolume(volumeName: String?): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && volumeName == MediaStore.VOLUME_EXTERNAL_PRIMARY

internal fun resolveQueryFilePath(
    rawPath: String?,
    relativePath: String?,
    displayName: String?
): String? {
    return existingAbsoluteQueryPath(rawPath) ?: reconstructedExternalStoragePath(relativePath, displayName)
}

private fun existingAbsoluteQueryPath(rawPath: String?): String? {
    val path = rawPath?.substringBefore(" (deleted)") ?: return null
    return path.takeIf { it.startsWith("/") && File(it).exists() }
}

private fun reconstructedExternalStoragePath(relativePath: String?, displayName: String?): String? {
    if (relativePath.isNullOrBlank() || displayName.isNullOrBlank()) return null
    val reconstructed = File(Environment.getExternalStorageDirectory(), relativePath).resolve(displayName)
    return reconstructed.absolutePath.takeIf { reconstructed.exists() }
}

internal fun resolveSizeFromAssetDescriptor(context: Context, uri: Uri): Long? {
    if (!uri.isSupportedLocalMediaUri()) {
        return null
    }
    return runCatching {
        context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { descriptor ->
            descriptor.length.takeIf { it >= 0L }
        }
    }.getOrElse {
        NPLogger.w(LOCAL_MEDIA_TAG, "resolveSizeFromAssetDescriptor failed for $uri: ${it.message}")
        null
    }
}

internal fun inspectAudioTrackInfo(context: Context, uri: Uri): AudioTrackTechInfo? {
    val extractor = MediaExtractor()
    return try {
        extractor.setDataSource(context, uri, emptyMap())
        for (trackIndex in 0 until extractor.trackCount) {
            val format = extractor.getTrackFormat(trackIndex)
            val trackMimeType = format.getOptionalString(MediaFormat.KEY_MIME)
            if (trackMimeType?.startsWith("audio/") != true) continue

            val durationMs = if (format.containsKey(MediaFormat.KEY_DURATION)) {
                format.getLong(MediaFormat.KEY_DURATION)
                    .div(1_000L)
                    .takeIf { it > 0L }
            } else {
                null
            }
            val bitrateKbps = format.getOptionalInt(MediaFormat.KEY_BIT_RATE)
                ?.let { max(0, (it + 500) / 1000) }
            val sampleRateHz = format.getOptionalInt(MediaFormat.KEY_SAMPLE_RATE)
            val channelCount = format.getOptionalInt(MediaFormat.KEY_CHANNEL_COUNT)
            return AudioTrackTechInfo(
                audioMimeType = trackMimeType,
                bitrateKbps = bitrateKbps,
                sampleRateHz = sampleRateHz,
                channelCount = channelCount,
                durationMs = durationMs
            )
        }
        null
    } catch (error: Exception) {
        NPLogger.w(LOCAL_MEDIA_TAG, "inspectAudioTrackInfo failed for $uri: ${error.message}")
        null
    } finally {
        runCatching { extractor.release() }
    }
}

internal fun readRetrieverTextMetadata(context: Context, uri: Uri): RetrieverTextMetadata {
    val retriever = MediaMetadataRetriever()
    return try {
        retriever.setDataSource(context, uri)
        RetrieverTextMetadata(
            title = retriever.extractNonBlankMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE),
            artist = retriever.extractNonBlankMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST),
            album = retriever.extractNonBlankMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM),
            albumArtist = retriever.extractNonBlankMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST),
            composer = retriever.extractNonBlankMetadata(MediaMetadataRetriever.METADATA_KEY_COMPOSER),
            genre = retriever.extractNonBlankMetadata(MediaMetadataRetriever.METADATA_KEY_GENRE),
            year = retriever.extractNonBlankMetadata(MediaMetadataRetriever.METADATA_KEY_YEAR)
                ?.extractYear(),
            trackNumber = parseIndexedMetadata(
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER)
            ),
            discNumber = parseIndexedMetadata(
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DISC_NUMBER)
            ),
            durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull(),
            mimeType = retriever.extractNonBlankMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE),
            bitrateKbps = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)
                ?.toIntOrNull()
                ?.let { max(0, (it + 500) / 1000) },
            sampleRateHz = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_SAMPLERATE)
                    ?.toIntOrNull()
            } else {
                null
            }
        )
    } catch (error: Exception) {
        NPLogger.d(LOCAL_MEDIA_TAG, "read retriever metadata unavailable for $uri: ${error.message}")
        RetrieverTextMetadata()
    } finally {
        runCatching { retriever.release() }
    }
}

internal fun inspectTagLibMetadata(
    context: Context,
    uri: Uri,
    file: File?,
    includeEmbeddedAssets: Boolean = true,
    includeEmbeddedLyrics: Boolean = includeEmbeddedAssets,
    includeAudioProperties: Boolean = true
): TagLibMetadata? {
    return openTagLibDescriptor(context, uri, file)?.use { descriptor ->
        val metadata = runCatching {
            TagLib.getMetadata(descriptor.dup().detachFd(), includeEmbeddedAssets)
        }.getOrElse {
            NPLogger.w(LOCAL_MEDIA_TAG, "TagLib metadata failed for $uri: ${it.message}")
            null
        }
        val audioProperties = if (includeAudioProperties) {
            runCatching {
                TagLib.getAudioProperties(descriptor.dup().detachFd())
            }.getOrElse {
                NPLogger.w(LOCAL_MEDIA_TAG, "TagLib audio properties failed for $uri: ${it.message}")
                null
            }
        } else {
            null
        }

        if (metadata == null && audioProperties == null) {
            return@use null
        }

        val propertyMap = metadata?.propertyMap
        val coverBytes = if (includeEmbeddedAssets) {
            metadata?.pictures
                ?.firstOrNull { it.pictureType.equals("Front Cover", ignoreCase = true) }
                ?.data
                ?: metadata?.pictures?.firstOrNull()?.data
        } else {
            null
        }

        TagLibMetadata(
            title = propertyMap.readFirstValue("TITLE", "TRACKTITLE", "SUBTITLE"),
            artist = propertyMap.readFirstValue("ARTIST", "ARTISTS", "PERFORMER", "AUTHOR"),
            album = propertyMap.readFirstValue("ALBUM", "ALBUMTITLE"),
            albumArtist = propertyMap.readFirstValue("ALBUMARTIST", "ALBUM ARTIST", "ENSEMBLE"),
            composer = propertyMap.readFirstValue("COMPOSER", "WRITER"),
            genre = propertyMap.readFirstValue("GENRE"),
            year = propertyMap.readFirstValue("DATE", "YEAR", "ORIGINALDATE")?.extractYear(),
            trackNumber = parseIndexedMetadata(propertyMap.readFirstValue("TRACKNUMBER", "TRACK", "TRACKNUM")),
            discNumber = parseIndexedMetadata(propertyMap.readFirstValue("DISCNUMBER", "DISC", "DISCNUM")),
            durationMs = audioProperties?.length?.toLong()?.takeIf { it > 0L },
            bitrateKbps = audioProperties?.bitrate?.takeIf { it > 0 },
            sampleRateHz = audioProperties?.sampleRate?.takeIf { it > 0 },
            channelCount = audioProperties?.channels?.takeIf { it > 0 },
            lyrics = if (includeEmbeddedLyrics) {
                propertyMap.readFirstValue(
                    NERI_ORIGINAL_LYRICS_METADATA_KEY,
                    "LYRICS",
                    "UNSYNCEDLYRICS",
                    "DESCRIPTION"
                )
            } else {
                null
            },
            translatedLyrics = if (includeEmbeddedLyrics) {
                propertyMap.readFirstValue(*translatedLyricsMetadataKeys.toTypedArray())
            } else {
                null
            },
            romanizedLyrics = if (includeEmbeddedLyrics) {
                propertyMap.readFirstValue(NERI_ROMANIZED_LYRICS_METADATA_KEY)
            } else {
                null
            },
            coverBytes = coverBytes?.takeIf { it.isNotEmpty() },
            sourceStableKey = propertyMap.readNeriSourceStableKey()
        )
    }
}

internal fun openTagLibDescriptor(
    context: Context,
    uri: Uri,
    file: File?
): ParcelFileDescriptor? {
    if (!uri.isSupportedLocalMediaUri()) {
        return null
    }
    return openLocalMediaDescriptor(context, uri, file, "r", ParcelFileDescriptor.MODE_READ_ONLY)
        ?: run {
            NPLogger.w(LOCAL_MEDIA_TAG, "openTagLibDescriptor failed for $uri")
            null
        }
}

internal fun openWritableTagLibDescriptor(
    context: Context,
    uri: Uri,
    file: File?
): ParcelFileDescriptor? {
    return openLocalMediaDescriptor(context, uri, file, "rw", ParcelFileDescriptor.MODE_READ_WRITE)
        ?: run {
            NPLogger.w(LOCAL_MEDIA_TAG, "open writable metadata descriptor failed for $uri")
            null
        }
}

private fun openLocalMediaDescriptor(
    context: Context,
    uri: Uri,
    file: File?,
    resolverMode: String,
    fileMode: Int
): ParcelFileDescriptor? {
    if (uri.scheme.equals("content", ignoreCase = true)) {
        return openResolverDescriptor(context, uri, resolverMode) ?: openFileDescriptorOrNull(file, fileMode)
    }
    return openFileDescriptorOrNull(file, fileMode) ?: openResolverDescriptor(context, uri, resolverMode)
}

private fun openResolverDescriptor(context: Context, uri: Uri, mode: String): ParcelFileDescriptor? {
    return try {
        context.contentResolver.openFileDescriptor(uri, mode)
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (_: Exception) {
        null
    }
}

private fun openFileDescriptorOrNull(file: File?, mode: Int): ParcelFileDescriptor? {
    return try {
        file?.let { ParcelFileDescriptor.open(it, mode) }
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (_: Exception) {
        null
    }
}

internal fun loadTagLibPropertyMap(descriptor: ParcelFileDescriptor): PropertyMap? {
    return runCatching {
        TagLib.getMetadata(descriptor.dup().detachFd(), false)?.propertyMap
    }.getOrNull()
}
