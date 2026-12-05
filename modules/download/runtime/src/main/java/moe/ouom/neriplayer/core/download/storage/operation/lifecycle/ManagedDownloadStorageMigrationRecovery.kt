package moe.ouom.neriplayer.core.download.storage.operation.lifecycle

import android.content.Context
import kotlinx.coroutines.CancellationException
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.*
import moe.ouom.neriplayer.core.download.MigrationRecoveryTargetResolution
import moe.ouom.neriplayer.core.download.OrphanMigrationReplacementRecoveryResult
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.storage.COVER_SUBDIRECTORY
import moe.ouom.neriplayer.core.download.storage.LYRIC_SUBDIRECTORY
import moe.ouom.neriplayer.core.download.storage.MANAGED_DOWNLOAD_STORAGE_TAG as TAG
import moe.ouom.neriplayer.core.download.storage.commit.ManagedDownloadStorageCommitWriter
import moe.ouom.neriplayer.core.download.storage.commit.sameManagedMigrationStoredEntryIdentity
import moe.ouom.neriplayer.core.download.storage.commit.sameMigrationReplacementBackupIdentity
import moe.ouom.neriplayer.core.download.storage.migration.plan.CopiedMigrationEntry
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedDownloadMigrationException
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedMigrationCleanupReceipt
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedMigrationCopyReceipt
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedMigrationEntry
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedMigrationReplacementJournal
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedMigrationReplacementPlan
import moe.ouom.neriplayer.core.download.storage.migration.plan.toCopiedMigrationEntry
import moe.ouom.neriplayer.core.download.storage.migration.recovery.ManagedDownloadMigrationFinalizer
import moe.ouom.neriplayer.core.download.storage.migration.recovery.ManagedMigrationDeletedSourceCopyReceiptRecoveryPlan
import moe.ouom.neriplayer.core.download.storage.migration.recovery.canReuseMigrationTargetDigest
import moe.ouom.neriplayer.core.download.storage.migration.recovery.mergePersistedMigrationCleanupReceipts
import moe.ouom.neriplayer.core.download.storage.migration.recovery.migrationSourceEntryCount
import moe.ouom.neriplayer.core.download.storage.migration.recovery.selectOrphanedMigrationReplacementPlans
import moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadRootHandle as RootHandle
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeDirectories
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeNaming
import moe.ouom.neriplayer.data.model.download.DownloadedAudioMetadata

internal class ManagedDownloadStorageMigrationRecovery(
    private val commitWriter: ManagedDownloadStorageCommitWriter,
    private val migrationFinalizer: ManagedDownloadMigrationFinalizer,
    private val treeDirectories: ManagedDownloadTreeDirectories,
    private val migrationReceipts: ManagedDownloadStorageMigrationReceipts
) {
    internal suspend fun applyDeletedSourceCopyReceiptRecoveryPlan(
        context: Context,
        targetRoot: RootHandle,
        journal: ManagedMigrationReplacementJournal,
        plan: ManagedMigrationDeletedSourceCopyReceiptRecoveryPlan
    ): ManagedMigrationReplacementJournal {
        if (
            plan.promoteCandidates.isEmpty() &&
            plan.rollbackCandidates.isEmpty() &&
            plan.preserveCandidates.isEmpty()
        ) {
            return journal
        }

        val targetResolver = DeletedSourceTargetResolver(context, targetRoot)
        plan.rollbackCandidates.forEach { receipt ->
            // 目标不存在时已经完成回滚，仍存在时用身份和摘要保护用户文件
            val targetResolution = targetResolver.resolveTarget(receipt)
            if (targetResolution.alreadyRestored) {
                return@forEach
            }
            val target = targetResolution.entry
            val copied = receipt.toCopiedMigrationEntry(
                original = sourceEntryFor(receipt),
                targetEntry = target ?: receipt.targetEntry
            )
            val failed = migrationFinalizer.rollbackMigratedEntries(
                context = context,
                copiedEntries = listOf(copied),
                targetRoot = targetRoot
            )
            if (failed > 0) {
                throw ManagedDownloadMigrationException.transient(
                    "迁移缺失源目标回滚暂时失败: ${receipt.targetEntry.name}"
                )
            }
        }

        val cleanupReceipts = buildList {
            (plan.promoteCandidates + plan.preserveCandidates).forEach { receipt ->
                val target = targetResolver.resolveTarget(receipt).entry
                    ?: throw ManagedDownloadMigrationException.transient(
                        "迁移缺失源目标暂时不可用: ${receipt.targetEntry.name}"
                    )
                val targetDigest = migrationReceipts.readMigrationTargetDigest(context, target)
                add(
                    ManagedMigrationCleanupReceipt(
                        sourceReference = receipt.sourceReference,
                        sourceName = receipt.sourceName,
                        sourceSubdirectory = receipt.sourceSubdirectory,
                        targetEntry = target,
                        targetDigest = targetDigest,
                        sourceLogicalCreatedAtMs = receipt.sourceLogicalCreatedAtMs,
                        sourceCreatedAtSource = receipt.sourceCreatedAtSource,
                        sourceCreatedAtConfidence = receipt.sourceCreatedAtConfidence
                    )
                )
            }
        }
        val mergedCleanupReceipts = mergePersistedMigrationCleanupReceipts(
            persisted = journal.cleanupReceipts,
            current = cleanupReceipts
        )
        return journal.copy(
            cleanupReceipts = mergedCleanupReceipts,
            sourceEntryCount = migrationSourceEntryCount(
                sourceEntries = journal.sourceEntries,
                cleanupReceipts = mergedCleanupReceipts
            ),
            sourceEntriesComplete = true,
            deletedSourceAudioCount = maxOf(
                journal.deletedSourceAudioCount,
                plan.deletedSourceAudioCount
            )
        )
    }

    private fun sourceEntryFor(receipt: ManagedMigrationCopyReceipt): ManagedMigrationEntry {
        val reference = receipt.sourceReference.trim()
        return ManagedMigrationEntry(
            subdirectory = receipt.sourceSubdirectory,
            entry = StoredEntry(
                name = receipt.sourceName,
                reference = reference,
                mediaUri = reference,
                localFilePath = reference.takeIf { it.startsWith("/") },
                sizeBytes = receipt.sourceSizeBytes.coerceAtLeast(0L),
                lastModifiedMs = receipt.sourceLastModifiedMs.coerceAtLeast(0L),
                isDirectory = false
            ),
            metadata = DownloadedAudioMetadata(
                createdAtMs = receipt.sourceLogicalCreatedAtMs,
                createdAtSource = receipt.sourceCreatedAtSource,
                createdAtConfidence = receipt.sourceCreatedAtConfidence
            )
        )
    }

    private inner class DeletedSourceTargetResolver(
        private val context: Context,
        private val targetRoot: RootHandle
    ) {
        fun expectedTargetDigest(receipt: ManagedMigrationCopyReceipt): String? {
            receipt.verifiedTargetDigest
                ?.trim()
                ?.takeIf(String::isNotBlank)
                ?.let { return it }
            // 复制凭据落盘后元数据可能已经改写，改写前的源摘要不能证明目标内容
            return receipt.sourceDigest
                ?.trim()
                ?.takeIf(String::isNotBlank)
                ?.takeUnless { ManagedDownloadTreeNaming.isMetadataName(receipt.sourceName) }
        }

        val targetCandidatesBySubdirectory = mutableMapOf<
            String?,
            List<StoredEntry>?
        >()

        fun targetCandidates(subdirectory: String?): List<StoredEntry>? {
            if (targetCandidatesBySubdirectory.containsKey(subdirectory)) {
                return targetCandidatesBySubdirectory[subdirectory]
            }
            val refresh = try {
                if (subdirectory == null) {
                    treeDirectories.refreshRootEntries(
                        context = context,
                        root = targetRoot
                    ).let { result -> result.entries to result.isComplete }
                } else {
                    treeDirectories.refreshSubdirectoryEntries(
                        context = context,
                        root = targetRoot,
                        subdirectory = subdirectory
                    ).let { result -> result.entries to result.isComplete }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                throw ManagedDownloadMigrationException.transient(
                    "迁移恢复目标枚举暂时失败",
                    error
                )
            }
            val entries = refresh.first.takeIf { refresh.second }
            targetCandidatesBySubdirectory[subdirectory] = entries
            return entries
        }

        suspend fun resolveTarget(
            receipt: ManagedMigrationCopyReceipt
        ): MigrationRecoveryTargetResolution {
            val target = statMigrationTargetEntry(
                context = context,
                targetRoot = targetRoot,
                expected = receipt.targetEntry
            )
            if (target != null) {
                val expectedDigest = expectedTargetDigest(receipt)
                val actualDigest = expectedDigest?.let { migrationReceipts.readMigrationTargetDigest(context, target) }
                if (
                    sameManagedMigrationStoredEntryIdentity(receipt.targetEntry, target) &&
                    (expectedDigest == null || actualDigest.equals(expectedDigest, true))
                ) {
                    return MigrationRecoveryTargetResolution(
                        entry = target,
                        alreadyRestored = false
                    )
                }
                val backup = receipt.replacementBackup
                if (
                    backup != null &&
                    isRestoredMigrationReplacementTarget(
                        expectedTarget = receipt.targetEntry,
                        actualTarget = target,
                        replacementBackup = backup,
                        targetDigest = actualDigest,
                        expectedTargetDigest = expectedDigest
                    )
                ) {
                    return MigrationRecoveryTargetResolution(
                        entry = target,
                        alreadyRestored = true
                    )
                }
                throw ManagedDownloadMigrationException.targetChanged(
                    if (sameManagedMigrationStoredEntryIdentity(receipt.targetEntry, target)) {
                        "迁移恢复目标内容已发生变化: ${receipt.targetEntry.name}"
                    } else {
                        "迁移恢复目标文档已发生变化: ${receipt.targetEntry.name}"
                    }
                )
            }

            val backup = receipt.replacementBackup
                ?: return MigrationRecoveryTargetResolution(
                    entry = null,
                    alreadyRestored = false
                )
            val candidates = targetCandidates(receipt.sourceSubdirectory)
                ?: return MigrationRecoveryTargetResolution(
                    entry = null,
                    alreadyRestored = false
                )
            val matchingName = candidates.filter { candidate ->
                !candidate.isDirectory && candidate.name == receipt.targetEntry.name
            }
            if (matchingName.size > 1) {
                throw ManagedDownloadMigrationException.targetChanged(
                    "迁移恢复目标名称存在多个候选: ${receipt.targetEntry.name}"
                )
            }
            val candidate = matchingName.singleOrNull()
                ?: return MigrationRecoveryTargetResolution(
                    entry = null,
                    alreadyRestored = false
                )
            val expectedDigest = expectedTargetDigest(receipt)
            val actualDigest = expectedDigest?.let { migrationReceipts.readMigrationTargetDigest(context, candidate) }
            if (
                isRestoredMigrationReplacementTarget(
                    expectedTarget = receipt.targetEntry,
                    actualTarget = candidate,
                    replacementBackup = backup,
                    targetDigest = actualDigest,
                    expectedTargetDigest = expectedDigest
                )
            ) {
                return MigrationRecoveryTargetResolution(
                    entry = candidate,
                    alreadyRestored = true
                )
            }
            throw ManagedDownloadMigrationException.targetChanged(
                "迁移恢复目标文档身份无法确认: ${receipt.targetEntry.name}"
            )
        }
    }

    internal suspend fun recoverOrphanedMigrationReplacements(
        context: Context,
        targetRoot: RootHandle,
        journal: ManagedMigrationReplacementJournal,
        missingSourceReferences: Iterable<String>,
        persistedCopyReceiptReferences: Iterable<String>
    ): OrphanMigrationReplacementRecoveryResult {
        val plans = selectOrphanedMigrationReplacementPlans(
            journal = journal,
            missingSourceReferences = missingSourceReferences,
            persistedCopyReceiptReferences = persistedCopyReceiptReferences
        )
        if (plans.isEmpty()) {
            return OrphanMigrationReplacementRecoveryResult(
                resolvedReferences = emptySet(),
                unresolvedReferences = emptySet()
            )
        }
        val refresh = try {
            treeDirectories.refreshManagedMigrationEntries(context, targetRoot)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            throw ManagedDownloadMigrationException.transient(
                "迁移孤儿替换目标枚举暂时失败",
                error
            )
        }
        if (!refresh.isComplete) {
            throw ManagedDownloadMigrationException.transient(
                "迁移孤儿替换目标枚举不完整，保留替换事务等待恢复"
            )
        }

        fun entriesFor(subdirectory: String?): List<StoredEntry> = when (subdirectory) {
            null -> refresh.rootEntries
            COVER_SUBDIRECTORY -> refresh.coverEntries
            LYRIC_SUBDIRECTORY -> refresh.lyricEntries
            else -> emptyList()
        }

        val resolved = linkedSetOf<String>()
        val unresolved = linkedSetOf<String>()
        plans.forEach { plan ->
            val candidates = entriesFor(plan.subdirectory).filter { entry ->
                !entry.isDirectory && entry.name == plan.backupName
            }
            if (candidates.size > 1) {
                throw ManagedDownloadMigrationException.targetChanged(
                    "迁移孤儿替换备份存在多个候选: ${plan.backupName}"
                )
            }
            val backup = candidates.singleOrNull()
            val target = entriesFor(plan.subdirectory).firstOrNull { entry ->
                !entry.isDirectory && entry.name == plan.targetName
            }
            when {
                backup != null && !sameMigrationReplacementBackupIdentity(
                    plan.targetEntry,
                    backup
                ) -> {
                    unresolved += plan.sourceReference
                    NPLogger.w(
                        TAG,
                        "迁移孤儿替换备份身份变化，保留事务: ${plan.backupName}"
                    )
                }

                backup != null -> {
                    val copied = CopiedMigrationEntry(
                        original = sourceEntryFor(journal, plan),
                        copiedEntry = plan.targetEntry,
                        createdNew = false,
                        replacementBackup = backup,
                        sourceAuthoritative = true
                    )
                    if (commitWriter.restoreMigrationReplacement(
                            context = context,
                            root = targetRoot,
                            copied = copied
                        )
                    ) {
                        resolved += plan.sourceReference
                    } else {
                        unresolved += plan.sourceReference
                        NPLogger.w(
                            TAG,
                            "迁移孤儿替换备份恢复未确认，保留事务: ${plan.backupName}"
                        )
                    }
                }

                targetIsUnchanged(plan.targetEntry, target) -> {
                    // 目标仍是迁移前的同一文件，说明替换尚未开始
                    resolved += plan.sourceReference
                }

                else -> {
                    unresolved += plan.sourceReference
                    NPLogger.w(
                        TAG,
                        "迁移孤儿替换缺少可恢复目标，保留事务: ${plan.targetName}"
                    )
                }
            }
        }
        return OrphanMigrationReplacementRecoveryResult(
            resolvedReferences = resolved,
            unresolvedReferences = unresolved
        )
    }

    private fun sourceEntryFor(journal: ManagedMigrationReplacementJournal, plan: ManagedMigrationReplacementPlan): ManagedMigrationEntry {
        val source = journal.sourceEntries.firstOrNull { entry ->
            entry.sourceReference.trim() == plan.sourceReference.trim()
        }
        val sourceReference = plan.sourceReference.trim()
        return ManagedMigrationEntry(
            subdirectory = plan.subdirectory,
            entry = StoredEntry(
                name = source?.sourceName ?: plan.targetName,
                reference = sourceReference,
                mediaUri = sourceReference,
                localFilePath = sourceReference.takeIf { it.startsWith("/") },
                sizeBytes = source?.sizeBytes?.coerceAtLeast(0L)
                    ?: plan.targetEntry.sizeBytes.coerceAtLeast(0L),
                lastModifiedMs = source?.lastModifiedMs?.coerceAtLeast(0L)
                    ?: plan.targetEntry.lastModifiedMs.coerceAtLeast(0L),
                isDirectory = false
            )
        )
    }

    private fun targetIsUnchanged(
        expected: StoredEntry,
        actual: StoredEntry?
    ): Boolean {
        if (actual == null || !sameManagedMigrationStoredEntryIdentity(expected, actual)) {
            return false
        }
        return canReuseMigrationTargetDigest(
            expectedSizeBytes = expected.sizeBytes,
            actualSizeBytes = actual.sizeBytes,
            expectedLastModifiedMs = expected.lastModifiedMs,
            actualLastModifiedMs = actual.lastModifiedMs
        )
    }
}
