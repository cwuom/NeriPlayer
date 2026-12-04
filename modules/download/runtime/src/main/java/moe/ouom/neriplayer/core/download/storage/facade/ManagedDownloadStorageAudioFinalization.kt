package moe.ouom.neriplayer.core.download.storage.facade

import android.content.Context
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.*
import moe.ouom.neriplayer.core.download.FinalizedPendingAudioPromotion
import moe.ouom.neriplayer.core.download.SnapshotEntryBucket
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.policy.publication.isFinalizedDownloadedMetadata
import moe.ouom.neriplayer.core.download.storage.MANAGED_DOWNLOAD_STORAGE_TAG as TAG
import moe.ouom.neriplayer.core.download.storage.operation.*
import moe.ouom.neriplayer.core.download.storage.operation.ManagedDownloadStorageDirectoryAccess
import moe.ouom.neriplayer.core.download.storage.operation.content.*
import moe.ouom.neriplayer.core.download.storage.operation.content.ManagedDownloadStorageAudioPromotion
import moe.ouom.neriplayer.core.download.storage.operation.content.ManagedDownloadStorageCoreMetadata
import moe.ouom.neriplayer.core.download.storage.operation.content.ManagedDownloadStorageMetadata
import moe.ouom.neriplayer.core.download.storage.operation.content.ManagedDownloadStoragePublicationReceipt
import moe.ouom.neriplayer.core.download.storage.operation.content.ManagedDownloadStorageTreeAudioPromotion
import moe.ouom.neriplayer.core.download.storage.operation.content.buildPendingAudioWriteName
import moe.ouom.neriplayer.core.download.storage.operation.content.demotePublishedFileAudio
import moe.ouom.neriplayer.core.download.storage.operation.content.parseDownloadedAudioMetadataJson
import moe.ouom.neriplayer.core.download.storage.operation.content.readTextInternal
import moe.ouom.neriplayer.core.download.storage.operation.content.toStoredEntry
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.*
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageSnapshotPublication
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageTemporaryRoot
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageTerminalCleanup
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.completeTerminalTemporaryWriteFinalization
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.prepareTerminalTemporaryWriteFinalization
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.recordTerminalTemporaryWriteCleanup
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.terminalTemporaryWriteCleanupTargetsForFinalization
import moe.ouom.neriplayer.core.download.storage.recovery.*
import moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadRootHandle as RootHandle

internal class ManagedDownloadStorageAudioFinalization(
    private val audioPromotion: ManagedDownloadStorageAudioPromotion,
    private val coreMetadata: ManagedDownloadStorageCoreMetadata,
    private val directoryAccess: ManagedDownloadStorageDirectoryAccess,
    private val metadata: ManagedDownloadStorageMetadata,
    private val publicationReceipt: ManagedDownloadStoragePublicationReceipt,
    private val snapshotPublication: ManagedDownloadStorageSnapshotPublication,
    private val temporaryRoot: ManagedDownloadStorageTemporaryRoot,
    private val terminalCleanup: ManagedDownloadStorageTerminalCleanup,
    private val treeAudioPromotion: ManagedDownloadStorageTreeAudioPromotion
) {
    internal suspend fun promoteFinalizedPendingAudio(
        context: Context,
        audio: StoredEntry
    ): FinalizedPendingAudioPromotion? = promoteFinalizedPendingAudioImpl(context, audio)

    internal suspend fun promoteCoreCommittedPendingAudio(
        context: Context,
        audio: StoredEntry,
        directoryUri: String? = null,
        promotePendingMetadata: Boolean = false,
        useDefaultRootWhenDirectoryUriMissing: Boolean = false
    ): StoredEntry? = promoteCoreCommittedPendingAudioImpl(context, audio, directoryUri, promotePendingMetadata, useDefaultRootWhenDirectoryUriMissing)

    internal suspend fun demotePublishedAudioForFinalization(
        context: Context,
        audio: StoredEntry,
        expectedMetadataFinalized: Boolean?
    ): StoredEntry? = demotePublishedAudioForFinalizationImpl(context, audio, expectedMetadataFinalized)

    internal suspend fun promoteFinalizedPendingAudioImpl(
        context: Context,
        audio: StoredEntry
    ): FinalizedPendingAudioPromotion? = withContext(Dispatchers.IO) {
        val metadataEntry = metadata.findMetadataForAudioBlocking(context, audio) ?: return@withContext null
        val rawMetadata = readTextInternal(context, metadataEntry.reference)
            ?: return@withContext null
        val metadata = rawMetadata
            .let(::parseDownloadedAudioMetadataJson)
            ?: return@withContext null
        if (!isFinalizedDownloadedMetadata(metadata)) {
            NPLogger.w(
                TAG,
                "拒绝提升未完成元信息收尾的 pending 音频: ${audio.logicalName}"
            )
            return@withContext null
        }
        val root = directoryAccess.resolveRootBlocking(context)
        if (!audio.isPendingAudioWrite) {
            publicationReceipt.sealAudioPublicationReceipt(context, root, audio)
            val terminalTemporaryWriteTargets =
                terminalTemporaryWriteCleanupTargetsForFinalization(
                    pendingAudio = audio,
                    metadata = metadata
                )
            val recordedTerminalCleanup = recordTerminalTemporaryWriteCleanup(
                context = context,
                root = root,
                targets = terminalTemporaryWriteTargets
            )
            if (!recordedTerminalCleanup) {
                NPLogger.w(
                    TAG,
                    "已发布音频未能持久化临时写入清理记录，拒绝重复最终发布: " +
                        "audio=${audio.logicalName}"
                )
                return@withContext null
            }
            return@withContext FinalizedPendingAudioPromotion(
                audio = audio,
                terminalTemporaryWriteCleanupRecorded = true
            )
        }
        val preparedMetadata = terminalCleanup.ensureTerminalTemporaryWriteFinalizationIdentity(
            context = context,
            root = root,
            metadataEntry = metadataEntry,
            metadata = metadata,
            rawMetadata = rawMetadata
        ) ?: run {
            NPLogger.w(
                TAG,
                "下载最终发布前未能持久化可验证身份，保留 pending 证据: " +
                    "audio=${audio.logicalName}"
            )
            return@withContext null
        }
        val terminalTemporaryWriteTargets =
            terminalTemporaryWriteCleanupTargetsForFinalization(
                pendingAudio = audio,
                metadata = preparedMetadata
            )
        val preparation = prepareTerminalTemporaryWriteFinalization(
            context = context,
            root = root,
            pendingAudio = audio,
            metadata = preparedMetadata,
            targets = terminalTemporaryWriteTargets
        ) ?: run {
            NPLogger.w(
                TAG,
                "下载最终发布前未能持久化临时写入准备记录，保留 pending 证据: " +
                    "audio=${audio.logicalName}"
            )
            return@withContext null
        }
        val promoted = audioPromotion.promotePendingAudio(
            context = context,
            root = root,
            audio = audio
        )
        if (promoted != null && !snapshotPublication.updateSnapshotCacheAfterStoredEntryWrite(
                context,
                promoted,
                SnapshotEntryBucket.AUDIO
            )
        ) {
            snapshotPublication.invalidateSnapshotCache(context)
        }
        promoted?.let { finalizedAudio ->
            publicationReceipt.sealAudioPublicationReceipt(context, root, finalizedAudio)
            val recordedTerminalCleanup = completeTerminalTemporaryWriteFinalization(
                context = context,
                preparation = preparation
            )
            if (!recordedTerminalCleanup) {
                NPLogger.w(
                    TAG,
                    "下载音频已发布但临时写入清理仍处于准备态，等待恢复重试: " +
                        "audio=${audio.logicalName}"
                )
            }
            FinalizedPendingAudioPromotion(
                audio = finalizedAudio,
                terminalTemporaryWriteCleanupRecorded = recordedTerminalCleanup
            )
        }
    }

    internal suspend fun promoteCoreCommittedPendingAudioImpl(
        context: Context,
        audio: StoredEntry,
        directoryUri: String? = null,
        promotePendingMetadata: Boolean = false,
        useDefaultRootWhenDirectoryUriMissing: Boolean = false
    ): StoredEntry? = withContext(Dispatchers.IO) {
        if (!audio.isPendingAudioWrite) return@withContext audio
        val root = directoryAccess.resolveRootForOperation(
            context = context,
            directoryUri = directoryUri,
            useDefaultRootWhenDirectoryUriMissing = useDefaultRootWhenDirectoryUriMissing,
            unavailableMessage = "迁移前提升 pending 音频的目录不可用"
        ) ?: return@withContext null
        val metadataEntry = if (promotePendingMetadata) {
            val pendingLookup = metadata.findPendingMetadataForAudioBlocking(
                context = context,
                root = root,
                audio = audio
            )
            if (pendingLookup.entry != null || !pendingLookup.complete) {
                pendingLookup.entry
            } else {
                metadata.findMetadataForAudioBlocking(
                    context = context,
                    audio = audio,
                    rootOverride = root
                )
            }
        } else {
            metadata.findMetadataForAudioBlocking(
                context = context,
                audio = audio,
                rootOverride = root
            )
        } ?: return@withContext null
        val rawMetadata = readTextInternal(context, metadataEntry.reference)
            ?: return@withContext null
        val metadata = rawMetadata
            .let(::parseDownloadedAudioMetadataJson)
            ?: return@withContext null
        if (!isDurableCoreMetadata(metadata)) {
            return@withContext null
        }
        val finalAudioName = if (promotePendingMetadata) {
            coreMetadata.resolvePendingCorePromotionFinalName(
                context = context,
                root = root,
                audio = audio,
                metadataEntry = metadataEntry,
                metadata = metadata
            ) ?: run {
                NPLogger.w(
                    TAG,
                    "迁移前无法安全解析 pending 音频最终名称，保留凭据: " +
                        "audio=${audio.logicalName}"
                )
                return@withContext null
            }
        } else {
            audio.logicalName
        }
        if (
            promotePendingMetadata &&
                !coreMetadata.promotePendingCoreMetadata(
                    context = context,
                    root = root,
                    audio = audio,
                    metadataEntry = metadataEntry,
                    rawMetadata = rawMetadata,
                    metadata = metadata,
                    finalAudioName = finalAudioName
                )
        ) {
            NPLogger.w(
                TAG,
                "迁移前 core metadata 未能提升到正式名称，保留 pending 凭据: " +
                    "audio=${audio.logicalName}"
            )
            return@withContext null
        }
        val promoted = audioPromotion.promotePendingAudio(
            context = context,
            root = root,
            audio = audio,
            finalAudioName = finalAudioName
        ) ?: return@withContext null
        if (promoted.isPendingAudioWrite) {
            return@withContext null
        }
        publicationReceipt.sealAudioPublicationReceipt(context, root, promoted)
        if (promotePendingMetadata) {
            coreMetadata.cleanupPendingCoreMetadataAfterAudioPromotion(
                context = context,
                root = root,
                audio = audio,
                metadataEntry = metadataEntry
            )
        }
        if (!snapshotPublication.updateSnapshotCacheAfterStoredEntryWrite(
                context = context,
                promoted,
                SnapshotEntryBucket.AUDIO
            )
        ) {
            snapshotPublication.invalidateSnapshotCache(context)
        }
        promoted
    }

    internal suspend fun demotePublishedAudioForFinalizationImpl(
        context: Context,
        audio: StoredEntry,
        expectedMetadataFinalized: Boolean?
    ): StoredEntry? = withContext(Dispatchers.IO) {
        if (audio.isPendingAudioWrite) {
            return@withContext audio
        }
        val metadataEntry = metadata.findMetadataForAudioBlocking(context, audio) ?: return@withContext null
        val metadata = readTextInternal(context, metadataEntry.reference)
            ?.let(::parseDownloadedAudioMetadataJson)
            ?: return@withContext null
        if (metadata.downloadFinalized != expectedMetadataFinalized) {
            NPLogger.d(
                TAG,
                "跳过已变更状态的已发布音频回退: " +
                    "file=${audio.name}, expected=$expectedMetadataFinalized, " +
                    "actual=${metadata.downloadFinalized}"
            )
            return@withContext null
        }
        val pendingName = buildPendingAudioWriteName(audio.logicalName)
        val demoted = when (val root = directoryAccess.resolveRootBlocking(context)) {
            is RootHandle.FileRoot -> {
                val temporaryRoot = temporaryRoot.resolveTemporaryRoot(
                    context = context,
                    root = root,
                    create = true
                ) as? RootHandle.FileRoot
                    ?: throw IOException("无法准备下载 .tmp 目录")
                demotePublishedFileAudio(
                    root = root.dir,
                    publishedName = audio.name,
                    pendingName = pendingName,
                    pendingRoot = temporaryRoot.dir
                )?.toStoredEntry()
            }

            is RootHandle.TreeRoot -> {
                val temporaryRoot = temporaryRoot.resolveTemporaryRoot(
                    context = context,
                    root = root,
                    create = true
                ) as? RootHandle.TreeRoot
                    ?: throw IOException("无法准备下载 .tmp 目录")
                treeAudioPromotion.demotePublishedTreeAudioToTemporary(
                    context = context,
                    root = root,
                    audio = audio,
                    pendingName = pendingName,
                    temporaryRoot = temporaryRoot
                )
            }
        }
        if (demoted != null) {
            // pending 项不能增量写入可见目录快照，强制下次读取重新枚举
            snapshotPublication.invalidateSnapshotCache(context)
        }
        demoted
    }
}
