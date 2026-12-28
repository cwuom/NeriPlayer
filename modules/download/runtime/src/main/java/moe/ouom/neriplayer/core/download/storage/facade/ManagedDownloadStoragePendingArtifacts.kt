package moe.ouom.neriplayer.core.download.storage.facade

import android.content.Context
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.*
import moe.ouom.neriplayer.core.download.PendingArtifactScanResult
import moe.ouom.neriplayer.core.download.PendingAudioWriteScanResult
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.policy.commit.isDurableCoreArtifactState
import moe.ouom.neriplayer.core.download.storage.KNOWN_TRANSIENT_PENDING_ARTIFACT_STATES
import moe.ouom.neriplayer.core.download.storage.MANAGED_DOWNLOAD_STORAGE_TAG as TAG
import moe.ouom.neriplayer.core.download.storage.PENDING_AUDIO_WRITE_MARKER
import moe.ouom.neriplayer.core.download.storage.PENDING_METADATA_SUFFIX
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedDownloadMigrationEntryCollector
import moe.ouom.neriplayer.core.download.storage.operation.*
import moe.ouom.neriplayer.core.download.storage.operation.ManagedDownloadStorageDirectoryAccess
import moe.ouom.neriplayer.core.download.storage.operation.content.*
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.*
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageTemporaryRoot
import moe.ouom.neriplayer.core.download.storage.recovery.*
import moe.ouom.neriplayer.core.download.storage.snapshot.ManagedDownloadSnapshotCacheStore
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeDirectories
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeNaming
import moe.ouom.neriplayer.data.model.download.DownloadedAudioMetadata

internal class ManagedDownloadStoragePendingArtifacts(
    private val snapshotCacheStore: ManagedDownloadSnapshotCacheStore,
    private val treeDirectories: ManagedDownloadTreeDirectories,
    private val directoryAccess: ManagedDownloadStorageDirectoryAccess,
    private val temporaryRoot: ManagedDownloadStorageTemporaryRoot
) {
    internal suspend fun listPendingAudioWrites(
        context: Context,
        forceRefresh: Boolean = false,
        directoryUri: String? = null,
        useDefaultRootWhenDirectoryUriMissing: Boolean = false
    ): List<StoredEntry> = scanPendingAudioWrites(
        context = context,
        forceRefresh = forceRefresh,
        directoryUri = directoryUri,
        useDefaultRootWhenDirectoryUriMissing = useDefaultRootWhenDirectoryUriMissing
    ).entries

    internal suspend fun scanPendingAudioWrites(
        context: Context,
        forceRefresh: Boolean = false,
        directoryUri: String? = null,
        useDefaultRootWhenDirectoryUriMissing: Boolean = false
    ): PendingAudioWriteScanResult = scanPendingAudioWritesImpl(context, forceRefresh, directoryUri, useDefaultRootWhenDirectoryUriMissing)

    internal suspend fun scanPendingDownloadArtifacts(
        context: Context,
        protectedReferences: Set<String> = emptySet(),
        directoryUri: String? = null,
        useDefaultRootWhenDirectoryUriMissing: Boolean = false
    ): PendingArtifactScanResult = scanPendingDownloadArtifactsImpl(context, protectedReferences, directoryUri, useDefaultRootWhenDirectoryUriMissing)

    internal suspend fun scanPendingAudioWritesImpl(
        context: Context,
        forceRefresh: Boolean = false,
        directoryUri: String? = null,
        useDefaultRootWhenDirectoryUriMissing: Boolean = false
    ): PendingAudioWriteScanResult = withContext(Dispatchers.IO) {
        val root = directoryAccess.resolveRootForOperation(
            context = context,
            directoryUri = directoryUri,
            useDefaultRootWhenDirectoryUriMissing = useDefaultRootWhenDirectoryUriMissing,
            unavailableMessage = "pending 音频源目录不可用，暂缓恢复"
        ) ?: return@withContext PendingAudioWriteScanResult(
            entries = emptyList(),
            isComplete = false
        )
        val refresh = treeDirectories.refreshRootEntries(context, root)
        if (!refresh.isComplete && forceRefresh) {
            NPLogger.w(TAG, "pending 音频枚举不完整，跳过恢复: root=${root.javaClass.simpleName}")
            return@withContext PendingAudioWriteScanResult(
                entries = emptyList(),
                isComplete = false
            )
        }
        val temporary = temporaryRoot.readPendingRecoveryEntries(
            context = context,
            root = root,
            forceRefresh = forceRefresh,
            migrationSource = useDefaultRootWhenDirectoryUriMissing
        )
        if (!temporary.isComplete && forceRefresh) {
            NPLogger.w(TAG, "下载 .tmp 目录枚举不完整，跳过 pending 恢复")
            return@withContext PendingAudioWriteScanResult(
                entries = emptyList(),
                isComplete = false
            )
        }
        PendingAudioWriteScanResult(
            entries = (refresh.entries + temporary.entries)
            .asSequence()
            .filterNot(StoredEntry::isDirectory)
            .filter(StoredEntry::isPendingAudioWrite)
            .distinctBy(StoredEntry::reference)
            .toList(),
            isComplete = refresh.isComplete && temporary.isComplete
        )
    }

    internal suspend fun scanPendingDownloadArtifactsImpl(
        context: Context,
        protectedReferences: Set<String> = emptySet(),
        directoryUri: String? = null,
        useDefaultRootWhenDirectoryUriMissing: Boolean = false
    ): PendingArtifactScanResult = withContext(Dispatchers.IO) {
        val normalizedProtectedReferences = protectedReferences
            .map(String::trim)
            .filter(String::isNotBlank)
            .toSet()
        val root = directoryAccess.resolveRootForOperation(
            context = context,
            directoryUri = directoryUri,
            useDefaultRootWhenDirectoryUriMissing = useDefaultRootWhenDirectoryUriMissing,
            unavailableMessage = "pending 源目录不可用，无法证明临时文件已收敛"
        ) ?: return@withContext PendingArtifactScanResult(
            count = 0,
            isComplete = false
        )
        val refresh = treeDirectories.refreshRootEntries(context, root)
        if (!refresh.isComplete) {
            return@withContext PendingArtifactScanResult(0, isComplete = false)
        }
        val temporary = temporaryRoot.readPendingRecoveryEntries(
            context = context,
            root = root,
            forceRefresh = true,
            migrationSource = useDefaultRootWhenDirectoryUriMissing
        )
        if (!temporary.isComplete) {
            return@withContext PendingArtifactScanResult(0, isComplete = false)
        }
        val pendingEntries = (refresh.entries + temporary.entries)
            .asSequence()
            .filterNot(StoredEntry::isDirectory)
            .filter { entry ->
                entry.isPendingAudioWrite ||
                    entry.name.contains(PENDING_AUDIO_WRITE_MARKER) ||
                    entry.name.contains(PENDING_METADATA_SUFFIX, ignoreCase = true)
            }
            .toList()
        val migrationPendingArtifacts =
            ManagedDownloadMigrationEntryCollector.classifyPendingArtifacts(
                rootEntries = refresh.entries,
                temporaryEntries = temporary.entries
            )
        val count = pendingEntries.size
        val cachedDurableAudioNames = if (
            directoryUri?.trim()?.isNotBlank() == true ||
            useDefaultRootWhenDirectoryUriMissing
        ) {
            // 显式源目录可能已经不是当前配置根，不能拿目标目录缓存保护同名 pending
            emptySet()
        } else {
            snapshotCacheStore
                .cachedSnapshot(context, restorePersisted = false)
                ?.pendingMetadataByAudioName
                .orEmpty()
                .filterValues(::isDurableCoreMetadata)
                .keys
        }
        val cachedProtectedReferences = pendingEntries
            .asSequence()
            .filter { entry ->
                pendingArtifactLogicalName(entry) in cachedDurableAudioNames
            }
            .mapTo(linkedSetOf(), StoredEntry::reference)
        val allProtectedReferences = normalizedProtectedReferences + cachedProtectedReferences
        val protectedCount = pendingEntries.count { entry ->
            entry.reference in allProtectedReferences
        }
        PendingArtifactScanResult(
            count = count,
            isComplete = true,
            protectedCount = protectedCount,
            migrationBlockingArtifactCount = migrationPendingArtifacts.blockingNames.size,
            migrationMetadataOnlyArtifactCount = migrationPendingArtifacts.metadataOnlyNames.size
        )
    }
}

internal fun isKnownTransientPendingMetadata(
    metadata: DownloadedAudioMetadata
): Boolean {
    return isKnownTransientPendingMetadataImpl(metadata)
}

internal fun isKnownTransientPendingMetadataImpl(
    metadata: DownloadedAudioMetadata
): Boolean {
    if (metadata.downloadFinalized == true) return false
    val state = metadata.artifactState
        ?.trim()
        ?.uppercase(Locale.ROOT)
        ?: return false
    return state in KNOWN_TRANSIENT_PENDING_ARTIFACT_STATES
}

internal fun pendingArtifactLogicalName(entry: StoredEntry): String? {
    return if (entry.isPendingAudioWrite) {
        entry.logicalName
    } else {
        ManagedDownloadTreeNaming.metadataAudioName(entry.name)
    }
}

internal fun isDurableCoreMetadata(metadata: DownloadedAudioMetadata): Boolean {
    if (metadata.downloadFinalized == true) {
        return true
    }
    return isDurableCoreArtifactState(
        metadata.artifactState
            ?.trim()
            ?.uppercase(Locale.ROOT)
    )
}
