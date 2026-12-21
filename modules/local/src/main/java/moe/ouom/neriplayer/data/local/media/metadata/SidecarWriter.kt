package moe.ouom.neriplayer.data.local.media.metadata

import android.content.Context
import android.net.Uri
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeMutationLocks
import android.os.SystemClock
import android.provider.DocumentsContract
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.io.isFileInsideDirectory
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.identity.stableKey as songStableKey
import moe.ouom.neriplayer.data.local.media.document.LOCAL_MEDIA_TAG
import moe.ouom.neriplayer.data.local.media.sidecar.ContentSidecarLookup
import moe.ouom.neriplayer.data.local.media.sidecar.ContentSidecarReferences
import moe.ouom.neriplayer.data.local.media.document.DocumentChild
import moe.ouom.neriplayer.data.local.media.document.DocumentLyricReferenceResolution
import moe.ouom.neriplayer.data.local.media.document.DocumentTree
import moe.ouom.neriplayer.data.local.media.EDITABLE_METADATA_WRITE_BUDGET_MS
import moe.ouom.neriplayer.data.local.media.EditableCoverMutation
import moe.ouom.neriplayer.data.local.media.cover.FileCoverLookup
import moe.ouom.neriplayer.data.local.media.LEGACY_DOWNLOAD_ROOT
import moe.ouom.neriplayer.data.local.media.document.LocalAssetCacheInvalidation
import moe.ouom.neriplayer.data.local.media.lyrics.LyricKind
import moe.ouom.neriplayer.data.local.media.NearbyLyricFiles
import moe.ouom.neriplayer.data.local.media.NearbyLyricReferences
import moe.ouom.neriplayer.data.local.media.tags.coverExtensionForMimeType
import moe.ouom.neriplayer.data.local.media.curation.FolderArtworkLocator
import moe.ouom.neriplayer.data.local.media.curation.resolveSharedAudioPathWriteTarget
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.local.media.tags.editableMetadataSourceStableKey
import moe.ouom.neriplayer.data.local.media.sidecar.imageExtensions
import moe.ouom.neriplayer.data.local.media.isExternalStorageDocumentUri
import moe.ouom.neriplayer.data.local.media.isMediaStoreAuthority
import moe.ouom.neriplayer.data.local.media.isMediaStoreUri
import moe.ouom.neriplayer.data.local.media.sidecar.localCoverSidecarNames
import moe.ouom.neriplayer.data.local.media.localMediaUriCandidates
import moe.ouom.neriplayer.data.local.media.logEditableMetadataFailure
import moe.ouom.neriplayer.data.local.media.sidecar.lyricSidecarNames
import moe.ouom.neriplayer.data.local.media.document.mediaStoreDocumentVolumeId
import moe.ouom.neriplayer.data.local.media.inspection.queryContentInfo
import moe.ouom.neriplayer.data.local.media.tags.readEditableCoverBytesImpl
import moe.ouom.neriplayer.data.local.media.tags.readTextContentImpl
import moe.ouom.neriplayer.data.local.media.tags.readTextFileImpl
import moe.ouom.neriplayer.data.local.media.sidecar.resolveCachedEditableMetadataReference
import moe.ouom.neriplayer.data.local.media.tags.resolveEditableCoverMimeType
import moe.ouom.neriplayer.data.local.media.tags.resolveEditableCoverMutationImpl
import moe.ouom.neriplayer.data.local.media.document.hasCompanionTree
import moe.ouom.neriplayer.data.local.media.lyrics.resolveLocalLyricsTargetDirectoryImpl
import moe.ouom.neriplayer.data.local.media.shouldUseDocumentSidecarMutation
import moe.ouom.neriplayer.data.local.media.sidecar.findNearbyLyricFilesImpl
import moe.ouom.neriplayer.data.local.media.sidecar.localCoverSidecarNameImpl
import moe.ouom.neriplayer.data.local.media.source.ResolvedLocalMediaSource
import moe.ouom.neriplayer.data.model.SongItem

internal fun shouldSkipLocalCoverSidecar(sourceReference: String, file: File?): Boolean {
    val authority = sourceReference
        .substringAfter("://", missingDelimiterValue = "")
        .substringBefore('/')
    return file == null && isMediaStoreAuthority(authority)
}

internal data class EditableLocalMediaTargets(
    val candidates: List<Uri>,
    val recoveryReferences: List<String>,
    val mediaStoreFile: File?
)

internal class EditableMediaTargets(
    private val documentTree: DocumentTree
) {
    /**
     * MediaStore 条目对应的 SAF 文档只是更好的写入路径；只读授权的文件夹会在探测时抛出拒绝，
     * 这时跳过镜像，继续使用 MediaStore 自身（可能已经通过系统授权获得写权限）
     */
    private fun resolveWritableSafMirrorOrNull(context: Context, source: Uri): Uri? = try {
        documentTree.resolveWritableLocalMediaUri(context, source)
    } catch (error: SecurityException) {
        NPLogger.d(LOCAL_MEDIA_TAG, "skip read-only SAF mirror for $source: ${error.javaClass.simpleName}")
        null
    }

    internal fun editableLocalMediaTargets(
        context: Context,
        song: SongItem,
        sidecarsOnly: Boolean = false
    ): EditableLocalMediaTargets {
        val sources = song.localMediaUriCandidates()
        val source = sources.firstOrNull()
        val documentPath = source?.takeIf(::isExternalStorageDocumentUri)?.let { uri ->
            runCatching { ResolvedLocalMediaSource.externalStorageFile(uri)?.let(Uri::fromFile) }.getOrNull()
        }
        val pathTarget = (documentPath ?: source)?.let { uri ->
            resolveSharedAudioPathWriteTarget(context, uri, sidecarsOnly) {
                context.contentResolver.persistedUriPermissions.orEmpty()
            }
        }
        val directCandidates = sources.map { uri ->
            FolderArtworkLocator.writableExternalStorageDocumentUri(context, uri) ?: uri
        }
        val safCandidates = directCandidates.asSequence()
            .filter(::isMediaStoreUri)
            .mapNotNull { source -> resolveWritableSafMirrorOrNull(context, source) }
            .toList()
        val orderedCandidates = (safCandidates + directCandidates).sortedBy { uri ->
            when {
                uri.scheme.equals("file", ignoreCase = true) -> 0
                isMediaStoreUri(uri) -> 2
                else -> 1
            }
        }
        // 媒体条目授权只覆盖音频本身，单独写侧载仍需通过文件路径或 SAF 树
        val preferred = pathTarget?.uri?.takeIf { uri ->
            documentPath == null && (!sidecarsOnly || !isMediaStoreUri(uri))
        }
        val candidates = (listOfNotNull(preferred) + orderedCandidates).distinctBy(Uri::toString)
        // 即使授权变化导致写入目标切换，也要检查旧引用是否有待恢复的事务
        val recoveryAliases = pathTarget?.let { it.recoveryAliases + listOfNotNull(documentPath) }.orEmpty()
        val recoveryReferences = (candidates + recoveryAliases).map(Uri::toString).distinct()
        val mediaStoreFile = pathTarget?.file?.takeIf { preferred?.let(::isMediaStoreUri) == true }
        return EditableLocalMediaTargets(candidates, recoveryReferences, mediaStoreFile)
    }

    internal fun isStandaloneContentMetadataTarget(
        context: Context,
        sourceUri: Uri,
        localFile: File?
    ): Boolean {
        if (!sourceUri.scheme.equals("content", ignoreCase = true) || localFile != null) return false
        if (DocumentsContract.isDocumentUri(context, sourceUri) || DocumentsContract.isTreeUri(sourceUri)) {
            return false
        }
        if (isMediaStoreUri(sourceUri)) {
            val info = queryContentInfo(context, sourceUri)
            val relativePath = info.relativePath?.trim()?.trim('/') ?: return false
            val volumeId = mediaStoreDocumentVolumeId(sourceUri, info.volumeName)
            // 目录查询失败不代表相邻文件不存在，匹配根仍需保持侧载事务；只读授权写不了侧载，按独立文件处理
            return !hasCompanionTree(context, relativePath, volumeId)
        }
        // 单文件授权没有相邻文件命名空间，已有 SAF 目录授权仍沿完整侧载事务处理
        return documentTree.resolveLocalDocumentNavigation(context, sourceUri)?.parentDocumentId == null
    }
}

internal class LocalSidecarWriter(
    private val sidecarLookup: ContentSidecarLookup,
    private val documentSidecarWriter: DocumentSidecarWriter,
    private val documentTree: DocumentTree,
    private val editableTargets: EditableMediaTargets,
    private val fileCoverLookup: FileCoverLookup,
    private val cacheInvalidation: LocalAssetCacheInvalidation
) {
    internal suspend fun writeLocalLyricsSidecars(
        context: Context,
        song: SongItem,
        persistMetadata: Boolean = false
    ): Boolean = withContext(Dispatchers.IO) {
        val startedAtMs = SystemClock.elapsedRealtime()
        val (candidates, recoveryReferences) = editableTargets.editableLocalMediaTargets(context, song, sidecarsOnly = true)
        if (candidates.isEmpty()) {
            NPLogger.w(LOCAL_MEDIA_TAG, "lyric sidecar not written, the song has no writable location: song=${song.songStableKey()}")
            return@withContext false
        }
        val written = LocalMediaMetadataRecoveryStore.withRecoveredTargets(
            context = context.applicationContext,
            targetReferences = recoveryReferences,
            blockedResult = false
        ) {
            candidates.any { sourceUri ->
                currentCoroutineContext().ensureActive()
                val file = resolveEditableSidecarFile(context, sourceUri)
                val displayName = song.sidecarDisplayName(sourceUri)
                val transaction = LocalMediaCompanionTransaction(context, sourceUri.toString())
                var committed = false
                var rollbackSucceeded = true
                try {
                    val references = sidecarLookup.resolveContentSidecarReferences(
                        context, sourceUri, displayName, file, forMutation = true
                    )
                    val lyricsWritten = writeLocalLyricsSidecars(
                        context = context,
                        sourceUri = sourceUri,
                        file = file,
                        displayName = displayName,
                        song = song,
                        knownReferences = references.lyricReferences,
                        companionTransaction = transaction,
                        parentChildrenForMutation = references.mutationParentChildren,
                        parentChildrenFresh = references.mutationParentChildrenFresh
                    )
                    val metadataWritten = !persistMetadata || lyricsWritten && documentSidecarWriter.writeLocalLyricsMetadata(
                        context = context,
                        sourceUri = sourceUri,
                        file = file,
                        displayName = displayName,
                        song = song,
                        knownReference = references.metadataReference,
                        writeFullMetadata = true,
                        writeLyricFields = true,
                        companionTransaction = transaction,
                        parentChildrenForMutation = references.mutationParentChildren
                    )
                    if (lyricsWritten && metadataWritten) {
                        currentCoroutineContext().ensureActive()
                        val complete = transaction.record == null || transaction.commit()
                        committed = true
                        if (!complete) return@withRecoveredTargets false
                    }
                } finally {
                    if (!committed) {
                        rollbackSucceeded = runCatching { transaction.rollback() }
                            .onFailure { error -> logEditableMetadataFailure("rollback_lyric_sidecars", sourceUri, error) }
                            .getOrDefault(false)
                    }
                    cacheInvalidation.clearLyricsLookupCache()
                }
                if (!rollbackSucceeded) return@withRecoveredTargets false
                committed
            }
        }
        if (written) cacheInvalidation.clearLyricsLookupCache()
        val elapsedMs = SystemClock.elapsedRealtime() - startedAtMs
        val message = "local lyric sidecar write finished: song=${song.name}, " +
            "written=$written, candidates=${candidates.size}, elapsedMs=$elapsedMs"
        if (elapsedMs >= EDITABLE_METADATA_WRITE_BUDGET_MS) {
            NPLogger.w(LOCAL_MEDIA_TAG, "$message, overBudget=true")
        } else {
            NPLogger.d(LOCAL_MEDIA_TAG, "$message, overBudget=false")
        }
        written
    }

    internal suspend fun writeLocalCoverSidecar(
        context: Context,
        song: SongItem,
        coverReference: String?,
        writeCover: Boolean,
        stableIdentityKey: String? = null
    ): Boolean = withContext(Dispatchers.IO) {
        val candidates = editableTargets.editableLocalMediaTargets(context, song, sidecarsOnly = true).candidates
        if (candidates.isEmpty() || !writeCover) return@withContext true
        val resolvedStableIdentityKey = stableIdentityKey
            ?.trim()
            ?.takeIf(String::isNotBlank)
            ?: editableMetadataSourceStableKey(song)
        candidates.any { sourceUri ->
            val file = resolveEditableSidecarFile(context, sourceUri)
            writeLocalCoverSidecar(
                context = context,
                sourceUri = sourceUri,
                file = file,
                displayName = song.sidecarDisplayName(sourceUri),
                coverReference = coverReference,
                stableIdentityKey = resolvedStableIdentityKey
            )
        }.also { written ->
            if (written) cacheInvalidation.clearCoverLookupCache()
        }
    }

    internal suspend fun writeLocalMetadataSidecar(
        context: Context,
        song: SongItem,
        writeLyrics: Boolean = false,
        coverReference: String? = null,
        clearCoverReference: Boolean = false,
        /** false 时只合并歌词字段，侧载里已有的标题、艺人和封面覆盖值保持不变 */
        writeSongInfo: Boolean = true
    ): Boolean = withContext(Dispatchers.IO) {
        val (candidates, recoveryReferences) = editableTargets.editableLocalMediaTargets(context, song, sidecarsOnly = true)
        if (candidates.isEmpty()) {
            NPLogger.w(LOCAL_MEDIA_TAG, "metadata sidecar not written, the song has no writable location: song=${song.songStableKey()}")
            return@withContext false
        }
        val writesCover = coverReference != null || clearCoverReference
        LocalMediaMetadataRecoveryStore.withRecoveredTargets(
            context = context.applicationContext,
            targetReferences = recoveryReferences,
            blockedResult = false
        ) {
            candidates.any { sourceUri ->
                currentCoroutineContext().ensureActive()
                val file = resolveEditableSidecarFile(context, sourceUri)
                val displayName = song.sidecarDisplayName(sourceUri)
                val transaction = LocalMediaCompanionTransaction(context, sourceUri.toString())
                var committed = false
                var rollbackSucceeded = true
                try {
                    val fastMetadataReference = if (!writeLyrics && !writesCover && file == null) {
                        resolveCachedEditableMetadataReference(context, sourceUri, displayName)
                    } else null
                    val references = if (fastMetadataReference != null) {
                        ContentSidecarReferences(
                            metadataReference = fastMetadataReference,
                            lyricReferences = NearbyLyricReferences(null, null, null)
                        )
                    } else {
                        sidecarLookup.resolveContentSidecarReferences(
                            context = context,
                            sourceUri = sourceUri,
                            file = file,
                            displayName = displayName,
                            forMutation = true
                        )
                    }
                    val companionReferencesBeforeCover = transaction.record?.companions
                        ?.mapTo(mutableSetOf()) { it.reference }.orEmpty()
                    val coverWritten = !writesCover || writeLocalCoverSidecar(
                        context = context,
                        sourceUri = sourceUri,
                        file = file,
                        displayName = displayName,
                        coverReference = coverReference.takeUnless { clearCoverReference },
                        stableIdentityKey = song.songStableKey(),
                        companionTransaction = transaction,
                        parentChildrenForMutation = references.mutationParentChildren
                    )
                    if (coverWritten) {
                        val effectiveCoverReference = if (!coverReference.isNullOrBlank() && !clearCoverReference) {
                            transaction.record?.companions
                                ?.filter { !it.deferredDelete && it.reference !in companionReferencesBeforeCover }
                                ?.takeIf { it.isNotEmpty() }?.single()?.reference ?: coverReference
                        } else coverReference
                        val metadataWritten = documentSidecarWriter.writeLocalLyricsMetadata(
                            context = context,
                            sourceUri = sourceUri,
                            file = file,
                            displayName = displayName,
                            song = song,
                            knownReference = references.metadataReference,
                            writeFullMetadata = writeSongInfo || writesCover,
                            writeLyricFields = writeLyrics,
                            coverReference = effectiveCoverReference,
                            clearCoverReference = clearCoverReference,
                            companionTransaction = transaction,
                            parentChildrenForMutation = references.mutationParentChildren,
                            useVerifiedExistingReference = fastMetadataReference != null
                        )
                        if (metadataWritten) {
                            currentCoroutineContext().ensureActive()
                            val complete = transaction.record == null || transaction.commit()
                            committed = true
                            if (!complete) return@withRecoveredTargets false
                        }
                    }
                } finally {
                    if (!committed) {
                        rollbackSucceeded = runCatching { transaction.rollback() }
                            .onFailure { error -> logEditableMetadataFailure("rollback_metadata_sidecars", sourceUri, error) }
                            .getOrDefault(false)
                    }
                    cacheInvalidation.clearLyricsLookupCache()
                    cacheInvalidation.clearCoverLookupCache()
                }
                if (!rollbackSucceeded) return@withRecoveredTargets false
                committed
            }
        }.also { written ->
            NPLogger.d(LOCAL_MEDIA_TAG, "metadata sidecar write finished: song=${song.songStableKey()}, written=$written, " +
                "lyrics=$writeLyrics, cover=$writesCover, candidates=${candidates.size}")
        }
    }

    internal fun writeLocalCoverSidecar(
        context: Context,
        sourceUri: Uri,
        file: File?,
        displayName: String,
        coverReference: String?,
        stableIdentityKey: String?,
        companionTransaction: LocalMediaCompanionTransaction? = null,
        parentChildrenForMutation: List<DocumentChild>? = null
    ): Boolean {
        val mutation = resolveEditableCoverMutationImpl(
            writeCover = true,
            coverReference = coverReference
        )
        val localFile = file.takeUnless {
            shouldUseDocumentSidecarMutation(sourceUri)
        }
        if (localFile != null) {
            return writeLocalFileCoverSidecar(
                context = context,
                file = localFile,
                coverReference = coverReference,
                mutation = mutation,
                stableIdentityKey = stableIdentityKey,
                companionTransaction = companionTransaction
            )
        }
        if (shouldSkipLocalCoverSidecar(sourceUri.toString(), localFile)) {
            val navigation = try {
                documentTree.resolveLocalDocumentNavigation(context, sourceUri)
            } catch (error: SecurityException) {
                throw error
            } catch (_: Exception) {
                null
            }
            if (navigation?.parentDocumentId.isNullOrBlank()) {
                return true
            }
        }
        if (!sourceUri.scheme.equals("content", ignoreCase = true)) {
            return false
        }
        return documentSidecarWriter.writeDocumentCoverSidecar(
            context = context,
            sourceUri = sourceUri,
            displayName = displayName,
            coverReference = coverReference,
            mutation = mutation,
            stableIdentityKey = stableIdentityKey,
            companionTransaction = companionTransaction,
            parentChildrenForMutation = parentChildrenForMutation
        )
    }

    internal fun writeLocalFileCoverSidecar(
        context: Context,
        file: File,
        coverReference: String?,
        mutation: EditableCoverMutation,
        stableIdentityKey: String?,
        companionTransaction: LocalMediaCompanionTransaction? = null
    ): Boolean {
        val parent = file.parentFile ?: return false
        val coverDirectory = fileCoverLookup.findCoversDirectory(parent) ?: File(parent, "Covers")
        val baseName = file.nameWithoutExtension
        val existingSpecificFiles = imageExtensions
            .flatMap { extension ->
                localCoverSidecarNames(baseName, extension, stableIdentityKey)
                    .map { name -> File(coverDirectory, name) }
            }
            .filter(File::isFile)
        val existingParentSpecificFiles = imageExtensions.map { extension ->
            File(parent, "$baseName.$extension")
        }.filter(File::isFile)
        if (mutation == EditableCoverMutation.CLEAR) {
            return (existingSpecificFiles + existingParentSpecificFiles).all { candidate ->
                !candidate.exists() || if (companionTransaction != null) {
                    companionTransaction.deferDelete(candidate.absolutePath)
                    true
                } else {
                    candidate.delete()
                }
            }
        }
        val reference = coverReference?.trim()?.takeIf(String::isNotBlank) ?: return false
        val bytes = readEditableCoverBytesImpl(context, reference) ?: return false
        val mimeType = resolveEditableCoverMimeType(context, reference, bytes)
        val extension = coverExtensionForMimeType(mimeType)
        val target = File(
            coverDirectory,
            localCoverSidecarNameImpl(baseName, extension, stableIdentityKey)
        )
        if (companionTransaction != null) {
            companionTransaction.write(target.absolutePath, bytes, created = !target.exists())
        } else if (!writeBytesFileAtomically(target, bytes)) return false
        (existingSpecificFiles + existingParentSpecificFiles).filter { it != target }.forEach { old ->
            if (old.exists()) {
                if (companionTransaction != null) {
                    companionTransaction.deferDelete(old.absolutePath)
                } else if (!old.delete()) {
                    return false
                }
            }
        }
        return target.isFile && target.length() == bytes.size.toLong()
    }

    internal fun writeLocalLyricsSidecars(
        context: Context,
        sourceUri: Uri,
        file: File?,
        displayName: String,
        song: SongItem,
        knownReferences: NearbyLyricReferences? = null,
        companionTransaction: LocalMediaCompanionTransaction? = null,
        parentChildrenForMutation: List<DocumentChild>? = null,
        parentChildrenFresh: Boolean = false
    ): Boolean {
        val contents = listOf(
            LyricKind.ORIGINAL to (song.matchedLyric ?: song.originalLyric),
            LyricKind.TRANSLATED to
                (song.matchedTranslatedLyric ?: song.originalTranslatedLyric),
            LyricKind.ROMANIZED to
                (song.matchedRomanizedLyric ?: song.originalRomanizedLyric)
        )
        val localFile = file.takeUnless {
            shouldUseDocumentSidecarMutation(sourceUri)
        }
        if (localFile != null) {
            return writeFileLyricSidecars(localFile, contents, knownReferences, companionTransaction)
        }

        val navigation = documentTree.resolveLocalDocumentNavigation(context, sourceUri)
        val parentId = navigation?.parentDocumentId
        val writeDocumentSidecars = writeDocumentSidecars@{
            val rawReferences = knownReferences ?: sidecarLookup.findNearbyLyricReferences(
                context = context,
                uri = sourceUri,
                file = null,
                displayName = displayName
            )
            val existingReferences = rawReferences.copy(
                original = rawReferences.original?.takeUnless { reference ->
                    shouldUseDocumentSidecarMutation(sourceUri) && reference.startsWith("/")
                },
                translated = rawReferences.translated?.takeUnless { reference ->
                    shouldUseDocumentSidecarMutation(sourceUri) && reference.startsWith("/")
                },
                romanized = rawReferences.romanized?.takeUnless { reference ->
                    shouldUseDocumentSidecarMutation(sourceUri) && reference.startsWith("/")
                }
            )
            val lyricResolution = documentSidecarWriter.ensureDocumentLyricReferences(
                context = context,
                uri = sourceUri,
                displayName = displayName,
                requiredKinds = contents.mapNotNullTo(mutableSetOf()) { (kind, content) ->
                    kind.takeIf { content != null }
                },
                existing = existingReferences,
                parentChildrenForMutation = parentChildrenForMutation,
                createKinds = contents.mapNotNullTo(mutableSetOf()) { (kind, content) ->
                    kind.takeIf { !content.isNullOrBlank() }
                },
                onCreated = { child -> companionTransaction?.created(child.uri) },
                parentChildrenFresh = parentChildrenFresh
            )
            if (!lyricResolution.lookupSucceeded) return@writeDocumentSidecars false
            val references = lyricResolution.references
            var invalidPlan = false
            val plans = contents.mapNotNull { (kind, content) ->
                if (content == null) {
                    // null 表示调用方没有修改这一种歌词
                    return@mapNotNull null
                }
                val contentValue = content
                val reference = when (kind) {
                    LyricKind.ORIGINAL -> references.original
                    LyricKind.TRANSLATED -> references.translated
                    LyricKind.ROMANIZED -> references.romanized
                }
                if (reference == null) {
                    if (content.isNotBlank()) invalidPlan = true
                    return@mapNotNull null
                }
                val previous = readTextContentImpl(context, reference)
                val existedBefore = reference !in lyricResolution.createdReferences
                if (existedBefore && previous == null) {
                    invalidPlan = true
                    return@mapNotNull null
                }
                Triple(reference, contentValue, previous to existedBefore)
            }
            if (invalidPlan) {
                if (companionTransaction == null) {
                    lyricResolution.createdReferences.values.forEach { created ->
                        deleteDocumentReference(context, created)
                    }
                }
                return@writeDocumentSidecars false
            }
            var written = true
            plans.forEach { (reference, content, _) ->
                val bytes = content.toByteArray(Charsets.UTF_8)
                val success = if (companionTransaction != null) {
                    companionTransaction.write(reference, bytes, created = reference in lyricResolution.createdReferences)
                } else writeTextContent(context, reference, content)
                if (!success) {
                    written = false
                    NPLogger.w(LOCAL_MEDIA_TAG, "SAF lyric variant write failed: reference=$reference")
                }
            }
            if (!written && companionTransaction == null) {
                rollbackDocumentLyricSidecars(context, lyricResolution, plans)
            }
            written
        }
        val written = if (navigation != null && parentId != null) {
            ManagedDownloadTreeMutationLocks.withLock(navigation.treeUri ?: navigation.baseUri, parentId) {
                writeDocumentSidecars()
            }
        } else {
            writeDocumentSidecars()
        }
        cacheInvalidation.clearLyricsLookupCache()
        return written
    }

    private fun writeFileLyricSidecars(
        localFile: File,
        contents: List<Pair<LyricKind, String?>>,
        knownReferences: NearbyLyricReferences?,
        companionTransaction: LocalMediaCompanionTransaction?
    ): Boolean {
        val nearby = knownReferences?.let { references ->
            NearbyLyricFiles(
                original = references.original?.let(::File),
                translated = references.translated?.let(::File),
                romanized = references.romanized?.let(::File)
            )
        } ?: findNearbyLyricFilesImpl(localFile)
        val legacyRoot = File(LEGACY_DOWNLOAD_ROOT)
        val isLegacyDownload = runCatching {
            isFileInsideDirectory(localFile, legacyRoot)
        }.getOrDefault(false)
        val targetDirectory = resolveLocalLyricsTargetDirectoryImpl(
            file = localFile,
            nearby = nearby,
            legacyRoot = legacyRoot,
            isLegacyDownload = isLegacyDownload
        )
        fun isInLyricsDirectory(candidate: File): Boolean {
            return runCatching {
                val parent = candidate.canonicalFile.parentFile
                parent == targetDirectory.canonicalFile || parent == localFile.canonicalFile.parentFile
            }.getOrDefault(false)
        }
        val plans = contents.mapNotNull { (kind, content) ->
            val existing = when (kind) {
                LyricKind.ORIGINAL -> nearby.original
                LyricKind.TRANSLATED -> nearby.translated
                LyricKind.ROMANIZED -> nearby.romanized
            }?.takeIf(::isInLyricsDirectory)
            if (content == null) {
                // null 表示调用方没有修改这一种歌词
                return@mapNotNull null
            }
            if (content.isBlank() && existing == null) return@mapNotNull null
            val contentValue = content
            val target = existing ?: File(
                targetDirectory,
                lyricSidecarNames(
                    baseName = localFile.nameWithoutExtension,
                    kind = kind,
                    extensions = listOf("lrc")
                ).first()
            )
            val existed = target.isFile
            val previous = if (existed) readTextFileImpl(target) else null
            if (existed && previous == null) return false
            Triple(target, contentValue, previous)
        }
        val written = plans.all { (target, content, _) ->
            val bytes = content.toByteArray(Charsets.UTF_8)
            val success = if (companionTransaction != null) {
                companionTransaction.write(target.absolutePath, bytes, created = !target.exists())
            } else writeTextFileAtomically(target, content) && readTextFileImpl(target) == content
            success
        }
        if (!written && companionTransaction == null) {
            plans.asReversed().forEach { (target, _, previous) ->
                if (previous == null) {
                    if (target.exists() && !target.delete()) {
                        NPLogger.w(LOCAL_MEDIA_TAG, "rollback lyric sidecar delete failed: ${target.absolutePath}")
                    }
                } else if (!writeTextFileAtomically(target, previous)) {
                    NPLogger.w(LOCAL_MEDIA_TAG, "rollback lyric sidecar restore failed: ${target.absolutePath}")
                }
            }
        }
        cacheInvalidation.clearLyricsLookupCache()
        return written
    }

    private fun rollbackDocumentLyricSidecars(
        context: Context,
        lyricResolution: DocumentLyricReferenceResolution,
        plans: List<Triple<String, String, Pair<String?, Boolean>>>
    ) {
        plans.asReversed().forEach { (reference, _, previousState) ->
            val (previous, existedBefore) = previousState
            if (existedBefore) {
                if (previous != null && !writeTextContent(context, reference, previous)) {
                    NPLogger.w(LOCAL_MEDIA_TAG, "rollback SAF lyric sidecar restore failed: $reference")
                }
            } else if (
                lyricResolution.createdReferences[reference]
                    ?.let { created -> !deleteDocumentReference(context, created) }
                    == true
            ) {
                NPLogger.w(LOCAL_MEDIA_TAG, "rollback SAF lyric sidecar delete failed: $reference")
            }
        }
    }
}
