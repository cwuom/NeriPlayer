package moe.ouom.neriplayer.core.download.storage.facade

import moe.ouom.neriplayer.core.download.storage.METADATA_SUFFIX
import android.content.Context
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.*
import moe.ouom.neriplayer.core.download.ManagedDownloadStartupRecovery
import moe.ouom.neriplayer.core.download.StartupRecoveryResult
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.cleanup.ManagedDownloadParsedMetadataEntry
import moe.ouom.neriplayer.core.download.cleanup.ManagedDownloadUnfinalizedCleanupPlanner
import moe.ouom.neriplayer.core.download.pendingAudioWriteNames
import moe.ouom.neriplayer.core.download.storage.MANAGED_DOWNLOAD_STORAGE_TAG as TAG
import moe.ouom.neriplayer.core.download.storage.PENDING_AUDIO_WRITE_MARKER
import moe.ouom.neriplayer.core.download.storage.metadata.withoutLyricContents
import moe.ouom.neriplayer.core.download.storage.operation.*
import moe.ouom.neriplayer.core.download.storage.operation.ManagedDownloadStorageDirectoryAccess
import moe.ouom.neriplayer.core.download.storage.operation.content.*
import moe.ouom.neriplayer.core.download.storage.operation.content.ManagedDownloadStorageDeletion
import moe.ouom.neriplayer.core.download.storage.operation.content.parseDownloadedAudioMetadata
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.*
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageTemporaryRoot
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageTerminalCleanup
import moe.ouom.neriplayer.core.download.storage.recovery.*
import moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadRootUnavailableException
import moe.ouom.neriplayer.core.download.storage.snapshot.ManagedDownloadSnapshotCacheStore
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeDirectories
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeNaming
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.stableKey

internal class ManagedDownloadStorageArtifactRecovery(
    private val startupRecovery: ManagedDownloadStartupRecovery,
    private val treeDirectories: ManagedDownloadTreeDirectories,
    private val deletion: ManagedDownloadStorageDeletion,
    private val directoryAccess: ManagedDownloadStorageDirectoryAccess,
    private val temporaryRoot: ManagedDownloadStorageTemporaryRoot,
    private val terminalCleanup: ManagedDownloadStorageTerminalCleanup,
    private val snapshotCacheStore: ManagedDownloadSnapshotCacheStore
) {
    internal fun consumeStartupRecoveryResult(): StartupRecoveryResult = startupRecovery.consume()

    internal suspend fun reconcilePendingArtifactsAfterStorageMutation(
        context: Context
    ): StartupRecoveryResult = reconcilePendingArtifactsAfterStorageMutationImpl(context)

    internal fun cleanupUnfinalizedDownloadArtifacts(context: Context): StartupRecoveryResult {
        return cleanupUnfinalizedDownloadArtifactsImpl(context)
    }

    internal suspend fun reconcilePendingArtifactsAfterStorageMutationImpl(
        context: Context
    ): StartupRecoveryResult = withContext(Dispatchers.IO) {
        val pending = cleanupPendingAudioWrites(context)
        val unfinalized = cleanupUnfinalizedDownloadArtifacts(context)
        val terminal = terminalCleanup.cleanupPersistedTerminalTemporaryWriteArtifacts(context)
        StartupRecoveryResult(
            cleanedCount = pending.cleanedCount +
                unfinalized.cleanedCount +
                terminal.cleanedCount,
            failedCount = pending.failedCount +
                unfinalized.failedCount +
                terminal.failedCount,
            externalSignalRequiredCount = pending.externalSignalRequiredCount +
                unfinalized.externalSignalRequiredCount +
                terminal.externalSignalRequiredCount,
            protectedCount = pending.protectedCount +
                unfinalized.protectedCount +
                terminal.protectedCount,
            protectedReferences = pending.protectedReferences +
                unfinalized.protectedReferences +
                terminal.protectedReferences
        )
    }

    internal fun cleanupUnfinalizedDownloadArtifactsImpl(context: Context): StartupRecoveryResult {
        return try {
            val root = directoryAccess.resolveRootBlocking(context)
            val refresh = treeDirectories.refreshManagedMigrationEntries(context, root)
            if (!refresh.isComplete) {
                NPLogger.w(TAG, "下载目录枚举不完整，跳过未完成半成品清理")
                return StartupRecoveryResult(failedCount = 1)
            }
            val temporary = temporaryRoot.readTemporaryDirectoryEntries(
                context = context,
                root = root,
                forceRefresh = true,
                rootAlreadyRefreshed = true
            )
            if (!temporary.isComplete) {
                NPLogger.w(TAG, "下载 .tmp 目录枚举不完整，跳过未完成半成品清理")
                return StartupRecoveryResult(failedCount = 1)
            }
            val rootEntries = (refresh.rootEntries + temporary.entries)
                .filterNot(StoredEntry::isDirectory)
            val referencesToDelete = planUnfinalizedCleanup(
                context = context,
                rootEntries = rootEntries,
                managedSidecarReferences = refresh.coverEntries
                    .plus(refresh.lyricEntries)
                    .mapTo(linkedSetOf(), StoredEntry::reference),
                saved = snapshotCacheStore.readSavedSnapshot(context, rootKeyForResolvedRoot(root))
            )
            if (referencesToDelete.isEmpty()) {
                StartupRecoveryResult()
            } else {
                var cleanedCount = 0
                var failedCount = 0
                referencesToDelete.forEach { reference ->
                    val deleted = deletion.deleteInternal(
                        context = context,
                        reference = reference,
                        trustedReferences = referencesToDelete.toSet(),
                        invalidateSnapshot = false
                    )
                    if (deleted) {
                        cleanedCount++
                    } else {
                        failedCount++
                    }
                }
                if (cleanedCount > 0 || failedCount > 0) {
                    NPLogger.d(TAG, "清理未完成下载半成品完成: cleaned=$cleanedCount, failed=$failedCount")
                }
                StartupRecoveryResult(
                    cleanedCount = cleanedCount,
                    failedCount = failedCount
                )
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: SecurityException) {
            throw error
        } catch (error: ManagedDownloadRootUnavailableException) {
            throw error
        } catch (error: Exception) {
            NPLogger.w(TAG, "清理未完成下载半成品失败: ${error.javaClass.simpleName}")
            StartupRecoveryResult(failedCount = 1)
        }
    }

    private fun planUnfinalizedCleanup(
        context: Context,
        rootEntries: List<StoredEntry>,
        managedSidecarReferences: Set<String>,
        saved: DownloadLibrarySnapshot?
    ): Set<String> {
        fun read(entry: StoredEntry): ManagedDownloadParsedMetadataEntry? =
            parseDownloadedAudioMetadata(context, entry)
                ?.let { ManagedDownloadParsedMetadataEntry(entry, it.withoutLyricContents()) }

        fun plan(metadataEntries: List<ManagedDownloadParsedMetadataEntry>): Set<String> =
            ManagedDownloadUnfinalizedCleanupPlanner.planReferencesToDelete(
                rootEntries = rootEntries,
                parsedMetadataEntries = metadataEntries,
                managedSidecarReferences = managedSidecarReferences
            )

        val metadataFiles = rootEntries.filter { ManagedDownloadTreeNaming.isMetadataName(it.name) }
        val savedMetadataEntries = unchangedFinalizedMetadata(rootEntries, saved)
        val savedReferences = savedMetadataEntries.mapTo(hashSetOf()) { it.entry.reference }
        val readMetadataEntries = metadataFiles
            .filter { it.reference !in savedReferences }
            .mapNotNull(::read)
        val planned = plan(savedMetadataEntries + readMetadataEntries)
        if (planned.none(managedSidecarReferences::contains)) return planned
        // 封面和歌词可能还有别的歌在用，删了就找不回来，要以现读到的为准，不能只信存下的索引
        val currentMetadataEntries = savedMetadataEntries.mapNotNull { read(it.entry) } + readMetadataEntries
        // 有信息文件读不出来，就不知道它在用哪些封面和歌词，这次先都留着
        if (currentMetadataEntries.size < metadataFiles.size) return planned - managedSidecarReferences
        return plan(currentMetadataEntries)
    }

    internal fun cleanupPendingAudioWrites(context: Context): StartupRecoveryResult {
        return try {
            val root = directoryAccess.resolveRootBlocking(context)
            val refresh = treeDirectories.refreshRootEntries(context, root)
            if (!refresh.isComplete) {
                NPLogger.w(TAG, "下载目录枚举不完整，跳过待提交音频清理")
                return StartupRecoveryResult(failedCount = 1)
            }
            val temporary = temporaryRoot.readTemporaryDirectoryEntries(
                context = context,
                root = root,
                forceRefresh = true,
                rootAlreadyRefreshed = true
            )
            if (!temporary.isComplete) {
                NPLogger.w(TAG, "下载 .tmp 目录枚举不完整，跳过待提交音频清理")
                return StartupRecoveryResult(failedCount = 1)
            }
            val rootEntries = (refresh.entries + temporary.entries)
                .filterNot(StoredEntry::isDirectory)
            val metadataNames = rootEntries.mapTo(linkedSetOf(), StoredEntry::name)
            val pendingEntries = rootEntries.filter { entry ->
                entry.isPendingAudioWrite ||
                    entry.name.contains(PENDING_AUDIO_WRITE_MARKER)
            }
            val unresolvedEntries = pendingEntries.filterNot { entry ->
                val logicalName = pendingAudioWriteNames.logicalAudioName(entry.name)
                metadataNames.any { candidate ->
                    candidate == "$logicalName$METADATA_SUFFIX" ||
                        ManagedDownloadTreeNaming.isPendingMetadataName(
                            actualName = candidate,
                            audioName = logicalName
                        )
                }
            }
            if (unresolvedEntries.isNotEmpty()) {
                NPLogger.w(
                    TAG,
                    "待提交音频缺少可验证 metadata，保留 payload 等待恢复: " +
                        "count=${unresolvedEntries.size}"
                )
            }
            // 没有 owner/终态凭据时不能猜测删除。已完成的 pending 会由
            // recoverPendingAudioWritesFromRoot 先提升，取消项由 operation planner 清理
            if (pendingEntries.isEmpty()) {
                return StartupRecoveryResult()
            }
            StartupRecoveryResult(
                failedCount = unresolvedEntries.size
            )
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: SecurityException) {
            throw error
        } catch (error: ManagedDownloadRootUnavailableException) {
            throw error
        } catch (error: Exception) {
            NPLogger.w(TAG, "下载目录不可用，跳过待提交音频清理: ${error.javaClass.simpleName}")
            StartupRecoveryResult(failedCount = 1)
        }
    }
}

/** 已经做完、信息文件也没变过的歌不用再读；没做完的一律现读，删不删只看现读到的内容 */
internal fun unchangedFinalizedMetadata(
    entries: List<StoredEntry>,
    saved: DownloadLibrarySnapshot?
): List<ManagedDownloadParsedMetadataEntry> = entries.mapNotNull { entry ->
    val audioName = ManagedDownloadTreeNaming.metadataAudioName(entry.name)
    val metadata = saved?.metadataByAudioName?.get(audioName)?.takeIf { it.downloadFinalized == true }
    val unchanged = canReuseCachedDownloadedMetadata(
        cachedEntry = saved?.metadataEntriesByAudioName?.get(audioName),
        currentEntry = entry,
        cachedMetadata = metadata
    )
    if (metadata != null && unchanged) ManagedDownloadParsedMetadataEntry(entry, metadata) else null
}

internal fun resolveFailedStableKeys(
    referencesByStableKey: Map<String, Set<String>>,
    failedReferences: Set<String>
): Set<String> {
    return resolveFailedStableKeysImpl(referencesByStableKey, failedReferences)
}

internal fun resolveUnreadablePendingArtifactReferences(
    pendingEntries: Collection<StoredEntry>,
    metadataEntries: Collection<StoredEntry>,
    unreadableMetadataReferences: Set<String>
): Set<String> {
    return resolveUnreadablePendingArtifactReferencesImpl(pendingEntries, metadataEntries, unreadableMetadataReferences)
}

internal fun cleanupStagingFiles(context: Context): StartupRecoveryResult {
    return ManagedDownloadRecoveryFiles.cleanupStagingFiles(context)
}

internal fun cleanupStagingFilesInDirectory(
    stagingDir: File,
    nowMs: Long = System.currentTimeMillis()
): StartupRecoveryResult {
    return ManagedDownloadRecoveryFiles.cleanupStagingFilesInDirectory(stagingDir, nowMs)
}

internal fun resolveFailedStableKeysImpl(
    referencesByStableKey: Map<String, Set<String>>,
    failedReferences: Set<String>
): Set<String> {
    if (referencesByStableKey.isEmpty() || failedReferences.isEmpty()) {
        return emptySet()
    }
    return referencesByStableKey
        .asSequence()
        .filter { (_, references) -> references.any(failedReferences::contains) }
        .mapTo(linkedSetOf()) { (stableKey, _) -> stableKey }
}

internal fun resolveUnreadablePendingArtifactReferencesImpl(
    pendingEntries: Collection<StoredEntry>,
    metadataEntries: Collection<StoredEntry>,
    unreadableMetadataReferences: Set<String>
): Set<String> {
    if (
        pendingEntries.isEmpty() ||
        metadataEntries.isEmpty() ||
        unreadableMetadataReferences.isEmpty()
    ) {
        return emptySet()
    }
    val unreadableAudioNames = metadataEntries
        .asSequence()
        .filter { it.reference in unreadableMetadataReferences }
        .mapNotNull { entry ->
            ManagedDownloadTreeNaming.metadataAudioName(entry.name)
        }
        .toSet()
    if (unreadableAudioNames.isEmpty()) return emptySet()
    return pendingEntries
        .asSequence()
        .filter { entry ->
            val logicalName = if (entry.isPendingAudioWrite) {
                entry.logicalName
            } else {
                ManagedDownloadTreeNaming.metadataAudioName(entry.name)
            }
            entry.reference in unreadableMetadataReferences ||
                logicalName != null && logicalName in unreadableAudioNames
        }
        .mapTo(linkedSetOf(), StoredEntry::reference)
}
