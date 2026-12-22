package moe.ouom.neriplayer.core.download.storage.facade

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.MigrationSourceContentCheck
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.*
import moe.ouom.neriplayer.core.download.MigrationResult
import moe.ouom.neriplayer.core.download.storage.MANAGED_DOWNLOAD_STORAGE_TAG as TAG
import moe.ouom.neriplayer.core.download.storage.audioExtensions
import moe.ouom.neriplayer.core.download.storage.migration.copy.ManagedDownloadMigrationCopyWorker
import moe.ouom.neriplayer.core.download.storage.migration.copy.ManagedMigrationCopyResult
import moe.ouom.neriplayer.core.download.storage.migration.copy.collectReusableMigrationCopyPairs
import moe.ouom.neriplayer.core.download.storage.migration.copy.requireSuccessfulMigrationCopies
import moe.ouom.neriplayer.core.download.storage.migration.plan.CopiedMigrationEntry
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedDownloadMigrationException
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedDownloadMigrationNamePlanner
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedMigrationCopyReceipt
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedMigrationEntry
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.MigrationCleanupStep
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedMigrationNamePlan
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedMigrationProgressReporter
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedMigrationReplacementJournal
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedMigrationReplacementJournalPhase
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedMigrationSourceEntry
import moe.ouom.neriplayer.core.download.storage.migration.plan.resolveMinimumMigrationAudioCount
import moe.ouom.neriplayer.core.download.storage.migration.plan.toCopiedMigrationEntry
import moe.ouom.neriplayer.core.download.storage.migration.progress.ManagedDownloadMigrationProgressSession
import moe.ouom.neriplayer.core.download.storage.migration.recovery.ManagedDownloadMigrationFinalizer
import moe.ouom.neriplayer.core.download.storage.migration.recovery.ManagedMetadataRepairCandidate
import moe.ouom.neriplayer.core.download.storage.migration.recovery.committedMigrationReceiptsMeetAudioMinimum
import moe.ouom.neriplayer.core.download.storage.migration.recovery.hasCompleteMigrationCleanupReceipts
import moe.ouom.neriplayer.core.download.storage.migration.recovery.mergePersistedMigrationCleanupReceipts
import moe.ouom.neriplayer.core.download.storage.migration.recovery.mergePersistedMigrationTargetNames
import moe.ouom.neriplayer.core.download.storage.migration.recovery.migrationSourceEntryCount
import moe.ouom.neriplayer.core.download.storage.migration.recovery.persistedMigrationJournalTargetNames
import moe.ouom.neriplayer.core.download.storage.migration.recovery.planDeletedSourceCopyReceiptRecovery
import moe.ouom.neriplayer.core.download.storage.migration.recovery.reconcileMigrationSourceManifest
import moe.ouom.neriplayer.core.download.storage.migration.recovery.removeDeletedMigrationSources
import moe.ouom.neriplayer.core.download.storage.migration.recovery.shouldRetryActiveMigrationJournal
import moe.ouom.neriplayer.core.download.storage.migration.recovery.shouldUseDirectMigrationReceiptValidation
import moe.ouom.neriplayer.core.download.storage.migration.recovery.upgradeLegacyMigrationReplacementJournal
import moe.ouom.neriplayer.core.download.storage.operation.*
import moe.ouom.neriplayer.core.download.storage.operation.ManagedDownloadStorageDirectoryAccess
import moe.ouom.neriplayer.core.download.storage.operation.ManagedDownloadStorageMigrationScan
import moe.ouom.neriplayer.core.download.storage.operation.areEquivalentDirectoryUris
import moe.ouom.neriplayer.core.download.storage.operation.buildMigrationNamePlan
import moe.ouom.neriplayer.core.download.storage.operation.content.*
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.*
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageMigrationDeletion
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageMigrationReceipts
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageMigrationRecovery
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageSnapshotPublication
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.mergeMigrationCopyReceiptsForRecovery
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.restoreManagedMigrationEntriesFromJournal
import moe.ouom.neriplayer.core.download.storage.operation.mergePersistedReplacementPlan
import moe.ouom.neriplayer.core.download.storage.operation.migrationCopyParallelism
import moe.ouom.neriplayer.core.download.storage.recovery.*
import moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadRootHandle as RootHandle
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeNaming

internal class ManagedDownloadStorageMigrationAttempt(
    private val request: ManagedDownloadMigrationRequest,
    private val migrationCopyWorker: ManagedDownloadMigrationCopyWorker,
    private val migrationFinalizer: ManagedDownloadMigrationFinalizer,
    private val migrationProgressSession: ManagedDownloadMigrationProgressSession,
    private val directoryAccess: ManagedDownloadStorageDirectoryAccess,
    private val migrationDeletion: ManagedDownloadStorageMigrationDeletion,
    private val migrationReceipts: ManagedDownloadStorageMigrationReceipts,
    private val migrationRecovery: ManagedDownloadStorageMigrationRecovery,
    private val migrationScan: ManagedDownloadStorageMigrationScan,
    private val snapshotPublication: ManagedDownloadStorageSnapshotPublication
) {
    private val context get() = request.context
    private val fromDirectoryUri get() = request.fromDirectoryUri
    private val toDirectoryUri get() = request.toDirectoryUri
    private val minimumSourceEntryCount get() = request.minimumSourceEntryCount
    private val targetPreviouslyCommitted get() = request.targetPreviouslyCommitted
    private val persistedTargetNames get() = request.persistedTargetNames
    private val onSourceAudioCountResolved get() = request.onSourceAudioCountResolved
    private val onTargetNamePlanResolved get() = request.onTargetNamePlanResolved
    private val onTargetVerified get() = request.onTargetVerified
    private val persistedReplacementJournal get() = request.persistedReplacementJournal
    private val replacementJournalWorkId get() = request.replacementJournalWorkId
    private val onReplacementJournalUpdated get() = request.onReplacementJournalUpdated
    private val persistedProgress get() = request.persistedProgress
    private val normalizedProgressOwner get() = request.normalizedProgressOwner
    private val persistedCopyReceipts get() = request.persistedCopyReceipts
    private val onCopyReceipt get() = request.onCopyReceipt
    private val onCopyReceiptInvalidated get() = request.onCopyReceiptInvalidated
    private val onCopyReceiptsFlush get() = request.onCopyReceiptsFlush
    private val pendingArtifactsPreflightVerified get() = request.pendingArtifactsPreflightVerified

    /** 恢复收尾时每个源文件对应的目标在核对内容那一刻的属性，删源前拿来确认目标没再变 */
    private val checkedTargets = java.util.concurrent.ConcurrentHashMap<String, StoredEntry>()

    suspend fun execute(): MigrationResult {
        if (areEquivalentDirectoryUris(fromDirectoryUri, toDirectoryUri)) {
            return MigrationResult(movedFiles = 0, skippedFiles = 0)
        }

        val targetRoot = directoryAccess.resolveRoot(context, toDirectoryUri)
            ?: throw ManagedDownloadMigrationException.permanent("目标下载目录不可用")
        val sourceRoot = directoryAccess.resolveRoot(context, fromDirectoryUri)
        val persistedPhase = persistedReplacementJournal?.phase
        finishPreviouslyCommitted(targetRoot, sourceRoot, persistedPhase)?.let { return it }

        val availableSourceRoot = checkNotNull(sourceRoot)
        val source = prepareMigrationSource(availableSourceRoot, targetRoot)
        finishIfSourceEmpty(targetRoot, persistedPhase, source)?.let { return it }
        finishVerifiedMigrationCleanup(availableSourceRoot, targetRoot, source)?.let { return it }

        val prepared = prepareMigrationCopies(availableSourceRoot, targetRoot, source)
        val copies = copyMigrationEntries(availableSourceRoot, targetRoot, prepared)
        val recovered = reconcileDeletedCopiedSources(
            targetRoot, copies.results, prepared.entries, prepared.journal, source.minimumAudioCount,
            source.discoveredSourceAudioCount
        )
        val orderedCopies = requireOrderedCopies(targetRoot, prepared.entries, copies, recovered.minimumAudioCount)
        return verifyAndCommitMigration(
            availableSourceRoot, targetRoot, orderedCopies, prepared.progressTracker,
            recovered.journal, recovered.minimumAudioCount
        )
    }

    private suspend fun finishPreviouslyCommitted(
        targetRoot: RootHandle,
        sourceRoot: RootHandle?,
        persistedPhase: ManagedMigrationReplacementJournalPhase?
    ): MigrationResult? {
        if (persistedPhase == ManagedMigrationReplacementJournalPhase.DIRECTORY_COMMITTED) {
            val committedJournal = requireNotNull(persistedReplacementJournal)
            val committedMinimumAudioCount = resolveMinimumMigrationAudioCount(
                requestedMinimum = minimumSourceEntryCount,
                discoveredSourceAudioCount = 0,
                deletedSourceAudioCount = committedJournal.deletedSourceAudioCount
            )
            migrationReceipts.verifyCommittedMigrationReplacementJournal(
                context = context,
                targetRoot = targetRoot,
                journal = committedJournal
            )
            migrationReceipts.verifyMigrationCleanupReceipts(
                context = context,
                targetRoot = targetRoot,
                journal = committedJournal
            )
            if (!committedMigrationReceiptsMeetAudioMinimum(
                    committedJournal,
                    committedMinimumAudioCount
                )
            ) {
                migrationReceipts.verifyPreviouslyCommittedMigrationTarget(
                    context = context,
                    targetRoot = targetRoot,
                    toDirectoryUri = toDirectoryUri,
                    minimumAudioCount = committedMinimumAudioCount
                )
            }
            onTargetVerified()
            return previouslyCommittedMigrationResult(committedJournal)
        }
        if (shouldRetryActiveMigrationJournal(
                phase = persistedPhase,
                sourceRootAvailable = sourceRoot != null,
                sourceEntriesEmpty = false
            )
        ) {
            throw ManagedDownloadMigrationException.transient(
                "迁移源目录暂时不可用，保留事务等待恢复"
            )
        }
        if (sourceRoot == null) {
            if (!targetPreviouslyCommitted) {
                throw if (persistedPhase == null) {
                    ManagedDownloadMigrationException.permanent("源下载目录不可用")
                } else {
                    ManagedDownloadMigrationException.transient(
                        "迁移源目录暂时不可用，保留事务等待恢复"
                    )
                }
            }
            if (persistedPhase != null) {
                throw ManagedDownloadMigrationException.transient(
                    "迁移源目录暂时不可用，保留事务等待恢复"
                )
            }
            migrationReceipts.verifyPreviouslyCommittedMigrationTarget(
                context = context,
                targetRoot = targetRoot,
                toDirectoryUri = toDirectoryUri,
                minimumAudioCount = resolveMinimumMigrationAudioCount(
                    requestedMinimum = minimumSourceEntryCount,
                    discoveredSourceAudioCount = 0,
                    deletedSourceAudioCount = persistedReplacementJournal
                        ?.deletedSourceAudioCount
                        ?: 0
                )
            )
            onTargetVerified()
            return MigrationResult(movedFiles = 0, skippedFiles = 0)
        }

        return null
    }

    private suspend fun prepareMigrationSource(
        sourceRoot: RootHandle,
        targetRoot: RootHandle
    ): PreparedMigrationSource {
        // 目标目录也可能留有上次中断的临时目录，迁移前一并整体移除
        migrationScan.discardMigrationTemporaryDirectory(context, targetRoot)
        // pending 音频和 metadata 不是可迁移的正式媒体，迁移前直接移除
        // 应用自己的 .tmp 目录，避免半成品把目录变更卡在重试状态
        if (pendingArtifactsPreflightVerified) {
            NPLogger.d(
                TAG,
                "迁移复用已持有目录租约内的 pending 预检结果，跳过重复枚举"
            )
        } else {
            migrationScan.requireMigrationSourceHasNoPendingArtifacts(
                context = context,
                sourceRoot = sourceRoot
            )
        }

        val journalTargetNames = mergePersistedMigrationTargetNames(
            buildList {
                persistedReplacementJournal?.let { journal ->
                    add(persistedMigrationJournalTargetNames(journal))
                }
            }
        )
        val restoredManifest = persistedReplacementJournal?.let { journal ->
            restoreManagedMigrationEntriesFromJournal(
                root = sourceRoot,
                journal = journal,
                persistedTargetNames = mergePersistedMigrationTargetNames(
                    listOf(persistedTargetNames, journalTargetNames)
                )
            )
        }
        val persistedManifestEntries = restoredManifest?.entries
        val usePersistedManifest = persistedManifestEntries != null
        val entries = persistedManifestEntries ?: migrationScan.collectManagedMigrationEntries(
            context = context,
            root = sourceRoot,
            allowMetadataLessAudio = directoryAccess.shouldIndexMetadataLessAudio(fromDirectoryUri)
        )
        val discoveredSourceAudioCount = entries.count { migrationEntry ->
            migrationEntry.subdirectory == null &&
                migrationEntry.entry.extension in audioExtensions
        }
        val minimumAudioCount = resolveMinimumMigrationAudioCount(
            requestedMinimum = minimumSourceEntryCount,
            discoveredSourceAudioCount = discoveredSourceAudioCount,
            deletedSourceAudioCount = persistedReplacementJournal
                ?.deletedSourceAudioCount
                ?: 0
        )
        onSourceAudioCountResolved(minimumAudioCount)
        val recovered = reconcilePersistedSourceManifest(
            targetRoot, entries, usePersistedManifest, minimumAudioCount, discoveredSourceAudioCount
        )
        return PreparedMigrationSource(
            entries, usePersistedManifest, discoveredSourceAudioCount, recovered.minimumAudioCount, recovered.journal
        )
    }

    private suspend fun reconcilePersistedSourceManifest(
        targetRoot: RootHandle,
        entries: List<ManagedMigrationEntry>,
        usePersistedManifest: Boolean,
        initialMinimumAudioCount: Int,
        discoveredSourceAudioCount: Int
    ): RecoveredMigrationJournal {
        var minimumAudioCount = initialMinimumAudioCount
        val upgradedPersistedJournal = persistedReplacementJournal?.let { journal ->
            upgradeLegacyMigrationReplacementJournal(
                journal = journal,
                sourceEntryCount = entries.size
            )
        }
        // 只有完整的 Provider 列举才能确认源文件消失，清单快路径把判断交给
        // 复制 Worker，那里可以区分文件缺失和权限错误
        val deletedSourceRecoveryPlan = if (
            !usePersistedManifest &&
            upgradedPersistedJournal != null &&
            persistedCopyReceipts.isNotEmpty()
        ) {
            planDeletedSourceCopyReceiptRecovery(
                journal = upgradedPersistedJournal,
                currentSourceReferences = entries.map { it.entry.reference },
                copyReceipts = persistedCopyReceipts
            )
        } else {
            null
        }
        var persistedJournalForAttempt = upgradedPersistedJournal?.let { journal ->
            reconcileMigrationSourceManifest(
                journal = deletedSourceRecoveryPlan?.journal ?: journal,
                currentEntries = entries
            )
        }
        if (deletedSourceRecoveryPlan != null && persistedJournalForAttempt != null) {
            persistedJournalForAttempt = migrationRecovery.applyDeletedSourceCopyReceiptRecoveryPlan(
                context = context,
                targetRoot = targetRoot,
                journal = persistedJournalForAttempt,
                plan = deletedSourceRecoveryPlan
            )
        }
        if (persistedJournalForAttempt != null &&
            persistedJournalForAttempt != persistedReplacementJournal
        ) {
            onReplacementJournalUpdated(persistedJournalForAttempt)
            deletedSourceRecoveryPlan?.let { plan ->
                (plan.promoteCandidates + plan.rollbackCandidates + plan.preserveCandidates)
                    .map(ManagedMigrationCopyReceipt::sourceReference)
                    .distinct()
                    .forEach { sourceReference ->
                        onCopyReceiptInvalidated(sourceReference)
                    }
            }
            minimumAudioCount = resolveMinimumMigrationAudioCount(
                requestedMinimum = minimumSourceEntryCount,
                discoveredSourceAudioCount = discoveredSourceAudioCount,
                deletedSourceAudioCount = persistedJournalForAttempt.deletedSourceAudioCount
            )
            onSourceAudioCountResolved(minimumAudioCount)
        }
        if (!usePersistedManifest && persistedJournalForAttempt != null) {
            val journalForAttempt = persistedJournalForAttempt
            val currentSourceReferences = entries.mapTo(HashSet()) { entry ->
                entry.entry.reference.trim()
            }
            val journalReferences = buildSet {
                journalForAttempt.sourceEntries.forEach { entry ->
                    add(entry.sourceReference.trim())
                }
                journalForAttempt.replacements.forEach { replacement ->
                    add(replacement.sourceReference.trim())
                }
            }
            val missingSourceReferences = journalReferences.filterTo(linkedSetOf()) {
                it.isNotBlank() && it !in currentSourceReferences
            }
            val orphanRecovery = migrationRecovery.recoverOrphanedMigrationReplacements(
                context = context,
                targetRoot = targetRoot,
                journal = journalForAttempt,
                missingSourceReferences = missingSourceReferences,
                persistedCopyReceiptReferences = persistedCopyReceipts.keys
            )
            if (orphanRecovery.resolvedReferences.isNotEmpty()) {
                persistedJournalForAttempt = removeDeletedMigrationSources(
                    journal = journalForAttempt,
                    deletedReferences = orphanRecovery.resolvedReferences
                )
                onReplacementJournalUpdated(checkNotNull(persistedJournalForAttempt))
            }
            if (orphanRecovery.unresolvedReferences.isNotEmpty()) {
                throw ManagedDownloadMigrationException.transient(
                    "迁移孤儿替换尚未收敛，保留事务等待恢复: " +
                        "count=${orphanRecovery.unresolvedReferences.size}"
                )
            }
        }
        return RecoveredMigrationJournal(persistedJournalForAttempt, minimumAudioCount)
    }

    private suspend fun finishIfSourceEmpty(
        targetRoot: RootHandle,
        persistedPhase: ManagedMigrationReplacementJournalPhase?,
        source: PreparedMigrationSource
    ): MigrationResult? {
        val (entries, _, _, minimumAudioCount, persistedJournalForAttempt) = source
        if (shouldRetryActiveMigrationJournal(
                phase = persistedPhase,
                sourceRootAvailable = true,
                sourceEntriesEmpty = entries.isEmpty(),
                cleanupReceiptComplete = persistedJournalForAttempt?.let {
                    hasCompleteMigrationCleanupReceipts(it)
                } == true,
                sourceEntryCountKnown = persistedJournalForAttempt?.sourceEntryCountKnown
                    ?: true,
                sourceEntriesIncomplete = false
            )
        ) {
            throw ManagedDownloadMigrationException.transient(
                "迁移源目录未返回完整文件列表，保留事务等待恢复"
            )
        }
        if (entries.isEmpty()) {
            val cleanupReceiptsReady = persistedJournalForAttempt?.let {
                hasCompleteMigrationCleanupReceipts(it)
            } == true
            if (cleanupReceiptsReady) {
                val journal = requireNotNull(persistedJournalForAttempt)
                migrationReceipts.verifyCommittedMigrationReplacementJournal(
                    context = context,
                    targetRoot = targetRoot,
                    journal = journal
                )
                migrationReceipts.verifyMigrationCleanupReceipts(
                    context = context,
                    targetRoot = targetRoot,
                    journal = journal
                )
                if (!committedMigrationReceiptsMeetAudioMinimum(journal, minimumAudioCount)) {
                    migrationReceipts.verifyPreviouslyCommittedMigrationTarget(
                        context = context,
                        targetRoot = targetRoot,
                        toDirectoryUri = toDirectoryUri,
                        minimumAudioCount = minimumAudioCount
                    )
                }
                onReplacementJournalUpdated(
                    journal.copy(
                        phase = ManagedMigrationReplacementJournalPhase.DIRECTORY_COMMITTED,
                        cleanupComplete = true
                    )
                )
            }
            if (minimumAudioCount > 0) {
                if (!targetPreviouslyCommitted) {
                    throw ManagedDownloadMigrationException.permanent(
                        "源下载目录未返回已缓存的下载文件"
                    )
                }
                migrationReceipts.verifyPreviouslyCommittedMigrationTarget(
                    context = context,
                    targetRoot = targetRoot,
                    toDirectoryUri = toDirectoryUri,
                    minimumAudioCount = minimumAudioCount
                )
            }
            onTargetVerified()
            NPLogger.i(TAG, "迁移源目录没有可迁移的文件，直接切换目录: cleanupReceiptsReady=$cleanupReceiptsReady, minimumAudio=$minimumAudioCount")
            return MigrationResult(movedFiles = 0, skippedFiles = 0)
        }

        return null
    }

    /**
     * 目标已全部校验并写好清理凭据后，在删除源文件途中被杀时，接着删完剩下的源文件再提交
     *
     * 重新走复制流程会去读已经删掉的源元数据，改写全部失败并反复回滚，迁移永远停在半路。
     * 只有清理凭据覆盖全部计划源条目时才走这里（凭据只在全部目标校验通过后才写入，
     * 旧版本恢复失败后日志可能被改回 PLANNED，但凭据仍在）。删除前要求：
     * - 每个剩余的受管源文件都在最初的计划里，大小和修改时间与计划一致，并且有清理凭据；
     * - 源目录里所有属于计划的文件（包括已不再关联歌曲的封面、歌词）同样与计划一致；
     * - 全部目标文件按清理凭据重新读取并核对摘要，不复用旧摘要。
     * 任何一项对不上都交回原流程，不删任何东西
     */
    /**
     * 删源批次前按内容核对一个文件，用在重建过缺失目标之后（见 sourceContentCheckRequired）：
     * - 目标必须仍是首次校验过的字节，否则这次不删（目标在核对后被别的应用删掉或改了）；
     * - 源文件和复制时记下的原始字节摘要比较；没有记下时，音频、封面、歌词是逐字节副本，和目标摘要比较；
     *   元数据的目标是改写过的，没有原始摘要就证明不了源文件没变，留在旧目录
     */
    private suspend fun checkSourceBeforeDelete(
        targetRoot: RootHandle,
        copy: CopiedMigrationEntry
    ): MigrationSourceContentCheck {
        val reference = copy.original.entry.reference
        val recordedSourceDigest = (persistedCopyReceipts[reference] ?: persistedCopyReceipts[reference.trim()])
            ?.sourceDigest
            ?.takeIf(String::isNotBlank)
        val verifiedTargetDigest = copy.verifiedTargetDigest ?: return MigrationSourceContentCheck.UNVERIFIED
        return try {
            checkedTargets.remove(reference.trim())
            val isMetadata = ManagedDownloadTreeNaming.isMetadataName(copy.original.entry.name)
            checkSourceAgainstTarget(
                expectedTargetDigest = verifiedTargetDigest,
                expectedSourceDigest = recordedSourceDigest ?: verifiedTargetDigest.takeUnless { isMetadata },
                lookupTarget = { lookupMigrationTargetEntry(context, targetRoot, copy.copiedEntry) },
                targetDigest = { migrationReceipts.readMigrationTargetDigest(context, copy.copiedEntry) },
                sourceDigest = { migrationReceipts.readMigrationTargetDigest(context, copy.original.entry) },
                // 删除前的快速核对拿它比较，看目标有没有再变
                onTargetConfirmed = { target -> checkedTargets[reference.trim()] = target }
            ).also { result ->
                if (result == MigrationSourceContentCheck.UNVERIFIED) {
                    NPLogger.w(TAG, "删源前目标不见了或已不是校验过的内容，这次不删源文件: ${copy.copiedEntry.name}")
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            NPLogger.w(TAG, "删源前无法按内容核对，这次不删: ${copy.original.entry.name}", error)
            MigrationSourceContentCheck.UNVERIFIED
        }
    }

    /** 目标的大小和修改时间还和读内容之前一样；任何一项拿不到都算说不准，由调用方重新按内容核对 */
    private suspend fun isTargetUnchangedSince(
        targetRoot: RootHandle,
        copy: CopiedMigrationEntry
    ): Boolean {
        val checked = checkedTargets[copy.original.entry.reference.trim()] ?: return false
        val current = lookupMigrationTargetEntry(context, targetRoot, copy.copiedEntry)
        return current is MigrationTargetLookup.Found && hasSameKnownAttributes(checked, current.entry)
    }

    /** 普通恢复每批删源前确认目标还在、仍是校验过的内容；确认不了就不删，下次恢复再处理 */
    private suspend fun confirmTargetBeforeDelete(targetRoot: RootHandle, copy: CopiedMigrationEntry): Boolean {
        val reference = copy.original.entry.reference.trim()
        val confirmed = try {
            confirmVerifiedTarget(
                verified = checkedTargets[reference],
                expectedTargetDigest = copy.verifiedTargetDigest,
                lookupTarget = { lookupMigrationTargetEntry(context, targetRoot, copy.copiedEntry) },
                targetDigest = { migrationReceipts.readMigrationTargetDigest(context, copy.copiedEntry) },
                onTargetConfirmed = { target -> checkedTargets[reference] = target }
            )
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            NPLogger.w(TAG, "删源前读取目标失败: ${copy.copiedEntry.name}", error)
            false
        }
        if (!confirmed) {
            NPLogger.w(TAG, "删源前目标不见了或已不是校验过的内容，这次不删源文件: ${copy.copiedEntry.name}")
        }
        return confirmed
    }

    /** 元数据重新生成时要用的封面、歌词目标名：和修复时同一套 */
    private fun metadataAssetCopies(
        journal: ManagedMigrationReplacementJournal,
        managedSources: List<ManagedMigrationEntry>,
        remainingPlannedFiles: List<ManagedMigrationEntry>
    ): List<CopiedMigrationEntry> {
        val managedByReference = managedSources.associateBy { it.entry.reference.trim() }
        val remainingByReference = remainingPlannedFiles.associateBy { it.entry.reference.trim() }
        return journal.cleanupReceipts
            .filterNot { ManagedDownloadTreeNaming.isMetadataName(it.sourceName) }
            .map { receipt ->
                val reference = receipt.sourceReference.trim()
                val original = managedByReference[reference]
                    ?: remainingByReference[reference]
                    ?: ManagedMigrationEntry(
                        subdirectory = receipt.sourceSubdirectory,
                        // 与清单恢复路径相同的源条目形状：源文件已删，只剩引用；
                        // 别名不全时算出的内容与首次摘要对不上，修复会被拒绝
                        entry = StoredEntry(
                            name = receipt.sourceName,
                            reference = reference,
                            mediaUri = reference,
                            localFilePath = reference.takeIf { it.startsWith("/") },
                            sizeBytes = 0L,
                            lastModifiedMs = 0L,
                            isDirectory = false
                        )
                    )
                CopiedMigrationEntry(
                    original = original,
                    copiedEntry = receipt.targetEntry,
                    createdNew = false,
                    verifiedTargetDigest = receipt.targetDigest
                )
            }
    }

    /**
     * 已经有源文件按设计留在旧目录、部分源文件已删时，完整恢复会重新复制并改写已校验的目标，
     * 还可能删掉留下的文件。这种情况停下等用户处理，不交回完整恢复
     */
    private fun refuseFullRecoveryWithRetainedSources(retained: Set<String>, changedName: String) {
        if (retained.isEmpty()) return
        throw ManagedDownloadMigrationException.permanent(
            "迁移收尾时又有源文件被其他应用修改（$changedName），已有文件留在旧目录，停止迁移以免覆盖"
        )
    }

    /**
     * 恢复收尾已经重建过缺失的目标（要逐个核对内容），或已有源文件留在旧目录时，不能交回完整恢复：
     * 完整流程会重写日志、丢掉这些记录，再按属性判断删源。这种情况停下，什么都不删
     */
    private suspend fun finishVerifiedMigrationCleanup(
        sourceRoot: RootHandle,
        targetRoot: RootHandle,
        source: PreparedMigrationSource
    ): MigrationResult? {
        val result = finishVerifiedMigrationCleanupOrHandOff(sourceRoot, targetRoot, source)
        if (result == null) {
            val guardedJournal = listOfNotNull(persistedReplacementJournal, source.journal).firstOrNull { journal ->
                journal.phase != ManagedMigrationReplacementJournalPhase.DIRECTORY_COMMITTED && (
                    journal.sourceContentCheckRequired || journal.retainedSourceReferences.isNotEmpty()
                    )
            }
            if (guardedJournal != null) {
                throw ManagedDownloadMigrationException.permanent(
                    "迁移收尾时源目录又有变化，之前已按源文件重建目标或把文件留在旧目录，停止迁移以免误删"
                )
            }
        }
        return result
    }

    private suspend fun finishVerifiedMigrationCleanupOrHandOff(
        sourceRoot: RootHandle,
        targetRoot: RootHandle,
        source: PreparedMigrationSource
    ): MigrationResult? {
        val journal = source.journal ?: return null
        // 指纹必须和最初落盘的计划比较：清单恢复失败时，本轮的 journal 会被当前扫描结果覆盖
        val originalJournal = persistedReplacementJournal ?: return null
        if (
            journal.phase != ManagedMigrationReplacementJournalPhase.TARGETS_VERIFIED &&
            journal.phase != ManagedMigrationReplacementJournalPhase.PLANNED ||
            journal.replacements.isNotEmpty() ||
            originalJournal.replacements.isNotEmpty() ||
            originalJournal.sourceEntries.isEmpty() ||
            !hasCompleteMigrationCleanupReceipts(journal)
        ) {
            return null
        }
        val remaining = listRemainingSourcesMatchingPlan(sourceRoot, journal, originalJournal) ?: return null
        NPLogger.i(
            TAG,
            "迁移目标已校验，继续删除剩余源文件: phase=${journal.phase}, " +
                "remaining=${remaining.plannedFiles.size}, receipts=${journal.cleanupReceipts.size}"
        )
        val progressTracker = startVerifiedCleanupProgress(journal)
        val verifiedJournal = verifyTargetsBeforeSourceDeletion(
            targetRoot = targetRoot,
            journal = journal,
            remaining = remaining,
            minimumAudioCount = source.minimumAudioCount,
            progressTracker = progressTracker
        )
        return deleteVerifiedSources(
            sourceRoot = sourceRoot,
            targetRoot = targetRoot,
            verifiedJournal = verifiedJournal,
            plannedCopies = plannedSourceDeletions(verifiedJournal, remaining.plannedFiles),
            progressTracker = progressTracker
        )
    }

    /** 旧目录里还没删的受管条目，以及其中仍在计划里、没被留下的文件 */
    private class RemainingMigrationSources(
        val managedSources: List<ManagedMigrationEntry>,
        val plannedFiles: List<ManagedMigrationEntry>
    )

    /** 重新列举旧目录；剩余源文件和计划对不上时返回 null，交回完整恢复 */
    private suspend fun listRemainingSourcesMatchingPlan(
        sourceRoot: RootHandle,
        journal: ManagedMigrationReplacementJournal,
        originalJournal: ManagedMigrationReplacementJournal
    ): RemainingMigrationSources? {
        val cleanupReceiptsBySource = journal.cleanupReceipts.associateBy { receipt ->
            receipt.sourceReference.trim()
        }
        val plannedSourcesByReference = originalJournal.sourceEntries.associateBy { entry ->
            entry.sourceReference.trim()
        }
        fun matchesPlan(remaining: ManagedMigrationEntry): Boolean {
            val reference = remaining.entry.reference.trim()
            val planned = plannedSourcesByReference[reference] ?: return false
            val receipt = cleanupReceiptsBySource[reference] ?: return false
            // 复制时记下的源指纹也必须一致：计划清单在两次中断之间可能被当前扫描覆盖过
            val copied = persistedCopyReceipts[remaining.entry.reference]
                ?: persistedCopyReceipts[reference]
            if (
                copied != null && (
                    copied.sourceSizeBytes != remaining.entry.sizeBytes ||
                        copied.sourceLastModifiedMs != remaining.entry.lastModifiedMs
                    )
            ) {
                return false
            }
            // SAF 把未知大小记成 0，0 字节不能当作“没变”的证据
            return planned.sizeBytes > 0L &&
                planned.lastModifiedMs > 0L &&
                planned.sourceName == remaining.entry.name &&
                planned.sourceSubdirectory == remaining.subdirectory &&
                planned.sizeBytes == remaining.entry.sizeBytes &&
                planned.lastModifiedMs == remaining.entry.lastModifiedMs &&
                receipt.sourceName == remaining.entry.name &&
                receipt.sourceSubdirectory == remaining.subdirectory
        }
        // 清单快路径不检查源文件是否还在，这里必须重新完整列举
        val managedSources = migrationScan.collectManagedMigrationEntries(
            context = context,
            root = sourceRoot,
            allowMetadataLessAudio = directoryAccess.shouldIndexMetadataLessAudio(fromDirectoryUri)
        )
        // 上一轮已经决定留在旧目录的源文件不再和计划比较，也不再删除
        val retainedReferences = journal.retainedSourceReferences
        managedSources.firstOrNull {
            it.entry.reference.trim() !in retainedReferences && !matchesPlan(it)
        }?.let { changed ->
            NPLogger.w(
                TAG,
                "已校验迁移的剩余源文件与计划不一致，改走完整恢复: name=${changed.entry.name}"
            )
            refuseFullRecoveryWithRetainedSources(retainedReferences, changed.entry.name)
            return null
        }
        // 第二次列举在解析元数据之后：解析期间被别的应用改过的源文件在这里就能发现
        val remainingPlannedFiles = migrationScan.listMigrationSourceFiles(context, sourceRoot)
            .filter { file ->
                val reference = file.entry.reference.trim()
                reference in plannedSourcesByReference && reference !in retainedReferences
            }
        remainingPlannedFiles.firstOrNull { !matchesPlan(it) }?.let { changed ->
            NPLogger.w(
                TAG,
                "已校验迁移的剩余计划文件已变化，改走完整恢复: name=${changed.entry.name}"
            )
            refuseFullRecoveryWithRetainedSources(retainedReferences, changed.entry.name)
            return null
        }
        return RemainingMigrationSources(managedSources, remainingPlannedFiles)
    }

    /**
     * 从这里起一定走恢复收尾，不会再交回完整流程：进度按收尾步骤报告。
     * 跟踪器每次运行都是新的一轮，上一轮停下时留下的进度不会压住这一轮
     */
    private fun startVerifiedCleanupProgress(
        journal: ManagedMigrationReplacementJournal
    ): ManagedMigrationProgressReporter {
        val progressTracker = ManagedMigrationProgressReporter(
            totalFiles = journal.cleanupReceipts.size,
            totalBytes = journal.cleanupReceipts.sumOf { it.targetEntry.sizeBytes.coerceAtLeast(0L) },
            metadataFilesTotal = journal.cleanupReceipts.count {
                ManagedDownloadTreeNaming.isMetadataName(it.sourceName)
            },
            onProgress = { progress ->
                migrationProgressSession.publish(normalizedProgressOwner, progress)
            },
            initialProgress = persistedProgress
        )
        // 复制早就完成了：已复制的文件数和字节数照实显示，不从零开始
        progressTracker.seedCompletedCopies(
            journal.cleanupReceipts.map { receipt ->
                ManagedMigrationEntry(subdirectory = receipt.sourceSubdirectory, entry = receipt.targetEntry)
            }
        )
        return progressTracker
    }

    /** 逐个核对目标，能证明的才找回或修复；返回的日志里每份凭据都对得上当前目标 */
    private suspend fun verifyTargetsBeforeSourceDeletion(
        targetRoot: RootHandle,
        journal: ManagedMigrationReplacementJournal,
        remaining: RemainingMigrationSources,
        minimumAudioCount: Int,
        progressTracker: ManagedMigrationProgressReporter
    ): ManagedMigrationReplacementJournal {
        progressTracker.startCleanupStep(
            MigrationCleanupStep.CHECKING_TARGETS,
            journal.cleanupReceipts.size
        )
        migrationReceipts.verifyCommittedMigrationReplacementJournal(
            context = context,
            targetRoot = targetRoot,
            journal = journal
        )
        val changedTargets = migrationReceipts.collectChangedMigrationCleanupTargets(
            context = context,
            targetRoot = targetRoot,
            journal = journal,
            onTargetVerified = { sourceReference, target -> checkedTargets[sourceReference] = target },
            onTargetChecked = progressTracker::advanceCleanupStep
        )
        // 要按源文件重建缺失的目标：先把"删源前逐个核对内容"落盘，再动手。
        // 重建完又被杀时，下一次看不出曾经缺过，只能靠这个标记
        val checkedJournal = if (
            changedTargets.any { changed -> changed.currentTarget == null || changed.documentMissing } &&
            !journal.sourceContentCheckRequired
        ) {
            journal.copy(sourceContentCheckRequired = true).also { flagged -> onReplacementJournalUpdated(flagged) }
        } else {
            journal
        }
        val relinkedTargets = changedTargets.filter { changed -> changed.alreadyVerified && changed.currentTarget != null }
        val relinkedJournal = relinkMovedTargets(checkedJournal, relinkedTargets)
        val targetsToRepair = changedTargets - relinkedTargets.toSet()
        val verifiedJournal = if (targetsToRepair.isEmpty()) {
            relinkedJournal
        } else {
            repairChangedMetadataTargets(
                targetRoot = targetRoot,
                journal = relinkedJournal,
                changedTargets = targetsToRepair,
                managedSources = remaining.managedSources,
                remainingPlannedFiles = remaining.plannedFiles,
                progressTracker = progressTracker
            )
        }
        if (
            targetPreviouslyCommitted ||
            !committedMigrationReceiptsMeetAudioMinimum(verifiedJournal, minimumAudioCount)
        ) {
            migrationReceipts.verifyPreviouslyCommittedMigrationTarget(
                context = context,
                targetRoot = targetRoot,
                toDirectoryUri = toDirectoryUri,
                minimumAudioCount = minimumAudioCount
            )
        }
        return verifiedJournal
    }

    /** 按名字找回、内容正是首次校验字节的目标：只把新身份记进凭据，不写（有的 Provider 不支持替换） */
    private suspend fun relinkMovedTargets(
        checkedJournal: ManagedMigrationReplacementJournal,
        relinkedTargets: List<ChangedMigrationCleanupTarget>
    ): ManagedMigrationReplacementJournal {
        return if (relinkedTargets.isEmpty()) {
            checkedJournal
        } else {
            val relinkedBySource = relinkedTargets.associateBy { it.receipt.sourceReference.trim() }
            NPLogger.w(TAG, "迁移目标文档身份已变，按名字找回并更新凭据: count=${relinkedTargets.size}")
            checkedJournal.copy(
                cleanupReceipts = checkedJournal.cleanupReceipts.map { receipt ->
                    relinkedBySource[receipt.sourceReference.trim()]?.currentTarget
                        ?.let { found -> receipt.copy(targetEntry = found) }
                        ?: receipt
                }
            ).also { updated -> onReplacementJournalUpdated(updated) }
        }
    }

    private fun plannedSourceDeletions(
        verifiedJournal: ManagedMigrationReplacementJournal,
        remainingPlannedFiles: List<ManagedMigrationEntry>
    ): List<CopiedMigrationEntry> {
        val verifiedReceiptsBySource = verifiedJournal.cleanupReceipts.associateBy { receipt ->
            receipt.sourceReference.trim()
        }
        val plannedCopies = remainingPlannedFiles.map { remaining ->
            val receipt = checkNotNull(verifiedReceiptsBySource[remaining.entry.reference.trim()])
            CopiedMigrationEntry(
                original = remaining,
                copiedEntry = receipt.targetEntry,
                createdNew = false,
                verifiedTargetDigest = receipt.targetDigest
            )
        }
        if (verifiedJournal.sourceContentCheckRequired) {
            NPLogger.i(
                TAG,
                "重建过缺失的目标，删源时逐批按内容核对: count=${plannedCopies.size}, " +
                    "rawDigest=${plannedCopies.count { copy ->
                        (persistedCopyReceipts[copy.original.entry.reference]
                            ?: persistedCopyReceipts[copy.original.entry.reference.trim()])?.sourceDigest != null
                    }}"
            )
        }
        return plannedCopies
    }

    /** 逐批核对并删除源文件；全部有结果后提交目录切换 */
    private suspend fun deleteVerifiedSources(
        sourceRoot: RootHandle,
        targetRoot: RootHandle,
        verifiedJournal: ManagedMigrationReplacementJournal,
        plannedCopies: List<CopiedMigrationEntry>,
        progressTracker: ManagedMigrationProgressReporter
    ): MigrationResult {
        // 删源前再写一次替换日志：既把核对过的凭据落盘，也确认这个 Worker 仍然拥有迁移请求。
        // 被新任务接管时这里会抛出，不会在没有日志的情况下删任何源文件
        onReplacementJournalUpdated(verifiedJournal)
        var committingJournal = verifiedJournal
        progressTracker.startCleanupStep(
            MigrationCleanupStep.DELETING_SOURCES,
            plannedCopies.size
        )
        val cleanupResult = migrationFinalizer.cleanupMigratedEntriesDetailed(
            context = context,
            copiedEntries = plannedCopies,
            sourceRoot = sourceRoot,
            targetsAlreadyVerified = true,
            progressTracker = progressTracker,
            requireUnchangedSources = true,
            // 缺失的目标是按源文件重建的；原来遇到这种状态会整批停下、不删源。重建过以后（含之前几次运行），
            // 每批删除前按内容核对：大小和时间没变、内容变了的情况，属性比较看不出来
            checkSourceContent = if (verifiedJournal.sourceContentCheckRequired) {
                { copy -> checkSourceBeforeDelete(targetRoot, copy) }
            } else {
                null
            },
            // 整轮校验和删源之间隔着几千个文件的时间，普通恢复也要在每批删除前确认目标还在
            confirmTarget = if (verifiedJournal.sourceContentCheckRequired) {
                null
            } else {
                { copy -> confirmTargetBeforeDelete(targetRoot, copy) }
            },
            targetUnchangedSinceCheck = { copy -> isTargetUnchangedSince(targetRoot, copy) },
            onSourcesRetained = { references ->
                committingJournal = committingJournal.copy(
                    retainedSourceReferences = committingJournal.retainedSourceReferences + references
                )
                onReplacementJournalUpdated(committingJournal)
            }
        )
        if (cleanupResult.sourceChangedFiles > 0) {
            // 删除前的最后一次列举发现有源文件被别的应用改过：那几个文件留在旧目录不删，
            // 其余照常提交。这里不交回完整恢复：部分源文件已删时重做复制会改坏已校验的目标
            NPLogger.w(
                TAG,
                "已校验迁移的源文件在删除前变化，保留在旧目录: changed=${cleanupResult.sourceChangedFiles}"
            )
        }
        if (cleanupResult.failedFiles == 0) commitVerifiedDirectory(committingJournal)
        // 有源文件没删掉时不报“已完成”：那份进度会被保存下来，压住下一次重试
        if (cleanupResult.failedFiles == 0) progressTracker.finishAll()
        snapshotPublication.invalidateSnapshotCache(context)
        return MigrationResult(
            movedFiles = verifiedJournal.cleanupReceipts.size,
            skippedFiles = 0,
            retainedSourceFiles = committingJournal.retainedSourceReferences.size,
            cleanupFailedFiles = cleanupResult.failedFiles,
            cleanupRetryableFailedFiles = cleanupResult.retryableFailedFiles
        )
    }

    private suspend fun commitVerifiedDirectory(committingJournal: ManagedMigrationReplacementJournal) {
        onReplacementJournalUpdated(
            committingJournal.copy(
                phase = ManagedMigrationReplacementJournalPhase.DIRECTORY_COMMITTED,
                cleanupComplete = true
            )
        )
        try {
            onTargetVerified()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            NPLogger.w(
                TAG,
                "迁移目录已提交但目录设置回写失败，保留替换日志等待重试: " + error.message,
                error
            )
            throw ManagedDownloadMigrationException.transient(
                "迁移目录已提交但目录设置回写失败，保留事务等待重试",
                error
            )
        }
    }

    /**
     * 清理凭据对不上的目标只允许是源文件仍在、且与计划一致的元数据。按源文件算出的内容必须
     * 等于首次校验通过的那份目标（摘要相同），写回后把全部目标重新读一遍，然后才删除源文件。
     * 原名下找不到的元数据目标同样按源文件写回。音频、封面、歌词、源已删除的元数据照旧拒绝，不删任何东西
     */
    private suspend fun repairChangedMetadataTargets(
        targetRoot: RootHandle,
        journal: ManagedMigrationReplacementJournal,
        changedTargets: List<ChangedMigrationCleanupTarget>,
        managedSources: List<ManagedMigrationEntry>,
        remainingPlannedFiles: List<ManagedMigrationEntry>,
        progressTracker: ManagedMigrationProgressReporter
    ): ManagedMigrationReplacementJournal {
        val managedByReference = managedSources.associateBy { it.entry.reference.trim() }
        val remainingByReference = remainingPlannedFiles.associateBy { it.entry.reference.trim() }
        val candidates = changedTargets.map { changed ->
            val receipt = changed.receipt
            val reference = receipt.sourceReference.trim()
            val source = managedByReference[reference]
            if (
                !ManagedDownloadTreeNaming.isMetadataName(receipt.sourceName) ||
                source == null ||
                reference !in remainingByReference
            ) {
                throw ManagedDownloadMigrationException.targetChanged(
                    "迁移清理凭据目标内容已变化: ${receipt.targetEntry.name}"
                )
            }
            ManagedMetadataRepairCandidate(
                copied = CopiedMigrationEntry(
                    original = source,
                    copiedEntry = changed.currentTarget ?: receipt.targetEntry,
                    createdNew = false,
                    verifiedTargetDigest = receipt.targetDigest
                ),
                originalTargetDigest = receipt.targetDigest,
                targetMissing = changed.currentTarget == null
            )
        }
        val assetCopies = metadataAssetCopies(journal, managedSources, remainingPlannedFiles)
        NPLogger.w(
            TAG,
            "迁移目标元数据与清理凭据不一致，源文件仍在，按源文件恢复首次校验的内容: " +
                "count=${candidates.size}"
        )
        progressTracker.startCleanupStep(
            MigrationCleanupStep.REPAIRING_METADATA,
            candidates.size
        )
        // 摘要不变；只有写入换了文档身份时才需要把新文档记进凭据
        val changedBySource = changedTargets.associateBy { it.receipt.sourceReference.trim() }
        suspend fun recordMovedTargets(repaired: Collection<CopiedMigrationEntry>): ManagedMigrationReplacementJournal {
            val movedTargets = repaired
                .filterNot { copied ->
                    val receipt = checkNotNull(changedBySource[copied.original.entry.reference.trim()]).receipt
                    areEquivalentMigrationTargetIdentity(receipt.targetEntry, copied.copiedEntry)
                }
                .associateBy { it.original.entry.reference.trim() }
            if (movedTargets.isEmpty()) return journal
            return journal.copy(
                cleanupReceipts = journal.cleanupReceipts.map { receipt ->
                    val copied = movedTargets[receipt.sourceReference.trim()] ?: return@map receipt
                    receipt.copy(targetEntry = copied.copiedEntry)
                }
            ).also { updated -> onReplacementJournalUpdated(updated) }
        }
        val written = java.util.concurrent.ConcurrentLinkedQueue<CopiedMigrationEntry>()
        val repairStartedAtNs = System.nanoTime()
        val repaired = try {
            migrationFinalizer.repairChangedMetadataTargets(
                context = context,
                targetRoot = targetRoot,
                assetCopies = assetCopies,
                candidates = candidates,
                onTargetWritten = written::add,
                onTargetRepaired = progressTracker::advanceCleanupStep
            )
        } catch (error: Throwable) {
            // 一部分已经写好时，换了文档身份的那些先记进凭据，否则下次只会按旧 URI 去找
            withContext(NonCancellable) {
                runCatching { recordMovedTargets(written.toList()) }
                    .onFailure(error::addSuppressed)
            }
            throw error
        }
        NPLogger.i(
            TAG,
            "迁移目标元数据修复完成: count=${repaired.size}, " +
                "costMs=${(System.nanoTime() - repairStartedAtNs) / 1_000_000L}"
        )
        val repairedJournal = recordMovedTargets(repaired)
        // 修复花了时间，删源前把全部目标按凭据重新读一遍，修复项的摘要必须回到首次校验的摘要
        progressTracker.startCleanupStep(
            MigrationCleanupStep.RECHECKING_TARGETS,
            repairedJournal.cleanupReceipts.size
        )
        migrationReceipts.verifyMigrationCleanupReceipts(
            context = context,
            targetRoot = targetRoot,
            journal = repairedJournal,
            rereadEveryTarget = true,
            onTargetChecked = progressTracker::advanceCleanupStep
        )
        return repairedJournal
    }

    private suspend fun prepareMigrationCopies(
        sourceRoot: RootHandle,
        targetRoot: RootHandle,
        source: PreparedMigrationSource
    ): PreparedMigrationCopies {
        val (entries, usePersistedManifest, _, _, persistedJournalForAttempt) = source
        val receiptValidation = migrationReceipts.validateMigrationSourceCopyReceipts(
            context = context,
            sourceRoot = sourceRoot,
            entries = entries,
            persistedCopyReceipts = persistedCopyReceipts,
            preferDirectStats = shouldUseDirectMigrationReceiptValidation(
                usePersistedManifest = usePersistedManifest,
                persistedReceiptCount = persistedCopyReceipts.size
            )
        )
        val validatedCopyReceipts = receiptValidation.receipts
        // 只刷新一次清单指纹，让恢复进度和复制判断使用当前 Provider 事实
        val migrationEntries = entries.map { entry ->
            val current = receiptValidation.sourceEntriesByReference[entry.entry.reference]
            if (current == null) {
                entry
            } else {
                entry.copy(
                    entry = entry.entry.copy(
                        sizeBytes = current.sizeBytes,
                        lastModifiedMs = current.lastModifiedMs
                    )
                )
            }
        }
        val metadataEntriesTotal = migrationEntries.count {
            ManagedDownloadTreeNaming.isMetadataName(it.entry.name)
        }
        val progressTracker = ManagedMigrationProgressReporter(
            totalFiles = migrationEntries.size,
            totalBytes = migrationEntries.sumOf { it.entry.sizeBytes.coerceAtLeast(0L) },
            metadataFilesTotal = metadataEntriesTotal,
            onProgress = { progress ->
                migrationProgressSession.publish(normalizedProgressOwner, progress)
            },
            initialProgress = persistedProgress
        )
        progressTracker.startPreparing(migrationEntries.firstOrNull()?.entry?.name)
        val persistedNames = mergePersistedMigrationTargetNames(
            buildList {
                add(persistedTargetNames)
                persistedJournalForAttempt?.let { journal ->
                    add(persistedMigrationJournalTargetNames(journal))
                }
            }
        )
        val receiptTargetIndex = if (usePersistedManifest) {
            migrationReceipts.buildMigrationTargetIndexFromReceipts(
                context = context,
                targetRoot = targetRoot,
                entries = migrationEntries,
                persistedCopyReceipts = persistedCopyReceipts,
                persistedTargetNames = persistedNames
            )
        } else {
            null
        }
        val targetIndex = receiptTargetIndex ?: migrationScan.buildMigrationTargetIndex(
            context = context,
            targetRoot = targetRoot,
            skipMetadataParsing = usePersistedManifest
        )
        NPLogger.d(
            TAG,
            "migration_resume target_index=" +
                (if (receiptTargetIndex != null) "receipts" else "provider_scan") +
                " entries=${migrationEntries.size} receipts=${persistedCopyReceipts.size}"
        )
        val sourceMetadataByAudioName = migrationEntries
            .asSequence()
            .filter { entry -> entry.subdirectory == null && entry.metadata != null }
            .associate { entry -> entry.entry.name to requireNotNull(entry.metadata) }
        val generatedNamePlan = if (usePersistedManifest) {
            ManagedMigrationNamePlan(targetNamesByReference = emptyMap())
        } else {
            buildMigrationNamePlan(
                entries = migrationEntries,
                targetIndex = targetIndex,
                sourceMetadataByAudioName = sourceMetadataByAudioName,
                replacementBackupNamespace = persistedJournalForAttempt?.backupNamespace
                    ?: replacementJournalWorkId.takeIf(String::isNotBlank)
                    ?: "migration"
            )
        }
        var namePlan = ManagedDownloadMigrationNamePlanner.restorePersistedNamePlan(
            entries = migrationEntries.map(ManagedMigrationEntry::toRef),
            targetIndex = targetIndex,
            generatedPlan = generatedNamePlan,
            persistedTargetNames = persistedNames
        ) ?: generatedNamePlan
        namePlan = mergePersistedReplacementPlan(
            fromDirectoryUri = fromDirectoryUri,
            toDirectoryUri = toDirectoryUri,
            generatedPlan = namePlan,
            persistedJournal = persistedJournalForAttempt
        )
        onTargetNamePlanResolved(namePlan.targetNamesByReference)
        NPLogger.d(TAG, "迁移计划已确定: files=${migrationEntries.size}, metadata=$metadataEntriesTotal, renamed=${namePlan.targetNamesByReference.size}, replacements=${namePlan.replacementPlansByReference.size}, fromManifest=$usePersistedManifest")
        val journal = persistPlannedMigration(
            migrationEntries, receiptValidation.sourceEntriesByReference, persistedJournalForAttempt, namePlan
        )
        return PreparedMigrationCopies(
            migrationEntries, validatedCopyReceipts, progressTracker, targetIndex, namePlan, journal
        )
    }

    private suspend fun persistPlannedMigration(
        migrationEntries: List<ManagedMigrationEntry>,
        sourceEntriesByReference: Map<String, StoredEntry>,
        persistedJournalForAttempt: ManagedMigrationReplacementJournal?,
        namePlan: ManagedMigrationNamePlan
    ): ManagedMigrationReplacementJournal? {
        val freshSourceManifestByReference = migrationEntries
            .filter { entry ->
                entry.entry.reference in sourceEntriesByReference
            }
            .associate { entry ->
                entry.entry.reference to ManagedMigrationSourceEntry(
                    sourceReference = entry.entry.reference,
                    sourceName = entry.entry.name,
                    sourceSubdirectory = entry.subdirectory,
                    sizeBytes = entry.entry.sizeBytes.coerceAtLeast(0L),
                    lastModifiedMs = entry.entry.lastModifiedMs.coerceAtLeast(0L),
                    logicalCreatedAtMs = entry.logicalCreatedAtMs(),
                    createdAtSource = entry.logicalCreatedAtSource(),
                    createdAtConfidence = entry.logicalCreatedAtConfidence()
                )
            }
        val sourceManifest = persistedJournalForAttempt?.sourceEntries
            ?.takeIf { it.isNotEmpty() }
            ?.map { persisted ->
                freshSourceManifestByReference[persisted.sourceReference]
                    ?: persisted
            }
            ?: migrationEntries.map { entry ->
                ManagedMigrationSourceEntry(
                    sourceReference = entry.entry.reference,
                    sourceName = entry.entry.name,
                    sourceSubdirectory = entry.subdirectory,
                    sizeBytes = entry.entry.sizeBytes.coerceAtLeast(0L),
                    lastModifiedMs = entry.entry.lastModifiedMs.coerceAtLeast(0L),
                    logicalCreatedAtMs = entry.logicalCreatedAtMs(),
                    createdAtSource = entry.logicalCreatedAtSource(),
                    createdAtConfidence = entry.logicalCreatedAtConfidence()
                )
            }
        val replacementJournal: ManagedMigrationReplacementJournal? =
            ManagedMigrationReplacementJournal(
                workId = replacementJournalWorkId.ifBlank {
                    persistedJournalForAttempt?.workId.orEmpty()
                },
                fromDirectoryUri = fromDirectoryUri,
                toDirectoryUri = toDirectoryUri,
                backupNamespace = persistedJournalForAttempt?.backupNamespace
                    ?: replacementJournalWorkId.ifBlank { "migration" },
                phase = ManagedMigrationReplacementJournalPhase.PLANNED,
                replacements = namePlan.replacementPlansByReference.values.toList(),
                targetNamesByReference = namePlan.targetNamesByReference,
                cleanupReceipts = persistedJournalForAttempt?.cleanupReceipts.orEmpty(),
                sourceEntryCount = migrationSourceEntryCount(
                    sourceEntries = sourceManifest,
                    cleanupReceipts = persistedJournalForAttempt
                        ?.cleanupReceipts
                        .orEmpty()
                ),
                sourceEntries = sourceManifest,
                deletedSourceAudioCount = persistedJournalForAttempt
                    ?.deletedSourceAudioCount
                    ?: 0,
                sourceEntriesComplete = true
            )
        replacementJournal?.let { onReplacementJournalUpdated(it) }

        return replacementJournal
    }

    private suspend fun copyMigrationEntries(
        sourceRoot: RootHandle,
        targetRoot: RootHandle,
        prepared: PreparedMigrationCopies
    ): MigrationCopies {
        val (migrationEntries, validatedCopyReceipts, progressTracker, targetIndex, namePlan) = prepared
        val reusableCopyPairs = collectReusableMigrationCopyPairs(
            entries = migrationEntries,
            persistedCopyReceipts = validatedCopyReceipts,
            namePlan = namePlan,
            targetIndex = targetIndex
        )
        val reusableCopyEntries = reusableCopyPairs.map { pair -> pair.sourceEntry }
        val reusableCopiesByReference = reusableCopyPairs.associate { pair ->
            pair.sourceEntry.entry.reference to pair.receipt.toCopiedMigrationEntry(
                original = pair.sourceEntry,
                targetEntry = pair.targetEntry,
                reusedFromReceipt = true
            )
        }
        progressTracker.seedCompletedCopies(reusableCopyEntries)
        val entriesToCopy = migrationEntries.filterNot { entry ->
            entry.entry.reference in reusableCopiesByReference
        }

        suspend fun copyAll(
            entries: List<ManagedMigrationEntry>,
            finalMetadata: ((ManagedMigrationEntry, String) -> String)?
        ): List<ManagedMigrationCopyResult> = coroutineScope {
            if (entries.isEmpty()) return@coroutineScope emptyList()
            val entriesChannel = kotlinx.coroutines.channels.Channel<ManagedMigrationEntry>(
                capacity = migrationCopyParallelism(sourceRoot, targetRoot).coerceAtLeast(1)
            )
            val workers = List(
                migrationCopyParallelism(sourceRoot, targetRoot)
                    .coerceAtLeast(1)
                    .coerceAtMost(entries.size.coerceAtLeast(1))
            ) {
                async(Dispatchers.IO) {
                    buildList {
                        for (migrationEntry in entriesChannel) {
                            val result = migrationCopyWorker.copyEntry(
                                context = context,
                                targetRoot = targetRoot,
                                migrationEntry = migrationEntry,
                                targetIndex = targetIndex,
                                namePlan = namePlan,
                                progressTracker = progressTracker,
                                resumeReceipt = validatedCopyReceipts[
                                    migrationEntry.entry.reference
                                ],
                                finalMetadataContent = finalMetadata?.let { render ->
                                    { sourceText -> render(migrationEntry, sourceText) }
                                }
                            )
                            result.copiedEntry?.toCopyReceipt()?.let { receipt ->
                                onCopyReceipt(receipt)
                            }
                            add(result)
                        }
                    }
                }
            }
            entries.forEach { entry ->
                entriesChannel.send(entry)
            }
            entriesChannel.close()
            workers.awaitAll().flatten()
        }

        // SAF 目标先复制音频、封面和歌词，再按它们的新引用把元数据一次写成最终内容，
        // 省掉改写阶段对每个元数据的整份替换（两次改名加一次删除）；
        // 前一阶段有失败时元数据照旧原样复制，交给改写阶段和回滚处理
        val copyResults = if (targetRoot is RootHandle.TreeRoot) {
            val (metadataEntries, assetEntries) = entriesToCopy.partition { entry ->
                ManagedDownloadTreeNaming.isMetadataName(entry.entry.name)
            }
            val assetResults = copyAll(assetEntries, finalMetadata = null)
            val renderer = if (assetResults.none { it.error != null || it.sourceDeleted }) {
                migrationFinalizer.finalMetadataRenderer(
                    reusableCopiesByReference.values.filterNot { copied ->
                        ManagedDownloadTreeNaming.isMetadataName(copied.original.entry.name)
                    } + assetResults.mapNotNull(ManagedMigrationCopyResult::copiedEntry)
                )
            } else {
                null
            }
            assetResults + copyAll(metadataEntries, finalMetadata = renderer)
        } else {
            copyAll(entriesToCopy, finalMetadata = null)
        }
        // 复制结果落盘后才能改写元数据或清理源文件，让目标成为权威副本
        onCopyReceiptsFlush()
        NPLogger.i(TAG, "迁移复制阶段结束: copied=${copyResults.count { it.copiedEntry != null }}, reused=${reusableCopiesByReference.size}, sourceDeleted=${copyResults.count { it.sourceDeleted }}, failed=${copyResults.count { it.error != null }}, firstError=${copyResults.firstNotNullOfOrNull { it.error }?.message}")
        return MigrationCopies(copyResults, reusableCopiesByReference)
    }

    private suspend fun reconcileDeletedCopiedSources(
        targetRoot: RootHandle,
        copyResults: List<ManagedMigrationCopyResult>,
        migrationEntries: List<ManagedMigrationEntry>,
        initialJournal: ManagedMigrationReplacementJournal?,
        initialMinimumAudioCount: Int,
        discoveredSourceAudioCount: Int
    ): RecoveredMigrationJournal {
        var replacementJournal = initialJournal
        var minimumAudioCount = initialMinimumAudioCount
        val currentCopyReceipts = copyResults.mapNotNull { result ->
            result.copiedEntry?.toCopyReceipt()
        }
        val copyReceiptsForRecovery = mergeMigrationCopyReceiptsForRecovery(
            persisted = persistedCopyReceipts,
            current = currentCopyReceipts
        )
        val deletedSourceReferences = copyResults
            .asSequence()
            .filter(ManagedMigrationCopyResult::sourceDeleted)
            .mapNotNull { result -> result.sourceReference.trim().takeIf(String::isNotBlank) }
            .toSet()
        if (deletedSourceReferences.isNotEmpty()) {
            val deletedSourceReceiptPlan = replacementJournal?.let { journal ->
                planDeletedSourceCopyReceiptRecovery(
                    journal = journal,
                    currentSourceReferences = migrationEntries.asSequence()
                        .map { entry -> entry.entry.reference }
                        .filterNot(deletedSourceReferences::contains)
                        .toList(),
                    copyReceipts = copyReceiptsForRecovery
                )
            }
            replacementJournal = deletedSourceReceiptPlan?.let { plan ->
                migrationRecovery.applyDeletedSourceCopyReceiptRecoveryPlan(
                    context = context,
                    targetRoot = targetRoot,
                    journal = plan.journal,
                    plan = plan
                )
            } ?: replacementJournal
            val orphanRecovery = replacementJournal?.let { journal ->
                migrationRecovery.recoverOrphanedMigrationReplacements(
                    context = context,
                    targetRoot = targetRoot,
                    journal = journal,
                    missingSourceReferences = deletedSourceReferences,
                    persistedCopyReceiptReferences = copyReceiptsForRecovery.keys
                )
            }
            val unresolvedOrphanReferences = orphanRecovery
                ?.unresolvedReferences
                .orEmpty()
            replacementJournal = replacementJournal?.let { journal ->
                removeDeletedMigrationSources(
                    journal = journal,
                    deletedReferences = deletedSourceReferences
                        .filterNot(unresolvedOrphanReferences::contains)
                )
            }
            replacementJournal?.let { onReplacementJournalUpdated(it) }
            deletedSourceReceiptPlan?.let { plan ->
                (plan.promoteCandidates + plan.rollbackCandidates + plan.preserveCandidates)
                    .map(ManagedMigrationCopyReceipt::sourceReference)
                    .distinct()
                    .forEach { sourceReference ->
                        onCopyReceiptInvalidated(sourceReference)
                    }
            }
            if (unresolvedOrphanReferences.isNotEmpty()) {
                throw ManagedDownloadMigrationException.transient(
                    "迁移孤儿替换尚未收敛，保留事务等待恢复: " +
                        "count=${unresolvedOrphanReferences.size}"
                )
            }
            minimumAudioCount = resolveMinimumMigrationAudioCount(
                requestedMinimum = minimumSourceEntryCount,
                discoveredSourceAudioCount = discoveredSourceAudioCount,
                deletedSourceAudioCount = replacementJournal
                    ?.deletedSourceAudioCount
                    ?: 0
            )
            onSourceAudioCountResolved(minimumAudioCount)
        }
        return RecoveredMigrationJournal(replacementJournal, minimumAudioCount)
    }

    private suspend fun requireOrderedCopies(
        targetRoot: RootHandle,
        migrationEntries: List<ManagedMigrationEntry>,
        copies: MigrationCopies,
        minimumAudioCount: Int
    ): List<CopiedMigrationEntry> {
        val (copyResults, reusableCopiesByReference) = copies
        val newlyCopiedEntries = try {
            requireSuccessfulMigrationCopies(copyResults) { completedEntries ->
                migrationFinalizer.rollbackMigratedEntries(context = context, copiedEntries = completedEntries, targetRoot = targetRoot)
            }
        } catch (error: ManagedDownloadMigrationException) {
            copyResults.mapNotNull(ManagedMigrationCopyResult::copiedEntry)
                .map { copied -> copied.original.entry.reference }
                .distinct()
                .forEach { sourceReference -> onCopyReceiptInvalidated(sourceReference) }
            verifyCommittedTargetBeforeReturningFailure(targetRoot, minimumAudioCount)
            throw error
        }
        val newlyCopiedByReference = newlyCopiedEntries.associateBy {
            it.original.entry.reference
        }
        return migrationEntries.mapNotNull { entry ->
            reusableCopiesByReference[entry.entry.reference]
                ?: newlyCopiedByReference[entry.entry.reference]
        }

    }

    private fun verifyCommittedTargetBeforeReturningFailure(targetRoot: RootHandle, minimumAudioCount: Int) {
        if (!targetPreviouslyCommitted) return
        migrationReceipts.verifyPreviouslyCommittedMigrationTarget(
            context = context,
            targetRoot = targetRoot,
            toDirectoryUri = toDirectoryUri,
            minimumAudioCount = minimumAudioCount
        )
    }
    private suspend fun invalidateCopyReceipts(entriesToInvalidate: Iterable<CopiedMigrationEntry>) {
        entriesToInvalidate
            .map { copied -> copied.original.entry.reference }
            .distinct()
            .forEach { sourceReference -> onCopyReceiptInvalidated(sourceReference) }
    }

    private suspend fun verifyAndCommitMigration(
        sourceRoot: RootHandle,
        targetRoot: RootHandle,
        initialCopiedEntries: List<CopiedMigrationEntry>,
        progressTracker: ManagedMigrationProgressReporter,
        initialJournal: ManagedMigrationReplacementJournal?,
        minimumAudioCount: Int
    ): MigrationResult {
        var copiedEntries = initialCopiedEntries
        var replacementJournal = initialJournal
        val rewriteResult = migrationFinalizer.rewriteMigratedMetadataReferences(
            context = context,
            targetRoot = targetRoot,
            copiedEntries = copiedEntries,
            progressTracker = progressTracker
        )
        copiedEntries = rewriteResult.copiedEntries
        if (rewriteResult.failedFiles > 0) {
            NPLogger.w(TAG, "迁移改写 metadata 失败，回滚目标目录: failed=${rewriteResult.failedFiles}, copied=${copiedEntries.size}", rewriteResult.error)
            invalidateCopyReceipts(copiedEntries)
            migrationFinalizer.rollbackMigratedEntries(context = context, copiedEntries = copiedEntries, targetRoot = targetRoot)
            verifyCommittedTargetBeforeReturningFailure(targetRoot, minimumAudioCount)
            rewriteResult.error?.let { error -> throw error }
            return MigrationResult(
                movedFiles = 0,
                skippedFiles = rewriteResult.failedFiles
            )
        }

        val verificationResult = migrationFinalizer.verifyMigratedEntriesDetailed(
            context = context,
            targetRoot = targetRoot,
            copiedEntries = copiedEntries,
            progressTracker = progressTracker,
            onEntryVerified = { copied -> onCopyReceipt(copied.toCopyReceipt()) }
        )
        onCopyReceiptsFlush()
        if (verificationResult.failedFiles > 0) {
            NPLogger.w(TAG, "迁移目标校验失败，回滚目标目录: failed=${verificationResult.failedFiles}, copied=${copiedEntries.size}", verificationResult.error)
            invalidateCopyReceipts(copiedEntries)
            migrationFinalizer.rollbackMigratedEntries(context = context, copiedEntries = copiedEntries, targetRoot = targetRoot)
            verifyCommittedTargetBeforeReturningFailure(targetRoot, minimumAudioCount)
            verificationResult.error?.let { error -> throw error }
            return MigrationResult(
                movedFiles = 0,
                skippedFiles = verificationResult.failedFiles
            )
        }
        copiedEntries = verificationResult.verifiedEntries

        replacementJournal = replacementJournal?.let { journal ->
            try {
                val mergedJournal = journal.copy(
                    cleanupReceipts = mergePersistedMigrationCleanupReceipts(
                        persisted = journal.cleanupReceipts,
                        current = migrationReceipts.buildMigrationCleanupReceipts(
                            context = context,
                            copiedEntries = copiedEntries
                        )
                    )
                )
                if (!hasCompleteMigrationCleanupReceipts(mergedJournal)) {
                    throw ManagedDownloadMigrationException.transient(
                        "迁移清理凭据未覆盖全部源条目，保留源文件等待恢复"
                    )
                }
                mergedJournal
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                invalidateCopyReceipts(copiedEntries)
                migrationFinalizer.rollbackMigratedEntries(context = context, copiedEntries = copiedEntries, targetRoot = targetRoot)
                verifyCommittedTargetBeforeReturningFailure(targetRoot, minimumAudioCount)
                throw error
            }
        }
        replacementJournal?.let { onReplacementJournalUpdated(it) }

        replacementJournal = replacementJournal?.copy(
            phase = ManagedMigrationReplacementJournalPhase.TARGETS_VERIFIED
        )
        replacementJournal?.let { onReplacementJournalUpdated(it) }

        return commitVerifiedMigration(
            sourceRoot, targetRoot, copiedEntries, progressTracker, replacementJournal, minimumAudioCount
        )
    }

    private suspend fun commitVerifiedMigration(
        sourceRoot: RootHandle,
        targetRoot: RootHandle,
        copiedEntries: List<CopiedMigrationEntry>,
        progressTracker: ManagedMigrationProgressReporter,
        verifiedJournal: ManagedMigrationReplacementJournal?,
        minimumAudioCount: Int
    ): MigrationResult {
        var replacementJournal = verifiedJournal
        if (targetPreviouslyCommitted) {
            migrationReceipts.verifyPreviouslyCommittedMigrationTarget(
                context = context,
                targetRoot = targetRoot,
                toDirectoryUri = toDirectoryUri,
                minimumAudioCount = minimumAudioCount
            )
        }

        val replacementBackupCleanup = migrationDeletion.cleanupMigrationReplacementBackups(
            context = context,
            targetRoot = targetRoot,
            copiedEntries = copiedEntries,
            progressTracker = progressTracker
        )
        if (replacementBackupCleanup.failedFiles > 0) {
            return MigrationResult(
                movedFiles = 0,
                skippedFiles = replacementBackupCleanup.failedFiles,
                cleanupFailedFiles = replacementBackupCleanup.failedFiles,
                cleanupRetryableFailedFiles =
                    replacementBackupCleanup.retryableFailedFiles
            )
        }

        val cleanupResult = migrationFinalizer.cleanupMigratedEntriesDetailed(
            context = context,
            copiedEntries = copiedEntries,
            sourceRoot = sourceRoot,
            targetsAlreadyVerified = true,
            progressTracker = progressTracker
        )
        if (cleanupResult.failedFiles == 0) {
            replacementJournal = replacementJournal?.let { journal ->
                if (!hasCompleteMigrationCleanupReceipts(journal)) {
                    throw ManagedDownloadMigrationException.transient(
                        "迁移清理凭据未覆盖全部源条目，保留事务等待恢复"
                    )
                }
                journal.copy(
                    phase = ManagedMigrationReplacementJournalPhase.DIRECTORY_COMMITTED,
                    cleanupComplete = true
                )
            }
            replacementJournal?.let { onReplacementJournalUpdated(it) }
            try {
                onTargetVerified()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                NPLogger.w(
                    TAG,
                    "迁移目录已提交但目录设置回写失败，保留替换日志等待重试: " +
                        error.message,
                    error
                )
                throw ManagedDownloadMigrationException.transient(
                    "迁移目录已提交但目录设置回写失败，保留事务等待重试",
                    error
                )
            }
        }
        // 有源文件没删掉时不报“已完成”：那份进度会被保存下来，压住下一次重试
        if (cleanupResult.failedFiles == 0) progressTracker.finishAll()

        snapshotPublication.invalidateSnapshotCache(context)
        return MigrationResult(
            movedFiles = copiedEntries.size,
            skippedFiles = 0,
            cleanupFailedFiles = cleanupResult.failedFiles,
            cleanupRetryableFailedFiles = cleanupResult.retryableFailedFiles
        )
    }
}

/** 提交后被杀、重启时直接按日志报告结果：留在旧目录的文件要照样告诉用户，旧目录的授权也不能放掉 */
internal fun previouslyCommittedMigrationResult(journal: ManagedMigrationReplacementJournal): MigrationResult =
    MigrationResult(
        movedFiles = journal.cleanupReceipts.size,
        skippedFiles = 0,
        retainedSourceFiles = journal.retainedSourceReferences.size
    )
