package moe.ouom.neriplayer.data.local.media.tags

import moe.ouom.neriplayer.data.local.media.EDITABLE_METADATA_WRITE_BUDGET_MS
import moe.ouom.neriplayer.data.local.media.LOCAL_METADATA_IO_BUFFER_BYTES
import moe.ouom.neriplayer.data.local.media.LocalMediaMetadataWriteOutcome
import moe.ouom.neriplayer.data.local.media.NearbyLyricReferences
import moe.ouom.neriplayer.data.local.media.combineEditableMetadataWriteOutcome
import moe.ouom.neriplayer.data.local.media.cover.CoverLookupCache
import moe.ouom.neriplayer.data.local.media.displayArtist
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.local.media.document.LOCAL_MEDIA_TAG
import moe.ouom.neriplayer.data.local.media.document.LocalAssetCacheInvalidation
import moe.ouom.neriplayer.data.local.media.inspection.QueriedContentInfo
import moe.ouom.neriplayer.data.local.media.inspection.ResolvedInspectableLocalMedia
import moe.ouom.neriplayer.data.local.media.inspection.directFilePath
import moe.ouom.neriplayer.data.local.media.inspection.loadTagLibPropertyMap
import moe.ouom.neriplayer.data.local.media.inspection.openTagLibDescriptor
import moe.ouom.neriplayer.data.local.media.inspection.openWritableTagLibDescriptor
import moe.ouom.neriplayer.data.local.media.inspection.queryContentInfo
import moe.ouom.neriplayer.data.local.media.inspection.resolveInspectableLocalMedia
import moe.ouom.neriplayer.data.local.media.localMediaUri
import moe.ouom.neriplayer.data.local.media.logEditableMetadataFailure
import moe.ouom.neriplayer.data.local.media.sidecar.ContentSidecarLookup
import moe.ouom.neriplayer.data.local.media.sidecar.ContentSidecarReferences
import moe.ouom.neriplayer.data.local.media.sidecar.resolveCachedEditableMetadataReference
import android.os.ParcelFileDescriptor
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import moe.ouom.neriplayer.data.local.media.metadata.LocalMetadataRecoveryRecord
import moe.ouom.neriplayer.lyrics.embedded.mergeLyricsForExternalPlayers
import android.content.Context
import android.net.Uri
import android.os.SystemClock
import com.kyant.taglib.PropertyMap
import com.kyant.taglib.TagLib
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.local.media.metadata.DocumentSidecarWriter
import moe.ouom.neriplayer.data.local.media.metadata.EditableMediaTargets
import moe.ouom.neriplayer.data.local.media.metadata.LocalMediaCompanionTransaction
import moe.ouom.neriplayer.data.local.media.metadata.LocalMediaMetadataRecoveryStore
import moe.ouom.neriplayer.data.local.media.metadata.LocalSidecarWriter
import moe.ouom.neriplayer.data.local.media.metadata.canCreateSidecarTemporaryFile
import moe.ouom.neriplayer.data.local.media.metadata.logEditableMetadataWriteTiming
import moe.ouom.neriplayer.data.local.media.metadata.resolveEditableSidecarFile
import moe.ouom.neriplayer.data.local.media.metadata.sidecarDisplayName
import moe.ouom.neriplayer.data.model.SongItem

internal class EditableMetadataWriter(
    private val sidecarLookup: ContentSidecarLookup,
    private val documentSidecarWriter: DocumentSidecarWriter,
    private val editableTargets: EditableMediaTargets,
    private val embeddedTags: EmbeddedTagTransaction,
    private val cacheInvalidation: LocalAssetCacheInvalidation,
    private val sidecarWriter: LocalSidecarWriter
) {
    internal suspend fun writeEditableMetadataInternal(
        context: Context,
        song: SongItem,
        coverReference: String? = song.customCoverUrl,
        writeCover: Boolean = coverReference != null,
        writeLyrics: Boolean = false,
        embeddedPropertyMapOverride: PropertyMap? = null,
        requiredEmbeddedPropertyKeys: Set<String> = emptySet(),
        persistCompanionSidecars: Boolean = true,
        embeddedPropertyPlanFactory: ((PropertyMap) -> EmbeddedMetadataPropertyPlan)? = null,
        candidates: List<Uri>,
        mediaStoreFile: File? = null,
        writeSongInfo: Boolean = true
    ): LocalMediaMetadataWriteOutcome = withContext(Dispatchers.IO) {
        val startedAtMs = SystemClock.elapsedRealtime()
        if (candidates.isEmpty()) {
            NPLogger.w(LOCAL_MEDIA_TAG, "local metadata not written, the song has no writable location: song=${song.id}")
            return@withContext LocalMediaMetadataWriteOutcome.NOT_WRITABLE
        }

        val options = EditableWriteOptions(
            coverReference, writeCover, writeLyrics, embeddedPropertyMapOverride,
            requiredEmbeddedPropertyKeys, persistCompanionSidecars, embeddedPropertyPlanFactory, writeSongInfo
        )
        var fallbackOutcome = LocalMediaMetadataWriteOutcome.NOT_WRITABLE
        candidates.forEach { sourceUri ->
            currentCoroutineContext().ensureActive()
            val candidate = prepareEditableWrite(context, song, sourceUri, candidates, mediaStoreFile, options)
            val (persistAvailableSidecars, stagedAttempted, companionTransaction, writeTransaction) = candidate
            val outcome = writeTransaction.outcome
            var embeddedTransactionSettled = outcome != LocalMediaMetadataWriteOutcome.SUCCESS
            var companionTransactionSettled = companionTransaction == null
            var rollbackSucceeded = true
            try {
                if (!persistAvailableSidecars) {
                    val finalOutcome = if (outcome == LocalMediaMetadataWriteOutcome.SUCCESS) {
                        commitEmbeddedOnly(sourceUri, writeTransaction).also { embeddedTransactionSettled = true }
                    } else {
                        outcome
                    }
                    logEditableMetadataWriteTiming(
                        sourceUri = sourceUri,
                        startedAtMs = startedAtMs,
                        outcome = finalOutcome,
                        mode = if (stagedAttempted) "staged_embedded" else "direct_embedded"
                    )
                    if (finalOutcome == LocalMediaMetadataWriteOutcome.SUCCESS) return@withContext finalOutcome
                    fallbackOutcome = selectEditableMetadataWriteFallback(fallbackOutcome, finalOutcome)
                    return@forEach
                }
                val (lyricsSidecarWritten, coverSidecarWritten, metadataSidecarWritten, usedCachedMetadata) =
                    writeCompanionSidecars(context, song, options, candidate)
                val sidecarsWritten = lyricsSidecarWritten && coverSidecarWritten && metadataSidecarWritten
                var finalOutcome = combineEditableMetadataWriteOutcome(
                    directOutcome = outcome,
                    lyricsSidecarWritten = lyricsSidecarWritten && metadataSidecarWritten,
                    coverSidecarWritten = coverSidecarWritten,
                    allowSidecarAuthoritativeFallback = embeddedPropertyMapOverride == null && embeddedPropertyPlanFactory == null
                )
                if (!sidecarsWritten) {
                    rollbackSucceeded = companionTransaction?.rollback() ?: run {
                        writeTransaction.rollback?.invoke()
                        true
                    }
                    embeddedTransactionSettled = true
                    companionTransactionSettled = true
                    NPLogger.w(LOCAL_MEDIA_TAG, "write local metadata sidecar failed for $sourceUri")
                }
                if (sidecarsWritten && (finalOutcome == LocalMediaMetadataWriteOutcome.SUCCESS ||
                        finalOutcome == LocalMediaMetadataWriteOutcome.SIDECAR_ONLY)) {
                    val committed = runCatching {
                        companionTransaction?.commit() ?: writeTransaction.commit?.invoke()
                    }.onFailure { error ->
                        logEditableMetadataFailure("commit_recovery_record", sourceUri, error)
                    }.isSuccess
                    if (!committed) {
                        rollbackSucceeded = companionTransaction?.rollback() ?: run {
                            writeTransaction.rollback?.invoke()
                            true
                        }
                        finalOutcome = LocalMediaMetadataWriteOutcome.FAILED
                    }
                    embeddedTransactionSettled = true
                    companionTransactionSettled = true
                }
                logEditableMetadataWriteTiming(
                    sourceUri = sourceUri,
                    startedAtMs = startedAtMs,
                    outcome = finalOutcome,
                    mode = when {
                        usedCachedMetadata -> "cached_metadata_sidecar"
                        stagedAttempted -> "staged"
                        else -> "direct"
                    }
                )
                if (!rollbackSucceeded) return@withContext LocalMediaMetadataWriteOutcome.FAILED
                if (finalOutcome == LocalMediaMetadataWriteOutcome.SUCCESS) {
                    return@withContext finalOutcome
                }
                fallbackOutcome = selectEditableMetadataWriteFallback(fallbackOutcome, finalOutcome)
            } finally {
                if (!companionTransactionSettled) {
                    companionTransaction?.rollback()
                } else if (!embeddedTransactionSettled) {
                    writeTransaction.rollback?.invoke()
                }
                if (companionTransaction != null) {
                    cacheInvalidation.clearLyricsLookupCache()
                    cacheInvalidation.clearCoverLookupCache()
                }
            }
        }
        logEditableMetadataWriteTiming(
            sourceUri = candidates.lastOrNull(),
            startedAtMs = startedAtMs,
            outcome = fallbackOutcome,
            mode = "fallback"
        )
        fallbackOutcome
    }

    internal suspend fun writeEditableMetadata(
        context: Context,
        song: SongItem,
        coverReference: String? = song.customCoverUrl,
        writeCover: Boolean = coverReference != null,
        writeLyrics: Boolean = false,
        embeddedPropertyMapOverride: PropertyMap? = null,
        requiredEmbeddedPropertyKeys: Set<String> = emptySet(),
        persistCompanionSidecars: Boolean = true,
        embeddedPropertyPlanFactory: ((PropertyMap) -> EmbeddedMetadataPropertyPlan)? = null,
        writeSongInfo: Boolean = true
    ): LocalMediaMetadataWriteOutcome {
        return try {
            val (candidates, recoveryReferences, mediaStoreFile) = withContext(Dispatchers.IO) {
                editableTargets.editableLocalMediaTargets(context, song)
            }
            if (candidates.isEmpty()) return LocalMediaMetadataWriteOutcome.NOT_WRITABLE
            LocalMediaMetadataRecoveryStore.withRecoveredTargets(
                context = context.applicationContext,
                targetReferences = recoveryReferences,
                blockedResult = LocalMediaMetadataWriteOutcome.FAILED
            ) {
                writeEditableMetadataInternal(
                    context = context,
                    song = song,
                    coverReference = coverReference,
                    writeCover = writeCover,
                    writeLyrics = writeLyrics,
                    embeddedPropertyMapOverride = embeddedPropertyMapOverride,
                    requiredEmbeddedPropertyKeys = requiredEmbeddedPropertyKeys,
                    persistCompanionSidecars = persistCompanionSidecars,
                    embeddedPropertyPlanFactory = embeddedPropertyPlanFactory,
                    candidates = candidates,
                    mediaStoreFile = mediaStoreFile,
                    writeSongInfo = writeSongInfo
                )
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: SecurityException) {
            throw error
        } catch (error: Throwable) {
            logEditableMetadataFailure(
                "unhandled",
                song.localMediaUri() ?: Uri.EMPTY,
                error
            )
            LocalMediaMetadataWriteOutcome.FAILED
        }
    }

    private data class EditableWriteOptions(
        val coverReference: String?,
        val writeCover: Boolean,
        val writeLyrics: Boolean,
        val embeddedPropertyMapOverride: PropertyMap?,
        val requiredEmbeddedPropertyKeys: Set<String>,
        val persistCompanionSidecars: Boolean,
        val embeddedPropertyPlanFactory: ((PropertyMap) -> EmbeddedMetadataPropertyPlan)?,
        val writeSongInfo: Boolean
    )

    private data class CandidateTransaction(
        val persistAvailableSidecars: Boolean,
        val stagedAttempted: Boolean,
        val companionTransaction: LocalMediaCompanionTransaction?,
        val writeTransaction: EditableMetadataWriteTransaction,
        val sidecarUri: Uri,
        val localFile: File?
    )

    private data class CompanionWriteResult(
        val lyricsWritten: Boolean,
        val coverWritten: Boolean,
        val metadataWritten: Boolean,
        val usedCachedMetadata: Boolean
    )

    private fun prepareEditableWrite(
        context: Context,
        song: SongItem,
        sourceUri: Uri,
        candidates: List<Uri>,
        mediaStoreFile: File?,
        options: EditableWriteOptions
    ): CandidateTransaction {
        val (coverReference, writeCover, writeLyrics, embeddedPropertyMapOverride,
            requiredEmbeddedPropertyKeys, persistCompanionSidecars, embeddedPropertyPlanFactory, writeSongInfo) = options
        val directSidecarFile = mediaStoreFile?.takeIf {
            persistCompanionSidecars && sourceUri == candidates.first() && canCreateSidecarTemporaryFile(it)
        }
        val sidecarUri = directSidecarFile?.let(Uri::fromFile) ?: sourceUri
        val localFile = if (persistCompanionSidecars) {
            directSidecarFile ?: resolveEditableSidecarFile(context, sidecarUri)
        } else {
            null
        }
        val persistAvailableSidecars = persistCompanionSidecars &&
            !editableTargets.isStandaloneContentMetadataTarget(context, sidecarUri, localFile)
        val stagedAttempted = embeddedPropertyPlanFactory != null || shouldUseTransactionalStagedWriteImpl(sourceUri)
        val companionTransaction = if (persistAvailableSidecars) {
            LocalMediaCompanionTransaction(context, sourceUri.toString())
        } else null
        val writeTransaction = if (stagedAttempted) {
            embeddedTags.writeEditableMetadataThroughStagedContentCopy(
                context = context,
                song = song,
                sourceUri = sourceUri,
                coverReference = coverReference,
                writeCover = writeCover,
                writeLyrics = writeLyrics,
                fallbackOutcome = LocalMediaMetadataWriteOutcome.FAILED,
                embeddedPropertyMapOverride = embeddedPropertyMapOverride,
                requiredEmbeddedPropertyKeys = requiredEmbeddedPropertyKeys,
                companionTransaction = companionTransaction,
                embeddedPropertyPlanFactory = embeddedPropertyPlanFactory,
                writeSongInfo = writeSongInfo
            )
        } else {
            embeddedTags.writeEditableMetadataDirectTransaction(
                context = context,
                song = song,
                sourceUri = sourceUri,
                coverReference = coverReference,
                writeCover = writeCover,
                writeLyrics = writeLyrics,
                embeddedPropertyMapOverride = embeddedPropertyMapOverride,
                requiredEmbeddedPropertyKeys = requiredEmbeddedPropertyKeys,
                writeSongInfo = writeSongInfo
            )
        }
        return CandidateTransaction(
            persistAvailableSidecars, stagedAttempted, companionTransaction, writeTransaction, sidecarUri, localFile
        )
    }

    private suspend fun writeCompanionSidecars(
        context: Context,
        song: SongItem,
        options: EditableWriteOptions,
        candidate: CandidateTransaction
    ): CompanionWriteResult {
        val (coverReference, writeCover, writeLyrics) = options
        val companionTransaction = candidate.companionTransaction
        val sidecarUri = candidate.sidecarUri
        val localFile = candidate.localFile
        // 嵌入标签和侧载文件是两条独立的恢复路径。TagLib 暂不支持某种
        // 容器时仍必须保存 Lyrics 和 npmeta，不能让嵌入失败阻断侧载重建
        val displayName = song.sidecarDisplayName(sidecarUri)
        val fastLyricsReferences = if (
            writeLyrics && !writeCover && localFile == null
        ) {
            sidecarLookup.resolveCachedEditableLyricsReferences(context, sidecarUri, displayName)
        } else null
        val fastMetadataReference = fastLyricsReferences?.metadataReference ?: if (
            !writeLyrics && !writeCover && localFile == null
        ) {
            resolveCachedEditableMetadataReference(context, sidecarUri, displayName)
        } else null
        val knownSidecarReferences = if (fastLyricsReferences != null) {
            fastLyricsReferences
        } else if (fastMetadataReference != null) {
            ContentSidecarReferences(
                metadataReference = fastMetadataReference,
                lyricReferences = NearbyLyricReferences(null, null, null)
            )
        } else {
            sidecarLookup.resolveContentSidecarReferences(
                context = context,
                sourceUri = sidecarUri,
                file = localFile,
                displayName = displayName,
                forMutation = true,
            )
        }
        companionTransaction?.initializeSidecarsOnly()
        val lyricsSidecarWritten = if (writeLyrics) {
            currentCoroutineContext().ensureActive()
            sidecarWriter.writeLocalLyricsSidecars(
                context = context,
                sourceUri = sidecarUri,
                file = localFile,
                displayName = displayName,
                song = song,
                knownReferences = knownSidecarReferences.lyricReferences,
                companionTransaction = companionTransaction,
                parentChildrenForMutation = knownSidecarReferences.mutationParentChildren,
                parentChildrenFresh = knownSidecarReferences.mutationParentChildrenFresh
            )
        } else {
            true
        }
        val companionReferencesBeforeCover = companionTransaction?.record?.companions
            ?.mapTo(mutableSetOf()) { it.reference }.orEmpty()
        val coverSidecarWritten = if (writeCover) {
            currentCoroutineContext().ensureActive()
            sidecarWriter.writeLocalCoverSidecar(
                context = context,
                sourceUri = sidecarUri,
                file = localFile,
                displayName = displayName,
                coverReference = coverReference,
                stableIdentityKey = editableMetadataSourceStableKey(song),
                companionTransaction = companionTransaction,
                parentChildrenForMutation = knownSidecarReferences.mutationParentChildren
            )
        } else {
            true
        }
        val metadataCoverReference = if (writeCover && !coverReference.isNullOrBlank()) {
            // 目录快照早于侧载创建，采用本次封面阶段确认写入的引用
            companionTransaction?.record?.companions
                ?.filter { !it.deferredDelete && it.reference !in companionReferencesBeforeCover }
                ?.takeIf { it.isNotEmpty() }?.single()?.reference ?: coverReference
        } else {
            null
        }
        val metadataSidecarWritten = documentSidecarWriter.writeLocalLyricsMetadata(
            context = context,
            sourceUri = sidecarUri,
            file = localFile,
            displayName = displayName,
            song = song,
            knownReference = knownSidecarReferences.metadataReference,
            writeFullMetadata = true,
            writeLyricFields = writeLyrics,
            coverReference = metadataCoverReference,
            clearCoverReference = writeCover && coverReference.isNullOrBlank(),
            companionTransaction = companionTransaction,
            parentChildrenForMutation = knownSidecarReferences.mutationParentChildren,
            useVerifiedExistingReference = fastMetadataReference != null
        )
        return CompanionWriteResult(
            lyricsSidecarWritten, coverSidecarWritten, metadataSidecarWritten, fastMetadataReference != null
        )
    }

    private fun commitEmbeddedOnly(sourceUri: Uri, writeTransaction: EditableMetadataWriteTransaction): LocalMediaMetadataWriteOutcome {
        val committed = runCatching {
            writeTransaction.commit?.invoke()
        }.onFailure { error ->
            logEditableMetadataFailure("commit_recovery_record", sourceUri, error)
        }.isSuccess
        if (!committed) {
            writeTransaction.rollback?.invoke()
            return LocalMediaMetadataWriteOutcome.FAILED
        }
        return LocalMediaMetadataWriteOutcome.SUCCESS
    }
}

internal class EmbeddedTagTransaction(
    private val coverCache: CoverLookupCache
) {
    internal fun writeEditableMetadataDirect(
        context: Context,
        song: SongItem,
        sourceUri: Uri,
        coverReference: String?,
        writeCover: Boolean,
        writeLyrics: Boolean,
        embeddedPropertyMapOverride: PropertyMap? = null,
        requiredEmbeddedPropertyKeys: Set<String> = emptySet(),
        writeSongInfo: Boolean = true
    ): LocalMediaMetadataWriteOutcome = writeEditableMetadataDirectTransaction(
        context = context,
        song = song,
        sourceUri = sourceUri,
        coverReference = coverReference,
        writeCover = writeCover,
        writeLyrics = writeLyrics,
        embeddedPropertyMapOverride = embeddedPropertyMapOverride,
        requiredEmbeddedPropertyKeys = requiredEmbeddedPropertyKeys,
        writeSongInfo = writeSongInfo
    ).outcome

    internal fun writeEditableMetadataDirectTransaction(
        context: Context,
        song: SongItem,
        sourceUri: Uri,
        coverReference: String?,
        writeCover: Boolean,
        writeLyrics: Boolean,
        embeddedPropertyMapOverride: PropertyMap? = null,
        requiredEmbeddedPropertyKeys: Set<String> = emptySet(),
        writeSongInfo: Boolean = true
    ): EditableMetadataWriteTransaction {
        val resolved = runCatching {
            resolveInspectableLocalMedia(
                context = context,
                uri = sourceUri,
                allowDescriptorFallback = true
            )
        }.getOrElse { error ->
            logEditableMetadataFailure("resolve", sourceUri, error)
            return EditableMetadataWriteTransaction(LocalMediaMetadataWriteOutcome.FAILED)
        }
        val metadataSnapshot = readEditableMetadataSnapshot(
            context, song, sourceUri, resolved, coverReference, writeCover, writeLyrics,
            embeddedPropertyMapOverride, requiredEmbeddedPropertyKeys, writeSongInfo
        ) ?: run {
            logEditableMetadataFailure(
                "taglib_read",
                sourceUri,
                IllegalStateException("TagLib metadata unavailable")
            )
            return EditableMetadataWriteTransaction(
                LocalMediaMetadataWriteOutcome.UNSUPPORTED_OR_UNREADABLE
            )
        }

        if (metadataSnapshot.picturePlan == EditableCoverWritePlan.Unreadable) {
            NPLogger.w(
                LOCAL_MEDIA_TAG,
                "本地封面不可读，跳过嵌入封面并保留侧载恢复: " +
                    "stage=cover_read, uri=$sourceUri"
            )
            return EditableMetadataWriteTransaction(LocalMediaMetadataWriteOutcome.FAILED)
        }

        val rollbackUsed = AtomicBoolean(false)
        fun rollbackEmbeddedMetadata() {
            if (rollbackUsed.compareAndSet(false, true)) {
                restoreEditableMetadata(context, sourceUri, resolved, metadataSnapshot)
            }
        }

        val propertyMapChanged = !propertyMapsEquivalent(
            metadataSnapshot.existingProperties,
            metadataSnapshot.updatedProperties
        )
        val restorePropertiesAfterCover = shouldRestoreEditablePropertiesAfterCoverWrite(
            audioExtension = resolved.fileExtension,
            writesCover = metadataSnapshot.picturePlan is EditableCoverWritePlan.Update
        )
        if (!restorePropertiesAfterCover && propertyMapChanged && !saveEditableProperties(context, sourceUri, resolved.file, metadataSnapshot.updatedProperties)) {
            rollbackEmbeddedMetadata()
            return EditableMetadataWriteTransaction(LocalMediaMetadataWriteOutcome.FAILED)
        }

        val coverSaved = when (val picturePlan = metadataSnapshot.picturePlan) {
            EditableCoverWritePlan.Unchanged -> true
            EditableCoverWritePlan.Unreadable -> false
            is EditableCoverWritePlan.Update -> {
                openWritableTagLibDescriptor(
                    context = context,
                    uri = sourceUri,
                    file = resolved.file
                )?.use { target ->
                    runCatching {
                        TagLib.savePictures(target.dup().detachFd(), picturePlan.pictures)
                    }.getOrElse { error ->
                        logEditableMetadataFailure("cover_write", sourceUri, error)
                        false
                    }
                } ?: false
            }
        }
        if (!coverSaved) {
            rollbackEmbeddedMetadata()
            return EditableMetadataWriteTransaction(LocalMediaMetadataWriteOutcome.FAILED)
        }
        if (restorePropertiesAfterCover && !saveEditableProperties(context, sourceUri, resolved.file, metadataSnapshot.updatedProperties)) {
            rollbackEmbeddedMetadata()
            return EditableMetadataWriteTransaction(LocalMediaMetadataWriteOutcome.FAILED)
        }

        val readbackOutcome = verifyEditableMetadataReadback(
            context = context,
            song = song,
            sourceUri = sourceUri,
            resolved = resolved,
            metadataSnapshot = metadataSnapshot
        )
        if (readbackOutcome != LocalMediaMetadataWriteOutcome.SUCCESS) {
            logEditableMetadataFailure(
                "readback",
                sourceUri,
                IllegalStateException("required metadata readback mismatch")
            )
            rollbackEmbeddedMetadata()
            return EditableMetadataWriteTransaction(readbackOutcome)
        }

        if (metadataSnapshot.picturePlan !is EditableCoverWritePlan.Unchanged) {
            coverCache.invalidateLocalCoverLookupCache(context, sourceUri, resolved)
        }
        return EditableMetadataWriteTransaction(
            outcome = LocalMediaMetadataWriteOutcome.SUCCESS,
            rollback = ::rollbackEmbeddedMetadata
        )
    }

    internal fun writeEditableMetadataThroughStagedContentCopy(
        context: Context,
        song: SongItem,
        sourceUri: Uri,
        coverReference: String?,
        writeCover: Boolean,
        writeLyrics: Boolean,
        fallbackOutcome: LocalMediaMetadataWriteOutcome,
        embeddedPropertyMapOverride: PropertyMap? = null,
        requiredEmbeddedPropertyKeys: Set<String> = emptySet(),
        companionTransaction: LocalMediaCompanionTransaction? = null,
        embeddedPropertyPlanFactory: ((PropertyMap) -> EmbeddedMetadataPropertyPlan)? = null,
        writeSongInfo: Boolean = true
    ): EditableMetadataWriteTransaction {
        val startedAtMs = SystemClock.elapsedRealtime()
        val stagingDirectory = LocalMediaMetadataRecoveryStore.stagingDirectory(context)
        if (!stagingDirectory.exists() && !stagingDirectory.mkdirs()) {
            NPLogger.w(LOCAL_MEDIA_TAG, "create staged metadata directory failed")
            return EditableMetadataWriteTransaction(fallbackOutcome)
        }
        val extension = resolveEditableMediaExtension(song, sourceUri)
        val backup = runCatching {
            File.createTempFile("metadata-source-", ".${extension}", stagingDirectory)
        }.onFailure { error ->
            logEditableMetadataFailure("staged_backup_create", sourceUri, error)
        }.getOrNull() ?: return EditableMetadataWriteTransaction(fallbackOutcome)
        val updated = runCatching {
            File.createTempFile("metadata-updated-", ".${extension}", stagingDirectory)
        }.onFailure { error ->
            logEditableMetadataFailure("staged_update_create", sourceUri, error)
        }.getOrNull() ?: run {
            backup.delete()
            return EditableMetadataWriteTransaction(fallbackOutcome)
        }
        var recoveryRecord: LocalMetadataRecoveryRecord? = null
        var transactionReturned = false
        try {
            val sourceInfo = queryContentInfo(context, sourceUri)
            val sourceFile = directFilePath(sourceUri)?.let(::File)?.takeIf(File::isFile)
            val copied = copySourceToBackup(context, sourceUri, sourceFile, sourceInfo, backup)
            if (!copied) {
                NPLogger.w(
                    LOCAL_MEDIA_TAG,
                    "暂存元数据写入源音频为空或不可读: " +
                        "stage=staged_copy, uri=$sourceUri"
                )
                return EditableMetadataWriteTransaction(fallbackOutcome)
            }
            FileInputStream(backup).use { input ->
                FileOutputStream(updated).use { output ->
                    input.copyTo(output, LOCAL_METADATA_IO_BUFFER_BYTES)
                    output.fd.sync()
                }
            }
            companionTransaction?.let { group ->
                recoveryRecord = group.initialize(backup, updated, sourceFile?.lastModified()
                    ?.takeIf { it > 0L } ?: sourceInfo.lastModifiedMs?.takeIf { it > 0L })
            }
            val stagedOutcome = writeStagedTags(
                context, song, updated, coverReference, writeCover, writeLyrics,
                embeddedPropertyMapOverride, requiredEmbeddedPropertyKeys, embeddedPropertyPlanFactory, writeSongInfo
            )
            if (stagedOutcome != LocalMediaMetadataWriteOutcome.SUCCESS) {
                NPLogger.w(
                    LOCAL_MEDIA_TAG,
                    "暂存 TagLib 回写未确认，保留原音频并等待重试: " +
                        "stage=staged_taglib, uri=$sourceUri, outcome=$stagedOutcome"
                )
                return EditableMetadataWriteTransaction(
                    if (stagedOutcome == LocalMediaMetadataWriteOutcome.UNSUPPORTED_EMBEDDED_COVER) {
                        stagedOutcome
                    } else {
                        fallbackOutcome
                    }
                )
            }
            val preparedRecord = companionTransaction?.record ?: LocalMediaMetadataRecoveryStore.begin(
                context = context,
                targetReference = sourceUri.toString(),
                backupFile = backup,
                updatedFile = updated,
                originalLastModifiedMs = sourceFile?.lastModified()
                    ?.takeIf { it > 0L }
                    ?: sourceInfo.lastModifiedMs?.takeIf { it > 0L }
            )
            recoveryRecord = preparedRecord
            return replaceStagedAudio(
                context, sourceUri, updated, writeCover, fallbackOutcome, companionTransaction, preparedRecord, startedAtMs,
                { recoveryRecord = it },
                { transactionReturned = true }
            )
        } catch (error: CancellationException) {
            recoveryRecord?.let { record ->
                if (!(companionTransaction?.rollback()
                        ?: LocalMediaMetadataRecoveryStore.rollback(context, record))) {
                    NPLogger.e(LOCAL_MEDIA_TAG, "元信息取消后原音频恢复未确认: $sourceUri")
                }
            }
            throw error
        } catch (error: Exception) {
            logEditableMetadataFailure("staged_copy", sourceUri, error)
            recoveryRecord?.let { record ->
                if (!(companionTransaction?.rollback()
                        ?: LocalMediaMetadataRecoveryStore.rollback(context, record))) {
                    NPLogger.e(LOCAL_MEDIA_TAG, "元信息异常后原音频恢复未确认: $sourceUri")
                }
            }
            return EditableMetadataWriteTransaction(fallbackOutcome)
        } finally {
            val journalRetained = recoveryRecord?.journalFile?.exists() == true
            if (!transactionReturned && !journalRetained) {
                if (backup.exists() && !backup.delete()) {
                    NPLogger.w(LOCAL_MEDIA_TAG, "delete staged metadata backup failed: ${backup.name}")
                }
                if (updated.exists() && !updated.delete()) {
                    NPLogger.w(LOCAL_MEDIA_TAG, "delete staged metadata update failed: ${updated.name}")
                }
            }
        }
    }

    private fun readEditableMetadataSnapshot(
        context: Context,
        song: SongItem,
        sourceUri: Uri,
        resolved: ResolvedInspectableLocalMedia,
        coverReference: String?,
        writeCover: Boolean,
        writeLyrics: Boolean,
        embeddedPropertyMapOverride: PropertyMap?,
        requiredEmbeddedPropertyKeys: Set<String>,
        writeSongInfo: Boolean
    ): EditableMetadataSnapshot? {
        return openTagLibDescriptor(
            context = context,
            uri = sourceUri,
            file = resolved.file
        )?.use { target ->
            val existing = loadTagLibPropertyMap(target)
                ?: return@use null
            val lyrics = if (writeLyrics) {
                song.matchedLyric ?: song.originalLyric
            } else {
                null
            }
            val translatedLyrics = if (writeLyrics) {
                song.matchedTranslatedLyric ?: song.originalTranslatedLyric
            } else {
                null
            }
            val romanizedLyrics = if (writeLyrics) {
                song.matchedRomanizedLyric ?: song.originalRomanizedLyric
            } else {
                null
            }
            val updated = embeddedPropertyMapOverride?.let(::copyEditablePropertyMap)
                ?: applyEditableMetadataImpl(
                    propertyMap = existing,
                    title = song.displayName().takeIf { writeSongInfo },
                    artist = song.displayArtist().takeIf { writeSongInfo },
                    lyrics = lyrics,
                    translatedLyrics = translatedLyrics,
                    romanizedLyrics = romanizedLyrics,
                    audioExtension = resolved.fileExtension,
                    writeLyrics = writeLyrics,
                    sourceStableKey = editableMetadataSourceStableKey(song)
                )
            normalizeWritableComments(updated)
            val picturePlan = buildEditableCoverWritePlan(
                context = context,
                descriptor = target,
                coverReference = coverReference,
                writeCover = writeCover,
                audioExtension = resolved.fileExtension
            )
            EditableMetadataSnapshot(
                existingProperties = existing,
                updatedProperties = updated,
                picturePlan = picturePlan,
                expectedStandardLyrics = mergeLyricsForExternalPlayers(lyrics, translatedLyrics),
                sourceStableKey = editableMetadataSourceStableKey(song),
                writesLyrics = writeLyrics,
                clearsMissingLyrics = writeLyrics,
                requiredEmbeddedPropertyKeys = requiredEmbeddedPropertyKeys,
                writesSongInfo = writeSongInfo
            )
        }
    }

    private fun restoreEditableMetadata(
        context: Context,
        sourceUri: Uri,
        resolved: ResolvedInspectableLocalMedia,
        metadataSnapshot: EditableMetadataSnapshot
    ) {
        val restored = openWritableTagLibDescriptor(
            context = context,
            uri = sourceUri,
            file = resolved.file
        )?.use { target ->
            val propertiesRestored = runCatching {
                TagLib.savePropertyMap(
                    target.dup().detachFd(),
                    metadataSnapshot.existingProperties
                )
                true
            }.getOrElse { error ->
                logEditableMetadataFailure("rollback_properties", sourceUri, error)
                false
            }
            val picturesRestored = when (val picturePlan = metadataSnapshot.picturePlan) {
                is EditableCoverWritePlan.Update -> runCatching {
                    TagLib.savePictures(
                        target.dup().detachFd(),
                        picturePlan.originalPictures
                    )
                    true
                }.getOrElse { error ->
                    logEditableMetadataFailure("rollback_cover", sourceUri, error)
                    false
                }
                else -> true
            }
            propertiesRestored && picturesRestored
        } == true
        if (!restored) {
            NPLogger.e(LOCAL_MEDIA_TAG, "rollback local embedded metadata was not confirmed: $sourceUri")
        }
    }

    private fun copySourceToBackup(
        context: Context,
        sourceUri: Uri,
        sourceFile: File?,
        sourceInfo: QueriedContentInfo,
        backup: File
    ): Boolean {
        val sourceExpectedBytes = sourceInfo.sizeBytes ?: sourceFile?.length()
        val sourceInput = sourceFile?.inputStream()
            ?: context.contentResolver.openInputStream(sourceUri)
        return sourceInput?.use { input ->
            FileOutputStream(backup).use { output ->
                val copiedBytes = input.copyTo(output, LOCAL_METADATA_IO_BUFFER_BYTES)
                output.fd.sync()
                if (copiedBytes <= 0L) {
                    throw IOException("staged source copy is empty")
                }
                if (sourceExpectedBytes != null &&
                    sourceExpectedBytes > 0L &&
                    copiedBytes < sourceExpectedBytes
                ) {
                    throw IOException(
                        "staged source copy is truncated: $copiedBytes/$sourceExpectedBytes"
                    )
                }
            }
            backup.length() > 0L
        } ?: false
    }

    private fun writeStagedTags(
        context: Context,
        song: SongItem,
        updated: File,
        coverReference: String?,
        writeCover: Boolean,
        writeLyrics: Boolean,
        embeddedPropertyMapOverride: PropertyMap?,
        requiredEmbeddedPropertyKeys: Set<String>,
        embeddedPropertyPlanFactory: ((PropertyMap) -> EmbeddedMetadataPropertyPlan)?,
        writeSongInfo: Boolean
    ): LocalMediaMetadataWriteOutcome {
        val stagedSong = song.copy(
            mediaUri = Uri.fromFile(updated).toString(),
            localFilePath = updated.absolutePath,
            localFileName = updated.name
        )
        val propertyPlan = embeddedPropertyPlanFactory?.let { factory ->
            val existing = ParcelFileDescriptor.open(updated, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
                loadTagLibPropertyMap(descriptor)
            } ?: throw IOException("staged property plan: TagLib metadata unavailable")
            factory(existing)
        }
        return writeEditableMetadataDirect(
            context = context,
            song = stagedSong,
            sourceUri = Uri.fromFile(updated),
            coverReference = coverReference,
            writeCover = writeCover,
            writeLyrics = writeLyrics,
            embeddedPropertyMapOverride = propertyPlan?.properties ?: embeddedPropertyMapOverride,
            requiredEmbeddedPropertyKeys = propertyPlan?.requiredKeys ?: requiredEmbeddedPropertyKeys,
            writeSongInfo = writeSongInfo
        )
    }

    private fun replaceStagedAudio(
        context: Context,
        sourceUri: Uri,
        updated: File,
        writeCover: Boolean,
        fallbackOutcome: LocalMediaMetadataWriteOutcome,
        companionTransaction: LocalMediaCompanionTransaction?,
        preparedRecord: LocalMetadataRecoveryRecord,
        startedAtMs: Long,
        onRecoveryRecord: (LocalMetadataRecoveryRecord) -> Unit,
        onTransactionReturned: () -> Unit
    ): EditableMetadataWriteTransaction {
        val replaceStartedAtMs = SystemClock.elapsedRealtime()
        var activeRecord = companionTransaction?.prepareUpdatedAudio()
            ?: LocalMediaMetadataRecoveryStore.markReplacing(preparedRecord)
        onRecoveryRecord(activeRecord)
        if (!LocalMediaMetadataRecoveryStore.replaceTargetFromFile(
                context = context,
                targetReference = sourceUri.toString(),
                source = updated,
                lastModifiedMs = activeRecord.originalLastModifiedMs,
                recoveryRecord = activeRecord
            ) || !retryEditableMetadataReadbackImpl(sourceUri.scheme) {
                LocalMediaMetadataRecoveryStore.targetMatches(
                    context = context,
                    targetReference = sourceUri.toString(),
                    expectedSha256 = activeRecord.updatedSha256
                )
            }
        ) {
            if (!(companionTransaction?.rollback()
                    ?: LocalMediaMetadataRecoveryStore.rollback(context, activeRecord))) {
                NPLogger.e(LOCAL_MEDIA_TAG, "元信息替换失败且原音频恢复未确认: $sourceUri")
            }
            return EditableMetadataWriteTransaction(fallbackOutcome)
        }
        activeRecord = companionTransaction?.audioVerified()
            ?: LocalMediaMetadataRecoveryStore.markTargetVerified(activeRecord)
        onRecoveryRecord(activeRecord)
        if (writeCover) {
            val resolvedSource = runCatching {
                resolveInspectableLocalMedia(
                    context = context,
                    uri = sourceUri,
                    allowDescriptorFallback = true
                )
            }.getOrNull()
            coverCache.invalidateLocalCoverLookupCache(
                context = context,
                uri = sourceUri,
                resolved = resolvedSource
            )
        }
        val elapsedMs = SystemClock.elapsedRealtime() - startedAtMs
        val replaceElapsedMs = SystemClock.elapsedRealtime() - replaceStartedAtMs
        val message = "staged metadata write completed for $sourceUri: " +
            "copyAndTagLibMs=${replaceStartedAtMs - startedAtMs}, " +
            "replaceMs=$replaceElapsedMs, totalMs=$elapsedMs"
        if (elapsedMs >= EDITABLE_METADATA_WRITE_BUDGET_MS) {
            NPLogger.w(LOCAL_MEDIA_TAG, "$message, overBudget=true")
        } else {
            NPLogger.d(LOCAL_MEDIA_TAG, "$message, overBudget=false")
        }
        val verifiedRecord = activeRecord
        onTransactionReturned()
        return EditableMetadataWriteTransaction(
            outcome = LocalMediaMetadataWriteOutcome.SUCCESS,
            rollback = {
                if (!(companionTransaction?.rollback() ?: LocalMediaMetadataRecoveryStore.rollback(context, verifiedRecord))) {
                    NPLogger.e(LOCAL_MEDIA_TAG, "回滚完整音频备份失败，恢复凭据已保留: $sourceUri")
                }
            },
            commit = { companionTransaction?.commit() ?: LocalMediaMetadataRecoveryStore.complete(verifiedRecord) }
        )
    }

    private fun saveEditableProperties(
        context: Context,
        sourceUri: Uri,
        file: File?,
        properties: PropertyMap
    ): Boolean {
        return openWritableTagLibDescriptor(
            context = context,
            uri = sourceUri,
            file = file
        )?.use { target ->
            runCatching {
                TagLib.savePropertyMap(target.dup().detachFd(), properties)
            }.getOrElse { error ->
                logEditableMetadataFailure("property_write", sourceUri, error)
                false
            }
        } ?: false
    }
}
