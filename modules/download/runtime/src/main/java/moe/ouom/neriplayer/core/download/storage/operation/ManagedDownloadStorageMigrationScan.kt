package moe.ouom.neriplayer.core.download.storage.operation

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.*
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.storage.DOWNLOAD_TEMPORARY_DIR_NAME
import moe.ouom.neriplayer.core.download.storage.MANAGED_DOWNLOAD_STORAGE_TAG as TAG
import moe.ouom.neriplayer.core.download.storage.audioExtensions
import moe.ouom.neriplayer.core.download.storage.PENDING_AUDIO_WRITE_MARKER
import moe.ouom.neriplayer.core.download.storage.backend.ManagedTemporaryWriteArtifacts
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
import moe.ouom.neriplayer.core.download.storage.tree.query.ManagedDownloadTreeChildQuery
import moe.ouom.neriplayer.data.model.download.DownloadedAudioMetadata
import moe.ouom.neriplayer.data.model.download.storage.StorageMutationResult
import moe.ouom.neriplayer.data.model.download.storage.StorageReference

private val pendingAudioSuffix = Regex(
    """\.[1-9][0-9]*|\.[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}\.pending"""
)
private val providerOrdinal = Regex(""" \([1-9][0-9]*\)(?=$|\.[^.]+$)""")

// 恢复时兼容的任意短 token 不能作为共享目录里的删除凭据
internal fun isManagedTemporaryFileName(name: String): Boolean {
    val original = name.replace(providerOrdinal, "")
    if (ManagedTemporaryWriteArtifacts.managedWriteToken(original) != null) return true
    val audio = ManagedDownloadTreeNaming.metadataAudioName(name)
    if (audio != null && audio.substringAfterLast('.', "").lowercase() in audioExtensions &&
        ManagedDownloadTreeNaming.isPendingMetadataName(name, audio)
    ) return true
    val marker = original.lastIndexOf(PENDING_AUDIO_WRITE_MARKER)
    if (marker <= 0) return false
    val extension = original.substring(0, marker).substringAfterLast('.', "").lowercase()
    return extension in audioExtensions &&
        pendingAudioSuffix.matches(original.substring(marker + PENDING_AUDIO_WRITE_MARKER.length))
}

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
        try {
            when (root) {
                is RootHandle.FileRoot -> {
                    val children = root.dir.listFiles()
                        ?: throw ManagedDownloadMigrationException.transient("迁移前无法检查临时目录")
                    for (directory in children) {
                        if (!isTemporaryDirectoryName(directory.name) ||
                            Files.isSymbolicLink(directory.toPath()) || !directory.isDirectory
                        ) continue
                        cleanTemporaryFiles(directory, deletedReferences)
                    }
                }
                is RootHandle.TreeRoot -> {
                    val refresh = treeChildRegistry.refreshTreeChildrenWithStatus(context, root.tree)
                    requireCompleteMigrationDirectoryScan(root, refresh.isComplete)
                    for (child in refresh.children) {
                        if (child.isDirectory && isTemporaryDirectoryName(child.name)) {
                            cleanTemporaryDocuments(context, root, child, deletedReferences)
                        }
                    }
                }
            }
        } finally {
            deletion.forgetDeletedReferencesFromCaches(deletedReferences)
        }
        if (deletedReferences.isNotEmpty()) {
            NPLogger.i(TAG, "迁移前清理下载临时条目: count=${deletedReferences.size}")
        }
        return true
    }

    private fun isTemporaryDirectoryName(name: String): Boolean =
        ManagedDownloadTreeNaming.matchesManagedSubdirectoryName(name, DOWNLOAD_TEMPORARY_DIR_NAME)

    private fun cleanTemporaryFiles(directory: File, deleted: MutableSet<String>) {
        val files = directory.listFiles()
            ?: throw ManagedDownloadMigrationException.transient("迁移前无法枚举 .tmp")
        for (file in files) {
            if (!isManagedTemporaryFileName(file.name) || Files.isSymbolicLink(file.toPath()) || !file.isFile) continue
            if (!file.delete() && file.exists()) {
                throw ManagedDownloadMigrationException.transient("迁移前无法删除下载临时文件")
            }
            deleted += file.absolutePath
        }
        if (directory.list()?.isEmpty() == true && directory.delete()) {
            deleted += directory.absolutePath
        }
    }

    private fun cleanTemporaryDocuments(
        context: Context,
        root: RootHandle.TreeRoot,
        child: QueriedTreeChild,
        deleted: MutableSet<String>
    ) {
        val directory = treeChildRegistry.toDocumentFile(context, root.tree, child)
            ?: throw ManagedDownloadMigrationException.transient("迁移前无法读取 .tmp")
        val listing = ManagedDownloadTreeChildQuery.queryChildrenApart(context, directory)
        if (listing == null || !listing.isComplete) {
            throw ManagedDownloadMigrationException.transient("迁移前无法完整枚举 .tmp")
        }
        if (listing.hasUnidentifiedChildren) NPLogger.w(TAG, "迁移前 .tmp 有认不出来源的条目，保留它们和目录")
        var retained = listing.hasUnidentifiedChildren
        for (file in listing.children) {
            if (file.isIdentified && !file.isDirectory && isManagedTemporaryFileName(file.name)) {
                deleteTemporaryDocument(context, file.documentUri, deleted)
            } else {
                retained = true
            }
        }
        if (retained) return
        // SAF 删除目录会递归删除子项，必须在删除文件后独立确认目录为空
        val remaining = ManagedDownloadTreeChildQuery.queryChildrenApart(context, directory)
        if (remaining == null || !remaining.isComplete || remaining.hasUnidentifiedChildren || remaining.children.isNotEmpty()) return
        // 空目录只删除一次，重试时提供方可能已经复用了这个路径
        if (directory.delete()) deleted += directory.uri.toString()
    }

    private fun deleteTemporaryDocument(context: Context, uri: Uri, deleted: MutableSet<String>) {
        val reference = TrustedManagedRef(reference = StorageReference.SafRef(uri), externalReference = uri.toString())
        when (deletion.deleteTrustedReference(context, reference)) {
            StorageMutationResult.Deleted, StorageMutationResult.Missing -> deleted += uri.toString()
            else -> throw ManagedDownloadMigrationException.transient("迁移前无法删除下载临时条目")
        }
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
            rootEntries = refresh.rootEntries.filterNot { it.isDirectory && isTemporaryDirectoryName(it.name) },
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
