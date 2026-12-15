package moe.ouom.neriplayer.data.local.audioimport

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.documentfile.provider.DocumentFile
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.local.media.source.LocalMediaHostAccess
import moe.ouom.neriplayer.data.model.local.LocalAudioScanPhase

internal suspend fun collectFolderCandidatesWithDocumentsContract(
    context: Context,
    folderUri: Uri,
    rootDisplayName: String?,
    progress: LocalAudioScanProgressEmitter,
    managedDownloadGate: ManagedDownloadCandidatePublicationGate
): FolderTraversalResult {
    val candidates = mutableListOf<FolderScanCandidate>()
    val failed = 0
    var visitedDirectoryCount = 0
    var withheldManagedCandidates = 0
    val treeDocumentId = configuredManagedDownloadTreeDocumentId()
    data class PendingDirectory(
        val uri: Uri,
        val isInsideManagedRoot: Boolean
    )
    val pendingDirectories = ArrayDeque<PendingDirectory>().apply {
        add(
            PendingDirectory(
                uri = folderUri,
                isInsideManagedRoot = isManagedDownloadDocumentDirectory(
                    context = context,
                    documentUri = folderUri,
                    treeDocumentId = treeDocumentId,
                    displayName = rootDisplayName
                )
            )
        )
    }
    var rootCoverIndex: Map<String, String> = emptyMap()
    var rootLyricsIndex: Map<String, String> = emptyMap()

    while (pendingDirectories.isNotEmpty()) {
        currentCoroutineContext().ensureActive()
        val directory = pendingDirectories.removeFirst()
        val directoryUri = directory.uri
        visitedDirectoryCount++
        progress.emit(
            phase = LocalAudioScanPhase.TRAVERSING,
            processed = visitedDirectoryCount,
            total = 0,
            discoveredSongs = candidates.size,
            visitedDirectories = visitedDirectoryCount
        )
        val children = queryFolderChildren(context, directoryUri)
            ?: error("Unable to query children for $directoryUri")
        val indexes = queryContractSidecars(context, children)
        if (directoryUri == folderUri) {
            rootCoverIndex = indexes.nestedCoverIndex
            rootLyricsIndex = indexes.nestedSidecarIndex
        }
        for (child in children) {
            currentCoroutineContext().ensureActive()
            when {
                child.isDirectory -> pendingDirectories.add(
                    PendingDirectory(
                        uri = child.documentUri,
                        isInsideManagedRoot = directory.isInsideManagedRoot ||
                            isManagedDownloadDocumentDirectory(
                                context = context,
                                documentUri = child.documentUri,
                                treeDocumentId = treeDocumentId,
                                displayName = child.displayName
                            )
                    )
                )
                child.isSupportedAudioDocument() -> {
                    if (!managedDownloadGate.evaluate(
                            isInsideManagedRoot = directory.isInsideManagedRoot,
                            displayName = child.displayName,
                            candidateReferences = listOf(child.documentUri.toString())
                        ).shouldPublish
                    ) {
                        withheldManagedCandidates++
                        continue
                    }
                    candidates += documentContractCandidate(
                        child, indexes, rootCoverIndex, rootLyricsIndex
                    )
                }
            }
        }
    }

    return FolderTraversalResult(
        candidates = candidates,
        visitedDirectoryCount = visitedDirectoryCount,
        failedCount = failed,
        mode = "documents_contract"
    ).also {
        if (withheldManagedCandidates > 0) {
            NPLogger.d(
                LOCAL_AUDIO_IMPORT_TAG,
                "scanFolderSongs withheld unfinalized managed candidates: " +
                    "$withheldManagedCandidates"
            )
        }
    }
}

internal suspend fun collectFolderCandidatesWithDocumentFile(
    context: Context,
    root: DocumentFile,
    progress: LocalAudioScanProgressEmitter,
    managedDownloadGate: ManagedDownloadCandidatePublicationGate
): FolderTraversalResult {
    val candidates = mutableListOf<FolderScanCandidate>()
    var failed = 0
    var visitedDirectoryCount = 0
    var withheldManagedCandidates = 0
    val treeDocumentId = configuredManagedDownloadTreeDocumentId()
    data class PendingDirectory(
        val document: DocumentFile,
        val isInsideManagedRoot: Boolean
    )
    val rootIsInsideManagedRoot = isManagedDownloadDocumentDirectory(
        context = context,
        documentUri = root.uri,
        treeDocumentId = treeDocumentId,
        displayName = root.name
    )
    val pendingDirectories = ArrayDeque<PendingDirectory>().apply {
        add(
            PendingDirectory(
                document = root,
                isInsideManagedRoot = rootIsInsideManagedRoot
            )
        )
    }
    var rootCoverIndex: Map<String, String> = emptyMap()
    var rootLyricsIndex: Map<String, String> = emptyMap()

    while (pendingDirectories.isNotEmpty()) {
        currentCoroutineContext().ensureActive()
        val pendingDirectory = pendingDirectories.removeFirst()
        val directory = pendingDirectory.document
        visitedDirectoryCount++
        progress.emit(
            phase = LocalAudioScanPhase.TRAVERSING,
            processed = visitedDirectoryCount,
            total = 0,
            discoveredSongs = candidates.size,
            visitedDirectories = visitedDirectoryCount
        )
        val children = try {
            directory.listFiles()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            failed++
            NPLogger.w(LOCAL_AUDIO_IMPORT_TAG, "scanFolderSongs failed to list ${directory.uri}: ${error.message}")
            null
        } ?: continue

        val indexes = readDocumentFileSidecars(children)
        if (directory.uri == root.uri) {
            rootCoverIndex = indexes.nestedCoverIndex
            rootLyricsIndex = indexes.nestedSidecarIndex
        }

        for (child in children) {
            currentCoroutineContext().ensureActive()
            when {
                child.isDirectory -> pendingDirectories.add(
                    PendingDirectory(
                        document = child,
                        isInsideManagedRoot = pendingDirectory.isInsideManagedRoot ||
                            isManagedDownloadDocumentDirectory(
                                context = context,
                                documentUri = child.uri,
                                treeDocumentId = treeDocumentId,
                                displayName = child.name
                            )
                    )
                )
                child.isFile && child.isSupportedAudioDocument() -> {
                    val displayName = child.name
                    if (!managedDownloadGate.evaluate(
                            isInsideManagedRoot = pendingDirectory.isInsideManagedRoot,
                            displayName = displayName.orEmpty(),
                            candidateReferences = listOf(child.uri.toString())
                        ).shouldPublish
                    ) {
                        withheldManagedCandidates++
                        continue
                    }
                    candidates += documentFileCandidate(
                        child, displayName, indexes, rootCoverIndex, rootLyricsIndex
                    )
                }
            }
        }
    }

    return FolderTraversalResult(
        candidates = candidates,
        visitedDirectoryCount = visitedDirectoryCount,
        failedCount = failed,
        mode = "document_file"
    ).also {
        if (withheldManagedCandidates > 0) {
            NPLogger.d(
                LOCAL_AUDIO_IMPORT_TAG,
                "scanFolderSongs withheld unfinalized managed candidates: " +
                    "$withheldManagedCandidates"
            )
        }
    }
}

private suspend fun queryContractSidecars(
    context: Context,
    children: List<QueriedFolderChild>
): SafDirectoryIndexes {
    val coversChildren = children
        .firstOrNull { it.isDirectory && it.displayName.equals("Covers", ignoreCase = true) }
        ?.let { queryFolderChildren(context, it.documentUri) }
        .orEmpty()
    val lyricsChildren = children
        .firstOrNull { it.isDirectory && it.displayName.equals("Lyrics", ignoreCase = true) }
        ?.let { queryFolderChildren(context, it.documentUri) }
        .orEmpty()
    val directCoverIndex = buildDocumentCoverIndex(children)
    val nestedCoverIndex = buildDocumentCoverIndex(coversChildren)
    val directSidecarIndex = buildDocumentNameIndex(children)
    val directMetadataIndex = buildDocumentMetadataIndex(children)
    val nestedSidecarIndex = buildDocumentNameIndex(lyricsChildren)
    return SafDirectoryIndexes(
        directCoverIndex, nestedCoverIndex, directSidecarIndex, directMetadataIndex, nestedSidecarIndex
    )
}

private fun readDocumentFileSidecars(children: Array<DocumentFile>): SafDirectoryIndexes {
    val coversChildren = children
        .firstOrNull { it.isDirectory && it.name.equals("Covers", ignoreCase = true) }
        ?.listFiles()
        ?.filter { it.isFile }
        .orEmpty()
    val lyricsChildren = children
        .firstOrNull { it.isDirectory && it.name.equals("Lyrics", ignoreCase = true) }
        ?.listFiles()
        ?.filter { it.isFile }
        .orEmpty()
    val directCoverIndex = buildSafCoverIndex(children.asList())
    val nestedCoverIndex = buildSafCoverIndex(coversChildren)
    val directSidecarIndex = buildSafDocumentNameIndex(children.asList())
    val directMetadataIndex = buildSafDocumentMetadataIndex(children.asList())
    val nestedSidecarIndex = buildSafDocumentNameIndex(lyricsChildren)
    return SafDirectoryIndexes(
        directCoverIndex, nestedCoverIndex, directSidecarIndex, directMetadataIndex, nestedSidecarIndex
    )
}

private fun documentContractCandidate(
    child: QueriedFolderChild,
    indexes: SafDirectoryIndexes,
    rootCoverIndex: Map<String, String>,
    rootLyricsIndex: Map<String, String>
): FolderScanCandidate {
    val baseName = child.displayName.substringBeforeLast('.', child.displayName)
    return FolderScanCandidate(
        uri = child.documentUri,
        displayName = child.displayName,
        nearbyCoverUri = findNearbyDocumentCoverReference(
            directCoverIndex = indexes.directCoverIndex,
            nestedCoverIndex = indexes.nestedCoverIndex,
            rootCoverIndex = rootCoverIndex,
            baseName = baseName
        ),
        sourceAddedAt = child.lastModifiedMs,
        sourceAddedAtSource = child.lastModifiedMs
            ?.takeIf { it > 0L }
            ?.let { "SAF_LAST_MODIFIED" },
        sourceAddedAtConfidence = child.lastModifiedMs
            ?.takeIf { it > 0L }
            ?.let { "INFERRED" },
        durationMs = child.durationMs,
        knownSidecarReferences = resolveKnownSidecarReferences(
            directIndex = indexes.directSidecarIndex,
            nestedIndex = indexes.nestedSidecarIndex,
            rootLyricsIndex = rootLyricsIndex,
            displayName = child.displayName,
            baseName = baseName,
            metadataIndex = indexes.directMetadataIndex
        )
    )
}

private fun documentFileCandidate(
    child: DocumentFile,
    displayName: String?,
    indexes: SafDirectoryIndexes,
    rootCoverIndex: Map<String, String>,
    rootLyricsIndex: Map<String, String>
): FolderScanCandidate {
    val baseName = displayName
        ?.substringBeforeLast('.', displayName)
        .orEmpty()
    val childLastModifiedMs = runCatching {
        child.lastModified()
    }.getOrNull()
    return FolderScanCandidate(
        uri = child.uri,
        displayName = displayName,
        nearbyCoverUri = findNearbySafCoverReference(
            directCoverIndex = indexes.directCoverIndex,
            nestedCoverIndex = indexes.nestedCoverIndex,
            rootCoverIndex = rootCoverIndex,
            baseName = baseName
        ),
        sourceAddedAt = childLastModifiedMs,
        sourceAddedAtSource = childLastModifiedMs
            ?.takeIf { it > 0L }
            ?.let { "SAF_LAST_MODIFIED" },
        sourceAddedAtConfidence = childLastModifiedMs
            ?.takeIf { it > 0L }
            ?.let { "INFERRED" },
        durationMs = null,
        knownSidecarReferences = resolveKnownSidecarReferences(
            directIndex = indexes.directSidecarIndex,
            nestedIndex = indexes.nestedSidecarIndex,
            rootLyricsIndex = rootLyricsIndex,
            displayName = displayName.orEmpty(),
            baseName = baseName,
            metadataIndex = indexes.directMetadataIndex
        )
    )
}

private data class SafDirectoryIndexes(
    val directCoverIndex: Map<String, String>,
    val nestedCoverIndex: Map<String, String>,
    val directSidecarIndex: Map<String, String>,
    val directMetadataIndex: Map<String, String>,
    val nestedSidecarIndex: Map<String, String>
)

internal suspend fun queryFolderChildren(
    context: Context,
    parentUri: Uri
): List<QueriedFolderChild>? {
    val documentId = resolveDocumentId(parentUri) ?: return null
    val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(parentUri, documentId)
    val scanContext = currentCoroutineContext()
    fun query(includeDuration: Boolean): List<QueriedFolderChild>? {
        val projection = buildList {
            add(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            add(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            add(DocumentsContract.Document.COLUMN_MIME_TYPE)
            add(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
            if (includeDuration) {
                add(MediaStore.Audio.Media.DURATION)
            }
        }.toTypedArray()
        return try {
            context.contentResolver.query(
                childrenUri,
                projection,
                null,
                null,
                null
            )?.use { cursor ->
            val idIndex = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameIndex = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val mimeTypeIndex = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
            val lastModifiedIndex = cursor.getColumnIndex(
                DocumentsContract.Document.COLUMN_LAST_MODIFIED
            )
            val durationIndex = if (includeDuration) {
                cursor.getColumnIndex(MediaStore.Audio.Media.DURATION)
            } else {
                -1
            }
            if (idIndex < 0 || nameIndex < 0 || mimeTypeIndex < 0) {
                return@use emptyList()
            }

            buildList {
                while (cursor.moveToNext()) {
                    scanContext.ensureActive()
                    val childDocumentId = cursor.getString(idIndex) ?: continue
                    val childDisplayName = cursor.getString(nameIndex) ?: continue
                    val childMimeType = cursor.getString(mimeTypeIndex).orEmpty()
                    val isDirectory = childMimeType ==
                        DocumentsContract.Document.MIME_TYPE_DIR
                    val extension = childDisplayName.substringAfterLast('.', "")
                        .lowercase(Locale.ROOT)
                    val isAudio = childMimeType.startsWith("audio/", ignoreCase = true) ||
                        extension in LOCAL_AUDIO_FILE_EXTENSIONS
                    val isSidecar = extension in lyricExtensions ||
                        extension in imageExtensions ||
                        extension == "json"
                    if (!isDirectory && !isAudio && !isSidecar) continue
                    add(
                        QueriedFolderChild(
                            documentUri = DocumentsContract.buildDocumentUriUsingTree(parentUri, childDocumentId),
                            displayName = childDisplayName,
                            mimeType = childMimeType,
                            isDirectory = isDirectory,
                            lastModifiedMs = lastModifiedIndex
                                .takeIf { it >= 0 && !cursor.isNull(it) }
                                ?.let(cursor::getLong),
                            durationMs = durationIndex
                                .takeIf { it >= 0 && !cursor.isNull(it) }
                                ?.let(cursor::getLong)
                        )
                    )
                }
            }
            }.also { result ->
                if (result == null) {
                    NPLogger.d(
                        LOCAL_AUDIO_IMPORT_TAG,
                        "queryFolderChildren returned no cursor: uri=$parentUri, " +
                            "includeDuration=$includeDuration"
                    )
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            NPLogger.d(
                LOCAL_AUDIO_IMPORT_TAG,
                "queryFolderChildren projection failed: uri=$parentUri, " +
                    "includeDuration=$includeDuration, error=${error.message}"
            )
            null
        }
    }
    return query(includeDuration = true) ?: query(includeDuration = false)
}

internal fun resolveDocumentId(uri: Uri): String? {
    return runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull()
        ?: runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull()
}

internal fun isManagedDownloadDocumentDirectory(
    context: Context,
    documentUri: Uri,
    treeDocumentId: String?,
    displayName: String?
): Boolean {
    if (LocalMediaHostAccess.downloads.isManagedDownloadRelativePath(displayName, treeDocumentId)) {
        return true
    }
    val configuredTreeDocumentId = (
        treeDocumentId
            ?.trim()
            ?.takeIf(String::isNotBlank)
            ?: return false
        )
    val documentId = resolveDocumentId(documentUri)
    if (documentId != null && LocalMediaHostAccess.downloads.isKnownManagedDownloadDocumentId(
            documentId = documentId,
            treeDocumentId = configuredTreeDocumentId
        )
    ) {
        return true
    }
    return runCatching {
        DocumentsContract.findDocumentPath(context.contentResolver, documentUri)
            ?.path
            ?.any { pathDocumentId -> pathDocumentId == configuredTreeDocumentId } == true
    }.getOrRethrowCancellation { error ->
        NPLogger.d(LOCAL_AUDIO_IMPORT_TAG, "managed document directory check unavailable: ${error.message}")
    } ?: false
}

internal fun DocumentFile.isSupportedAudioDocument(): Boolean {
    val mimeType = type?.lowercase()
    if (mimeType?.startsWith("audio/") == true) {
        return true
    }

    val extension = name
        ?.substringAfterLast('.', "")
        ?.lowercase()
        ?.takeIf { it.isNotBlank() }
        ?: return false
    return extension in LOCAL_AUDIO_FILE_EXTENSIONS
}

internal fun QueriedFolderChild.isSupportedAudioDocument(): Boolean {
    if (mimeType.startsWith("audio/", ignoreCase = true)) {
        return true
    }

    val extension = displayName
        .substringAfterLast('.', "")
        .lowercase()
        .takeIf { it.isNotBlank() }
        ?: return false
    return extension in LOCAL_AUDIO_FILE_EXTENSIONS
}
