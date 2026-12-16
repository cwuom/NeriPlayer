package moe.ouom.neriplayer.data.local.audioimport

import moe.ouom.neriplayer.data.local.media.LocalMediaSupport
import moe.ouom.neriplayer.data.local.media.downloadDirectory
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.os.SystemClock
import android.system.Os
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.logging.describeCauseChain
import moe.ouom.neriplayer.data.local.media.metadata.LocalMediaMetadataRecoveryStore
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.local.LocalAudioImportResult

internal const val MAX_EXTERNAL_IMPORT_COUNT = 500
internal const val MAX_EXTERNAL_IMPORT_BYTES = 2L * 1024L * 1024L * 1024L

internal suspend fun importExternalSongs(context: Context, uris: List<Uri>): LocalAudioImportResult = withContext(Dispatchers.IO) {
    LocalMediaMetadataRecoveryStore.recoverInterruptedWrites(context.applicationContext)
    val songs = mutableListOf<SongItem>()
    var failedCount = 0
    var withheldManagedCount = 0
    val managedDownloadGate = ManagedDownloadCandidatePublicationGate(
        snapshot = loadManagedDownloadSnapshotForScan(context),
        treeDocumentId = configuredManagedDownloadTreeDocumentId()
    )

    val started = SystemClock.elapsedRealtime()
    var firstFailure: String? = null
    val distinctUris = uris.distinctBy { it.toString() }
    failedCount += clippedExternalImportCount(distinctUris.size)
    if (distinctUris.size > MAX_EXTERNAL_IMPORT_COUNT) {
        NPLogger.w(
            LOCAL_AUDIO_IMPORT_TAG,
            "external import clipped: count=${distinctUris.size}, limit=$MAX_EXTERNAL_IMPORT_COUNT"
        )
    }

    distinctUris.take(MAX_EXTERNAL_IMPORT_COUNT).forEach { uri ->
        val sourceFile = resolveSourceFile(context, uri)
        val sourceCopyInfo = if (
            uri.scheme.equals("content", ignoreCase = true) &&
                uri.authority != MediaStore.AUTHORITY
        ) {
            queryExternalAudioCopyInfo(context, uri, sourceFile)
        } else {
            null
        }
        val displayName = sourceFile?.name
            ?: sourceCopyInfo?.displayName
            ?: uri.lastPathSegment
            ?: uri.toString()
        val candidateReferences = buildList {
            add(uri.toString())
            sourceFile?.absolutePath?.let(::add)
            sourceFile?.toURI()?.toString()?.let(::add)
        }
        if (!managedDownloadGate.evaluate(
                isInsideManagedRoot = isManagedExternalAudioCandidate(
                    context = context,
                    uri = uri,
                    sourceFile = sourceFile
                ),
                displayName = displayName,
                candidateReferences = candidateReferences
            ).shouldPublish
        ) {
            withheldManagedCount++
            NPLogger.d(LOCAL_AUDIO_IMPORT_TAG, "skip unfinalized managed external audio: $uri")
            return@forEach
        }
        val stabilizedAudio = runCatching {
            stabilizeExternalUri(
                context = context,
                uri = uri,
                sourceFile = sourceFile,
                copyInfo = sourceCopyInfo
            )
        }.getOrRethrowCancellation {
            firstFailure = firstFailure ?: "copy ${it.describeCauseChain()}"
            NPLogger.e(LOCAL_AUDIO_IMPORT_TAG, "Failed to stabilize external audio: $uri", it)
        }

        if (stabilizedAudio == null) {
            failedCount++
            return@forEach
        }

        val song = runCatching {
            val imported = buildQuickImportedSong(context, stabilizedAudio.uri).let { song ->
                song.copy(sourceModifiedAtMs = stabilizedAudio.sourceModifiedAtMs ?: song.sourceModifiedAtMs)
            }
            val sourceAddedAt = stabilizedAudio.sourceAddedAt
            if (sourceAddedAt == null || sourceAddedAt <= 0L) {
                imported
            } else {
                imported.copy(
                    addedAt = sourceAddedAt,
                    logicalCreatedAtMs = sourceAddedAt.takeUnless {
                        isNonCreationTimestampSource(stabilizedAudio.sourceAddedAtSource)
                    },
                    createdAtSource = stabilizedAudio.sourceAddedAtSource,
                    createdAtConfidence = stabilizedAudio.sourceAddedAtConfidence
                )
            }
        }.getOrRethrowCancellation {
            firstFailure = firstFailure ?: "metadata ${it.describeCauseChain()}"
            NPLogger.e(
                LOCAL_AUDIO_IMPORT_TAG,
                "Failed to import stabilized external audio: ${stabilizedAudio.uri}",
                it
            )
        }

        if (song != null) {
            songs += song
        } else {
            failedCount++
        }
    }

    if (withheldManagedCount > 0) {
        NPLogger.d(
            LOCAL_AUDIO_IMPORT_TAG,
            "external import withheld unfinalized managed audio: $withheldManagedCount"
        )
    }

    NPLogger.i(
        LOCAL_AUDIO_IMPORT_TAG,
        "external import finished: requested=${uris.size}, distinct=${distinctUris.size}, songs=${songs.size}, failed=$failedCount, " +
            "withheldManaged=$withheldManagedCount, elapsed=${SystemClock.elapsedRealtime() - started}ms, firstFailure=$firstFailure"
    )
    LocalAudioImportResult(
        songs = orderScannedSongs(songs),
        failedCount = failedCount,
        completed = true,
        metadataDeferred = false
    )
}

fun clippedExternalImportCount(
    distinctUriCount: Int,
    limit: Int = MAX_EXTERNAL_IMPORT_COUNT
): Int = (distinctUriCount - limit.coerceAtLeast(0)).coerceAtLeast(0)

internal fun stabilizeExternalUri(
    context: Context,
    uri: Uri,
    sourceFile: File? = null,
    copyInfo: ExternalAudioCopyInfo? = null
): StabilizedExternalAudio {
    if (uri.scheme.equals("file", ignoreCase = true)) {
        return StabilizedExternalAudio(uri)
    }
    if (uri.scheme.equals("content", ignoreCase = true) && uri.authority == MediaStore.AUTHORITY) {
        return StabilizedExternalAudio(uri)
    }

    val resolver = context.contentResolver
    val resolvedSourceFile = sourceFile ?: resolveSourceFile(context, uri)
    val resolvedCopyInfo = copyInfo
        ?: queryExternalAudioCopyInfo(context, uri, resolvedSourceFile)
    resolvedCopyInfo.sizeBytes?.takeIf { it > MAX_EXTERNAL_IMPORT_BYTES }?.let { sizeBytes ->
        error("External audio is too large: $sizeBytes bytes")
    }

    val displayName = resolvedCopyInfo.displayName ?: try {
        resolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null
        )?.use { cursor ->
            val column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (column >= 0 && cursor.moveToFirst()) {
                cursor.getString(column)
            } else {
                null
            }
        }
    } catch (error: CancellationException) {
        throw error
    } catch (error: Throwable) {
        NPLogger.fallback(LOCAL_AUDIO_IMPORT_TAG, "读取外部音频显示名失败: uri=$uri", error)
        null
    }

    val extension = displayName
        ?.substringAfterLast('.', "")
        ?.takeIf { it.isNotBlank() }
        ?: resolver.getType(uri)
            ?.substringAfterLast('/')
            ?.substringAfter('+')
            ?.takeIf { it.isNotBlank() }
        ?: "audio"

    val baseName = displayName
        ?.substringBeforeLast('.', displayName)
        ?.replace(Regex("[\\\\/:*?\"<>|]"), "_")
        ?.trim()
        ?.ifBlank { null }
        ?: stableKey(uri.toString()).take(16)

    val importsDir = File(downloadDirectory(context), "Imports").apply { mkdirs() }
    val targetFile = File(
        importsDir,
        "${baseName.take(48)}_${stableKey(uri.toString()).take(12)}.$extension"
    )

    if (shouldCopyExternalAudio(targetFile, resolvedCopyInfo.sizeBytes, resolvedCopyInfo.sourceLastModifiedAt)) {
        copyExternalAudioToTarget(
            context,
            uri,
            targetFile,
            resolvedCopyInfo.sizeBytes,
            resolvedCopyInfo.sourceLastModifiedAt
        )
        NPLogger.d(LOCAL_AUDIO_IMPORT_TAG, "已复制外部音频: ${targetFile.name}, bytes=${targetFile.length()}, expected=${resolvedCopyInfo.sizeBytes}")
    }
    resolvedCopyInfo.sourceLastModifiedAt
        ?.takeIf { it > 0L }
        ?.let { sourceLastModifiedAt ->
            runCatching {
                if (!targetFile.setLastModified(sourceLastModifiedAt)) {
                    throw IOException("无法保留导入文件修改时间: ${targetFile.name}")
                }
            }
                .onFailure { error ->
                    NPLogger.d(
                        LOCAL_AUDIO_IMPORT_TAG,
                        "无法保留导入文件 mtime: ${targetFile.name}, " +
                            "error=${error.message}"
                    )
                }
        }

    resolvedSourceFile?.let { sourceFile ->
        copyNearbySidecars(sourceFile, targetFile)
    }
    LocalMediaSupport.copyNearbyLyricSidecars(
        context = context,
        sourceUri = uri,
        sourceDisplayName = displayName ?: targetFile.name,
        targetFile = targetFile
    )

    return StabilizedExternalAudio(
        uri = Uri.fromFile(targetFile),
        sourceAddedAt = resolvedCopyInfo.sourceAddedAt,
        sourceModifiedAtMs = resolvedCopyInfo.sourceLastModifiedAt,
        sourceAddedAtSource = resolvedCopyInfo.sourceAddedAtSource,
        sourceAddedAtConfidence = resolvedCopyInfo.sourceAddedAtConfidence
    )
}

internal fun queryExternalAudioCopyInfo(
    context: Context,
    uri: Uri,
    sourceFile: File? = null
): ExternalAudioCopyInfo {
    val baseInfo = queryExternalAudioBaseInfo(context, uri)
    val filesystemCreation = sourceFile?.let(::resolveFilesystemCreationObservation)
    val filesystemModified = sourceFile?.lastModified()
        ?.toValidTimestampMsOrNull()
    val providerTimestamps = when {
        isMediaStoreAuthority(uri.authority) -> {
            queryExternalMediaStoreTimestamps(context, uri)
        }
        sourceFile == null -> queryExternalDocumentTimestamp(context, uri)
        else -> null
    }
    val sourceAddedAt = filesystemCreation?.timestampMs
        ?: providerTimestamps?.dateAddedMs
        ?: providerTimestamps?.dateModifiedMs
        ?: providerTimestamps?.documentLastModifiedMs
        ?: filesystemModified
    val sourceAddedAtSource = when {
        filesystemCreation != null -> "FILESYSTEM_BIRTH"
        providerTimestamps?.dateAddedMs != null -> "MEDIASTORE_DATE_ADDED"
        providerTimestamps?.dateModifiedMs != null -> "MEDIASTORE_DATE_MODIFIED"
        providerTimestamps?.documentLastModifiedMs != null -> "SAF_LAST_MODIFIED"
        filesystemModified != null -> "MTIME_FALLBACK"
        else -> null
    }
    val sourceAddedAtConfidence = when {
        filesystemCreation != null -> filesystemCreation.confidence
        providerTimestamps?.dateAddedMs != null -> "PROVIDER_REPORTED"
        providerTimestamps?.dateModifiedMs != null ||
            providerTimestamps?.documentLastModifiedMs != null ||
            filesystemModified != null -> "INFERRED"
        else -> null
    }
    return ExternalAudioCopyInfo(
        displayName = baseInfo?.displayName,
        sizeBytes = baseInfo?.sizeBytes,
        sourceAddedAt = sourceAddedAt,
        sourceAddedAtSource = sourceAddedAtSource,
        sourceAddedAtConfidence = sourceAddedAtConfidence,
        sourceLastModifiedAt = filesystemModified
            ?: providerTimestamps?.dateModifiedMs
            ?: providerTimestamps?.documentLastModifiedMs
    )
}

internal fun queryExternalAudioBaseInfo(
    context: Context,
    uri: Uri
): ExternalAudioBaseInfo? {
    return try {
        context.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
            null,
            null,
            null
        )?.use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            val displayNameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
            ExternalAudioBaseInfo(
                displayName = displayNameIndex
                    .takeIf { it >= 0 && !cursor.isNull(it) }
                    ?.let(cursor::getString),
                sizeBytes = sizeIndex
                    .takeIf { it >= 0 && !cursor.isNull(it) }
                    ?.let(cursor::getLong)
                    ?.takeIf { it >= 0L }
            )
        }
    } catch (error: CancellationException) {
        throw error
    } catch (error: Throwable) {
        NPLogger.fallback(LOCAL_AUDIO_IMPORT_TAG, "读取外部音频基础信息失败: uri=$uri", error)
        null
    }
}

internal fun queryExternalMediaStoreTimestamps(
    context: Context,
    uri: Uri
): ExternalProviderTimestampInfo? {
    return try {
        context.contentResolver.query(
            uri,
            arrayOf(
                MediaStore.MediaColumns.DATE_ADDED,
                MediaStore.MediaColumns.DATE_MODIFIED
            ),
            null,
            null,
            null
        )?.use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            val dateAdded = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_ADDED)
                .takeIf { it >= 0 && !cursor.isNull(it) }
                ?.let(cursor::getLong)
                .toEpochMillisOrNull()
            val dateModified = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED)
                .takeIf { it >= 0 && !cursor.isNull(it) }
                ?.let(cursor::getLong)
                .toEpochMillisOrNull()
            ExternalProviderTimestampInfo(
                dateAddedMs = dateAdded,
                dateModifiedMs = dateModified
            )
        }
    } catch (error: CancellationException) {
        throw error
    } catch (error: Throwable) {
        NPLogger.fallback(LOCAL_AUDIO_IMPORT_TAG, "读取 MediaStore 时间失败: uri=$uri", error)
        null
    }
}

internal fun queryExternalDocumentTimestamp(
    context: Context,
    uri: Uri
): ExternalProviderTimestampInfo? {
    return try {
        context.contentResolver.query(
            uri,
            arrayOf(DocumentsContract.Document.COLUMN_LAST_MODIFIED),
            null,
            null,
            null
        )?.use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            val lastModified = cursor
                .getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                .takeIf { it >= 0 && !cursor.isNull(it) }
                ?.let(cursor::getLong)
                .toValidTimestampMsOrNull()
            ExternalProviderTimestampInfo(documentLastModifiedMs = lastModified)
        }
    } catch (error: CancellationException) {
        throw error
    } catch (error: Throwable) {
        NPLogger.fallback(LOCAL_AUDIO_IMPORT_TAG, "读取 SAF 时间失败: uri=$uri", error)
        null
    }
}

internal fun isMediaStoreAuthority(authority: String?): Boolean {
    return authority == MediaStore.AUTHORITY ||
        authority == "com.android.providers.media.documents"
}

fun shouldCopyExternalAudio(
    targetFile: File,
    expectedBytes: Long?,
    sourceLastModifiedAt: Long? = null
): Boolean {
    if (!targetFile.exists()) return true
    if (!targetFile.isFile) return true
    if (targetFile.length() <= 0L) return true
    if (expectedBytes != null && targetFile.length() != expectedBytes) return true
    return isImportCopyBehindSource(targetFile, sourceLastModifiedAt)
}

// 导入副本的 mtime 会对齐源修改时间，同长度改写只能靠它识别；源未报告时间时仍按长度复用
private fun isImportCopyBehindSource(targetFile: File, sourceLastModifiedAt: Long?): Boolean {
    val sourceModifiedAt = sourceLastModifiedAt?.takeIf { it > 0L } ?: return false
    return targetFile.lastModified() != sourceModifiedAt
}

fun isExternalAudioCopySizeComplete(
    expectedBytes: Long?,
    copiedBytes: Long
): Boolean = copiedBytes > 0L && (expectedBytes == null || copiedBytes == expectedBytes)

fun copyExternalAudioToTarget(
    context: Context,
    uri: Uri,
    targetFile: File,
    expectedBytes: Long?,
    sourceLastModifiedAt: Long? = null
) {
    val partialFile = File(
        targetFile.parentFile ?: error("Import target has no parent"),
        ".${targetFile.name}.${stableKey(uri.toString()).take(8)}.partial"
    )
    val backupFile = File(
        targetFile.parentFile ?: error("Import target has no parent"),
        ".${targetFile.name}.${stableKey(uri.toString()).take(8)}.backup"
    )
    partialFile.delete()
    if (!targetFile.exists() && backupFile.isFile) {
        if (backupFile.renameTo(targetFile) &&
            !shouldCopyExternalAudio(targetFile, expectedBytes, sourceLastModifiedAt)
        ) {
            return
        }
    }
    var copiedBytes = 0L
    var stagedTargetFile: File? = null
    try {
        context.contentResolver.openInputStream(uri)?.use { input ->
            partialFile.outputStream().use { output ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                while (true) {
                    val read = input.read(buffer)
                    if (read == -1) break
                    copiedBytes += read
                    if (copiedBytes > MAX_EXTERNAL_IMPORT_BYTES) {
                        error("External audio exceeds import limit")
                    }
                    output.write(buffer, 0, read)
                }
                output.fd.sync()
            }
        } ?: error("Unable to open external audio stream")
        if (!isExternalAudioCopySizeComplete(expectedBytes, copiedBytes)) {
            error("External audio copy size mismatch: expected=$expectedBytes actual=$copiedBytes")
        }
        val hadExistingTarget = targetFile.exists()
        if (hadExistingTarget) {
            val stageFile = if (!backupFile.exists()) {
                backupFile
            } else {
                File(
                    targetFile.parentFile ?: error("Import target has no parent"),
                    ".${targetFile.name}.${stableKey(uri.toString()).take(8)}." +
                        "${UUID.randomUUID()}.stale"
                )
            }
            if (!targetFile.renameTo(stageFile)) {
                error("Unable to stage stale import file: ${targetFile.name}")
            }
            stagedTargetFile = stageFile
        }
        if (!partialFile.renameTo(targetFile)) {
            error("Unable to commit imported audio file: ${targetFile.name}")
        }
        stagedTargetFile?.let { stagedFile ->
            if (stagedFile.exists() && !stagedFile.delete()) {
                NPLogger.d(LOCAL_AUDIO_IMPORT_TAG, "无法删除外部导入备份文件: ${stagedFile.name}")
            }
        }
    } catch (error: CancellationException) {
        partialFile.delete()
        stagedTargetFile?.let { stagedFile ->
            if (!targetFile.exists() && stagedFile.isFile) {
                stagedFile.renameTo(targetFile)
            }
        }
        if (!targetFile.exists() && backupFile.isFile) {
            backupFile.renameTo(targetFile)
        }
        throw error
    } catch (error: Throwable) {
        partialFile.delete()
        stagedTargetFile?.let { stagedFile ->
            if (!targetFile.exists() && stagedFile.isFile) {
                stagedFile.renameTo(targetFile)
            }
        }
        if (!targetFile.exists() && backupFile.isFile) {
            backupFile.renameTo(targetFile)
        }
        throw error
    }
}

internal fun resolveSourceFile(context: Context, uri: Uri): File? {
    if (uri.scheme.equals("file", ignoreCase = true)) {
        return uri.path?.let(::File)?.takeIf(File::isFile)
    }

    val dataPath = try {
        context.contentResolver.query(
            uri,
            arrayOf(MediaStore.MediaColumns.DATA, "_data"),
            null,
            null,
            null
        )?.use { cursor ->
            val dataColumn = cursor.getColumnIndex(MediaStore.MediaColumns.DATA)
                .takeIf { it >= 0 }
                ?: cursor.getColumnIndex("_data").takeIf { it >= 0 }
            if (dataColumn != null && cursor.moveToFirst()) {
                cursor.getString(dataColumn)
            } else {
                null
            }
        }
    } catch (error: CancellationException) {
        throw error
    } catch (_: Throwable) {
        null
    }

    if (!dataPath.isNullOrBlank()) {
        return File(dataPath).takeIf(File::isFile)
    }

    return try {
        context.contentResolver.openFileDescriptor(uri, "r")?.use { descriptor ->
            Os.readlink("/proc/self/fd/${descriptor.fd}")
                .takeIf { it.startsWith("/") && File(it).isFile }
                ?.let(::File)
        }
    } catch (error: CancellationException) {
        throw error
    } catch (_: Throwable) {
        null
    }
}

internal fun stableKey(value: String): String {
    return MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray())
        .joinToString("") { "%02x".format(it) }
}
