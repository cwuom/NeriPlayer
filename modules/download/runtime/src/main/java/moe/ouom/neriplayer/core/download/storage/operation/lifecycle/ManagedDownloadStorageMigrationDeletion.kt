package moe.ouom.neriplayer.core.download.storage.operation.lifecycle

import android.content.Context
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.*
import moe.ouom.neriplayer.core.download.MigrationReplacementBackupCandidate
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.ValidatedMigrationReplacementBackup
import moe.ouom.neriplayer.core.download.storage.COVER_SUBDIRECTORY
import moe.ouom.neriplayer.core.download.storage.LYRIC_SUBDIRECTORY
import moe.ouom.neriplayer.core.download.storage.MANAGED_DOWNLOAD_STORAGE_TAG as TAG
import moe.ouom.neriplayer.core.download.storage.backend.TrustedManagedRef
import moe.ouom.neriplayer.core.download.storage.commit.sameManagedMigrationStoredEntryIdentity
import moe.ouom.neriplayer.core.download.storage.delete.ManagedDownloadReferenceDeleteExecutor
import moe.ouom.neriplayer.core.download.storage.facade.*
import moe.ouom.neriplayer.core.download.storage.facade.isMissingReplacementBackup
import moe.ouom.neriplayer.core.download.storage.migration.plan.CopiedMigrationEntry
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedMigrationCleanupResult
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedMigrationProgressReporter
import moe.ouom.neriplayer.core.download.storage.operation.*
import moe.ouom.neriplayer.core.download.storage.operation.content.*
import moe.ouom.neriplayer.core.download.storage.operation.content.ManagedDownloadStorageDeletion
import moe.ouom.neriplayer.core.download.storage.operation.content.contentReferenceAliasesForTrust
import moe.ouom.neriplayer.core.download.storage.operation.content.inspectStorageReference
import moe.ouom.neriplayer.core.download.storage.operation.content.isConfirmedStorageMutation
import moe.ouom.neriplayer.core.download.storage.operation.content.toMigrationDeletionResult
import moe.ouom.neriplayer.core.download.storage.operation.content.trustedManagedRef
import moe.ouom.neriplayer.core.download.storage.operation.migrationDeleteParallelism
import moe.ouom.neriplayer.core.download.storage.recovery.*
import moe.ouom.neriplayer.core.download.storage.reference.ManagedDownloadReferenceIo
import moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadRootHandle as RootHandle
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeDirectories
import moe.ouom.neriplayer.data.model.download.storage.StorageMutationResult

/** 要求源文件不变时，一个文件最多尝试删除几次；每次之前都重新核对 */
private const val MIGRATION_GUARDED_DELETE_ATTEMPTS = 3
private const val MIGRATION_GUARDED_DELETE_RETRY_DELAY_MS = 50L

internal class ManagedDownloadStorageMigrationDeletion(
    private val migrationCleanupTrustLock: Mutex,
    private val referenceDeleteExecutor: ManagedDownloadReferenceDeleteExecutor,
    private val treeDirectories: ManagedDownloadTreeDirectories,
    private val deletion: ManagedDownloadStorageDeletion
) {
    internal suspend fun deleteEnumeratedMigrationReferences(
        context: Context,
        references: Collection<TrustedManagedRef>,
        root: RootHandle,
        trustedReferencesSnapshot: Set<TrustedManagedRef>? = null,
        onDeleteStarted: (TrustedManagedRef) -> Unit = {},
        onDeleteFinished: (TrustedManagedRef) -> Unit = {},
        sourceGuard: MigrationSourceGuard? = null
    ): Map<TrustedManagedRef, StorageMutationResult> = deleteEnumeratedMigrationReferencesImpl(context, references, root, trustedReferencesSnapshot, onDeleteStarted, onDeleteFinished, sourceGuard)

    internal suspend fun deleteEnumeratedMigrationReferencesImpl(
        context: Context,
        references: Collection<TrustedManagedRef>,
        root: RootHandle,
        trustedReferencesSnapshot: Set<TrustedManagedRef>? = null,
        onDeleteStarted: (TrustedManagedRef) -> Unit = {},
        onDeleteFinished: (TrustedManagedRef) -> Unit = {},
        sourceGuard: MigrationSourceGuard? = null
    ): Map<TrustedManagedRef, StorageMutationResult> =
        migrationCleanupTrustLock.withLock {
            val expectations = sourceGuard?.expectations.orEmpty()
            if (references.isEmpty()) return@withLock emptyMap()
            var enumeratedEntries: Map<String, StoredEntry> = emptyMap()
            val trustedReferences = trustedReferencesSnapshot ?: try {
                val refresh = treeDirectories.refreshManagedMigrationEntries(context, root)
                if (refresh.isComplete) {
                    enumeratedEntries = (refresh.rootEntries + refresh.coverEntries + refresh.lyricEntries)
                        .associateBy { trustedManagedRef(it.reference).externalReference }
                    trustedReferencesFromMigrationRefresh(refresh)
                } else {
                    null
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                NPLogger.w(TAG, "迁移清理前枚举源目录失败，保留全部源文件: count=${references.size}", error)
                val result = error.toMigrationDeletionResult()
                return@withLock references.associateWith { result }
            } ?: run {
                val result = StorageMutationResult.ProviderFailure(
                    IllegalStateException("迁移删除前的完整枚举未完成")
                )
                return@withLock references.associateWith { result }
            }
            val trustedReferenceSet = trustedReferences.mapTo(linkedSetOf()) {
                it.externalReference
            }
            // 整个批次复用不可变的完整枚举信任快照, 只允许快照中的引用进入删除
            val trustedByExternalReference = trustedReferences.associateBy(
                TrustedManagedRef::externalReference
            )
            // 要求源文件不变时，删除前这次列举里和复制时不同（或找不到对应条目）的源文件保留不删：
            // 目标里没有这次改动，删了就丢了。其余源文件照常删除
            val changedSources = references.filter { reference ->
                val expected = expectations[reference.externalReference] ?: return@filter false
                val current = enumeratedEntries[reference.externalReference]
                val changed = current == null || expected.differsFrom(current)
                if (changed) {
                    NPLogger.w(
                        TAG,
                        "迁移删除前发现源文件已在复制后变化: name=${expected.name}->${current?.name}, " +
                            "size=${expected.sizeBytes}->${current?.sizeBytes}, " +
                            "mtime=${expected.lastModifiedMs}->${current?.lastModifiedMs}, " +
                            "directory=${current?.isDirectory}"
                    )
                }
                changed
            }.toSet()
            if (changedSources.isNotEmpty()) {
                NPLogger.w(TAG, "迁移删除前有源文件变化，保留这些源文件: changed=${changedSources.size}, count=${references.size}")
                // 先把"保留"落盘，再删别的源文件：落盘失败就一个都不删
                try {
                    sourceGuard?.onSourcesRetained?.invoke(
                        changedSources.mapTo(linkedSetOf()) { it.externalReference }
                    )
                } catch (error: kotlinx.coroutines.CancellationException) {
                    throw error
                } catch (error: Throwable) {
                    // 不能当作普通删除失败：那样上层会以为这一批只是删失败了，照样切换目录
                    throw MigrationSourceRetentionFailure(error)
                }
            }
            val eligibleReferences = references.asSequence()
                .mapNotNull { reference ->
                    if (reference in changedSources) {
                        null
                    } else if (reference.externalReference in trustedByExternalReference) {
                        reference
                    } else {
                        NPLogger.w(
                            TAG,
                            "迁移删除引用未来自当前完整枚举，保留源: " +
                                "reference=${reference.externalReference} " +
                                "root=${rootIdentityForLog(root)}"
                        )
                        null
                    }
                }
                .distinctBy(TrustedManagedRef::externalReference)
                .toList()
            val eligibleResults = if (eligibleReferences.isEmpty()) {
                emptyMap()
            } else if (expectations.isNotEmpty()) {
                deleteGuardedReferences(
                    context = context,
                    root = root,
                    references = eligibleReferences,
                    trustedReferenceSet = trustedReferenceSet,
                    sourceGuard = checkNotNull(sourceGuard),
                    onDeleteStarted = onDeleteStarted,
                    onDeleteFinished = onDeleteFinished
                )
            } else {
                val deletePolicy = deletion.buildManagedDeletePolicy(
                    context = context,
                    allowedRoot = root,
                    trustedReferences = trustedReferenceSet
                )
                val deleteParallelism = migrationDeleteParallelism(root).coerceAtLeast(1)
                val startedAtMs = System.currentTimeMillis()
                val deleteResult = referenceDeleteExecutor.deleteReferencesConcurrently(
                    context = context,
                    references = eligibleReferences,
                    deletePolicy = deletePolicy,
                    parallelism = deleteParallelism,
                    onDeleteStarted = onDeleteStarted,
                    onDeleteAttemptFinished = { reference, _ ->
                        onDeleteFinished(reference)
                    }
                )
                val unresolvedReferences = eligibleReferences.filterNot { reference ->
                    reference.externalReference in deleteResult.deletedReferences
                }
                val classifyLimiter = Semaphore(deleteParallelism)
                val unresolvedResults = coroutineScope {
                    unresolvedReferences.map { reference ->
                        async(Dispatchers.IO) {
                            classifyLimiter.withPermit {
                                try {
                                    classifyMigrationDeleteFailure(context, reference)
                                } catch (error: CancellationException) {
                                    throw error
                                } catch (error: Throwable) {
                                    error.toMigrationDeletionResult()
                                }
                            }
                        }
                    }.awaitAll()
                        .mapIndexed { index, result ->
                            unresolvedReferences[index].externalReference to result
                        }
                        .toMap()
                }
                val resultsByExternalReference = eligibleReferences.associate { reference ->
                    reference.externalReference to if (
                        reference.externalReference in deleteResult.deletedReferences
                    ) {
                        StorageMutationResult.Deleted
                    } else {
                        unresolvedResults[reference.externalReference]
                            ?: StorageMutationResult.ProviderFailure(
                                IllegalStateException("迁移源文件删除结果缺失")
                            )
                    }
                }
                NPLogger.d(
                    TAG,
                    "迁移源清理完成: requested=${eligibleReferences.size}, unresolved=${unresolvedReferences.size}, " +
                        "costMs=${System.currentTimeMillis() - startedAtMs}, " +
                        "parallelism=$deleteParallelism"
                )
                resultsByExternalReference
            }
            buildMap {
                references.forEach { reference ->
                    put(
                        reference,
                        if (reference in changedSources) {
                            StorageMutationResult.Unsupported(MIGRATION_SOURCE_CHANGED_OPERATION)
                        } else {
                            eligibleResults[reference.externalReference]
                                ?: StorageMutationResult.OutOfScope
                        }
                    )
                }
            }
        }

    private enum class SourceRecheck { UNCHANGED, CHANGED, UNAVAILABLE }

    /**
     * 要求源文件不变时逐个删除：每个文件都在自己的任务里先核对、紧接着删除，删除失败要重试时再核对一次。
     * 核对和删除之间只剩一次 Provider 调用的时间；SAF 没有"内容不变才删除"的操作，这一点无法再缩短
     */
    private suspend fun deleteGuardedReferences(
        context: Context,
        root: RootHandle,
        references: List<TrustedManagedRef>,
        trustedReferenceSet: Set<String>,
        sourceGuard: MigrationSourceGuard,
        onDeleteStarted: (TrustedManagedRef) -> Unit,
        onDeleteFinished: (TrustedManagedRef) -> Unit
    ): Map<String, StorageMutationResult> = coroutineScope {
        val parallelism = migrationDeleteParallelism(root).coerceAtLeast(1)
        val limiter = Semaphore(parallelism)
        // 保留记录要按顺序落盘：并发写日志会互相覆盖
        val retentionLock = Mutex()
        val startedAtMs = System.currentTimeMillis()
        val results = references.map { reference ->
            async(Dispatchers.IO) {
                limiter.withPermit {
                    val key = reference.externalReference
                    var started = false
                    // 只删这次完整列举里出现过的引用：deleteOnce 不再自己校验根目录
                    var outcome: StorageMutationResult? =
                        StorageMutationResult.OutOfScope.takeIf { key !in trustedReferenceSet }
                    for (attempt in 1..MIGRATION_GUARDED_DELETE_ATTEMPTS) {
                        if (outcome != null) break
                        when (recheckSourceBeforeDelete(context, root, key, sourceGuard)) {
                            SourceRecheck.CHANGED -> {
                                NPLogger.w(TAG, "迁移删除前发现源文件已变化，保留: ${sourceGuard.expectations[key]?.name}")
                                retentionLock.withLock {
                                    try {
                                        sourceGuard.onSourcesRetained(setOf(key))
                                    } catch (error: CancellationException) {
                                        throw error
                                    } catch (error: Throwable) {
                                        throw MigrationSourceRetentionFailure(error)
                                    }
                                }
                                outcome = StorageMutationResult.Unsupported(MIGRATION_SOURCE_CHANGED_OPERATION)
                            }
                            SourceRecheck.UNAVAILABLE -> outcome = StorageMutationResult.ProviderFailure(
                                IllegalStateException("删除前无法重新确认源文件")
                            )
                            SourceRecheck.UNCHANGED -> {
                                if (!started) {
                                    started = true
                                    onDeleteStarted(reference)
                                }
                                val deleted = try {
                                    deleteOnce(context, key)
                                } catch (error: CancellationException) {
                                    throw error
                                } catch (error: Throwable) {
                                    NPLogger.w(TAG, "迁移清理删除失败: $key", error)
                                    false
                                }
                                if (deleted) outcome = StorageMutationResult.Deleted
                            }
                        }
                        if (outcome != null) break
                        delay(MIGRATION_GUARDED_DELETE_RETRY_DELAY_MS * attempt)
                    }
                    onDeleteFinished(reference)
                    key to (outcome ?: try {
                        classifyMigrationDeleteFailure(context, reference)
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Throwable) {
                        error.toMigrationDeletionResult()
                    })
                }
            }
        }.awaitAll().toMap()
        NPLogger.d(
            TAG,
            "迁移源清理完成: requested=${references.size}, " +
                "unresolved=${results.values.count { it != StorageMutationResult.Deleted }}, " +
                "costMs=${System.currentTimeMillis() - startedAtMs}, parallelism=$parallelism, guarded=true"
        )
        results
    }

    /**
     * 只发一次删除请求：不换别名、不换删除方式、不在内部重试。引用已经在这次完整列举的信任集合里，
     * 重试由调用方在重新核对之后决定
     */
    private fun deleteOnce(context: Context, key: String): Boolean {
        return when {
            key.startsWith("content://") ->
                try {
                    android.provider.DocumentsContract.deleteDocument(context.contentResolver, android.net.Uri.parse(key))
                } catch (error: java.io.FileNotFoundException) {
                    false
                }
            key.startsWith("file://") -> android.net.Uri.parse(key).path?.let { path -> java.io.File(path).delete() } ?: false
            key.startsWith("/") -> java.io.File(key).delete()
            else -> false
        }
    }

    /** 删除前重新查一个源文件：不见了或属性和复制时不同算变化，查不到（Provider 出错）不删、按失败重试 */
    private suspend fun recheckSourceBeforeDelete(
        context: Context,
        root: RootHandle,
        key: String,
        sourceGuard: MigrationSourceGuard
    ): SourceRecheck {
        val expected = sourceGuard.expectations[key] ?: return SourceRecheck.UNCHANGED
        val probe = StoredEntry(
            name = expected.name,
            reference = key,
            mediaUri = key,
            localFilePath = key.takeIf { it.startsWith("/") },
            sizeBytes = expected.sizeBytes,
            lastModifiedMs = expected.lastModifiedMs,
            isDirectory = false
        )
        val attributes = when (val found = lookupMigrationTargetEntry(context, root, probe)) {
            is MigrationTargetLookup.Found ->
                if (expected.differsFrom(found.entry)) SourceRecheck.CHANGED else SourceRecheck.UNCHANGED
            MigrationTargetLookup.Missing -> SourceRecheck.CHANGED
            MigrationTargetLookup.Unavailable -> SourceRecheck.UNAVAILABLE
        }
        val contentCheck = sourceGuard.contentCheck
        if (attributes != SourceRecheck.UNCHANGED || contentCheck == null) return attributes
        return when (contentCheck(key)) {
            MigrationSourceContentCheck.UNCHANGED -> SourceRecheck.UNCHANGED
            MigrationSourceContentCheck.SOURCE_CHANGED -> SourceRecheck.CHANGED
            MigrationSourceContentCheck.UNVERIFIED -> SourceRecheck.UNAVAILABLE
        }
    }

    internal suspend fun deleteEnumeratedMigrationReference(
        context: Context,
        reference: TrustedManagedRef,
        root: RootHandle
    ): StorageMutationResult {
        // 在一次短事务内完成列举和删除，避免并发清理让另一个 Worker 使用失效凭据
        return migrationCleanupTrustLock.withLock {
            val trustedReferences = try {
                enumerateCompleteRootReferences(context, root)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                NPLogger.w(TAG, "迁移清理前枚举目录失败，保留文件: ${reference.externalReference}", error)
                return@withLock error.toMigrationDeletionResult()
            } ?: return@withLock StorageMutationResult.ProviderFailure(
                IllegalStateException("迁移删除前的完整枚举未完成")
            )
            val enumeratedReference = trustedReferences.firstOrNull { trusted ->
                trusted.externalReference == reference.externalReference
            } ?: run {
                NPLogger.w(
                    TAG,
                    "迁移删除引用未来自当前完整枚举，保留源: ${reference.externalReference}"
                )
                return@withLock StorageMutationResult.OutOfScope
            }
            try {
                val deleted = deletion.deleteInternal(
                    context = context,
                    reference = enumeratedReference.externalReference,
                    allowedRoot = root,
                    trustedReferences = trustedReferences.mapTo(linkedSetOf()) {
                        it.externalReference
                    },
                    invalidateSnapshot = false
                )
                if (deleted) {
                    StorageMutationResult.Deleted
                } else {
                    classifyMigrationDeleteFailure(context, reference)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                NPLogger.w(TAG, "迁移清理删除失败: ${reference.externalReference}", error)
                error.toMigrationDeletionResult()
            }
        }
    }

    internal fun enumerateCompleteRootReferences(
        context: Context,
        root: RootHandle
    ): Set<TrustedManagedRef>? {
        // 迁移清理必须依赖一次完整的根目录和侧载目录列举
        // 只列根目录会把嵌套的 Covers 和 Lyrics 文件遗留下来
        val refresh = treeDirectories.refreshManagedMigrationEntries(context, root)
        if (!refresh.isComplete) {
            return null
        }
        return trustedReferencesFromMigrationRefresh(refresh)
    }

    internal suspend fun cleanupMigrationReplacementBackups(
        context: Context,
        targetRoot: RootHandle,
        copiedEntries: List<CopiedMigrationEntry>,
        progressTracker: ManagedMigrationProgressReporter? = null
    ): ManagedMigrationCleanupResult {
        val candidates = copiedEntries.mapNotNull { copied ->
            copied.replacementBackup?.let { backup ->
                MigrationReplacementBackupCandidate(
                    backup = backup,
                    subdirectory = copied.original.subdirectory
                )
            }
        }.distinctBy { candidate -> candidate.backup.reference }
        if (candidates.isEmpty()) {
            return ManagedMigrationCleanupResult(
                failedFiles = 0,
                retryableFailedFiles = 0
            )
        }
        val total = candidates.size
        val refresh = try {
            treeDirectories.refreshManagedMigrationEntries(context, targetRoot)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            NPLogger.w(TAG, "迁移替换备份清理枚举失败: ${error.message}", error)
            null
        }
        if (refresh == null || !refresh.isComplete) {
            candidates.forEach { candidate ->
                progressTracker?.startCleanup(total, candidate.backup.name)
                progressTracker?.finishCleanup(candidate.backup.name)
            }
            return ManagedMigrationCleanupResult(
                failedFiles = total,
                retryableFailedFiles = total
            )
        }
        fun entriesFor(subdirectory: String?): List<StoredEntry> = when (subdirectory) {
            null -> refresh.rootEntries
            COVER_SUBDIRECTORY -> refresh.coverEntries
            LYRIC_SUBDIRECTORY -> refresh.lyricEntries
            else -> emptyList()
        }
        val validated = mutableListOf<ValidatedMigrationReplacementBackup>()
        var failed = 0
        var retryable = 0
        candidates.forEach { candidate ->
            val backup = candidate.backup
            progressTracker?.startCleanup(total, backup.name)
            val actual = entriesFor(candidate.subdirectory).firstOrNull { entry ->
                !entry.isDirectory && entry.name == backup.name
            }
            when {
                actual == null && isMissingReplacementBackup(context, targetRoot, backup) -> {
                    progressTracker?.finishCleanup(backup.name)
                }
                actual == null -> {
                    failed++
                    NPLogger.w(TAG, "迁移替换备份不在当前目标树，保留: ${backup.reference}")
                    progressTracker?.finishCleanup(backup.name)
                }
                !sameManagedMigrationStoredEntryIdentity(backup, actual) -> {
                    failed++
                    NPLogger.w(TAG, "迁移替换备份身份已变化，保留: ${backup.name}")
                    progressTracker?.finishCleanup(backup.name)
                }
                else -> {
                    validated += ValidatedMigrationReplacementBackup(
                        actual = actual
                    )
                }
            }
        }
        if (validated.isNotEmpty()) {
            val references = validated.map { candidate ->
                trustedManagedRef(candidate.actual.reference)
            }
            val results = deleteEnumeratedMigrationReferences(
                context = context,
                references = references,
                root = targetRoot,
                trustedReferencesSnapshot = trustedReferencesFromMigrationRefresh(refresh),
                onDeleteStarted = { reference ->
                    progressTracker?.startCleanup(total, reference.externalReference)
                },
                onDeleteFinished = { reference ->
                    progressTracker?.finishCleanup(reference.externalReference)
                }
            )
            validated.forEach { candidate ->
                val reference = trustedManagedRef(candidate.actual.reference)
                val result = results[reference] ?: StorageMutationResult.ProviderFailure(
                    IOException("replacement backup delete result missing")
                )
                if (!result.isConfirmedStorageMutation()) {
                    failed++
                    if (
                        result is StorageMutationResult.ProviderFailure ||
                        result is StorageMutationResult.PermissionLost
                    ) {
                        retryable++
                    }
                    NPLogger.w(TAG, "迁移替换备份清理未确认: ${candidate.actual.reference}")
                }
            }
        }
        return ManagedMigrationCleanupResult(
            failedFiles = failed,
            retryableFailedFiles = retryable
        )
    }
}

internal fun rootIdentityForLog(root: RootHandle): String {
    return when (root) {
        is RootHandle.FileRoot -> root.dir.absolutePath
        is RootHandle.TreeRoot -> root.tree.uri.toString()
    }
}

internal fun trustedReferencesFromMigrationRefresh(
    refresh: ManagedDownloadTreeDirectories.ManagedMigrationEntriesRefresh
): Set<TrustedManagedRef> {
    return buildSet {
        (refresh.rootEntries + refresh.coverEntries + refresh.lyricEntries).forEach { entry ->
            add(trustedManagedRef(entry.reference))
            contentReferenceAliasesForTrust(entry.reference).forEach { alias ->
                add(trustedManagedRef(alias))
            }
        }
    }
}

internal fun classifyMigrationDeleteFailure(
    context: Context,
    reference: TrustedManagedRef
): StorageMutationResult {
    return try {
        when (val access = inspectStorageReference(
            context,
            reference.externalReference
        )) {
            ManagedDownloadReferenceIo.AccessResult.Missing -> {
                StorageMutationResult.Missing
            }
            ManagedDownloadReferenceIo.AccessResult.PermissionLost -> {
                StorageMutationResult.PermissionLost
            }
            is ManagedDownloadReferenceIo.AccessResult.ProviderFailure -> {
                StorageMutationResult.ProviderFailure(access.error)
            }
            ManagedDownloadReferenceIo.AccessResult.Accessible -> {
                StorageMutationResult.ProviderFailure(
                    IllegalStateException("迁移源文件删除未确认")
                )
            }
        }
    } catch (error: CancellationException) {
        throw error
    } catch (_: SecurityException) {
        StorageMutationResult.PermissionLost
    } catch (error: Throwable) {
        StorageMutationResult.ProviderFailure(error)
    }
}

internal const val MIGRATION_SOURCE_CHANGED_OPERATION = "source changed after copy"

/** 保留源文件的记录没能落盘：一个源文件都没删，整个迁移事务按这个原因失败 */
internal class MigrationSourceRetentionFailure(cause: Throwable) : RuntimeException(cause)

/** 删除前核对源文件用：复制时看到的源文件，以及决定保留某些源文件时先调用的落盘回调 */
internal class MigrationSourceGuard(
    val expectations: Map<String, MigrationSourceExpectation>,
    val onSourcesRetained: suspend (Set<String>) -> Unit,
    /** 每批删除前按内容核对一个源文件（以及它的目标）；null 时只比较属性 */
    val contentCheck: (suspend (String) -> MigrationSourceContentCheck)? = null
)

internal enum class MigrationSourceContentCheck {
    /** 源文件内容和复制时一样，目标仍是校验过的字节：可以删 */
    UNCHANGED,
    /** 源文件内容变了，或无法证明没变：留在旧目录 */
    SOURCE_CHANGED,
    /** 读不到或目标不再是校验过的字节：这次不删，按失败重试 */
    UNVERIFIED
}

/**
 * 复制时看到的源文件。删除前的完整列举和它不一致（改名、变成目录、大小或修改时间不同，
 * 或原本知道的值变成未知），说明复制后源文件可能被改过，目标里没有这次改动，不能删。
 * 复制时就不知道的值（0）不参与比较
 */
internal data class MigrationSourceExpectation(
    val name: String,
    val sizeBytes: Long,
    val lastModifiedMs: Long
) {
    fun differsFrom(current: StoredEntry): Boolean {
        if (current.isDirectory || current.name != name) return true
        val sizeChanged = sizeBytes > 0L && current.sizeBytes != sizeBytes
        val timeChanged = lastModifiedMs > 0L && current.lastModifiedMs != lastModifiedMs
        return sizeChanged || timeChanged
    }
}
