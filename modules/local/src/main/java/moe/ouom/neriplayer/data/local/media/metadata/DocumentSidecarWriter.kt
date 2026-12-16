package moe.ouom.neriplayer.data.local.media.metadata

import android.os.SystemClock
import android.provider.DocumentsContract
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import androidx.core.net.toUri
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import moe.ouom.neriplayer.common.io.readBytesLimited
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.storage.reference.ManagedDownloadReferenceIo
import moe.ouom.neriplayer.data.local.media.DirectLocalLyricsInspection
import moe.ouom.neriplayer.data.local.media.EDITABLE_METADATA_WRITE_BUDGET_MS
import moe.ouom.neriplayer.data.local.media.document.LOCAL_MEDIA_TAG
import moe.ouom.neriplayer.data.local.media.LocalKnownSidecarReferences
import moe.ouom.neriplayer.data.local.media.LocalMediaMetadataWriteOutcome
import moe.ouom.neriplayer.data.local.media.MAX_EDITABLE_COVER_BYTES
import moe.ouom.neriplayer.data.local.media.SAF_WRITE_READBACK_DELAYS_MS
import moe.ouom.neriplayer.data.local.media.SAF_WRITE_READBACK_RETRY_COUNT
import moe.ouom.neriplayer.data.local.media.sidecar.buildEditableLocalMetadataJsonImpl
import moe.ouom.neriplayer.data.local.media.sidecar.buildLocalLyricsMetadataJsonImpl
import moe.ouom.neriplayer.data.local.media.isExternalStorageDocumentUri
import moe.ouom.neriplayer.data.local.media.sidecar.parseLocalMetadataSidecarImpl
import moe.ouom.neriplayer.data.local.media.tags.readTextFileImpl
import moe.ouom.neriplayer.data.local.media.inspection.resolveLocalFile
import android.content.Context
import android.net.Uri
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeMutationLocks
import java.io.File
import moe.ouom.neriplayer.data.local.media.sidecar.ContentSidecarLookup
import moe.ouom.neriplayer.data.local.media.document.DocumentChild
import moe.ouom.neriplayer.data.local.media.document.DocumentLyricReferenceResolution
import moe.ouom.neriplayer.data.local.media.document.DocumentTree
import moe.ouom.neriplayer.data.local.media.document.DocumentTreeCache
import moe.ouom.neriplayer.data.local.media.EditableCoverMutation
import moe.ouom.neriplayer.data.local.media.LOCAL_METADATA_SUFFIX
import moe.ouom.neriplayer.data.local.media.document.LocalAssetCacheInvalidation
import moe.ouom.neriplayer.data.local.media.lyrics.LyricKind
import moe.ouom.neriplayer.data.local.media.NearbyLyricReferences
import moe.ouom.neriplayer.data.local.media.sidecar.canonicalSafName
import moe.ouom.neriplayer.data.local.media.tags.coverExtensionForMimeType
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.local.media.document.documentChildrenContainSource
import moe.ouom.neriplayer.data.local.media.sidecar.findDocumentSidecarChild
import moe.ouom.neriplayer.data.local.media.sidecar.findExactDocumentSidecarChild
import moe.ouom.neriplayer.data.local.media.sidecar.findManagedSidecarDirectory
import moe.ouom.neriplayer.data.local.media.sidecar.imageExtensions
import moe.ouom.neriplayer.data.local.media.isMediaStoreSidecarReference
import moe.ouom.neriplayer.data.local.media.isMediaStoreUri
import moe.ouom.neriplayer.data.local.media.sidecar.localMetadataReference
import moe.ouom.neriplayer.data.local.media.sidecar.lyricSidecarNames
import moe.ouom.neriplayer.data.local.media.sidecar.managedCoverSidecarNames
import moe.ouom.neriplayer.data.local.media.tags.readEditableCoverBytesImpl
import moe.ouom.neriplayer.data.local.media.tags.readTextContentImpl
import moe.ouom.neriplayer.data.local.media.sidecar.resolveDocumentLyricReferences
import moe.ouom.neriplayer.data.local.media.tags.resolveEditableCoverMimeType
import moe.ouom.neriplayer.data.local.media.shouldUseDocumentSidecarMutation
import moe.ouom.neriplayer.data.local.media.sidecar.localCoverSidecarNameImpl
import moe.ouom.neriplayer.data.model.SongItem

internal class DocumentSidecarWriter(
    private val sidecarLookup: ContentSidecarLookup,
    private val documentTree: DocumentTree,
    private val documentCache: DocumentTreeCache,
    private val cacheInvalidation: LocalAssetCacheInvalidation
) {
    internal fun writeLocalLyricsMetadata(
        context: Context,
        sourceUri: Uri,
        file: File?,
        displayName: String,
        song: SongItem,
        knownReference: String? = null,
        writeFullMetadata: Boolean = false,
        writeLyricFields: Boolean = true,
        coverReference: String? = null,
        clearCoverReference: Boolean = false,
        companionTransaction: LocalMediaCompanionTransaction? = null,
        parentChildrenForMutation: List<DocumentChild>? = null,
        useVerifiedExistingReference: Boolean = false
    ): Boolean {
        val localFile = file.takeUnless {
            shouldUseDocumentSidecarMutation(sourceUri)
        }
        val localMetadataReference = knownReference
            ?.takeUnless(::isMediaStoreSidecarReference)
            ?.takeUnless { reference ->
                shouldUseDocumentSidecarMutation(sourceUri) && reference.startsWith("/")
            }
        val navigation = sourceUri.takeIf { uri ->
            uri.scheme.equals("content", ignoreCase = true)
        }?.let { uri -> documentTree.resolveLocalDocumentNavigation(context, uri) }
        val parentId = navigation?.parentDocumentId
        if (
            navigation != null && parentId != null &&
                (localFile == null || isMediaStoreUri(sourceUri))
        ) {
            val baseUri = navigation.treeUri ?: navigation.baseUri
            val metadataName = displayName + LOCAL_METADATA_SUFFIX
            val written = ManagedDownloadTreeMutationLocks.withLock(baseUri, parentId) {
                if (useVerifiedExistingReference && localMetadataReference != null) {
                    if (readTextContentImpl(context, localMetadataReference) == null) {
                        return@withLock false
                    }
                    return@withLock writeLocalLyricsMetadataReference(
                        context = context,
                        reference = localMetadataReference,
                        file = null,
                        song = song,
                        writeFullMetadata = writeFullMetadata,
                        writeLyricFields = writeLyricFields,
                        coverReference = coverReference,
                        clearCoverReference = clearCoverReference,
                        companionTransaction = companionTransaction
                    )
                }
                val parentChildren = parentChildrenForMutation ?: documentTree.queryDocumentChildrenForMutation(
                    context = context,
                    baseUri = baseUri,
                    parentDocumentId = parentId
                ) ?: return@withLock false
                if (!documentChildrenContainSource(
                        parentChildren = parentChildren,
                        sourceUri = sourceUri,
                        displayName = displayName,
                        parentDocumentId = parentId
                    )
                ) {
                    return@withLock false
                }
                val targetChild = parentChildren.firstOrNull { child ->
                    child.uri == localMetadataReference &&
                        !child.isDirectory &&
                        canonicalSafName(child.displayName) == canonicalSafName(metadataName)
                }
                    ?: findDocumentSidecarChild(parentChildren, metadataName)
                    ?: documentTree.createDocumentSidecarForMutation(
                        context = context,
                        baseUri = baseUri,
                        parentDocumentId = parentId,
                        mimeType = "application/json",
                        displayName = metadataName,
                        parentChildren
                    )
                    ?: return@withLock false
                if (targetChild.createdByCurrentMutation) {
                    companionTransaction?.created(targetChild.uri)
                }
                writeLocalLyricsMetadataReference(
                    context = context,
                    reference = targetChild.uri,
                    file = null,
                    song = song,
                    writeFullMetadata = writeFullMetadata,
                    writeLyricFields = writeLyricFields,
                    coverReference = coverReference,
                    clearCoverReference = clearCoverReference,
                    companionTransaction = companionTransaction
                )
            }
            cacheInvalidation.clearLyricsLookupCache()
            return written
        }
        return writeFileLyricsMetadata(
            context, sourceUri, localFile, displayName, song, localMetadataReference,
            writeFullMetadata, writeLyricFields, coverReference, clearCoverReference, companionTransaction
        )
    }

    internal fun createLocalMetadataReference(
        context: Context,
        sourceUri: Uri,
        file: File?,
        displayName: String,
        companionTransaction: LocalMediaCompanionTransaction? = null
    ): String? {
        val localFile = file.takeUnless {
            shouldUseDocumentSidecarMutation(sourceUri)
        }
        if (localFile != null && !isMediaStoreUri(sourceUri)) {
            return File(
                localFile.parentFile ?: return null,
                localFile.name + LOCAL_METADATA_SUFFIX
            ).absolutePath
        }
        val navigation = documentTree.resolveLocalDocumentNavigation(context, sourceUri) ?: return null
        val parentId = navigation.parentDocumentId ?: return null
        val baseUri = navigation.treeUri ?: navigation.baseUri
        val metadataName = displayName + LOCAL_METADATA_SUFFIX
        val documentReference = ManagedDownloadTreeMutationLocks.withLock(baseUri, parentId) {
            val parentChildren = documentTree.queryDocumentChildrenForMutation(
                context = context,
                baseUri = baseUri,
                parentDocumentId = parentId
            ) ?: return@withLock null
            if (!documentChildrenContainSource(
                    parentChildren = parentChildren,
                    sourceUri = sourceUri,
                    displayName = displayName,
                    parentDocumentId = parentId
                )
            ) {
                return@withLock null
            }
            val child = findDocumentSidecarChild(parentChildren, metadataName)
                ?: documentTree.createDocumentSidecarForMutation(
                    context = context,
                    baseUri = baseUri,
                    parentDocumentId = parentId,
                    mimeType = "application/json",
                    displayName = metadataName
                )
            child?.also { created ->
                if (created.createdByCurrentMutation) companionTransaction?.created(created.uri)
            }?.uri
        }
        if (documentReference != null) return documentReference
        if (isMediaStoreUri(sourceUri)) return null
        return localFile?.let { resolvedFile ->
            resolvedFile.parentFile
                ?.let { parent -> File(parent, resolvedFile.name + LOCAL_METADATA_SUFFIX) }
                ?.absolutePath
        }
    }

    internal fun writeDocumentCoverSidecar(
        context: Context,
        sourceUri: Uri,
        displayName: String,
        coverReference: String?,
        mutation: EditableCoverMutation,
        stableIdentityKey: String?,
        companionTransaction: LocalMediaCompanionTransaction? = null,
        parentChildrenForMutation: List<DocumentChild>? = null
    ): Boolean {
        val navigation = documentTree.resolveLocalDocumentNavigation(context, sourceUri) ?: return false
        val parentId = navigation.parentDocumentId ?: return false
        val baseUri = navigation.treeUri ?: navigation.baseUri
        val audioBaseName = displayName.substringBeforeLast('.', displayName)
        val managedNames = managedCoverSidecarNames(
            baseName = audioBaseName,
            extensions = imageExtensions,
            stableIdentityKey = stableIdentityKey
        )
        if (mutation == EditableCoverMutation.CLEAR) {
            return clearDocumentCoverSidecars(
                context, sourceUri, displayName, baseUri, parentId,
                managedNames, companionTransaction, parentChildrenForMutation
            )
        }
        val reference = coverReference?.trim()?.takeIf(String::isNotBlank) ?: return false
        val bytes = readEditableCoverBytesImpl(context, reference) ?: return false
        val mimeType = resolveEditableCoverMimeType(context, reference, bytes)
        val extension = coverExtensionForMimeType(mimeType)
        return ManagedDownloadTreeMutationLocks.withLock(baseUri, parentId) {
            val parentChildren = parentChildrenForMutation ?: documentTree.queryDocumentChildrenForMutation(
                context = context,
                baseUri = baseUri,
                parentDocumentId = parentId
            ) ?: return@withLock false
            if (!documentChildrenContainSource(
                    parentChildren = parentChildren,
                    sourceUri = sourceUri,
                    displayName = displayName,
                    parentDocumentId = parentId
                )
            ) {
                return@withLock false
            }
            val coversDirectory = findManagedSidecarDirectory(parentChildren, "Covers")
            val parentSpecific = parentChildren.filter { child ->
                !child.isDirectory && child.displayName in managedNames
            }
            val resolvedCoversDirectory = coversDirectory ?: documentTree.ensureDocumentSidecarDirectoryForMutation(
                context = context,
                baseUri = baseUri,
                parentDocumentId = parentId,
                directoryName = "Covers",
                parentChildren
            ) ?: return@withLock false
            val coversChildren = documentTree.queryDocumentChildrenForMutation(
                context = context,
                baseUri = baseUri,
                parentDocumentId = resolvedCoversDirectory.documentId
            ) ?: return@withLock false
            val targetName = localCoverSidecarNameImpl(audioBaseName, extension, stableIdentityKey)
            val specific = coversChildren.filter { child ->
                !child.isDirectory && child.displayName in managedNames
            }
            val targetChild = findExactDocumentSidecarChild(coversChildren, targetName)
                ?: documentTree.createDocumentSidecarForMutation(
                    context = context,
                    baseUri = baseUri,
                    parentDocumentId = resolvedCoversDirectory.documentId,
                    mimeType = mimeType,
                    displayName = targetName,
                    coversChildren
                )
                ?: return@withLock false
            val target = targetChild.uri
            if (targetChild.createdByCurrentMutation) {
                companionTransaction?.created(target)
            }
            if (companionTransaction != null) {
                companionTransaction.write(target, bytes, created = targetChild.createdByCurrentMutation)
            } else if (!writeBytesContent(context, target, bytes)) return@withLock false
            (specific + parentSpecific).distinctBy(DocumentChild::uri)
                .filter { it.uri != target }
                .forEach { old ->
                    if (companionTransaction != null) {
                        companionTransaction.deferDelete(old.uri)
                    } else if (!deleteDocumentReference(context, old)) {
                        return@withLock false
                    }
                }
            documentCache.invalidateDocumentChildrenCache(baseUri, parentId)
            documentCache.invalidateDocumentChildrenCache(baseUri, resolvedCoversDirectory.documentId)
            cacheInvalidation.clearCoverLookupCache()
            readBytesContentMatchesWithRetry(context, target, bytes)
        }
    }

    internal fun ensureDocumentLyricReferences(
        context: Context,
        uri: Uri,
        displayName: String,
        requiredKinds: Set<LyricKind>,
        existing: NearbyLyricReferences,
        parentChildrenForMutation: List<DocumentChild>? = null,
        createKinds: Set<LyricKind> = requiredKinds,
        onCreated: ((DocumentChild) -> Unit)? = null,
        parentChildrenFresh: Boolean = false
    ): DocumentLyricReferenceResolution {
        if (!uri.scheme.equals("content", ignoreCase = true) || requiredKinds.isEmpty()) {
            return DocumentLyricReferenceResolution(existing, emptyMap())
        }
        val unresolved = DocumentLyricReferenceResolution(
            NearbyLyricReferences(null, null, null), emptyMap(), lookupSucceeded = false
        )
        val navigation = documentTree.resolveLocalDocumentNavigation(context, uri)
            ?: return unresolved
        val parentId = navigation.parentDocumentId
            ?: return unresolved
        val baseUri = navigation.treeUri ?: navigation.baseUri
        val audioBaseName = displayName.substringBeforeLast('.', displayName)
        return ManagedDownloadTreeMutationLocks.withLock(baseUri, parentId) {
            val parentChildren = parentChildrenForMutation ?: documentTree.queryDocumentChildrenForMutation(
                context = context,
                baseUri = baseUri,
                parentDocumentId = parentId
            ) ?: return@withLock unresolved
            if (!documentChildrenContainSource(
                    parentChildren = parentChildren,
                    sourceUri = uri,
                    displayName = displayName,
                    parentDocumentId = parentId
                )
            ) {
                return@withLock unresolved
            }
            val existingLyricsDirectory = findManagedSidecarDirectory(parentChildren, "Lyrics")
            val existingLyricsChildren = existingLyricsDirectory?.let { directory ->
                documentTree.queryDocumentChildrenForMutation(context, baseUri, directory.documentId)
                    ?: return@withLock unresolved
            }.orEmpty()
            val nested = resolveDocumentLyricReferences(existingLyricsChildren, audioBaseName)
            val adjacent = resolveDocumentLyricReferences(parentChildren, audioBaseName)
            val resolved = NearbyLyricReferences(
                original = (nested.original ?: adjacent.original)
                    .takeIf { LyricKind.ORIGINAL in requiredKinds || existing.original != null },
                translated = (nested.translated ?: adjacent.translated)
                    .takeIf { LyricKind.TRANSLATED in requiredKinds || existing.translated != null },
                romanized = (nested.romanized ?: adjacent.romanized)
                    .takeIf { LyricKind.ROMANIZED in requiredKinds || existing.romanized != null }
            )
            fun reference(kind: LyricKind): String? = when (kind) {
                LyricKind.ORIGINAL -> resolved.original
                LyricKind.TRANSLATED -> resolved.translated
                LyricKind.ROMANIZED -> resolved.romanized
            }
            val missingKinds = requiredKinds.filterTo(mutableSetOf()) { kind ->
                kind in createKinds && reference(kind) == null
            }
            if (missingKinds.isEmpty()) {
                return@withLock DocumentLyricReferenceResolution(resolved, emptyMap())
            }
            // 旧快照不能证明相邻歌词仍不存在，创建前重新确认一次父目录
            if (parentChildrenForMutation != null && !parentChildrenFresh) {
                return@withLock ensureDocumentLyricReferences(
                    context, uri, displayName, requiredKinds, existing,
                    parentChildrenForMutation = null, createKinds = createKinds, onCreated = onCreated
                )
            }
            val lyricsDirectory = existingLyricsDirectory ?: documentTree.ensureDocumentSidecarDirectoryForMutation(
                    context = context,
                    baseUri = baseUri,
                    parentDocumentId = parentId,
                    directoryName = "Lyrics",
                    parentChildren
                )
                ?: return@withLock unresolved
            val targetChildren = if (existingLyricsDirectory != null) existingLyricsChildren else documentTree.queryDocumentChildrenForMutation(
                context = context,
                baseUri = baseUri,
                parentDocumentId = lyricsDirectory.documentId
            ) ?: return@withLock unresolved
            val createdReferences = linkedMapOf<String, DocumentChild>()
            fun ensure(kind: LyricKind, existingReference: String?): String? {
                val name = lyricSidecarNames(
                    baseName = audioBaseName,
                    kind = kind,
                    extensions = listOf("lrc")
                ).first()
                if (existingReference != null || kind !in missingKinds) {
                    return existingReference
                }
                findDocumentSidecarChild(targetChildren, name)?.uri?.let { return it }
                return documentTree.createDocumentSidecarForMutation(
                        context = context,
                        baseUri = baseUri,
                        parentDocumentId = lyricsDirectory.documentId,
                        mimeType = "text/plain",
                        displayName = name,
                        targetChildren
                    )?.also { child ->
                        if (child.createdByCurrentMutation) {
                            createdReferences[child.uri] = child
                            onCreated?.invoke(child)
                        }
                    }
                    ?.uri
            }
            DocumentLyricReferenceResolution(
                references = NearbyLyricReferences(
                    original = ensure(LyricKind.ORIGINAL, resolved.original),
                    translated = ensure(LyricKind.TRANSLATED, resolved.translated),
                    romanized = ensure(LyricKind.ROMANIZED, resolved.romanized)
                ),
                createdReferences = createdReferences
            )
        }
    }

    private fun writeFileLyricsMetadata(
        context: Context,
        sourceUri: Uri,
        localFile: File?,
        displayName: String,
        song: SongItem,
        localMetadataReference: String?,
        writeFullMetadata: Boolean,
        writeLyricFields: Boolean,
        coverReference: String?,
        clearCoverReference: Boolean,
        companionTransaction: LocalMediaCompanionTransaction?
    ): Boolean {
        val metadataReference = localMetadataReference
            ?: sidecarLookup.resolveLocalMetadataReference(
                context = context,
                sourceUri = sourceUri,
                file = localFile,
                displayName = displayName
            )
        val targetReference = metadataReference ?: createLocalMetadataReference(
            context = context,
            sourceUri = sourceUri,
            file = localFile,
            displayName = displayName,
            companionTransaction = companionTransaction
        ) ?: return false
        val written = writeLocalLyricsMetadataReference(
            context = context,
            reference = targetReference,
            file = localFile,
            song = song,
            writeFullMetadata = writeFullMetadata,
            writeLyricFields = writeLyricFields,
            coverReference = coverReference,
            clearCoverReference = clearCoverReference,
            companionTransaction = companionTransaction
        )
        cacheInvalidation.clearLyricsLookupCache()
        return written
    }

    private fun clearDocumentCoverSidecars(
        context: Context,
        sourceUri: Uri,
        displayName: String,
        baseUri: Uri,
        parentId: String,
        managedNames: Set<String>,
        companionTransaction: LocalMediaCompanionTransaction?,
        parentChildrenForMutation: List<DocumentChild>?
    ): Boolean {
        return ManagedDownloadTreeMutationLocks.withLock(baseUri, parentId) {
            val parentChildren = parentChildrenForMutation ?: documentTree.queryDocumentChildrenForMutation(
                context = context,
                baseUri = baseUri,
                parentDocumentId = parentId
            ) ?: return@withLock false
            if (!documentChildrenContainSource(
                    parentChildren = parentChildren,
                    sourceUri = sourceUri,
                    displayName = displayName,
                    parentDocumentId = parentId
                )
            ) {
                return@withLock false
            }
            val coversDirectory = findManagedSidecarDirectory(parentChildren, "Covers")
            if (managedNames.isEmpty()) return@withLock true
            val parentSpecific = parentChildren.filter { child ->
                !child.isDirectory && child.displayName in managedNames
            }
            val coversChildren = coversDirectory?.let { directory ->
                documentTree.queryDocumentChildrenForMutation(
                    context = context,
                    baseUri = baseUri,
                    parentDocumentId = directory.documentId
                ) ?: return@withLock false
            }.orEmpty()
            val specific = coversChildren.filter { child ->
                !child.isDirectory && child.displayName in managedNames
            }
            val deleted = (specific + parentSpecific).distinctBy(DocumentChild::uri).all { child ->
                if (companionTransaction != null) {
                    companionTransaction.deferDelete(child.uri)
                    true
                } else {
                    deleteDocumentReference(context, child)
                }
            }
            if (deleted) {
                documentCache.invalidateDocumentChildrenCache(baseUri, parentId)
                coversDirectory?.let { directory ->
                    documentCache.invalidateDocumentChildrenCache(baseUri, directory.documentId)
                }
                cacheInvalidation.clearCoverLookupCache()
            }
            deleted
        }
    }
}

internal fun writeLocalLyricsMetadataReference(
    context: Context,
    reference: String,
    file: File?,
    song: SongItem,
    writeFullMetadata: Boolean = false,
    writeLyricFields: Boolean = true,
    coverReference: String? = null,
    clearCoverReference: Boolean = false,
    companionTransaction: LocalMediaCompanionTransaction? = null
): Boolean {
    val existingRaw = readTextContentImpl(context, reference)
    if (existingRaw == null && isReadableLocalReference(context, reference)) {
        NPLogger.w(LOCAL_MEDIA_TAG, "拒绝覆盖无法读取的本地 metadata sidecar: $reference")
        return false
    }
    val updatedRaw = if (writeFullMetadata) {
        buildEditableLocalMetadataJsonImpl(
            existingRaw = existingRaw,
            song = song,
            writeLyrics = writeLyricFields,
            coverReference = coverReference,
            clearCoverReference = clearCoverReference
        )
    } else {
        buildLocalLyricsMetadataJsonImpl(
            existingRaw = existingRaw,
            song = song,
            clearMissingLyricFields = false
        )
    }
    val bytes = updatedRaw.toByteArray(Charsets.UTF_8)
    return if (companionTransaction != null) {
        companionTransaction.write(reference, bytes, created = existingRaw == null)
    } else writeLocalMetadataReference(context, reference, file, updatedRaw)
}

internal fun isReadableLocalReference(context: Context, reference: String): Boolean {
    if (reference.startsWith("/")) {
        return File(reference).isFile
    }
    val uri = runCatching { reference.toUri() }.getOrNull() ?: return false
    val isDocumentUri = try {
        DocumentsContract.isDocumentUri(context, uri)
    } catch (error: SecurityException) {
        throw error
    } catch (_: Exception) {
        false
    }
    if (!isDocumentUri) return false
    return when (
        val result = ManagedDownloadReferenceIo.inspect(context, uri.toString())
    ) {
        ManagedDownloadReferenceIo.AccessResult.Accessible -> true
        ManagedDownloadReferenceIo.AccessResult.Missing -> false
        ManagedDownloadReferenceIo.AccessResult.PermissionLost -> {
            throw SecurityException("local metadata permission lost: $uri")
        }
        is ManagedDownloadReferenceIo.AccessResult.ProviderFailure -> throw result.error
    }
}

internal fun writeLocalMetadataReference(
    context: Context,
    reference: String,
    file: File?,
    content: String
): Boolean {
    if (file != null && reference.startsWith("/")) {
        return writeTextFileAtomically(File(reference), content)
    }
    return writeTextContent(context, reference, content)
}

internal fun logEditableMetadataWriteTiming(
    sourceUri: Uri?,
    startedAtMs: Long,
    outcome: LocalMediaMetadataWriteOutcome,
    mode: String
) {
    val elapsedMs = SystemClock.elapsedRealtime() - startedAtMs
    val message = "local metadata write finished: uri=$sourceUri, " +
        "mode=$mode, outcome=$outcome, elapsedMs=$elapsedMs"
    if (elapsedMs >= EDITABLE_METADATA_WRITE_BUDGET_MS) {
        if (outcome == LocalMediaMetadataWriteOutcome.SUCCESS ||
            outcome == LocalMediaMetadataWriteOutcome.SIDECAR_ONLY
        ) {
            NPLogger.i(LOCAL_MEDIA_TAG, "$message, overBudget=true")
        } else {
            NPLogger.w(LOCAL_MEDIA_TAG, "$message, overBudget=true")
        }
    } else {
        NPLogger.d(LOCAL_MEDIA_TAG, "$message, overBudget=false")
    }
}

internal fun SongItem.sidecarDisplayName(sourceUri: Uri): String {
    localFileName?.takeIf(String::isNotBlank)?.let { return it }
    val segment = sourceUri.lastPathSegment.orEmpty()
    return if (isExternalStorageDocumentUri(sourceUri)) segment.substringAfter(':').substringAfterLast('/') else segment
}

internal fun canCreateSidecarTemporaryFile(file: File): Boolean {
    val parent = file.parentFile ?: return false
    if (!file.isFile) return false
    // 分区存储可能允许 stat 和音频回写，但仍拒绝同目录的临时文件
    val probe = File(parent, ".neri-sidecar-${UUID.randomUUID()}.tmp")
    val descriptor = try {
        Os.open(
            probe.path,
            OsConstants.O_WRONLY or OsConstants.O_CREAT or OsConstants.O_EXCL or OsConstants.O_CLOEXEC,
            OsConstants.S_IRUSR or OsConstants.S_IWUSR
        )
    } catch (error: ErrnoException) {
        when (error.errno) {
            OsConstants.EACCES, OsConstants.EPERM, OsConstants.EROFS -> return false
            else -> throw IOException(error.message, error)
        }
    }
    try {
        Os.remove(probe.path)
    } finally {
        Os.close(descriptor)
    }
    return true
}

internal fun resolveEditableSidecarFile(context: Context, sourceUri: Uri): File? {
    if (shouldUseDocumentSidecarMutation(sourceUri)) return null
    return runCatching { resolveLocalFile(context, sourceUri) }.getOrNull()
}

internal fun writeTextFileAtomically(target: File, content: String): Boolean {
    val parent = target.parentFile ?: return false
    if (!parent.exists() && !parent.mkdirs()) return false
    val temporary = runCatching {
        File.createTempFile(".${target.name}.", ".tmp", parent)
    }.onFailure { NPLogger.w(LOCAL_MEDIA_TAG, "sidecar folder is not writable: ${parent.absolutePath}", it) }.getOrNull() ?: return false
    return runCatching {
        java.io.FileOutputStream(temporary).use { it.write(content.toByteArray(Charsets.UTF_8)); it.fd.sync() }
        java.nio.file.Files.move(temporary.toPath(), target.toPath(),
            java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        target.isFile && readTextFileImpl(target) == content
    }.onFailure {
        temporary.delete()
        NPLogger.w(LOCAL_MEDIA_TAG, "write lyric sidecar failed for ${target.absolutePath}", it)
    }.getOrDefault(false)
}

internal fun writeBytesFileAtomically(target: File, bytes: ByteArray): Boolean {
    val parent = target.parentFile ?: return false
    if (!parent.exists() && !parent.mkdirs()) return false
    val temporary = runCatching {
        File.createTempFile(".${target.name}.", ".tmp", parent)
    }.onFailure { NPLogger.w(LOCAL_MEDIA_TAG, "sidecar folder is not writable: ${parent.absolutePath}", it) }.getOrNull() ?: return false
    return runCatching {
        java.io.FileOutputStream(temporary).use { output -> output.write(bytes); output.fd.sync() }
        java.nio.file.Files.move(temporary.toPath(), target.toPath(),
            java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        target.isFile && target.inputStream().use { input ->
            input.readBytesLimited(MAX_EDITABLE_COVER_BYTES).contentEquals(bytes)
        }
    }.onFailure {
        temporary.delete()
        NPLogger.w(LOCAL_MEDIA_TAG, "write cover sidecar failed for ${target.absolutePath}", it)
    }.getOrDefault(false)
}

internal fun writeTextContent(context: Context, reference: String, content: String): Boolean {
    val bytes = content.toByteArray(Charsets.UTF_8)
    var lastError: Throwable? = null
    for ((modeIndex, mode) in listOf("wt", "w").withIndex()) {
        val written = try {
            val output = context.contentResolver.openOutputStream(reference.toUri(), mode)
                ?: run {
                    lastError = IllegalStateException("provider returned no output stream")
                    null
                }
            if (output == null) {
                false
            } else {
                output.use {
                    it.write(bytes)
                    it.flush()
                }
                readTextContentMatchesWithRetry(context, reference, content)
            }
        } catch (error: SecurityException) {
            throw error
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            lastError = error
            false
        }
        if (written) {
            return true
        }
        if (lastError == null || lastError is IllegalStateException) {
            lastError = IOException("SAF lyric sidecar readback mismatch")
        }
        if (modeIndex + 1 < 2 && SAF_WRITE_READBACK_DELAYS_MS[modeIndex + 1] > 0L) {
            SystemClock.sleep(SAF_WRITE_READBACK_DELAYS_MS[modeIndex + 1])
        }
    }
    if (lastError == null) return true
    NPLogger.w(LOCAL_MEDIA_TAG, "write lyric sidecar failed for $reference", lastError)
    return false
}

internal fun writeBytesContent(context: Context, reference: String, bytes: ByteArray): Boolean {
    var lastError: Throwable? = null
    for ((modeIndex, mode) in listOf("rwt", "wt", "w").withIndex()) {
        val written = try {
            val output = context.contentResolver.openOutputStream(reference.toUri(), mode)
                ?: run {
                    lastError = IllegalStateException("provider returned no output stream")
                    null
                }
            if (output == null) {
                false
            } else {
                output.use { stream ->
                    stream.write(bytes)
                    stream.flush()
                }
                readBytesContentMatchesWithRetry(context, reference, bytes)
            }
        } catch (error: SecurityException) {
            throw error
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            lastError = error
            false
        }
        if (written) return true
        if (lastError == null || lastError is IllegalStateException) {
            lastError = IOException("SAF cover sidecar readback mismatch")
        }
        if (modeIndex + 1 < 3 && SAF_WRITE_READBACK_DELAYS_MS[modeIndex] > 0L) {
            SystemClock.sleep(SAF_WRITE_READBACK_DELAYS_MS[modeIndex])
        }
    }
    NPLogger.w(LOCAL_MEDIA_TAG, "write cover sidecar failed for $reference", lastError)
    return false
}

internal fun readTextContentMatchesWithRetry(
    context: Context,
    reference: String,
    expected: String
): Boolean {
    repeat(SAF_WRITE_READBACK_RETRY_COUNT) { attempt ->
        if (readTextContentImpl(context, reference) == expected) return true
        if (attempt + 1 < SAF_WRITE_READBACK_RETRY_COUNT) {
            SystemClock.sleep(SAF_WRITE_READBACK_DELAYS_MS[attempt + 1])
        }
    }
    return false
}

internal fun readBytesContentMatchesWithRetry(
    context: Context,
    reference: String,
    expected: ByteArray
): Boolean {
    repeat(SAF_WRITE_READBACK_RETRY_COUNT) { attempt ->
        if (readBytesContent(context, reference)?.contentEquals(expected) == true) {
            return true
        }
        if (attempt + 1 < SAF_WRITE_READBACK_RETRY_COUNT) {
            SystemClock.sleep(SAF_WRITE_READBACK_DELAYS_MS[attempt + 1])
        }
    }
    return false
}

internal fun readBytesContent(context: Context, reference: String): ByteArray? {
    return try {
        if (reference.startsWith("/")) {
            File(reference).inputStream().use { input ->
                input.readBytesLimited(MAX_EDITABLE_COVER_BYTES)
            }
        } else {
            context.contentResolver.openInputStream(reference.toUri())?.use { input ->
                input.readBytesLimited(MAX_EDITABLE_COVER_BYTES)
            }
        }
    } catch (error: SecurityException) {
        throw error
    } catch (error: Exception) {
        NPLogger.w(LOCAL_MEDIA_TAG, "read cover sidecar failed for $reference: ${error.message}")
        null
    }
}

internal fun deleteDocumentReference(context: Context, child: DocumentChild): Boolean {
    val uri = runCatching { child.uri.toUri() }.getOrNull() ?: return false
    val actualDocumentId = runCatching {
        DocumentsContract.getDocumentId(uri)
    }.getOrNull() ?: return false
    if (child.documentId.isBlank() || actualDocumentId != child.documentId) {
        NPLogger.w(LOCAL_MEDIA_TAG, "拒绝删除来源不明的 SAF sidecar: ${child.uri}")
        return false
    }
    return try {
        DocumentsContract.deleteDocument(context.contentResolver, uri)
    } catch (error: SecurityException) {
        throw error
    } catch (error: Exception) {
        NPLogger.w(LOCAL_MEDIA_TAG, "delete sidecar failed for ${child.uri}", error)
        false
    }
}

internal fun inspectLyricsFromKnownReferences(
    context: Context,
    references: LocalKnownSidecarReferences
): DirectLocalLyricsInspection {
    val metadata = references.metadata
        ?.takeUnless(::isMediaStoreSidecarReference)
        ?.let { reference ->
            readTextContentImpl(context, reference)?.let { raw ->
                parseLocalMetadataSidecarImpl(reference, raw)
            }
        }

    fun read(reference: String?): String? {
        return reference
            ?.takeUnless(::isMediaStoreSidecarReference)
            ?.let { readTextContentImpl(context, it) }
    }

    val original = read(references.lyrics.original)
    val translated = read(references.lyrics.translated)
    val romanized = read(references.lyrics.romanized)
    return DirectLocalLyricsInspection(
        original = original,
        translated = translated,
        romanized = romanized,
        metadataOriginal = metadata?.takeIf { it.hasLyricOverride }?.lyric,
        metadataTranslated = metadata
            ?.takeIf { it.hasTranslatedLyricOverride }
            ?.translatedLyric,
        metadataRomanized = metadata
            ?.takeIf { it.hasRomanizedLyricOverride }
            ?.romanizedLyric,
        hasOriginalSidecar = references.lyrics.original != null && original != null,
        hasTranslatedSidecar = references.lyrics.translated != null && translated != null,
        hasRomanizedSidecar = references.lyrics.romanized != null && romanized != null,
        originalSidecarResolved = original != null || references.lyrics.original == null && references.lyrics.lookupComplete,
        translatedSidecarResolved = translated != null || references.lyrics.translated == null && references.lyrics.lookupComplete,
        romanizedSidecarResolved = romanized != null || references.lyrics.romanized == null && references.lyrics.lookupComplete
    )
}
