package moe.ouom.neriplayer.data.local.audioimport

import moe.ouom.neriplayer.data.local.media.cover.mediaStoreAlbumArtUri
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.CancellationSignal
import android.os.Environment
import android.os.SystemClock
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import java.io.File
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.local.media.LocalKnownSidecarReferences
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.local.LocalAudioImportResult
import moe.ouom.neriplayer.data.model.local.LocalAudioScanPhase

internal const val EXTERNAL_STORAGE_DOCUMENTS_AUTHORITY =
    "com.android.externalstorage.documents"
internal const val EXTERNAL_STORAGE_PRIMARY_VOLUME_ID = "primary"
internal const val SCAN_PROGRESS_LOG_INTERVAL = 200
internal const val SLOW_SCAN_ITEM_THRESHOLD_MS = 120L

// 对没有 _data 的 MediaStore 行做有界可读性确认，超出上限后信任同次查询返回的 content URI
internal const val COMPLETE_SCAN_CONTENT_PROBE_LIMIT = 4_096

internal suspend fun queryMediaStoreWithProgress(
    context: Context,
    uri: Uri,
    projection: Array<String>,
    selection: String?,
    selectionArgs: Array<String>?,
    progress: LocalAudioScanProgressEmitter
): MediaStoreQueryResult? = awaitScanStage(
    progress = progress,
    phase = LocalAudioScanPhase.QUERYING_MEDIA_STORE
) {
    suspendCancellableCoroutine { continuation ->
        val cancellationSignal = CancellationSignal()
        continuation.invokeOnCancellation { cancellationSignal.cancel() }
        var cursor: Cursor? = null
        try {
            cursor = context.contentResolver.query(
                uri,
                projection,
                selection,
                selectionArgs,
                null,
                cancellationSignal
            )
            val result = cursor?.let { queriedCursor ->
                MediaStoreQueryResult(
                    cursor = queriedCursor,
                    totalCount = queriedCursor.count
                )
            }
            continuation.resume(result) { _, cancelledResult, _ ->
                cancelledResult?.close()
            }
        } catch (error: Throwable) {
            cursor?.close()
            if (continuation.isActive) {
                continuation.resumeWithException(error)
            }
        }
    }
}

@RequiresApi(Build.VERSION_CODES.Q)
internal fun resolveExternalStorageFolderMediaStoreScope(
    context: Context,
    folderUri: Uri
): ExternalStorageFolderMediaStoreScope? {
    if (folderUri.authority != EXTERNAL_STORAGE_DOCUMENTS_AUTHORITY) {
        return null
    }
    val documentId = runCatching {
        DocumentsContract.getTreeDocumentId(folderUri)
    }.getOrElse {
        runCatching { DocumentsContract.getDocumentId(folderUri) }.getOrNull()
    } ?: return null
    return parseExternalStorageFolderMediaStoreScope(
        documentId = documentId,
        knownVolumeNames = MediaStore.getExternalVolumeNames(context)
    )
}

internal fun escapeMediaStoreLikeValue(value: String): String {
    return value
        .replace("\\", "\\\\")
        .replace("%", "\\%")
        .replace("_", "\\_")
}

@RequiresApi(Build.VERSION_CODES.Q)
internal fun parseExternalStorageFolderMediaStoreScope(
    documentId: String,
    knownVolumeNames: Set<String>
): ExternalStorageFolderMediaStoreScope? {
    val separatorIndex = documentId.indexOf(':')
    if (separatorIndex <= 0) {
        return null
    }
    val volumeName = mediaStoreVolumeNameFor(documentId.substring(0, separatorIndex).trim(), knownVolumeNames)
        ?: return null
    return ExternalStorageFolderMediaStoreScope(
        volumeName = volumeName,
        relativePath = relativeFolderPath(documentId.substring(separatorIndex + 1))
    )
}

@RequiresApi(Build.VERSION_CODES.Q)
private fun mediaStoreVolumeNameFor(volumeId: String, knownVolumeNames: Set<String>): String? {
    if (volumeId.isBlank()) return null
    if (volumeId.equals(EXTERNAL_STORAGE_PRIMARY_VOLUME_ID, ignoreCase = true)) {
        return MediaStore.VOLUME_EXTERNAL_PRIMARY
    }
    return knownVolumeNames.firstOrNull { knownName -> knownName.equals(volumeId, ignoreCase = true) }
}

private fun relativeFolderPath(path: String): String {
    val trimmed = path.trim().trim('/')
    return if (trimmed.isBlank()) "" else "$trimmed/"
}

internal fun isMediaStoreRowInFolderScope(
    rowRelativePath: String?,
    selectedRelativePath: String
): Boolean {
    val selected = relativeFolderPath(selectedRelativePath.replace('\\', '/'))
    val row = relativeFolderPath(rowRelativePath.orEmpty().replace('\\', '/'))
    return if (selected.isBlank()) row.isBlank() else row.startsWith(selected)
}

internal fun resolveScannedFilePath(
    rawPath: String?,
    relativePath: String?,
    displayName: String?
): String? {
    val normalizedRawPath = rawPath
        ?.substringBefore(" (deleted)")
        ?.takeIf { it.startsWith("/") && File(it).isFile }
    if (normalizedRawPath != null) {
        return normalizedRawPath
    }

    val safeRelativePath = relativePath?.takeIf { it.isNotBlank() } ?: return null
    val safeDisplayName = displayName?.takeIf { it.isNotBlank() } ?: return null
    val reconstructed = File(Environment.getExternalStorageDirectory(), safeRelativePath)
        .resolve(safeDisplayName)
    return reconstructed.absolutePath.takeIf { reconstructed.isFile }
}

internal fun probeReadableContentReference(context: Context, uri: Uri): Boolean {
    return try {
        context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { descriptor ->
            // MediaStore 存在性探测不读取音频内容，避免大曲库产生逐首读放大
            descriptor.length != 0L
        } == true
    } catch (error: CancellationException) {
        throw error
    } catch (_: Throwable) {
        false
    }
}

internal class DeviceMediaStoreScan(
    private val context: Context,
    private val progress: LocalAudioScanProgressEmitter,
    private val scanStartedAt: Long,
    private val songSelection: ScannedSongSelection = ScannedSongSelection.ALL
) {
    private val songs = mutableListOf<SongItem>()
    private var failed = 0
    private var completed = false
    private var rawRowCount = 0
    private var acceptedRowCount = 0
    private var slowItemCount = 0
    private var staleRowCount = 0
    private var firstStaleRow: String? = null
    private var mediaStoreCoverHitCount = 0
    private var withheldManagedRowCount = 0
    private var mediaStoreQueryTotalCount = 0
    private val indexedManagedSidecarReferences = HashMap<String, LocalKnownSidecarReferences>()

    suspend fun scan(): LocalAudioImportResult {
        val managedSidecarIndex = ManagedMediaStoreSidecarIndex(
            snapshot = loadManagedDownloadSnapshotForScan(context, progress),
            treeDocumentId = configuredManagedDownloadTreeDocumentId()
        )

        val audioUri = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val includeRelativePath = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
        val projection = buildList {
            add(MediaStore.Audio.Media._ID)
            add(MediaStore.Audio.Media.TITLE)
            add(MediaStore.Audio.Media.ARTIST)
            add(MediaStore.Audio.Media.ALBUM)
            add(MediaStore.Audio.Media.ALBUM_ID)
            add(MediaStore.Audio.Media.DURATION)
            add(MediaStore.MediaColumns.DISPLAY_NAME)
            if (includeRelativePath) {
                add(MediaStore.MediaColumns.RELATIVE_PATH)
            }
            add(MediaStore.MediaColumns.DATE_ADDED)
            add(MediaStore.MediaColumns.DATE_MODIFIED)
            add("_data")
        }.toTypedArray()
        val selection = "${MediaStore.Audio.Media.IS_MUSIC}!=0"

        runCatching {
            queryMediaStoreWithProgress(
                context = context,
                uri = audioUri,
                projection = projection,
                selection = selection,
                selectionArgs = null,
                progress = progress
            )?.use { query ->
                readRows(query, includeRelativePath, managedSidecarIndex)
                completed = true
            } ?: NPLogger.w(LOCAL_AUDIO_IMPORT_TAG, "scanDeviceSongs got no cursor from MediaStore, the audio permission may be missing")
        }.onFailure { error ->
            if (error is CancellationException) {
                throw error
            }
            NPLogger.e(LOCAL_AUDIO_IMPORT_TAG, "scanDeviceSongs failed: ${error.message}", error)
            failed++
        }
        return finishScan()
    }

    private suspend fun readRows(
        query: MediaStoreQueryResult,
        includeRelativePath: Boolean,
        managedSidecarIndex: ManagedMediaStoreSidecarIndex
    ) {
        val cursor = query.cursor
        mediaStoreQueryTotalCount = query.totalCount.coerceAtLeast(0)
        val columns = MediaStoreAudioColumns(cursor, includeRelativePath)
        progress.emit(
            phase = LocalAudioScanPhase.BUILDING_ENTRIES,
            processed = 0,
            total = mediaStoreQueryTotalCount,
            discoveredSongs = 0,
            visitedDirectories = 0,
            force = true
        )
        while (cursor.moveToNext()) {
            currentCoroutineContext().ensureActive()
            val itemStartedAt = SystemClock.elapsedRealtime()
            rawRowCount++
            progress.emit(
                phase = LocalAudioScanPhase.BUILDING_ENTRIES,
                processed = rawRowCount,
                total = mediaStoreQueryTotalCount.coerceAtLeast(rawRowCount),
                discoveredSongs = songs.size,
                visitedDirectories = 0
            )
            val contentUri = readRow(cursor, columns, managedSidecarIndex) ?: continue
            val costMs = SystemClock.elapsedRealtime() - itemStartedAt
            if (costMs >= SLOW_SCAN_ITEM_THRESHOLD_MS) {
                slowItemCount++
                NPLogger.d(LOCAL_AUDIO_IMPORT_TAG, "scanDeviceSongs slow item: cost=${costMs}ms, uri=$contentUri")
            }
            if (rawRowCount % SCAN_PROGRESS_LOG_INTERVAL == 0) {
                NPLogger.d(
                    LOCAL_AUDIO_IMPORT_TAG,
                    "scanDeviceSongs progress: rows=$rawRowCount, songs=${songs.size}, slowItems=$slowItemCount, elapsed=${SystemClock.elapsedRealtime() - scanStartedAt}ms"
                )
            }
        }
    }

    private fun readRow(
        cursor: Cursor,
        columns: MediaStoreAudioColumns,
        managedSidecarIndex: ManagedMediaStoreSidecarIndex
    ): Uri? {
        val id = cursor.getLong(columns.id)
        val duration = cursor.getLong(columns.duration)
        val contentUri = Uri.withAppendedPath(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id.toString())
        val relativePath = columns.relativePath
            .takeIf { it >= 0 && !cursor.isNull(it) }
            ?.let(cursor::getString)
        val resolvedPath = resolveScannedFilePath(
            rawPath = columns.dataPath.takeIf { it >= 0 }?.let(cursor::getString),
            relativePath = relativePath,
            displayName = columns.displayName.takeIf { it >= 0 }?.let(cursor::getString)
        )
        val resolvedFile = resolvedPath?.let(::File)?.takeIf(File::isFile)
        val displayName = resolvedFile?.name
            ?: columns.displayName.takeIf { it >= 0 }?.let(cursor::getString)
            ?: contentUri.lastPathSegment
            ?: contentUri.toString()
        val candidateReferences = buildList {
            add(contentUri.toString())
            resolvedFile?.absolutePath?.let(::add)
            resolvedFile?.toURI()?.toString()?.let(::add)
        }
        if (!managedSidecarIndex.shouldPublish(
                relativePath = relativePath,
                displayName = displayName,
                candidateReferences = candidateReferences
            )
        ) {
            withheldManagedRowCount++
            return null
        }
        val shouldProbeContentReference = shouldProbeMediaStoreContentReference(
            rowOrdinal = rawRowCount,
            hasResolvedFile = resolvedFile != null,
            probeLimit = COMPLETE_SCAN_CONTENT_PROBE_LIMIT
        )
        val hasReadableMediaStoreReference = hasUsableMediaStoreContentReference(
            rowOrdinal = rawRowCount,
            hasResolvedFile = resolvedFile != null,
            probeSucceeded = !shouldProbeContentReference ||
                probeReadableContentReference(context, contentUri),
            probeLimit = COMPLETE_SCAN_CONTENT_PROBE_LIMIT
        )
        if (!shouldKeepMediaStoreAudioRow(
                hasResolvedFile = resolvedFile != null,
                hasProviderAudioReference = false,
                hasReadableMediaStoreReference = hasReadableMediaStoreReference
            )
        ) {
            staleRowCount++
            firstStaleRow = firstStaleRow ?: "uri=$contentUri, name=$displayName"
            return null
        }
        acceptedRowCount++
        progress.emit(
            phase = LocalAudioScanPhase.BUILDING_ENTRIES,
            processed = rawRowCount,
            total = mediaStoreQueryTotalCount.coerceAtLeast(rawRowCount),
            discoveredSongs = songs.size,
            visitedDirectories = 0
        )
        val mediaStoreCoverUri = columns.albumId
            .takeIf { it >= 0 && !cursor.isNull(it) }
            ?.let(cursor::getLong)
            ?.takeIf { it > 0L }
            ?.let(::mediaStoreAlbumArtUri)
            ?.also { mediaStoreCoverHitCount++ }
        val managedSidecarReferences = managedSidecarIndex.resolve(
            relativePath = relativePath,
            displayName = displayName
        )
        managedSidecarReferences?.let { references ->
            indexedManagedSidecarReferences[contentUri.toString()] = references
        }
        songs += buildSong(
            cursor, columns, contentUri, displayName, resolvedFile, duration,
            managedSidecarReferences?.cover, mediaStoreCoverUri
        )
        return contentUri
    }

    private fun buildSong(
        cursor: Cursor,
        columns: MediaStoreAudioColumns,
        contentUri: Uri,
        displayName: String,
        resolvedFile: File?,
        duration: Long,
        nearbyCoverUri: String?,
        mediaStoreCoverUri: String?
    ): SongItem {
        val dateAddedSeconds = columns.dateAdded
            .takeIf { it >= 0 && !cursor.isNull(it) }
            ?.let(cursor::getLong)
        val dateModifiedSeconds = columns.dateModified
            .takeIf { it >= 0 && !cursor.isNull(it) }
            ?.let(cursor::getLong)
        val filesystemCreation = resolvedFile
            ?.let(::resolveFilesystemCreationObservation)
        val mediaStoreSourceAddedAt = resolveMediaStoreSourceAddedAt(
            dateAddedSeconds = dateAddedSeconds,
            dateModifiedSeconds = dateModifiedSeconds
        )
        val sourceAddedAt = resolveScannedSourceAddedAt(
            preferredTimestampMs = filesystemCreation?.timestampMs,
            fallbackTimestampMs = mediaStoreSourceAddedAt
        )
        val sourceAddedAtSource = when {
            filesystemCreation != null -> "FILESYSTEM_BIRTH"
            dateAddedSeconds?.let { it > 0L } == true -> "MEDIASTORE_DATE_ADDED"
            dateModifiedSeconds?.let { it > 0L } == true -> "MEDIASTORE_DATE_MODIFIED"
            else -> "UNKNOWN"
        }
        val sourceAddedAtConfidence = when (sourceAddedAtSource) {
            "FILESYSTEM_BIRTH" -> filesystemCreation?.confidence ?: "EXACT"
            "MEDIASTORE_DATE_ADDED" -> "PROVIDER_REPORTED"
            "MEDIASTORE_DATE_MODIFIED" -> "INFERRED"
            else -> "UNKNOWN"
        }

        return buildQuickImportedSong(
            seed = QuickImportedSongSeed(
                sourceRef = contentUri.toString(),
                displayName = displayName,
                title = columns.title.takeIf { it >= 0 }?.let(cursor::getString),
                artist = columns.artist.takeIf { it >= 0 }?.let(cursor::getString),
                album = columns.album.takeIf { it >= 0 }?.let(cursor::getString),
                durationMs = duration,
                sourceAddedAt = sourceAddedAt,
                sourceModifiedAtMs = dateModifiedSeconds.toEpochMillisOrNull(),
                sourceAddedAtSource = sourceAddedAtSource,
                sourceAddedAtConfidence = sourceAddedAtConfidence,
                localFile = resolvedFile,
                nearbyCoverUri = nearbyCoverUri,
                mediaStoreCoverUri = mediaStoreCoverUri
            ),
            unknownArtistLabel = context.getString(CoreCommonR.string.music_unknown_artist)
        )
    }

    private suspend fun finishScan(): LocalAudioImportResult {
        val completion = if (completed) {
            val knownSidecarReferences = buildKnownManagedSidecarReferences(
                context = context,
                songs = songs
            ) + indexedManagedSidecarReferences
            completeScannedSongs(
                context = context,
                songs = orderScannedSongs(songSelection.select(songs)),
                progress = progress,
                visitedDirectories = 0,
                knownSidecarReferences = knownSidecarReferences
            )
        } else {
            CompletedScanSongs(
                songs = songs,
                metadataDeferred = false
            )
        }
        val completedSongs = completion.songs
        progress.emit(
            phase = LocalAudioScanPhase.COMPLETED,
            processed = maxOf(mediaStoreQueryTotalCount, rawRowCount),
            total = maxOf(mediaStoreQueryTotalCount, rawRowCount),
            discoveredSongs = completedSongs.size,
            visitedDirectories = 0,
            force = true
        )
        val totalElapsedMs = SystemClock.elapsedRealtime() - scanStartedAt
        NPLogger.d(
            LOCAL_AUDIO_IMPORT_TAG,
            "scanDeviceSongs finished: rows=$rawRowCount, songs=${completedSongs.size}, " +
                "acceptedRows=$acceptedRowCount, " +
                "withheldManagedRows=$withheldManagedRowCount, " +
                "staleRows=$staleRowCount, firstStale=[$firstStaleRow], metadataDeferred=${completion.metadataDeferred}, " +
                "failed=$failed, slowItems=$slowItemCount, " +
                "mediaStoreCoverHits=$mediaStoreCoverHitCount, completed=$completed, " +
                "totalElapsed=${totalElapsedMs}ms"
        )

        return LocalAudioImportResult(
            songs = if (completion.metadataDeferred) {
                distinctSongsPreservingOrder(completedSongs)
            } else {
                orderScannedSongs(completedSongs)
            },
            failedCount = failed,
            completed = completed,
            metadataDeferred = completion.metadataDeferred
        )
    }
}

internal suspend fun scanExternalStorageFolderWithMediaStore(
    context: Context,
    folderUri: Uri,
    progress: LocalAudioScanProgressEmitter,
    songSelection: ScannedSongSelection = ScannedSongSelection.ALL
): LocalAudioImportResult? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
        return null
    }
    val scope = resolveExternalStorageFolderMediaStoreScope(context, folderUri)
    NPLogger.d(LOCAL_AUDIO_IMPORT_TAG, "scanFolderSongs MediaStore scope: volume=${scope?.volumeName}, relativePath=${scope?.relativePath}")
    if (scope == null) return null
    // 空的相对路径表示整个存储卷，不能当作安全的 MediaStore 子目录查询
    // 交给 DocumentsContract 遍历来确认准确范围
    if (scope.relativePath.isBlank()) return null
    val audioUri = MediaStore.Audio.Media.getContentUri(scope.volumeName)
    val projection = arrayOf(
        MediaStore.Audio.Media._ID,
        MediaStore.Audio.Media.TITLE,
        MediaStore.Audio.Media.ARTIST,
        MediaStore.Audio.Media.ALBUM,
        MediaStore.Audio.Media.ALBUM_ID,
        MediaStore.Audio.Media.DURATION,
        MediaStore.MediaColumns.DISPLAY_NAME,
        MediaStore.MediaColumns.RELATIVE_PATH,
        MediaStore.MediaColumns.DATE_ADDED,
        MediaStore.MediaColumns.DATE_MODIFIED,
        "_data"
    )
    val selection = if (scope.relativePath.isBlank()) {
        null
    } else {
        "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ? ESCAPE '\\'"
    }
    val selectionArgs = scope.relativePath
        .takeIf(String::isNotBlank)
        ?.let { relativePath -> arrayOf("${escapeMediaStoreLikeValue(relativePath)}%") }
    val managedDownloadGate = ManagedDownloadCandidatePublicationGate(
        snapshot = loadManagedDownloadSnapshotForScan(context, progress),
        treeDocumentId = configuredManagedDownloadTreeDocumentId()
    )
    val knownSidecarReferences = HashMap<String, LocalKnownSidecarReferences>()
    val sidecarResolver = MediaStoreSidecarResolver(
        context = context,
        folderUri = folderUri,
        selectedRelativePath = scope.relativePath
    )
    val rows = FolderMediaStoreRows(context, scope, progress, managedDownloadGate, sidecarResolver, knownSidecarReferences)

    val rawResult = try {
        queryMediaStoreWithProgress(
            context = context,
            uri = audioUri,
            projection = projection,
            selection = selection,
            selectionArgs = selectionArgs,
            progress = progress
        )?.use { query ->
            rows.read(query, audioUri)
        }
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        NPLogger.w(
            LOCAL_AUDIO_IMPORT_TAG,
            "scanFolderSongs MediaStore fast path unavailable for $folderUri",
            error
        )
        null
    }
    if (rawResult == null) return null
    val completion = completeScannedSongs(
        context = context,
        songs = songSelection.select(rawResult.songs),
        progress = progress,
        visitedDirectories = 0,
        knownSidecarReferences = knownSidecarReferences
    )
    val completedSongs = completion.songs
    progress.emit(
        phase = LocalAudioScanPhase.COMPLETED,
        processed = rows.completedRowCount,
        total = rows.completedRowCount,
        discoveredSongs = completedSongs.size,
        visitedDirectories = 0,
        force = true
    )
    return rawResult.copy(
        songs = if (completion.metadataDeferred) {
            distinctSongsPreservingOrder(completedSongs)
        } else {
            orderScannedSongs(completedSongs)
        },
        metadataDeferred = completion.metadataDeferred
    )
}

private class FolderMediaStoreRows(
    private val context: Context,
    private val scope: ExternalStorageFolderMediaStoreScope,
    private val progress: LocalAudioScanProgressEmitter,
    private val managedDownloadGate: ManagedDownloadCandidatePublicationGate,
    private val sidecarResolver: MediaStoreSidecarResolver,
    private val knownSidecarReferences: MutableMap<String, LocalKnownSidecarReferences>
) {
    private var scannedRowCount = 0
    private var acceptedRows = 0
    private var skippedStaleRows = 0
    private var withheldManagedRows = 0
    private var safAudioFallbackRows = 0
    private var mediaStoreQueryTotalCount = 0
    private var resolvedPathCount = 0
    private var mediaStoreCoverHitCount = 0

    val completedRowCount: Int get() = maxOf(mediaStoreQueryTotalCount, acceptedRows)

    suspend fun read(query: MediaStoreQueryResult, audioUri: Uri): LocalAudioImportResult {
        val cursor = query.cursor
        val totalCount = query.totalCount
        mediaStoreQueryTotalCount = totalCount.coerceAtLeast(0)
        val columns = MediaStoreAudioColumns(cursor, includeRelativePath = true)
        val unknownArtistLabel = context.getString(CoreCommonR.string.music_unknown_artist)
        val songs = ArrayList<SongItem>(totalCount.coerceAtLeast(0))
        var slowRowCount = 0
        val startedAt = SystemClock.elapsedRealtime()

        progress.emit(
            phase = LocalAudioScanPhase.BUILDING_ENTRIES,
            processed = 0,
            total = totalCount.coerceAtLeast(0),
            discoveredSongs = 0,
            visitedDirectories = 0,
            force = true
        )
        while (cursor.moveToNext()) {
            currentCoroutineContext().ensureActive()
            scannedRowCount++
            progress.emit(
                phase = LocalAudioScanPhase.BUILDING_ENTRIES,
                processed = scannedRowCount,
                total = totalCount.coerceAtLeast(scannedRowCount),
                discoveredSongs = songs.size,
                visitedDirectories = 0
            )
            val rowStartedAt = SystemClock.elapsedRealtime()
            val contentUri = Uri.withAppendedPath(
                audioUri,
                cursor.getLong(columns.id).toString()
            )
            songs += readRow(cursor, columns, contentUri, unknownArtistLabel) ?: continue
            acceptedRows++
            val rowElapsedMs = SystemClock.elapsedRealtime() - rowStartedAt
            if (rowElapsedMs >= SLOW_SCAN_ITEM_THRESHOLD_MS) {
                slowRowCount++
                NPLogger.d(
                    LOCAL_AUDIO_IMPORT_TAG,
                    "scanFolderSongs MediaStore slow row: " +
                        "cost=${rowElapsedMs}ms, uri=$contentUri"
                )
            }
            progress.emit(
                phase = LocalAudioScanPhase.BUILDING_ENTRIES,
                processed = scannedRowCount,
                total = totalCount.coerceAtLeast(scannedRowCount),
                discoveredSongs = songs.size,
                visitedDirectories = 0
            )
        }
        NPLogger.d(
            LOCAL_AUDIO_IMPORT_TAG,
                "scanFolderSongs MediaStore finished: volume=${scope.volumeName}, " +
                "relativePath=${scope.relativePath}, songs=${songs.size}, " +
                "queryRows=$totalCount, acceptedRows=$acceptedRows, " +
                "resolvedPaths=$resolvedPathCount, " +
                "skippedStaleRows=$skippedStaleRows, " +
                "withheldManagedRows=$withheldManagedRows, " +
                "safAudioFallbackRows=$safAudioFallbackRows, " +
                "mediaStoreCoverHits=$mediaStoreCoverHitCount, " +
                "slowRows=$slowRowCount, elapsed=" +
                "${SystemClock.elapsedRealtime() - startedAt}ms"
        )
        return LocalAudioImportResult(
            songs = orderScannedSongs(songs),
            failedCount = 0,
            completed = true,
            metadataDeferred = false
        )
    }

    private fun readRow(
        cursor: Cursor,
        columns: MediaStoreAudioColumns,
        contentUri: Uri,
        unknownArtistLabel: String
    ): SongItem? {
        val displayName = columns.displayName
            .takeIf { it >= 0 && !cursor.isNull(it) }
            ?.let(cursor::getString)
            ?.takeIf(String::isNotBlank)
            ?: contentUri.lastPathSegment
            ?: contentUri.toString()
        val rowRelativePath = columns.relativePath
            .takeIf { it >= 0 && !cursor.isNull(it) }
            ?.let(cursor::getString)
        if (!isMediaStoreRowInFolderScope(
                rowRelativePath = rowRelativePath,
                selectedRelativePath = scope.relativePath
            )
        ) {
            skippedStaleRows++
            return null
        }
        val resolvedPath = resolveScannedFilePath(
            rawPath = columns.dataPath
                .takeIf { it >= 0 && !cursor.isNull(it) }
                ?.let(cursor::getString),
            relativePath = rowRelativePath,
            displayName = displayName
        )
        val resolvedFile = resolvedPath?.let(::File)?.takeIf(File::isFile)
        if (resolvedFile != null) {
            resolvedPathCount++
        }
        // 文件路径存在不代表拥有全媒体权限，保留用户授权目录内的文档引用
        val safAudioReference = sidecarResolver.resolveAudioReference(
            relativePath = rowRelativePath,
            displayName = displayName
        )
        val candidateReferences = buildList {
            add(contentUri.toString())
            resolvedFile?.absolutePath?.let(::add)
            resolvedFile?.toURI()?.toString()?.let(::add)
            safAudioReference?.takeIf(String::isNotBlank)?.let(::add)
        }
        if (!managedDownloadGate.evaluateRelativePath(
                relativePath = rowRelativePath,
                displayName = displayName,
                candidateReferences = candidateReferences
            ).shouldPublish
        ) {
            withheldManagedRows++
            return null
        }
        val mediaStoreCoverUri = columns.albumId
            .takeIf { it >= 0 && !cursor.isNull(it) }
            ?.let(cursor::getLong)
            ?.takeIf { it > 0L }
            ?.let(::mediaStoreAlbumArtUri)
        val sidecarReferences = sidecarResolver.resolve(
            relativePath = rowRelativePath,
            displayName = displayName
        )
        val shouldProbeContentReference = shouldProbeMediaStoreContentReference(
            rowOrdinal = scannedRowCount,
            hasResolvedFile = resolvedFile != null,
            probeLimit = COMPLETE_SCAN_CONTENT_PROBE_LIMIT
        )
        val hasReadableMediaStoreReference = hasUsableMediaStoreContentReference(
            rowOrdinal = scannedRowCount,
            hasResolvedFile = resolvedFile != null,
            probeSucceeded = !shouldProbeContentReference ||
                probeReadableContentReference(context, contentUri),
            probeLimit = COMPLETE_SCAN_CONTENT_PROBE_LIMIT
        )
        if (!shouldKeepMediaStoreAudioRow(
                hasResolvedFile = resolvedFile != null,
                hasProviderAudioReference = !safAudioReference.isNullOrBlank(),
                hasReadableMediaStoreReference = hasReadableMediaStoreReference
            )
        ) {
            skippedStaleRows++
            return null
        }
        mediaStoreCoverUri?.let { mediaStoreCoverHitCount++ }
        val nearbyCoverUri = sidecarResolver.resolveNearbyCoverReference(
            relativePath = rowRelativePath,
            displayName = displayName
        )
        val sourceReference = safAudioReference?.takeIf(String::isNotBlank)
            ?: contentUri.toString()
        if (sourceReference == safAudioReference) {
            safAudioFallbackRows++
        }
        sidecarReferences?.let { references ->
            knownSidecarReferences[sourceReference] = references
            if (sourceReference != contentUri.toString()) {
                knownSidecarReferences[contentUri.toString()] = references
            }
        }
        return buildSong(
            cursor, columns, contentUri, displayName, sourceReference, resolvedFile,
            nearbyCoverUri, mediaStoreCoverUri, unknownArtistLabel
        )
    }

    private fun buildSong(
        cursor: Cursor,
        columns: MediaStoreAudioColumns,
        contentUri: Uri,
        displayName: String,
        sourceReference: String,
        resolvedFile: File?,
        nearbyCoverUri: String?,
        mediaStoreCoverUri: String?,
        unknownArtistLabel: String
    ): SongItem {
        val dateAddedSeconds = columns.dateAdded
            .takeIf { it >= 0 && !cursor.isNull(it) }
            ?.let(cursor::getLong)
        val dateModifiedSeconds = columns.dateModified
            .takeIf { it >= 0 && !cursor.isNull(it) }
            ?.let(cursor::getLong)
        val filesystemCreation = resolvedFile
            ?.let(::resolveFilesystemCreationObservation)
        val mediaStoreSourceAddedAt = run {
            resolveMediaStoreSourceAddedAt(
                dateAddedSeconds = dateAddedSeconds,
                dateModifiedSeconds = dateModifiedSeconds
            )
        }
        val sourceAddedAt = resolveScannedSourceAddedAt(
            preferredTimestampMs = filesystemCreation?.timestampMs,
            fallbackTimestampMs = mediaStoreSourceAddedAt
        )
        val sourceAddedAtSource = when {
            filesystemCreation != null -> "FILESYSTEM_BIRTH"
            dateAddedSeconds?.let { it > 0L } == true -> "MEDIASTORE_DATE_ADDED"
            dateModifiedSeconds?.let { it > 0L } == true -> "MEDIASTORE_DATE_MODIFIED"
            else -> "UNKNOWN"
        }
        val sourceAddedAtConfidence = run {
            when (sourceAddedAtSource) {
                "FILESYSTEM_BIRTH" -> filesystemCreation?.confidence ?: "EXACT"
                "MEDIASTORE_DATE_ADDED" -> "PROVIDER_REPORTED"
                "MEDIASTORE_DATE_MODIFIED" -> "INFERRED"
                else -> "UNKNOWN"
            }
        }
        return buildQuickImportedSong(
            seed = QuickImportedSongSeed(
                sourceRef = sourceReference,
                displayName = displayName,
                title = columns.title
                    .takeIf { !cursor.isNull(it) }
                    ?.let(cursor::getString),
                artist = columns.artist
                    .takeIf { !cursor.isNull(it) }
                    ?.let(cursor::getString),
                album = columns.album
                    .takeIf { !cursor.isNull(it) }
                    ?.let(cursor::getString),
                durationMs = columns.duration
                    .takeIf { !cursor.isNull(it) }
                    ?.let(cursor::getLong),
                sourceAddedAt = sourceAddedAt,
                sourceModifiedAtMs = dateModifiedSeconds.toEpochMillisOrNull(),
                sourceAddedAtSource = sourceAddedAtSource,
                sourceAddedAtConfidence = sourceAddedAtConfidence,
                localFile = resolvedFile,
                nearbyCoverUri = nearbyCoverUri,
                mediaStoreCoverUri = mediaStoreCoverUri,
                stableIdentitySource = contentUri.toString()
            ),
            unknownArtistLabel = unknownArtistLabel
        )
    }
}

private class MediaStoreAudioColumns(cursor: Cursor, includeRelativePath: Boolean) {
    val id = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
    val title = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
    val artist = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
    val album = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
    val albumId = cursor.getColumnIndex(MediaStore.Audio.Media.ALBUM_ID)
    val duration = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
    val displayName = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
    val relativePath = if (includeRelativePath) {
        cursor.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH)
    } else {
        -1
    }
    val dateAdded = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_ADDED)
    val dateModified = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED)
    val dataPath = cursor.getColumnIndex("_data")
}
