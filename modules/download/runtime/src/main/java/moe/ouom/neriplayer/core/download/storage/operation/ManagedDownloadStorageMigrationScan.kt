package moe.ouom.neriplayer.core.download.storage.operation

import android.content.Context
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.*
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.storage.DOWNLOAD_TEMPORARY_DIR_NAME
import moe.ouom.neriplayer.core.download.storage.MANAGED_DOWNLOAD_STORAGE_TAG as TAG
import moe.ouom.neriplayer.core.download.storage.audioExtensions
import moe.ouom.neriplayer.core.download.storage.backend.TrustedManagedRef
import moe.ouom.neriplayer.core.download.storage.facade.*
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedDownloadMigrationEntryCollector
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedDownloadMigrationException
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedDownloadMigrationNamePlanner
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedDownloadMigrationPolicy
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedDownloadMigrationTargetIndexBuilder
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedMigrationEntry
import moe.ouom.neriplayer.core.download.storage.COVER_SUBDIRECTORY
import moe.ouom.neriplayer.core.download.storage.LYRIC_SUBDIRECTORY
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedMigrationReplacementJournal
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedMigrationTargetIndex
import moe.ouom.neriplayer.core.download.storage.migration.recovery.mergePersistedMigrationReplacementPlan
import moe.ouom.neriplayer.core.download.storage.operation.content.*
import moe.ouom.neriplayer.core.download.storage.operation.content.ManagedDownloadStorageDeletion
import moe.ouom.neriplayer.core.download.storage.operation.content.ManagedDownloadStorageMetadata
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.*
import moe.ouom.neriplayer.core.download.storage.recovery.*
import moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadRootHandle as RootHandle
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeChildRegistry
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeDirectories
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeNaming
import moe.ouom.neriplayer.core.download.storage.tree.cache.QueriedTreeChild
import moe.ouom.neriplayer.data.model.download.DownloadedAudioMetadata
import moe.ouom.neriplayer.data.model.download.storage.StorageMutationResult
import moe.ouom.neriplayer.data.model.download.storage.StorageReference

internal class ManagedDownloadStorageMigrationScan(
    private val treeChildRegistry: ManagedDownloadTreeChildRegistry,
    private val treeDirectories: ManagedDownloadTreeDirectories,
    private val deletion: ManagedDownloadStorageDeletion,
    private val directoryAccess: ManagedDownloadStorageDirectoryAccess,
    private val metadata: ManagedDownloadStorageMetadata
) {
    internal suspend fun discardMigrationTemporaryDirectory(
        context: Context,
        directoryUri: String?
    ): Boolean = withContext(Dispatchers.IO) {
        val root = directoryAccess.resolveRoot(context, directoryUri)
            ?: return@withContext false
        discardMigrationTemporaryDirectory(context, root)
    }

    /**
     * 完整列出源目录根和封面、歌词目录里的全部文件，不按是否还关联歌曲过滤
     *
     * 删到一半的迁移里，歌曲音频和元数据已删而封面、歌词还在，受管过滤会漏掉它们
     */
    internal fun listMigrationSourceFiles(
        context: Context,
        root: RootHandle
    ): List<ManagedMigrationEntry> {
        val refresh = treeDirectories.refreshManagedMigrationEntries(context, root)
        requireCompleteMigrationDirectoryScan(
            root = root,
            isComplete = refresh.isComplete
        )
        return migrationSourceFilesFrom(refresh)
    }

    /**
     * 恢复收尾同时需要受管条目和全部源文件：只列举一次源目录（SAF 上一次完整列举要几秒），
     * 两份清单来自同一个快照，也不会彼此不一致
     */
    internal fun scanMigrationSources(
        context: Context,
        root: RootHandle,
        allowMetadataLessAudio: Boolean
    ): MigrationSourceScan {
        val refresh = treeDirectories.refreshManagedMigrationEntries(context, root)
        requireCompleteMigrationDirectoryScan(
            root = root,
            isComplete = refresh.isComplete
        )
        return MigrationSourceScan(
            managedEntries = managedMigrationEntriesFrom(context, refresh, allowMetadataLessAudio),
            allFiles = migrationSourceFilesFrom(refresh)
        )
    }

    private fun migrationSourceFilesFrom(
        refresh: ManagedDownloadTreeDirectories.ManagedMigrationEntriesRefresh
    ): List<ManagedMigrationEntry> {
        return buildList {
            refresh.rootEntries.filterNot(StoredEntry::isDirectory).forEach { entry ->
                add(ManagedMigrationEntry(subdirectory = null, entry = entry))
            }
            refresh.coverEntries.filterNot(StoredEntry::isDirectory).forEach { entry ->
                add(ManagedMigrationEntry(subdirectory = COVER_SUBDIRECTORY, entry = entry))
            }
            refresh.lyricEntries.filterNot(StoredEntry::isDirectory).forEach { entry ->
                add(ManagedMigrationEntry(subdirectory = LYRIC_SUBDIRECTORY, entry = entry))
            }
        }
    }

    internal fun collectManagedMigrationEntries(
        context: Context,
        root: RootHandle,
        allowMetadataLessAudio: Boolean
    ): List<ManagedMigrationEntry> {
        val refresh = treeDirectories.refreshManagedMigrationEntries(context, root)
        requireCompleteMigrationDirectoryScan(
            root = root,
            isComplete = refresh.isComplete
        )
        return managedMigrationEntriesFrom(context, refresh, allowMetadataLessAudio)
    }

    private fun managedMigrationEntriesFrom(
        context: Context,
        refresh: ManagedDownloadTreeDirectories.ManagedMigrationEntriesRefresh,
        allowMetadataLessAudio: Boolean
    ): List<ManagedMigrationEntry> {
        val rootEntries = refresh.rootEntries.filterNot(StoredEntry::isDirectory)
        val metadataEntries = rootEntries.filter { ManagedDownloadTreeNaming.isMetadataName(it.name) }
        val coverEntries = refresh.coverEntries
        val lyricEntries = refresh.lyricEntries
        val metadataEntriesByAudioName = metadataEntries
            .mapNotNull { entry ->
                ManagedDownloadTreeNaming.metadataAudioName(entry.name)?.let { audioName ->
                    audioName to entry
                }
            }
            .groupBy { it.first }
            .mapValues { (audioName, entries) ->
                entries.minWithOrNull(
                    compareBy(
                        { ManagedDownloadTreeNaming.metadataNameOrdinal(it.second.name, audioName) ?: Int.MAX_VALUE },
                        { it.second.name }
                    )
                )!!.second
            }
        val audioLastModifiedByName = rootEntries
            .asSequence()
            .filter { entry -> entry.extension in audioExtensions }
            .associate { entry -> entry.name to entry.lastModifiedMs }
        val parsedMetadataByAudioName = metadata.parseDownloadedAudioMetadataBatch(
            context = context,
            entries = metadataEntriesByAudioName.map { (audioName, entry) ->
                audioName to entry
            }
        ).mapNotNull { (audioName, metadata) ->
            metadata?.let {
                audioName to enrichMigrationMetadataTemporalFields(
                    metadata = it,
                    audioLastModifiedMs = audioLastModifiedByName[audioName]
                )
            }
        }.toMap()
        return ManagedDownloadMigrationEntryCollector.collect(
            rootEntries = rootEntries,
            coverEntries = coverEntries,
            lyricEntries = lyricEntries,
            parsedMetadataByAudioName = parsedMetadataByAudioName,
            allowMetadataLessAudio = allowMetadataLessAudio
        )
    }

    internal fun requireMigrationSourceHasNoPendingArtifacts(
        context: Context,
        sourceRoot: RootHandle
    ) {
        discardMigrationTemporaryDirectory(context, sourceRoot)
    }

    internal fun discardMigrationTemporaryDirectory(
        context: Context,
        root: RootHandle
    ): Boolean {
        val deletedReferences = linkedSetOf<String>()
        when (root) {
            is RootHandle.FileRoot -> {
                val children = root.dir.listFiles()
                    ?: throw ManagedDownloadMigrationException.transient(
                        "迁移前无法检查源目录临时文件"
                    )
                children
                    .asSequence()
                    .filter(File::isDirectory)
                    .filter { directory ->
                        ManagedDownloadTreeNaming.matchesManagedSubdirectoryName(
                            directory.name,
                            DOWNLOAD_TEMPORARY_DIR_NAME
                        )
                    }
                    .forEach { directory ->
                        if (!directory.deleteRecursively() && directory.exists()) {
                            throw ManagedDownloadMigrationException.transient(
                                "迁移前无法删除源目录 .tmp"
                            )
                        }
                        deletedReferences += directory.absolutePath
                    }
            }

            is RootHandle.TreeRoot -> {
                val refresh = treeChildRegistry.refreshTreeChildrenWithStatus(
                    context = context,
                    parent = root.tree
                )
                if (!refresh.isComplete) {
                    throw ManagedDownloadMigrationException.transient(
                        "迁移前源目录枚举不完整，暂缓处理临时文件"
                    )
                }
                refresh.children
                    .asSequence()
                    .filter(QueriedTreeChild::isDirectory)
                    .filter { child ->
                        ManagedDownloadTreeNaming.matchesManagedSubdirectoryName(
                            child.name,
                            DOWNLOAD_TEMPORARY_DIR_NAME
                        )
                    }
                    .forEach { child ->
                        val directory = treeChildRegistry.toDocumentFile(
                            context,
                            root.tree,
                            child
                        ) ?: throw ManagedDownloadMigrationException.transient(
                            "迁移前无法读取源目录 .tmp"
                        )
                        when (
                            deletion.deleteTrustedReference(
                                context,
                                TrustedManagedRef(
                                    reference = StorageReference.SafRef(directory.uri),
                                    externalReference = directory.uri.toString()
                                )
                            )
                        ) {
                            StorageMutationResult.Deleted,
                            StorageMutationResult.Missing -> {
                                deletedReferences += directory.uri.toString()
                            }
                            StorageMutationResult.OutOfScope,
                            StorageMutationResult.PermissionLost,
                            is StorageMutationResult.ProviderFailure,
                            is StorageMutationResult.Unsupported -> {
                                throw ManagedDownloadMigrationException.transient(
                                    "迁移前无法删除源目录 .tmp"
                                )
                            }
                        }
                    }
            }
        }
        deletion.forgetDeletedReferencesFromCaches(deletedReferences)
        if (deletedReferences.isNotEmpty()) {
            NPLogger.i(
                TAG,
                "迁移前已整体删除 .tmp 目录: count=${deletedReferences.size}"
            )
        }
        return true
    }

    internal fun buildMigrationTargetIndex(
        context: Context,
        targetRoot: RootHandle,
        skipMetadataParsing: Boolean = false
    ): ManagedMigrationTargetIndex {
        val refresh = treeDirectories.refreshManagedMigrationEntries(context, targetRoot)
        requireCompleteMigrationDirectoryScan(
            root = targetRoot,
            isComplete = refresh.isComplete
        )
        val parsedMetadataByAudioName = if (skipMetadataParsing) {
            null
        } else {
            val metadataEntries = refresh.rootEntries
                .asSequence()
                .filterNot(StoredEntry::isDirectory)
                .filter { entry -> ManagedDownloadTreeNaming.isMetadataName(entry.name) }
                .mapNotNull { entry ->
                    ManagedDownloadTreeNaming.metadataAudioName(entry.name)?.let { audioName ->
                        audioName to entry
                    }
                }
                .groupBy({ (audioName, _) -> audioName }, { (_, entry) -> entry })
                .mapNotNull { (audioName, entries) ->
                    entries.minWithOrNull(
                        compareBy(
                            { candidate ->
                                ManagedDownloadTreeNaming.metadataNameOrdinal(
                                    candidate.name,
                                    audioName
                                ) ?: Int.MAX_VALUE
                            },
                            StoredEntry::name
                        )
                    )?.let { entry -> audioName to entry }
                }
            metadata.parseDownloadedAudioMetadataBatch(
                context = context,
                entries = metadataEntries
            ).mapNotNull { (audioName, metadata) ->
                metadata?.let { audioName to it }
            }.toMap()
        }
        return ManagedDownloadMigrationTargetIndexBuilder.build(
            rootEntries = refresh.rootEntries,
            coverEntries = refresh.coverEntries,
            lyricEntries = refresh.lyricEntries,
            parsedMetadataByAudioName = parsedMetadataByAudioName
        )
    }
}

internal fun buildMigrationNamePlan(
    entries: List<ManagedMigrationEntry>,
    targetIndex: ManagedMigrationTargetIndex,
    sourceMetadataByAudioName: Map<String, DownloadedAudioMetadata>,
    replacementBackupNamespace: String = "migration"
) = ManagedDownloadMigrationNamePlanner.buildNamePlan(
    entries = entries.map(ManagedMigrationEntry::toRef),
    targetIndex = targetIndex,
    sourceMetadataByAudioName = sourceMetadataByAudioName,
    replacementBackupNamespace = replacementBackupNamespace
)

internal fun enrichMigrationMetadataTemporalFields(
    metadata: DownloadedAudioMetadata,
    audioLastModifiedMs: Long?
): DownloadedAudioMetadata {
    val fallbackTimestamp = audioLastModifiedMs?.takeIf { it > 0L } ?: return metadata
    if (
        metadata.createdAtMs?.let { it > 0L } == true ||
            metadata.sourceCreatedAtMs?.let { it > 0L } == true
    ) {
        return metadata.copy(
            sourceModifiedAtMs = metadata.sourceModifiedAtMs?.takeIf { it > 0L } ?: fallbackTimestamp
        )
    }
    return metadata.copy(
        createdAtMs = fallbackTimestamp,
        createdAtSource = metadata.createdAtSource ?: "MTIME",
        createdAtConfidence = metadata.createdAtConfidence ?: "INFERRED",
        sourceModifiedAtMs = metadata.sourceModifiedAtMs?.takeIf { it > 0L } ?: fallbackTimestamp
    )
}

internal fun requireCompleteMigrationDirectoryScan(
    root: RootHandle,
    isComplete: Boolean
) {
    if (isComplete) {
        return
    }
    throw ManagedDownloadMigrationException.transient(
        "迁移目录枚举不完整: root=${root.javaClass.simpleName}"
    )
}

internal fun restoreStoredEntryLastModified(entry: StoredEntry, lastModifiedMs: Long) {
    if (lastModifiedMs <= 0L) {
        return
    }
    val localFile = entry.localFilePath
        ?.let(::File)
        ?.takeIf(File::exists)
    if (localFile != null) {
        if (!localFile.setLastModified(lastModifiedMs)) {
            throw IOException("无法保留迁移文件修改时间: ${entry.name}")
        }
        return
    }
    // SAF Provider 决定物理时间，来源时间保存在元数据中
}

internal fun migrationMimeTypeFor(entry: ManagedMigrationEntry): String {
    return ManagedDownloadMigrationPolicy.mimeTypeFor(entry.toRef())
}

internal fun migrationCopyParallelism(sourceRoot: RootHandle, targetRoot: RootHandle): Int {
    return ManagedDownloadMigrationPolicy.copyParallelism(
        usesTreeRoot = sourceRoot is RootHandle.TreeRoot || targetRoot is RootHandle.TreeRoot
    )
}

internal fun migrationRewriteParallelism(targetRoot: RootHandle): Int {
    return ManagedDownloadMigrationPolicy.rewriteParallelism(
        usesTreeRoot = targetRoot is RootHandle.TreeRoot
    )
}

internal fun migrationDeleteParallelism(root: RootHandle): Int {
    return ManagedDownloadMigrationPolicy.deleteParallelism(
        usesTreeRoot = root is RootHandle.TreeRoot
    )
}

internal fun mergePersistedReplacementPlan(
    fromDirectoryUri: String?,
    toDirectoryUri: String?,
    generatedPlan: moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedMigrationNamePlan,
    persistedJournal: ManagedMigrationReplacementJournal?
): moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedMigrationNamePlan {
    if (persistedJournal == null) return generatedPlan
    if (
        !areEquivalentDirectoryUris(fromDirectoryUri, persistedJournal.fromDirectoryUri) ||
        !areEquivalentDirectoryUris(toDirectoryUri, persistedJournal.toDirectoryUri)
    ) {
        throw ManagedDownloadMigrationException.transient(
            "迁移替换事务目录已变化，保留事务等待恢复"
        )
    }
    return mergePersistedMigrationReplacementPlan(
        generatedPlan = generatedPlan,
        persistedJournal = persistedJournal
    )
}

internal data class MigrationSourceScan(
    val managedEntries: List<ManagedMigrationEntry>,
    val allFiles: List<ManagedMigrationEntry>
)
