package moe.ouom.neriplayer.core.download

import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageSettings
import moe.ouom.neriplayer.core.download.storage.backend.FileStorageBackend
import moe.ouom.neriplayer.core.download.storage.backend.SafStorageBackend
import moe.ouom.neriplayer.core.download.storage.metadata.ManagedDownloadMetadataCodec
import android.content.Context
import android.net.Uri
import androidx.annotation.VisibleForTesting
import java.io.File
import moe.ouom.neriplayer.core.download.cleanup.ManagedDownloadDeletePlanner
import moe.ouom.neriplayer.data.model.download.DownloadedSong
import java.io.InputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.sync.Mutex
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.index.ManagedLibraryFastIndexMutationCoordinator
import moe.ouom.neriplayer.core.download.index.ManagedLibraryFastIndexMutationLocks
import moe.ouom.neriplayer.core.download.index.ManagedLibraryFastIndexMutationResult
import moe.ouom.neriplayer.core.download.index.ManagedLibraryFastIndexMutator
import moe.ouom.neriplayer.core.download.index.ManagedLibraryFastIndexRebuildToken
import moe.ouom.neriplayer.core.download.index.ManagedLibraryIndexEntry
import moe.ouom.neriplayer.core.download.storage.FILE_CHILDREN_WRITE_CACHE_VALIDATE_INTERVAL_MS
import moe.ouom.neriplayer.core.download.storage.MANAGED_DOWNLOAD_STORAGE_TAG as TAG
import moe.ouom.neriplayer.core.download.storage.METADATA_SCAN_PARALLELISM
import moe.ouom.neriplayer.core.download.storage.TREE_CHILDREN_CACHE_VALIDATE_INTERVAL_MS
import moe.ouom.neriplayer.core.download.storage.TREE_CHILDREN_WRITE_CACHE_VALIDATE_INTERVAL_MS
import moe.ouom.neriplayer.core.download.storage.backend.TrustedManagedRef
import moe.ouom.neriplayer.core.download.storage.commit.ManagedDownloadStorageCommitWriter
import moe.ouom.neriplayer.core.download.storage.commit.ManagedDownloadTreeFileCommitter
import moe.ouom.neriplayer.core.download.storage.facade.ManagedDownloadStorageArtifactRecovery
import moe.ouom.neriplayer.core.download.storage.facade.ManagedDownloadStorageAssetWrites
import moe.ouom.neriplayer.core.download.storage.facade.ManagedDownloadStorageAudioFinalization
import moe.ouom.neriplayer.core.download.storage.facade.ManagedDownloadStorageBootstrap
import moe.ouom.neriplayer.core.download.storage.facade.ManagedDownloadStorageCancelledCleanup
import moe.ouom.neriplayer.core.download.storage.facade.ManagedDownloadStorageCatalogLookup
import moe.ouom.neriplayer.core.download.storage.facade.ManagedDownloadStorageCoverLookup
import moe.ouom.neriplayer.core.download.storage.facade.ManagedDownloadStorageMigration
import moe.ouom.neriplayer.core.download.storage.facade.ManagedDownloadStoragePendingArtifacts
// 通过导入别名调用顶层实现，避免门面同名成员调用自身
import moe.ouom.neriplayer.core.download.storage.facade.cleanupStagingFiles as cleanupStagingFilesInStorage
import moe.ouom.neriplayer.core.download.storage.facade.normalizeManagedAudioFileName as normalizeManagedAudioFileNameInStorage
import moe.ouom.neriplayer.core.download.storage.facade.resolveFailedStableKeys as resolveFailedStableKeysInStorage
import moe.ouom.neriplayer.core.download.storage.facade.resolveUnreadablePendingArtifactReferences as resolveUnreadablePendingArtifactReferencesInStorage
import moe.ouom.neriplayer.core.download.storage.metadata.ManagedMetadataReadResult
import moe.ouom.neriplayer.core.download.storage.migration.copy.ManagedMigrationEntryReader
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedMigrationCopyReceipt
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedMigrationReplacementJournal
import moe.ouom.neriplayer.core.download.storage.migration.progress.ManagedDownloadMigrationProgressSession
import moe.ouom.neriplayer.core.download.storage.operation.ManagedDownloadStorageDirectoryAccess
import moe.ouom.neriplayer.core.download.storage.operation.ManagedDownloadStorageMigrationScan
import moe.ouom.neriplayer.core.download.storage.operation.areEquivalentDirectoryUris as areEquivalentDirectoryUrisInStorage
import moe.ouom.neriplayer.core.download.storage.operation.content.ManagedDownloadStorageAudioCommit
import moe.ouom.neriplayer.core.download.storage.operation.content.ManagedDownloadStorageAudioPromotion
import moe.ouom.neriplayer.core.download.storage.operation.content.ManagedDownloadStorageCoreMetadata
import moe.ouom.neriplayer.core.download.storage.operation.content.ManagedDownloadStorageDeletion
import moe.ouom.neriplayer.core.download.storage.operation.content.ManagedDownloadStorageFastIndex
import moe.ouom.neriplayer.core.download.storage.operation.content.ManagedDownloadStorageLyrics
import moe.ouom.neriplayer.core.download.storage.operation.content.ManagedDownloadStorageLyricsFastMetadata
import moe.ouom.neriplayer.core.download.storage.operation.content.ManagedDownloadStorageLyricsSidecarLookup
import moe.ouom.neriplayer.core.download.storage.operation.content.ManagedDownloadStorageManifest
import moe.ouom.neriplayer.core.download.storage.operation.content.ManagedDownloadStorageMetadata
import moe.ouom.neriplayer.core.download.storage.operation.content.ManagedDownloadStorageMetadataWrites
import moe.ouom.neriplayer.core.download.storage.operation.content.ManagedDownloadStoragePublicationReceipt
import moe.ouom.neriplayer.core.download.storage.operation.content.ManagedDownloadStorageReferenceAccess
import moe.ouom.neriplayer.core.download.storage.operation.content.ManagedDownloadStorageTreeAudioPromotion
import moe.ouom.neriplayer.core.download.storage.operation.content.hasReadableContent as hasReadableContentInStorage
import moe.ouom.neriplayer.core.download.storage.operation.content.isReferenceAllowedForManagedDelete as isReferenceAllowedForManagedDeleteInStorage
import moe.ouom.neriplayer.core.download.storage.operation.content.readStoredEntryForMigration as readStoredEntryForMigrationInStorage
import moe.ouom.neriplayer.core.download.storage.operation.content.readText as readTextInStorage
import moe.ouom.neriplayer.core.download.storage.operation.content.resolveStoredEntryPlaybackUri as resolveStoredEntryPlaybackUriInStorage
import moe.ouom.neriplayer.core.download.storage.operation.content.rewriteManagedMetadataReferences as rewriteManagedMetadataReferencesInStorage
import moe.ouom.neriplayer.core.download.storage.operation.content.toPlayableUri as toPlayableUriInStorage
import moe.ouom.neriplayer.core.download.storage.operation.content.verifyDocumentCommittedLength as verifyDocumentCommittedLengthInStorage
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageMigrationDeletion
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageMigrationReceipts
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageMigrationRecovery
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageSidecarSnapshot
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageSnapshotBuilder
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageSnapshotPublication
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageSnapshotWarmup
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageTemporaryRoot
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageTerminalCleanup
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.buildWorkingHlsCheckpointFile as buildWorkingHlsCheckpointFileInStorage
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.createWorkingFile as createWorkingFileInStorage
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.listPendingResumableDownloads as listPendingResumableDownloadsInStorage
import moe.ouom.neriplayer.core.download.storage.operation.releasePersistedDirectoryPermission as releasePersistedDirectoryPermissionInStorage
import moe.ouom.neriplayer.core.download.storage.recovery.*
import moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadRootHandle as RootHandle
import moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadRootProbeResult
import moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadRootResolver
import moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadTreeDirectoryLocks
import moe.ouom.neriplayer.core.download.storage.snapshot.ManagedDownloadSnapshotCacheStore
import moe.ouom.neriplayer.core.download.storage.snapshot.ManagedDownloadSnapshotIndex
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeChildRegistry
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeDirectories
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadedAudioMetadata
import moe.ouom.neriplayer.data.model.download.storage.StorageLookupResult
import moe.ouom.neriplayer.data.model.download.storage.StorageMutationResult
import moe.ouom.neriplayer.data.model.stableKey

object ManagedDownloadStorage {
    private val snapshotBuildLock = Any()
    private val metadataScanDispatcher =
        Dispatchers.IO.limitedParallelism(METADATA_SCAN_PARALLELISM)
    private val batchReferenceDeleteMutex = Mutex()
    private val snapshotScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val snapshotWarmup = ManagedDownloadSnapshotWarmup(snapshotScope)
    private val sidecarRefreshThrottle = ManagedDownloadSidecarRefreshThrottle()
    private val settings = ManagedDownloadStorageSettings(
        defaultRootPathProvider = { context ->
            ManagedDownloadRootResolver.defaultRootDirectory(context).absolutePath
        }
    )
    private val snapshotCacheStore = ManagedDownloadSnapshotCacheStore(
        scope = snapshotScope,
        cacheKeyProvider = ::resolveSnapshotCacheKey
    )
    private val treeChildRegistry = ManagedDownloadTreeChildRegistry(
        writeCacheValidateIntervalMs = FILE_CHILDREN_WRITE_CACHE_VALIDATE_INTERVAL_MS,
        treeCacheValidateIntervalMs = TREE_CHILDREN_CACHE_VALIDATE_INTERVAL_MS,
        treeWriteCacheValidateIntervalMs = TREE_CHILDREN_WRITE_CACHE_VALIDATE_INTERVAL_MS,
        onTreeQueryFailed = {
            NPLogger.w(
                TAG,
                "目录查询未完成，保留现有文件与恢复凭据: " +
                    "${it.javaClass.simpleName}: ${it.message}",
                it
            )
        }
    )
    private val treeDirectoryLocks = ManagedDownloadTreeDirectoryLocks()
    private val rootResolver = ManagedDownloadRootResolver(treeDirectoryLocks)
    private val treeDirectories = ManagedDownloadTreeDirectories(
        treeChildRegistry = treeChildRegistry,
        tag = TAG,
        deleteTrustedReference = ::deleteTrustedReference
    )
    private val treeFileCommitter = ManagedDownloadTreeFileCommitter(
        tag = TAG,
        verifyDocumentCommittedLength = { context, uri, expectedSizeBytes, description ->
            verifyDocumentCommittedLength(
                context = context,
                uri = uri,
                expectedSizeBytes = expectedSizeBytes,
                description = description
            )
        }
    )
    private val commitWriter = ManagedDownloadStorageCommitWriter(
        treeChildRegistry = treeChildRegistry,
        treeDirectories = treeDirectories,
        tag = TAG
    )
    private val fastIndexManifestLocks = ManagedLibraryFastIndexMutationLocks()
    private val fastIndexMutationCoordinator = ManagedLibraryFastIndexMutationCoordinator()
    private val fastIndexMutator = ManagedLibraryFastIndexMutator()
    private val migrationEntryReader = object : ManagedMigrationEntryReader {
        override suspend fun <T> read(
            context: Context,
            entry: StoredEntry,
            block: suspend (InputStream) -> T
        ): StorageLookupResult<Result<T>> {
            return readStoredEntryForMigration(context, entry, block)
        }
    }
    private val referenceDeleteExecutor = createManagedReferenceDeleteExecutor()
    private val migrationCleanupTrustLock = Mutex()
    private val startupRecovery = ManagedDownloadStartupRecovery()
    private val migrationProgressSession = ManagedDownloadMigrationProgressSession()
    val migrationProgressFlow: StateFlow<MigrationProgress?> = migrationProgressSession.flow
    private val lyricsRefresh = ManagedDownloadLyricsRefresh()
    val lyricsRefreshVersion: StateFlow<Long> = lyricsRefresh.version
    val coverLookupRevisions: Flow<String> = combine(
        snapshotCacheStore.coverRevision,
        settings.fileNameTemplateState
    ) { snapshotRevision, template -> "$snapshotRevision:${template.revision}" }
    private val lyricsFastMetadata = ManagedDownloadStorageLyricsFastMetadata(treeChildRegistry)
    private val lyricsSidecarLookup = ManagedDownloadStorageLyricsSidecarLookup(settings, treeChildRegistry)
    private val snapshotPublication = ManagedDownloadStorageSnapshotPublication(lyricsRefresh, snapshotCacheStore)
    private val temporaryRoot = ManagedDownloadStorageTemporaryRoot(treeChildRegistry, treeDirectories)
    private val directoryAccess = ManagedDownloadStorageDirectoryAccess(rootResolver, settings, treeChildRegistry, treeDirectories, snapshotPublication)
    private val terminalCleanup = ManagedDownloadStorageTerminalCleanup(treeDirectories, snapshotPublication, ::FileStorageBackend, { context -> SafStorageBackend(context) }, ManagedDownloadMetadataCodec)
    private val assetWrites = ManagedDownloadStorageAssetWrites(commitWriter, directoryAccess, snapshotPublication)
    private val deletion = ManagedDownloadStorageDeletion(
        batchReferenceDeleteMutex,
        referenceDeleteExecutor,
        treeChildRegistry,
        treeDirectories,
        directoryAccess,
        snapshotPublication
    )
    private val migrationCopyWorker = createManagedMigrationCopyWorker(migrationEntryReader, commitWriter)
    private val metadata = ManagedDownloadStorageMetadata(metadataScanDispatcher, treeChildRegistry, directoryAccess, snapshotPublication, temporaryRoot, ManagedDownloadMetadataCodec)
    private val pendingArtifacts = ManagedDownloadStoragePendingArtifacts(snapshotCacheStore, treeDirectories, directoryAccess, temporaryRoot)
    private val referenceAccess = ManagedDownloadStorageReferenceAccess(directoryAccess)
    private val sidecarSnapshot = ManagedDownloadStorageSidecarSnapshot(sidecarRefreshThrottle, snapshotCacheStore, ManagedDownloadSnapshotIndex, treeDirectories, directoryAccess, lyricsRefresh)
    private val artifactRecovery = ManagedDownloadStorageArtifactRecovery(startupRecovery, treeDirectories, deletion, directoryAccess, temporaryRoot, terminalCleanup, snapshotCacheStore)
    private val cancelledCleanup = ManagedDownloadStorageCancelledCleanup(treeDirectories, deletion, directoryAccess, metadata, temporaryRoot, terminalCleanup)
    private val manifest = ManagedDownloadStorageManifest(fastIndexManifestLocks, treeChildRegistry, commitWriter, directoryAccess)
    private val migrationDeletion = ManagedDownloadStorageMigrationDeletion(migrationCleanupTrustLock, referenceDeleteExecutor, treeDirectories, deletion)
    private val migrationScan = ManagedDownloadStorageMigrationScan(treeChildRegistry, treeDirectories, deletion, directoryAccess, metadata)
    private val publicationReceipt = ManagedDownloadStoragePublicationReceipt(treeChildRegistry, commitWriter, metadata, snapshotPublication, temporaryRoot, snapshotCacheStore)
    private val snapshotBuilder = ManagedDownloadStorageSnapshotBuilder(snapshotBuildLock, snapshotCacheStore, treeDirectories, directoryAccess, metadata, temporaryRoot, ManagedDownloadSnapshotIndex)
    private val catalogLookup = ManagedDownloadStorageCatalogLookup(
        settings,
        snapshotCacheStore,
        treeDirectories,
        directoryAccess,
        metadata,
        snapshotBuilder,
        snapshotPublication
    )
    private val coreMetadata = ManagedDownloadStorageCoreMetadata(
        snapshotCacheStore,
        treeChildRegistry,
        treeDirectories,
        commitWriter,
        deletion,
        directoryAccess,
        metadata,
        publicationReceipt,
        snapshotPublication,
        temporaryRoot,
        ManagedDownloadMetadataCodec
    )
    private val coverLookup = ManagedDownloadStorageCoverLookup(settings, snapshotCacheStore, sidecarSnapshot, snapshotBuilder, snapshotPublication)
    private val fastIndex = ManagedDownloadStorageFastIndex(
        commitWriter,
        fastIndexMutationCoordinator,
        fastIndexMutator,
        snapshotCacheStore,
        treeDirectories,
        directoryAccess,
        manifest,
        ManagedDownloadSnapshotIndex
    )
    private val metadataWrites = ManagedDownloadStorageMetadataWrites(commitWriter, directoryAccess, publicationReceipt, snapshotPublication, ManagedDownloadMetadataCodec, snapshotCacheStore)
    private val migrationReceipts = ManagedDownloadStorageMigrationReceipts(migrationEntryReader, treeDirectories, directoryAccess, migrationScan)
    private val treeAudioPromotion = ManagedDownloadStorageTreeAudioPromotion(
        treeChildRegistry,
        treeFileCommitter,
        deletion,
        publicationReceipt,
        snapshotPublication,
        temporaryRoot,
        { context -> SafStorageBackend(context) }
    )
    private val audioCommit = ManagedDownloadStorageAudioCommit(
        snapshotCacheStore,
        treeChildRegistry,
        coreMetadata,
        deletion,
        directoryAccess,
        metadata,
        publicationReceipt,
        snapshotBuilder,
        snapshotPublication,
        temporaryRoot,
        ::FileStorageBackend,
        ManagedDownloadMetadataCodec
    )
    private val audioPromotion = ManagedDownloadStorageAudioPromotion(treeChildRegistry, publicationReceipt, temporaryRoot, treeAudioPromotion, { context -> SafStorageBackend(context) }, treeFileCommitter)
    private val migrationFinalizer = createManagedMigrationFinalizer(migrationEntryReader, migrationDeletion, commitWriter)
    private val migrationRecovery = ManagedDownloadStorageMigrationRecovery(commitWriter, migrationFinalizer, treeDirectories, migrationReceipts)
    private val snapshotWarmupOperations = ManagedDownloadStorageSnapshotWarmup(
        snapshotCacheStore,
        snapshotWarmup,
        directoryAccess,
        fastIndex,
        sidecarSnapshot,
        snapshotBuilder,
        lyricsRefresh
    )
    private val audioFinalization = ManagedDownloadStorageAudioFinalization(
        audioPromotion,
        coreMetadata,
        directoryAccess,
        metadata,
        publicationReceipt,
        snapshotPublication,
        temporaryRoot,
        terminalCleanup,
        treeAudioPromotion
    )
    private val bootstrap = ManagedDownloadStorageBootstrap(
        migrationProgressSession,
        settings,
        snapshotScope,
        startupRecovery,
        artifactRecovery,
        rootResolver,
        snapshotWarmupOperations,
        terminalCleanup
    )
    private val lyrics = ManagedDownloadStorageLyrics(
        settings,
        snapshotCacheStore,
        assetWrites,
        catalogLookup,
        directoryAccess,
        lyricsFastMetadata,
        lyricsSidecarLookup,
        sidecarSnapshot,
        snapshotBuilder,
        snapshotPublication,
        snapshotWarmupOperations
    )
    private val migration = ManagedDownloadStorageMigration(
        migrationCopyWorker,
        migrationFinalizer,
        migrationProgressSession,
        directoryAccess,
        migrationDeletion,
        migrationReceipts,
        migrationRecovery,
        migrationScan,
        snapshotPublication
    )

    /** 在 Worker 开始收集前绑定进程级进度流 */
    internal fun beginMigrationProgressSession(ownerWorkId: String, persistedProgress: MigrationProgress?): Boolean =
        migration.beginMigrationProgressSession(ownerWorkId, persistedProgress)
    internal fun endMigrationProgressSession(ownerWorkId: String) = migration.endMigrationProgressSession(ownerWorkId)

    private val deletePlanner = ManagedDownloadDeletePlanner(
        directoryAccess, treeDirectories, temporaryRoot, metadata, snapshotPublication, snapshotBuilder, deletion
    )
    internal suspend fun buildFullLibraryDeletePlan(context: Context, selectedSongs: Collection<DownloadedSong> = emptyList()) =
        deletePlanner.buildFullLibraryDeletePlan(context, selectedSongs)
    internal suspend fun buildDeletePlans(context: Context, songs: List<DownloadedSong>) =
        deletePlanner.buildDeletePlans(context, songs)
    internal suspend fun removeArtifacts(
        context: Context, songName: String, storedAudio: StoredEntry?,
        explicitReferences: List<String> = emptyList(), useCachedSnapshotOnly: Boolean = false,
        logger: (String) -> Unit = {}
    ) = deletePlanner.removeArtifacts(context, songName, storedAudio, explicitReferences, useCachedSnapshotOnly, logger)
    fun initialize(context: Context) = bootstrap.initialize(context)

    /**
     * 检查迁移凭据时不触碰任一存储根。读取失败也必须保守延后清理,
     * 避免进程恢复窗口中把半成品误当成可删除文件
     */
    fun scheduleLyricsRefresh(context: Context) = lyrics.scheduleLyricsRefresh(context)

    /** 只把实际删除失败的引用归属到歌曲，避免把整批 operation 误报成残留 */
    internal fun resolveFailedStableKeys(
        referencesByStableKey: Map<String, Set<String>>,
        failedReferences: Set<String>
    ): Set<String> = resolveFailedStableKeysInStorage(referencesByStableKey, failedReferences)

    /**
     * metadata 读取失败时不能把同名 pending 音频当作无主临时文件删除
     * 让清空流程把这类引用保留为阻塞项，等下一轮恢复或人工处理
     */
    internal fun resolveUnreadablePendingArtifactReferences(
        pendingEntries: Collection<StoredEntry>,
        metadataEntries: Collection<StoredEntry>,
        unreadableMetadataReferences: Set<String>
    ): Set<String> = resolveUnreadablePendingArtifactReferencesInStorage(pendingEntries, metadataEntries, unreadableMetadataReferences)
    fun primeSettings(directoryUri: String?, directoryLabel: String?, fileNameTemplate: String? = null) =
        directoryAccess.primeSettings(directoryUri, directoryLabel, fileNameTemplate)
    fun updateCustomDirectoryUri(uri: String?) = directoryAccess.updateCustomDirectoryUri(uri)
    fun updateConfiguredTreeUri(uri: String?) = directoryAccess.updateConfiguredTreeUri(uri)
    fun updateCustomDirectoryLabel(label: String?) = directoryAccess.updateCustomDirectoryLabel(label)
    fun updateDownloadFileNameTemplate(template: String?) = directoryAccess.updateDownloadFileNameTemplate(template)
    internal fun currentDownloadFileNameTemplate(): String? = directoryAccess.currentDownloadFileNameTemplate()
    internal fun configuredDirectoryUri(): String? = directoryAccess.configuredDirectoryUri()
    fun isConfiguredDirectoryUri(uri: String): Boolean = directoryAccess.isConfiguredDirectoryUri(uri)
    fun currentSnapshotCacheKey(context: Context): String = snapshotPublication.currentSnapshotCacheKey(context)
    internal fun ensureSnapshotCacheReady(context: Context): Boolean = snapshotPublication.ensureSnapshotCacheReady(context)
    internal fun cachedDownloadLibrarySnapshot(
        context: Context,
        restorePersisted: Boolean = true
    ): DownloadLibrarySnapshot? = snapshotPublication.cachedDownloadLibrarySnapshot(context, restorePersisted)
    fun areEquivalentDirectoryUris(first: String?, second: String?): Boolean = areEquivalentDirectoryUrisInStorage(first, second)
    fun describeConfiguredDirectory(context: Context, uriString: String? = settings.configuredDirectoryUri): String =
        directoryAccess.describeConfiguredDirectory(context, uriString)
    suspend fun hasMigratableDownloads(context: Context, directoryUri: String?): Boolean =
        directoryAccess.hasMigratableDownloads(context, directoryUri)
    suspend fun hasActualDirectoryEntries(context: Context, directoryUri: String?): Boolean =
        directoryAccess.hasActualDirectoryEntries(context, directoryUri)

    /** 迁移持有目录租约时直接移除应用自己的临时目录 */
    internal suspend fun discardMigrationTemporaryDirectory(context: Context, directoryUri: String?): Boolean =
        migrationScan.discardMigrationTemporaryDirectory(context, directoryUri)
    internal suspend fun migrateManagedDownloads(
        context: Context,
        fromDirectoryUri: String?,
        toDirectoryUri: String?,
        minimumSourceEntryCount: Int = 0,
        targetPreviouslyCommitted: Boolean = false,
        persistedTargetNames: Map<String, String> = emptyMap(),
        onSourceAudioCountResolved: suspend (Int) -> Unit = {},
        onTargetNamePlanResolved: suspend (Map<String, String>) -> Unit = {},
        onTargetVerified: suspend () -> Unit = {},
        persistedReplacementJournal: ManagedMigrationReplacementJournal? = null,
        replacementJournalWorkId: String = "",
        onReplacementJournalUpdated: suspend (ManagedMigrationReplacementJournal) -> Unit = {},
        persistedProgress: MigrationProgress? = null,
        progressOwnerWorkId: String? = null,
        persistedCopyReceipts: Map<String, ManagedMigrationCopyReceipt> = emptyMap(),
        onCopyReceipt: suspend (ManagedMigrationCopyReceipt) -> Unit = {},
        onCopyReceiptInvalidated: suspend (String) -> Unit = {},
        onCopyReceiptsFlush: suspend () -> Unit = {},
        pendingArtifactsPreflightVerified: Boolean = false
    ): MigrationResult =
        migration.migrateManagedDownloads(
            context,
            fromDirectoryUri,
            toDirectoryUri,
            minimumSourceEntryCount,
            targetPreviouslyCommitted,
            persistedTargetNames,
            onSourceAudioCountResolved,
            onTargetNamePlanResolved,
            onTargetVerified,
            persistedReplacementJournal,
            replacementJournalWorkId,
            onReplacementJournalUpdated,
            persistedProgress,
            progressOwnerWorkId,
            persistedCopyReceipts,
            onCopyReceipt,
            onCopyReceiptInvalidated,
            onCopyReceiptsFlush,
            pendingArtifactsPreflightVerified
        )

    // 恢复凭据由模块内部的 Worker 管理，直接迁移入口只提供目录与进度参数
    suspend fun migrateManagedDownloads(
        context: Context,
        fromDirectoryUri: String?,
        toDirectoryUri: String?,
        minimumSourceEntryCount: Int = 0,
        targetPreviouslyCommitted: Boolean = false,
        onSourceAudioCountResolved: suspend (Int) -> Unit = {}
    ): MigrationResult =
        migration.migrateManagedDownloads(
            context,
            fromDirectoryUri,
            toDirectoryUri,
            minimumSourceEntryCount,
            targetPreviouslyCommitted,
            onSourceAudioCountResolved
        )
    fun releasePersistedDirectoryPermission(context: Context, uriString: String?) =
        releasePersistedDirectoryPermissionInStorage(context, uriString)
    fun buildDisplayBaseName(song: SongItem): String = catalogLookup.buildDisplayBaseName(song)
    internal fun buildWorkingHlsCheckpointFile(workingFile: File): File = buildWorkingHlsCheckpointFileInStorage(workingFile)
    fun createWorkingFile(context: Context, songKey: String, fileName: String, operationId: String? = null): File =
        createWorkingFileInStorage(context, songKey, fileName, operationId)
    fun listPendingResumableDownloads(context: Context): List<PendingResumableDownload> =
        listPendingResumableDownloadsInStorage(context)
    internal fun consumeStartupRecoveryResult(): StartupRecoveryResult = artifactRecovery.consumeStartupRecoveryResult()
    fun cleanupStagingFiles(context: Context): StartupRecoveryResult = cleanupStagingFilesInStorage(context)
    fun peekDownloadedAudio(song: SongItem): StoredEntry? = catalogLookup.peekDownloadedAudio(song)

    /**
     * 判断歌曲是否落在托管下载目录, 不恢复索引也不列举整棵目录
     */
    internal fun isLikelyManagedDownloadSong(context: Context, song: SongItem): Boolean =
        catalogLookup.isLikelyManagedDownloadSong(context, song)

    /**
     * 首屏只使用内存和 URI 线索判断下载来源, 不查询 MediaStore 或 SAF provider
     */
    fun isLikelyManagedDownloadSongFast(context: Context, song: SongItem): Boolean =
        catalogLookup.isLikelyManagedDownloadSongFast(context, song)

    /**
     * 将 SAF URI 或 document ID 归一为可用于侧载文件匹配的音频文件名
     */
    fun normalizeManagedAudioFileName(raw: String?): String? = normalizeManagedAudioFileNameInStorage(raw)
    fun peekCoverReference(audio: StoredEntry): String? = coverLookup.peekCoverReference(audio)

    /** 封面和模板可独立于下载目录更新，发布解析结果前需要核对当前版本 */
    fun coverLookupRevision(): String = coverLookup.coverLookupRevision()

    /**
     * 通过持久化逻辑文件名恢复 SAF 重授权后变化的 provider URI
     */
    suspend fun findCoverReferenceByFileName(
        context: Context,
        fileName: String?,
        forceRefresh: Boolean = true,
        preferSidecarRefresh: Boolean = false
    ): String? = coverLookup.findCoverReferenceByFileName(context, fileName, forceRefresh, preferSidecarRefresh)
    internal suspend fun isManagedCoverReference(context: Context, reference: String?): Boolean =
        coverLookup.isManagedCoverReference(context, reference)

    /**
     * 通过内容寻址封面哈希恢复跨 SAF 重授权后变化的 provider URI
     */
    internal suspend fun findCoverReferenceByAssetHash(context: Context, assetHash: String?): String? =
        coverLookup.findCoverReferenceByAssetHash(context, assetHash)
    fun buildCandidateBaseNames(song: SongItem): List<String> = catalogLookup.buildCandidateBaseNames(song)
    suspend fun findDownloadedAudio(context: Context, song: SongItem, forceRefresh: Boolean = false): StoredEntry? =
        catalogLookup.findDownloadedAudio(context, song, forceRefresh)
    internal suspend fun listPendingAudioWrites(
        context: Context,
        forceRefresh: Boolean = false,
        directoryUri: String? = null,
        useDefaultRootWhenDirectoryUriMissing: Boolean = false
    ): List<StoredEntry> =
        pendingArtifacts.listPendingAudioWrites(context, forceRefresh, directoryUri, useDefaultRootWhenDirectoryUriMissing)
    internal suspend fun scanPendingAudioWrites(
        context: Context,
        forceRefresh: Boolean = false,
        directoryUri: String? = null,
        useDefaultRootWhenDirectoryUriMissing: Boolean = false
    ): PendingAudioWriteScanResult =
        pendingArtifacts.scanPendingAudioWrites(context, forceRefresh, directoryUri, useDefaultRootWhenDirectoryUriMissing)

    /** 清空前使用一次完整快照确认没有遗留 pending，避免无凭据时误放行栅栏 */
    internal suspend fun scanPendingDownloadArtifacts(
        context: Context,
        protectedReferences: Set<String> = emptySet(),
        directoryUri: String? = null,
        useDefaultRootWhenDirectoryUriMissing: Boolean = false
    ): PendingArtifactScanResult =
        pendingArtifacts.scanPendingDownloadArtifacts(
            context,
            protectedReferences,
            directoryUri,
            useDefaultRootWhenDirectoryUriMissing
        )
    internal suspend fun findDownloadedAudioByCandidateBaseNames(
        context: Context,
        candidateBaseNames: List<String>
    ): StoredEntry? = catalogLookup.findDownloadedAudioByCandidateBaseNames(context, candidateBaseNames)
    fun findDownloadedAudio(snapshot: DownloadLibrarySnapshot, song: SongItem): StoredEntry? =
        catalogLookup.findDownloadedAudio(snapshot, song)

    /** 批量收敛还要看没有 metadata 的正式音频, 但只接受当前歌曲的严格文件名候选 */
    internal fun findDownloadedAudioIncludingMetadataLess(
        snapshot: DownloadLibrarySnapshot,
        song: SongItem
    ): StoredEntry? = catalogLookup.findDownloadedAudioIncludingMetadataLess(snapshot, song)
    internal fun findPendingDownloadedAudio(snapshot: DownloadLibrarySnapshot, song: SongItem): StoredEntry? =
        catalogLookup.findPendingDownloadedAudio(snapshot, song)
    internal fun peekPendingDownloadedAudio(song: SongItem): StoredEntry? = catalogLookup.peekPendingDownloadedAudio(song)
    suspend fun queryStoredEntry(context: Context, reference: String?): StoredEntry? =
        catalogLookup.queryStoredEntry(context, reference)
    suspend fun buildDownloadLibrarySnapshot(
        context: Context,
        forceRefresh: Boolean = false,
        includeMetadataLessAudioForLegacyUpgrade: Boolean = false
    ): DownloadLibrarySnapshot =
        snapshotBuilder.buildDownloadLibrarySnapshot(context, forceRefresh, includeMetadataLessAudioForLegacyUpgrade)
    suspend fun buildLegacyUpgradeSnapshot(context: Context): DownloadLibrarySnapshot =
        snapshotBuilder.buildLegacyUpgradeSnapshot(context)
    internal suspend fun upsertCompleteFastIndexEntry(
        context: Context,
        entry: ManagedLibraryIndexEntry
    ): ManagedLibraryFastIndexMutationResult = fastIndex.upsertCompleteFastIndexEntry(context, entry)
    internal suspend fun upsertCompleteFastIndexEntry(
        context: Context,
        song: SongItem,
        audio: StoredEntry,
        state: String,
        coverPath: String?
    ): ManagedLibraryFastIndexMutationResult = fastIndex.upsertCompleteFastIndexEntry(context, song, audio, state, coverPath)
    internal suspend fun updateExistingFastIndexEntry(
        context: Context,
        stableKey: String,
        transform: (ManagedLibraryIndexEntry) -> ManagedLibraryIndexEntry
    ): ManagedLibraryFastIndexMutationResult = fastIndex.updateExistingFastIndexEntry(context, stableKey, transform)

    /** 按分片一次性移除多首歌曲，避免全库删除退化为逐条 SAF 读写 */
    internal suspend fun removeFastIndexEntries(
        context: Context,
        stableKeys: Collection<String>
    ): List<ManagedLibraryFastIndexMutationResult> = fastIndex.removeFastIndexEntries(context, stableKeys)

    /** 全库物理删除确认后重建空索引，顺便清除不在 catalog 中的陈旧分片 */
    internal suspend fun clearFastIndexForConfirmedEmptyLibrary(context: Context): Boolean =
        fastIndex.clearFastIndexForConfirmedEmptyLibrary(context)
    internal suspend fun captureFastIndexRebuildToken(context: Context): ManagedLibraryFastIndexRebuildToken =
        fastIndex.captureFastIndexRebuildToken(context)
    internal suspend fun persistFastIndex(
        context: Context,
        snapshot: DownloadLibrarySnapshot,
        rebuildToken: ManagedLibraryFastIndexRebuildToken
    ) = fastIndex.persistFastIndex(context, snapshot, rebuildToken)
    internal suspend fun restoreFastIndexPreview(context: Context): DownloadLibrarySnapshot? =
        fastIndex.restoreFastIndexPreview(context)
    internal suspend fun refreshDownloadSidecarSnapshot(
        context: Context,
        snapshot: DownloadLibrarySnapshot,
        forceRefresh: Boolean = false
    ): DownloadLibrarySnapshot = sidecarSnapshot.refreshDownloadSidecarSnapshot(context, snapshot, forceRefresh)
    internal suspend fun listCoverReferences(context: Context): Set<String>? = sidecarSnapshot.listCoverReferences(context)
    internal fun rewriteManagedMetadataReferences(rawJson: String, referenceMap: Map<String, String>): String =
        rewriteManagedMetadataReferencesInStorage(rawJson, referenceMap)
    suspend fun findMetadataForAudio(context: Context, audio: StoredEntry): StoredEntry? =
        catalogLookup.findMetadataForAudio(context, audio)

    /** 迁移前从源 root 读取 metadata, 不让当前配置目录遮蔽旧目录凭据 */
    internal suspend fun readDownloadedMetadataFromRoot(
        context: Context,
        audio: StoredEntry,
        directoryUri: String?,
        preferPendingMetadata: Boolean = false,
        useDefaultRootWhenDirectoryUriMissing: Boolean = false
    ): DownloadedAudioMetadata? =
        metadata.readDownloadedMetadataFromRoot(
            context,
            audio,
            directoryUri,
            preferPendingMetadata,
            useDefaultRootWhenDirectoryUriMissing
        )
    suspend fun saveMetadata(context: Context, audio: StoredEntry, json: String): Boolean =
        metadataWrites.saveMetadata(context, audio, json)
    suspend fun prepareLegacyMetadataUpgrade(context: Context) = metadataWrites.prepareLegacyMetadataUpgrade(context)
    suspend fun saveMetadataForLegacyUpgrade(
        context: Context,
        audio: StoredEntry,
        json: String,
        expectedAbsent: Boolean,
        knownMetadataEntry: StoredEntry? = null
    ): Boolean = metadataWrites.saveMetadataForLegacyUpgrade(context, audio, json, expectedAbsent, knownMetadataEntry)
    internal suspend fun ensureManagedLibraryManifest(context: Context): String = manifest.ensureManagedLibraryManifest(context)
    internal suspend fun writePendingAudioMetadata(
        context: Context,
        audioName: String,
        json: String,
        operationId: String? = null
    ): Boolean = coreMetadata.writePendingAudioMetadata(context, audioName, json, operationId)
    internal suspend fun promoteFinalizedPendingAudio(
        context: Context,
        audio: StoredEntry
    ): FinalizedPendingAudioPromotion? = audioFinalization.promoteFinalizedPendingAudio(context, audio)

    /** core 提交后先把可播放音频提升出 .tmp，资产增强在目录变更结束后继续执行 */
    internal suspend fun promoteCoreCommittedPendingAudio(
        context: Context,
        audio: StoredEntry,
        directoryUri: String? = null,
        promotePendingMetadata: Boolean = false,
        useDefaultRootWhenDirectoryUriMissing: Boolean = false
    ): StoredEntry? =
        audioFinalization.promoteCoreCommittedPendingAudio(
            context,
            audio,
            directoryUri,
            promotePendingMetadata,
            useDefaultRootWhenDirectoryUriMissing
        )

    /**
     * 将旧流程过早公开的普通音频退回 pending 名称，避免未完成标签写入的文件进入目录索引
     */
    internal suspend fun demotePublishedAudioForFinalization(
        context: Context,
        audio: StoredEntry,
        expectedMetadataFinalized: Boolean?
    ): StoredEntry? = audioFinalization.demotePublishedAudioForFinalization(context, audio, expectedMetadataFinalized)
    internal suspend fun deletePendingAudioMetadata(context: Context, audioName: String): Boolean =
        coreMetadata.deletePendingAudioMetadata(context, audioName)

    /** 只删除已确认属于某个已取消 operation 的提交前待处理文件对
     * directoryUri 用于迁移期间清理仍保留凭据的旧源目录
     */
    internal suspend fun cleanupCancelledPendingDownloadArtifacts(
        context: Context,
        stableKey: String,
        operationId: String,
        directoryUri: String? = null,
        useDefaultRootWhenDirectoryUriMissing: Boolean = false
    ): StartupRecoveryResult =
        cancelledCleanup.cleanupCancelledPendingDownloadArtifacts(
            context,
            stableKey,
            operationId,
            directoryUri,
            useDefaultRootWhenDirectoryUriMissing
        )

    /** 清空全部任务时基于一次完整根目录快照解析所有 operation 的待处理文件对
     * 避免按歌曲重复扫描 SAF, directoryUri 为空时沿用当前配置根目录
     */
    internal suspend fun cleanupCancelledPendingDownloadArtifacts(
        context: Context,
        operations: Collection<CancelledPendingDownloadOperation>,
        onProgress: (completedItems: Int, totalItems: Int) -> Unit = { _, _ -> },
        directoryUri: String? = null,
        useDefaultRootWhenDirectoryUriMissing: Boolean = false
    ): StartupRecoveryResult =
        cancelledCleanup.cleanupCancelledPendingDownloadArtifacts(
            context,
            operations,
            onProgress,
            directoryUri,
            useDefaultRootWhenDirectoryUriMissing
        )

    /**
     * 清空任务时收敛没有 operation 凭据的临时文件
     *
     * 新版本的下载 staging 全部位于 .tmp，该目录只承载可恢复的中间产物
     * 在用户明确执行清空后，未跨过 core commit 的 .tmp 项可以安全删除
     * 已跨过 core commit 的项仍按 metadata 和调用方快照保护，根目录旧版本
     * 产物只有在 metadata 可解析且明确不是 durable core 时才删除，避免误伤
     * 用户已有的正式音频
     */
    internal suspend fun cleanupUnownedPendingDownloadArtifactsForClear(
        context: Context,
        protectedReferences: Set<String> = emptySet(),
        onProgress: (completedItems: Int, totalItems: Int) -> Unit = { _, _ -> }
    ): StartupRecoveryResult =
        cancelledCleanup.cleanupUnownedPendingDownloadArtifactsForClear(context, protectedReferences, onProgress)
    suspend fun usesDocumentTree(context: Context): Boolean = directoryAccess.usesDocumentTree(context)

    /**
     * 存储 root 是否仍可解析: 用于区分"确实没有下载"与"SAF 列举瞬时失败"
     * 未配置自定义 SAF 目录时使用应用私有目录, 始终可解析; 配置了 SAF 树目录时
     * 只有该树仍可解析才算可用 (树不可解析时不允许回退到其他目录)
     */
    suspend fun probeStorageRoot(context: Context): ManagedDownloadRootProbeResult = directoryAccess.probeStorageRoot(context)
    suspend fun isStorageRootResolvable(context: Context): Boolean = directoryAccess.isStorageRootResolvable(context)

    /** 返回当前配置目录的稳定根标识
     * 用来区分换目录后的真实空结果和同目录的瞬时列举失败
     * 等价 URI 会归一到同一身份，因此重新选择同一目录仍视为同一根
     */
    suspend fun currentSnapshotRootKey(context: Context): String = directoryAccess.currentSnapshotRootKey(context)

    /** 返回指定操作源目录的稳定根标识, 避免迁移后当前配置遮蔽旧源目录 */
    internal suspend fun snapshotRootKeyForOperation(
        context: Context,
        directoryUri: String? = null,
        useDefaultRootWhenDirectoryUriMissing: Boolean = false
    ): String? = referenceAccess.snapshotRootKeyForOperation(context, directoryUri, useDefaultRootWhenDirectoryUriMissing)
    suspend fun readText(context: Context, reference: String): String? = readTextInStorage(context, reference)
    suspend fun hasReadableContent(context: Context, entry: StoredEntry): Boolean = hasReadableContentInStorage(context, entry)

    /**
     * 兼容旧业务调用，真正的删除只在策略验证后进入 typed 执行器
     */
    suspend fun deleteReferences(
        context: Context,
        references: Collection<String?>,
        onDeleteAttemptFinished: (String, Boolean) -> Unit = { _, _ -> }
    ): Set<String> = deletion.deleteReferences(context, references, onDeleteAttemptFinished)
    internal suspend fun deleteFullLibraryReferences(
        context: Context,
        references: Collection<String?>,
        onDeleteAttemptFinished: (String, Boolean) -> Unit = { _, _ -> }
    ): Set<String> = deletion.deleteFullLibraryReferences(context, references, onDeleteAttemptFinished)
    suspend fun saveAudioFromTemp(
        context: Context,
        tempFile: File,
        fileName: String,
        mimeType: String?,
        expectedSizeBytes: Long? = null,
        transferSizeVerified: Boolean = false,
        seedMetadataJson: String? = null,
        pendingMetadataJson: String? = null
    ): StoredEntry =
        audioCommit.saveAudioFromTemp(
            context,
            tempFile,
            fileName,
            mimeType,
            expectedSizeBytes,
            transferSizeVerified,
            seedMetadataJson,
            pendingMetadataJson
        )
    fun commitCoverBytes(context: Context, bytes: ByteArray, fileName: String, mimeType: String?): StoredEntry? =
        assetWrites.commitCoverBytes(context, bytes, fileName, mimeType)

    /** 封面 source 已落到临时流后直接提交，避免在 storage 层再次复制整块内容 */
    internal suspend fun persistRemoteCoverStream(
        context: Context,
        input: InputStream,
        fileName: String,
        mimeType: String?,
        expectedSizeBytes: Long? = null
    ): String? = assetWrites.persistRemoteCoverStream(context, input, fileName, mimeType, expectedSizeBytes)
    fun overwriteLyric(context: Context, fileName: String, content: String): String? =
        assetWrites.overwriteLyric(context, fileName, content)
    fun findLyricLocation(
        context: Context,
        songId: Long,
        candidateBaseNames: List<String>,
        translated: Boolean
    ): String? = lyrics.findLyricLocation(context, songId, candidateBaseNames, translated)
    fun writeLyrics(context: Context, songId: Long, baseName: String, content: String, translated: Boolean): String? =
        lyrics.writeLyrics(context, songId, baseName, content, translated)
    internal fun writeRomanizedLyrics(context: Context, songId: Long, baseName: String, content: String): String? =
        lyrics.writeRomanizedLyrics(context, songId, baseName, content)
    fun readLyrics(context: Context, song: SongItem, translated: Boolean): String? = lyrics.readLyrics(context, song, translated)
    fun readRomanizedLyrics(context: Context, song: SongItem): String? = lyrics.readRomanizedLyrics(context, song)
    fun readLyricsBundle(context: Context, song: SongItem): DownloadedLyricsBundle = lyrics.readLyricsBundle(context, song)

    /**
     * 读取下载歌词的首屏快路径, 优先恢复持久化索引以避免 SAF 全目录枚举
     */
    internal fun readLyricsBundleFast(
        context: Context,
        song: SongItem,
        allowColdSafProbe: Boolean = true
    ): DownloadedLyricsBundle = lyrics.readLyricsBundleFast(context, song, allowColdSafProbe)
    internal fun resolveLyricsBundleFromEntries(
        song: SongItem,
        candidateBaseNames: List<String> = buildManagedLyricBaseNames(song),
        lyricEntries: Collection<StoredEntry>,
        readText: (String) -> String?
    ): DownloadedLyricsBundle = lyricsSidecarLookup.resolveLyricsBundleFromEntries(song, candidateBaseNames, lyricEntries, readText)
    internal fun resolveDownloadedLyricsBundle(
        context: Context,
        song: SongItem,
        snapshot: DownloadLibrarySnapshot,
        readText: (String) -> String?,
        exists: (Context, String?) -> Boolean
    ): DownloadedLyricsBundle = lyrics.resolveDownloadedLyricsBundle(context, song, snapshot, readText, exists)
    internal fun findRomanizedLyricLocation(
        context: Context,
        songId: Long,
        candidateBaseNames: List<String>
    ): String? = lyrics.findRomanizedLyricLocation(context, songId, candidateBaseNames)
    fun toPlayableUri(reference: String?): String? = toPlayableUriInStorage(reference)

    /**
     * 为旧版快照恢复一个可播放的本地引用
     *
     * 旧 JSON/Room 行可能没有 mediaUri，或把已经失效的远端地址写进了
     * mediaUri。reference 仍是存储后端的权威地址，但只有本地路径和
     * content/file URI 可以进入播放链，避免把网络地址误当成下载文件
     */
    fun resolveStoredEntryPlaybackUri(entry: StoredEntry, allowPending: Boolean = false): String? =
        resolveStoredEntryPlaybackUriInStorage(entry, allowPending)
    suspend fun findCoverReference(context: Context, audio: StoredEntry): String? = coverLookup.findCoverReference(context, audio)

    /**
     * 迁移释放目录栅栏后收敛旧版本和新版本的待提交凭据
     *
     * 该入口只在迁移 Worker 完成后调用，避免把迁移期间的临时音频误删
     */
    internal suspend fun cleanupPersistedTerminalTemporaryWriteArtifacts(context: Context): StartupRecoveryResult =
        terminalCleanup.cleanupPersistedTerminalTemporaryWriteArtifacts(context)
    internal suspend fun reconcilePendingArtifactsAfterStorageMutation(context: Context): StartupRecoveryResult =
        artifactRecovery.reconcilePendingArtifactsAfterStorageMutation(context)
    internal suspend fun <T> readStoredEntryForMigration(
        context: Context,
        entry: StoredEntry,
        block: suspend (InputStream) -> T
    ): StorageLookupResult<Result<T>> = readStoredEntryForMigrationInStorage(context, entry, block)
    internal suspend fun deleteEnumeratedMigrationReferences(
        context: Context,
        references: Collection<TrustedManagedRef>,
        root: RootHandle,
        trustedReferencesSnapshot: Set<TrustedManagedRef>? = null,
        onDeleteStarted: (TrustedManagedRef) -> Unit = {},
        onDeleteFinished: (TrustedManagedRef) -> Unit = {}
    ): Map<TrustedManagedRef, StorageMutationResult> =
        migrationDeletion.deleteEnumeratedMigrationReferences(
            context,
            references,
            root,
            trustedReferencesSnapshot,
            onDeleteStarted,
            onDeleteFinished
        )
    internal fun isReferenceAllowedForManagedDelete(
        reference: String,
        trustedReferences: Set<String>,
        managedFileRoots: Collection<String>,
        managedTreeRoots: Collection<String>
    ): Boolean = isReferenceAllowedForManagedDeleteInStorage(reference, trustedReferences, managedFileRoots, managedTreeRoots)
    internal fun resolveRootBlocking(context: Context): RootHandle = directoryAccess.resolveRootBlocking(context)
    internal fun resolveRootBlocking(context: Context, directoryUriString: String?): RootHandle? = directoryAccess.resolveRootBlocking(context, directoryUriString)
    internal fun markAudioPublicationPending(
        context: Context,
        root: RootHandle,
        pending: StoredEntry,
        finalName: String = pending.logicalName
    ) = publicationReceipt.markAudioPublicationPending(context, root, pending, finalName)
    internal fun recordAudioPublicationTarget(
        context: Context,
        root: RootHandle,
        pending: StoredEntry,
        targetReference: String,
        targetFileIdentity: String? = null,
        targetName: String = pending.logicalName
    ) = publicationReceipt.recordAudioPublicationTarget(context, root, pending, targetReference, targetFileIdentity, targetName)
    internal fun isVerifiedAudioPublicationTarget(
        context: Context,
        root: RootHandle,
        pendingName: String,
        finalName: String,
        targetReference: String,
        pendingReference: String? = null,
        requireCompleteTarget: Boolean = true
    ): Boolean = publicationReceipt.isVerifiedAudioPublicationTarget(context, root, pendingName, finalName, targetReference, pendingReference, requireCompleteTarget)
    internal fun sealAudioPublicationReceipt(context: Context, root: RootHandle, audio: StoredEntry) = publicationReceipt.sealAudioPublicationReceipt(context, root, audio)
    internal suspend fun promotePendingAudio(
        context: Context,
        root: RootHandle,
        audio: StoredEntry,
        finalAudioName: String = audio.logicalName
    ): StoredEntry? = audioPromotion.promotePendingAudio(context, root, audio, finalAudioName)


    internal fun resolveSnapshotCacheKey(context: Context): String = directoryAccess.resolveSnapshotCacheKey(context)
    internal fun deleteTrustedReference(
        context: Context,
        reference: TrustedManagedRef
    ): StorageMutationResult = deletion.deleteTrustedReference(context, reference)
    internal fun buildManagedLyricBaseNames(
        song: SongItem,
        audioName: String? = null
    ): List<String> = lyricsSidecarLookup.buildManagedLyricBaseNames(song, audioName)
    internal suspend fun readDownloadedAudioMetadataEntriesDetailed(
        context: Context,
        entries: Collection<StoredEntry>,
        fullLibraryDelete: Boolean = false
    ): Map<String, ManagedMetadataReadResult> = metadata.readDownloadedAudioMetadataEntriesDetailed(context, entries, fullLibraryDelete)
    internal fun verifyDocumentCommittedLength(
        context: Context,
        uri: Uri,
        expectedSizeBytes: Long,
        description: String
    ): Long = verifyDocumentCommittedLengthInStorage(context, uri, expectedSizeBytes, description)
    internal fun readTemporaryDirectoryEntries(
        context: Context,
        root: RootHandle,
        forceRefresh: Boolean,
        rootAlreadyRefreshed: Boolean = false
    ): TemporaryDirectoryEntries = temporaryRoot.readTemporaryDirectoryEntries(context, root, forceRefresh, rootAlreadyRefreshed)
    internal fun recoverPreparedTerminalTemporaryWriteFinalizations(
        context: Context
    ): StartupRecoveryResult = terminalCleanup.recoverPreparedTerminalTemporaryWriteFinalizations(context)
    internal suspend fun collectStartupRecoveryResults(collector: FlowCollector<StartupRecoveryResult>): Nothing =
        startupRecovery.results.collect(collector)
    @VisibleForTesting
    internal fun snapshotJobsForTest(): Set<Job> =
        checkNotNull(snapshotScope.coroutineContext[Job]).children.toSet()
    @VisibleForTesting
    internal fun snapshotCacheStoreForTest(): ManagedDownloadSnapshotCacheStore = snapshotCacheStore
    @VisibleForTesting
    internal fun settingsForTest(): ManagedDownloadStorageSettings = settings
    @VisibleForTesting
    internal fun rootResolverForTest(): ManagedDownloadRootResolver = rootResolver
    @VisibleForTesting
    internal fun treeDirectoriesForTest(): ManagedDownloadTreeDirectories = treeDirectories
    @VisibleForTesting
    internal fun migrationProgressSessionForTest(): ManagedDownloadMigrationProgressSession = migrationProgressSession
    @VisibleForTesting internal fun invalidateSnapshotForTest() = snapshotCacheStore.invalidate(null)
    @VisibleForTesting internal fun bootstrapForTest() = bootstrap
    @VisibleForTesting internal fun directoryAccessForTest() = directoryAccess
    @VisibleForTesting internal fun fastIndexForTest() = fastIndex
    @VisibleForTesting internal fun lyricsForTest() = lyrics
    @VisibleForTesting internal fun manifestForTest() = manifest
    @VisibleForTesting internal fun metadataForTest() = metadata
    @VisibleForTesting internal fun migrationDeletionForTest() = migrationDeletion
    @VisibleForTesting internal fun migrationScanForTest() = migrationScan
    @VisibleForTesting internal fun publicationReceiptForTest() = publicationReceipt
    @VisibleForTesting internal fun snapshotPublicationForTest() = snapshotPublication
    @VisibleForTesting internal fun treeAudioPromotionForTest() = treeAudioPromotion
    @VisibleForTesting internal fun treeChildRegistryForTest() = treeChildRegistry
    @VisibleForTesting internal fun <T> withSnapshotBuildLockForTest(block: () -> T): T = synchronized(snapshotBuildLock, block)
}
