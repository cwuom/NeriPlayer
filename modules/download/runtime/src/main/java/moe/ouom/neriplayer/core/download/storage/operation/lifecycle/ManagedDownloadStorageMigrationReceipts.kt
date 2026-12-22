package moe.ouom.neriplayer.core.download.storage.operation.lifecycle

import android.content.Context
import android.provider.DocumentsContract
import androidx.core.net.toUri
import java.io.File
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.*
import moe.ouom.neriplayer.core.download.RestoredMigrationManifest
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.ValidatedMigrationCopyReceipts
import moe.ouom.neriplayer.core.download.storage.COVER_SUBDIRECTORY
import moe.ouom.neriplayer.core.download.storage.LYRIC_SUBDIRECTORY
import moe.ouom.neriplayer.core.download.storage.MANAGED_DOWNLOAD_STORAGE_TAG
import moe.ouom.neriplayer.core.download.storage.audioExtensions
import moe.ouom.neriplayer.core.download.storage.commit.sameManagedMigrationStoredEntryIdentity
import moe.ouom.neriplayer.core.download.storage.facade.*
import moe.ouom.neriplayer.core.download.storage.migration.copy.ManagedMigrationEntryReader
import moe.ouom.neriplayer.core.download.storage.migration.copy.isCurrentMigrationSourceFingerprint
import moe.ouom.neriplayer.core.download.storage.migration.copy.sha256MigrationContent
import moe.ouom.neriplayer.core.download.storage.migration.plan.CopiedMigrationEntry
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedDownloadMigrationException
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedDownloadMigrationTargetIndexBuilder
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedMigrationCleanupReceipt
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedMigrationCopyReceipt
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedMigrationEntry
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedMigrationReplacementJournal
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedMigrationReplacementJournalPhase
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedMigrationSourceEntry
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedMigrationTargetIndex
import moe.ouom.neriplayer.core.download.storage.migration.recovery.canReuseMigrationTargetDigest
import moe.ouom.neriplayer.core.download.storage.migration.recovery.hasCompleteMigrationCleanupReceipts
import moe.ouom.neriplayer.core.download.storage.migration.recovery.isMigrationDocumentIdWithinTree
import moe.ouom.neriplayer.core.download.storage.migration.recovery.isSafeMigrationPlanName
import moe.ouom.neriplayer.core.download.storage.migration.recovery.mergePersistedMigrationCopyReceipts
import moe.ouom.neriplayer.core.download.storage.migration.recovery.persistedMigrationJournalTargetNames
import moe.ouom.neriplayer.core.download.storage.operation.*
import moe.ouom.neriplayer.core.download.storage.operation.ManagedDownloadStorageDirectoryAccess
import moe.ouom.neriplayer.core.download.storage.operation.ManagedDownloadStorageMigrationScan
import moe.ouom.neriplayer.core.download.storage.operation.content.*
import moe.ouom.neriplayer.core.download.storage.operation.content.backendReference
import moe.ouom.neriplayer.core.download.storage.operation.content.toStoredEntryForBackend
import moe.ouom.neriplayer.core.download.storage.operation.entryFor
import moe.ouom.neriplayer.core.download.storage.operation.migrationCopyParallelism
import moe.ouom.neriplayer.core.download.storage.operation.migrationDocumentIdFromSafPath
import moe.ouom.neriplayer.core.download.storage.operation.migrationRewriteParallelism
import moe.ouom.neriplayer.core.download.storage.recovery.*
import moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadRootHandle as RootHandle
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeDirectories
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeNaming
import moe.ouom.neriplayer.data.model.download.DownloadedAudioMetadata
import moe.ouom.neriplayer.data.model.download.storage.StorageLookupResult
import moe.ouom.neriplayer.data.model.download.storage.StorageStat

internal class ManagedDownloadStorageMigrationReceipts(
    private val migrationEntryReader: ManagedMigrationEntryReader,
    private val treeDirectories: ManagedDownloadTreeDirectories,
    private val directoryAccess: ManagedDownloadStorageDirectoryAccess,
    private val migrationScan: ManagedDownloadStorageMigrationScan
) {
    internal suspend fun verifyMigrationCleanupReceipts(
        context: Context,
        targetRoot: RootHandle,
        journal: ManagedMigrationReplacementJournal,
        rereadEveryTarget: Boolean = false,
        onTargetChecked: (String) -> Unit = {}
    ) = verifyMigrationCleanupReceiptsImpl(context, targetRoot, journal, rereadEveryTarget, onTargetChecked)

    /**
     * 和 [verifyMigrationCleanupReceipts] 一样重新读取每个目标，但摘要对不上时不抛出，
     * 而是连同刚核对过身份的当前文档一起返回，交给救援路径决定；
     * 目标不可用、文档身份变化和读取失败照旧抛出
     */
    internal suspend fun collectChangedMigrationCleanupTargets(
        context: Context,
        targetRoot: RootHandle,
        journal: ManagedMigrationReplacementJournal,
        /** 内容核对通过的目标：源引用，以及读内容之前查到的目标属性 */
        onTargetVerified: (String, StoredEntry) -> Unit = { _, _ -> },
        onTargetChecked: (String) -> Unit = {}
    ): List<ChangedMigrationCleanupTarget> =
        collectChangedMigrationCleanupTargetsImpl(context, targetRoot, journal, onTargetVerified, onTargetChecked)

    internal suspend fun buildMigrationTargetIndexFromReceipts(
        context: Context,
        targetRoot: RootHandle,
        entries: List<ManagedMigrationEntry>,
        persistedCopyReceipts: Map<String, ManagedMigrationCopyReceipt>,
        persistedTargetNames: Map<String, String>
    ): ManagedMigrationTargetIndex? = buildMigrationTargetIndexFromReceiptsImpl(context, targetRoot, entries, persistedCopyReceipts, persistedTargetNames)

    internal suspend fun validateMigrationSourceCopyReceipts(
        context: Context,
        sourceRoot: RootHandle,
        entries: List<ManagedMigrationEntry>,
        persistedCopyReceipts: Map<String, ManagedMigrationCopyReceipt>,
        preferDirectStats: Boolean
    ): ValidatedMigrationCopyReceipts = validateMigrationSourceCopyReceiptsImpl(context, sourceRoot, entries, persistedCopyReceipts, preferDirectStats)

    internal suspend fun buildMigrationTargetIndexFromReceiptsImpl(
        context: Context,
        targetRoot: RootHandle,
        entries: List<ManagedMigrationEntry>,
        persistedCopyReceipts: Map<String, ManagedMigrationCopyReceipt>,
        persistedTargetNames: Map<String, String>
    ): ManagedMigrationTargetIndex? = coroutineScope {
        if (entries.isEmpty() || persistedCopyReceipts.size < entries.size) {
            return@coroutineScope null
        }
        val receiptPairs = entries.mapNotNull { entry ->
            val receipt = persistedCopyReceipts[entry.entry.reference] ?: return@mapNotNull null
            val persistedName = persistedTargetNames[entry.entry.reference]
            if (
                receipt.sourceReference != entry.entry.reference ||
                receipt.sourceName != entry.entry.name ||
                receipt.sourceSubdirectory != entry.subdirectory ||
                !isSafeMigrationPlanName(receipt.targetEntry.name) ||
                persistedName != null && persistedName != receipt.targetEntry.name
            ) {
                return@mapNotNull null
            }
            entry to receipt
        }
        if (receiptPairs.size != entries.size) return@coroutineScope null

        fun buildIndex(
            resolvedEntries: List<Pair<String?, StoredEntry>>
        ): ManagedMigrationTargetIndex? {
            val duplicateKeys = resolvedEntries
                .map { (subdirectory, entry) -> subdirectory to entry.name }
                .let { keys -> keys.size != keys.toSet().size }
            if (duplicateKeys) return null
            return ManagedDownloadMigrationTargetIndexBuilder.build(
                rootEntries = resolvedEntries
                    .filter { (subdirectory, _) -> subdirectory == null }
                    .map { (_, entry) -> entry },
                coverEntries = resolvedEntries
                    .filter { (subdirectory, _) -> subdirectory == COVER_SUBDIRECTORY }
                    .map { (_, entry) -> entry },
                lyricEntries = resolvedEntries
                    .filter { (subdirectory, _) -> subdirectory == LYRIC_SUBDIRECTORY }
                    .map { (_, entry) -> entry }
            )
        }

        val statLimiter = Semaphore(
            migrationCopyParallelism(
                sourceRoot = targetRoot,
                targetRoot = targetRoot
            ).coerceAtLeast(1)
        )
        val actualEntries = receiptPairs.map { (entry, receipt) ->
            async(Dispatchers.IO) {
                statLimiter.withPermit {
                    statMigrationReceiptTarget(
                        context = context,
                        targetRoot = targetRoot,
                        receipt = receipt
                    )?.let { actual -> entry.subdirectory to actual }
                }
            }
        }.awaitAll()
        if (actualEntries.all { it != null }) {
            buildIndex(actualEntries.filterNotNull())?.let { return@coroutineScope it }
        }

        // 直接探测失败时无法确认受管子目录结构，保留完整回退扫描
        // 最终校验负责确认 Covers 和 Lyrics 位置并清理临时文件
        val snapshot = try {
            treeDirectories.refreshManagedMigrationEntries(context, targetRoot)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            NPLogger.fallback(MANAGED_DOWNLOAD_STORAGE_TAG, "枚举迁移目标目录失败，放弃复用已复制凭据", error)
            null
        }
        if (snapshot?.isComplete != true) return@coroutineScope null
        val snapshotEntries = receiptPairs.mapNotNull { (entry, receipt) ->
            if (!isMigrationReferenceBoundToRoot(targetRoot, receipt.targetEntry.reference)) {
                return@mapNotNull null
            }
            val actual = snapshot.entryFor(entry.subdirectory, receipt.targetEntry)
                ?.takeIf { candidate ->
                    !candidate.isDirectory && candidate.name == receipt.targetEntry.name
                }
                ?: return@mapNotNull null
            entry.subdirectory to actual
        }
        if (snapshotEntries.size != receiptPairs.size) return@coroutineScope null
        buildIndex(snapshotEntries)
    }

    internal suspend fun validateMigrationSourceCopyReceiptsImpl(
        context: Context,
        sourceRoot: RootHandle,
        entries: List<ManagedMigrationEntry>,
        persistedCopyReceipts: Map<String, ManagedMigrationCopyReceipt>,
        preferDirectStats: Boolean
    ): ValidatedMigrationCopyReceipts = coroutineScope {
        if (entries.isEmpty() || persistedCopyReceipts.isEmpty()) {
            return@coroutineScope ValidatedMigrationCopyReceipts(
                receipts = emptyMap(),
                sourceEntriesByReference = emptyMap()
            )
        }

        // 新迁移可以使用完整源快照，进程终止后的恢复只需直接校验持久凭据
        // 不必再次遍历整棵 SAF 目录
        val snapshot = if (preferDirectStats) {
            null
        } else {
            try {
                treeDirectories.refreshManagedMigrationEntries(context, sourceRoot)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                NPLogger.fallback(MANAGED_DOWNLOAD_STORAGE_TAG, "枚举迁移源目录失败，逐个核对已复制凭据", error)
                null
            }
        }
        if (snapshot?.isComplete == true) {
            val validated = entries.mapNotNull { sourceEntry ->
                val receipt = persistedCopyReceipts[sourceEntry.entry.reference]
                    ?: return@mapNotNull null
                if (!isMigrationReferenceBoundToRoot(sourceRoot, sourceEntry.entry.reference)) {
                    return@mapNotNull null
                }
                val current = snapshot.entryFor(sourceEntry.subdirectory, sourceEntry.entry)
                    ?: return@mapNotNull null
                if (
                    !isCurrentMigrationSourceFingerprint(
                        receipt = receipt,
                        sourceName = sourceEntry.entry.name,
                        entry = current
                    )
                ) {
                    return@mapNotNull null
                }
                sourceEntry.entry.reference to (receipt to current)
            }.toMap()
            return@coroutineScope ValidatedMigrationCopyReceipts(
                receipts = validated.mapValues { (_, value) -> value.first },
                sourceEntriesByReference = validated.mapValues { (_, value) -> value.second }
            )
        }

        val statLimiter = Semaphore(
            migrationCopyParallelism(
                sourceRoot = sourceRoot,
                targetRoot = sourceRoot
            ).coerceAtLeast(1)
        )
        val checks = entries.mapNotNull { sourceEntry ->
            val receipt = persistedCopyReceipts[sourceEntry.entry.reference]
                ?: return@mapNotNull null
            async(Dispatchers.IO) {
                statLimiter.withPermit {
                    // 清单中的 stat 只证明打开日志时源文件存在，复用凭据前仍要重新探测
                    val statResult = statMigrationReceiptSource(
                        context = context,
                        sourceRoot = sourceRoot,
                        sourceEntry = sourceEntry.entry
                    )
                    if (
                        isCurrentMigrationSourceFingerprint(
                            receipt = receipt,
                            sourceName = sourceEntry.entry.name,
                            statResult = statResult
                        )
                    ) {
                        val stat = (statResult as? StorageLookupResult.Found)?.value
                        stat?.let {
                            sourceEntry.entry.reference to (receipt to sourceEntry.entry.copy(
                                sizeBytes = it.sizeBytes ?: sourceEntry.entry.sizeBytes,
                                lastModifiedMs = it.lastModifiedMs
                                    ?: sourceEntry.entry.lastModifiedMs,
                                sizeKnown = it.sizeBytes != null || sourceEntry.entry.sizeKnown
                            ))
                        }
                    } else {
                        null
                    }
                }
            }
        }
        val validated = checks.awaitAll().filterNotNull().toMap()
        ValidatedMigrationCopyReceipts(
            receipts = validated.mapValues { (_, value) -> value.first },
            sourceEntriesByReference = validated.mapValues { (_, value) -> value.second }
        )
    }

    internal suspend fun verifyMigrationCleanupReceiptsImpl(
        context: Context,
        targetRoot: RootHandle,
        journal: ManagedMigrationReplacementJournal,
        rereadEveryTarget: Boolean = false,
        onTargetChecked: (String) -> Unit = {}
    ) = coroutineScope {
        if (journal.cleanupReceipts.isEmpty()) return@coroutineScope
        val verificationLimiter = Semaphore(
            migrationRewriteParallelism(targetRoot).coerceAtLeast(1)
        )
        journal.cleanupReceipts.map { receipt ->
            async(Dispatchers.IO) {
                verificationLimiter.withPermit {
                    val target = statMigrationTargetEntry(
                        context = context,
                        targetRoot = targetRoot,
                        expected = receipt.targetEntry
                    ) ?: throw ManagedDownloadMigrationException.transient(
                        "迁移清理凭据目标文件暂时不可用: ${receipt.targetEntry.name}"
                    )
                    if (!areEquivalentMigrationTargetIdentity(receipt.targetEntry, target)) {
                        throw ManagedDownloadMigrationException.targetChanged(
                            "迁移清理凭据目标文档已变化: ${receipt.targetEntry.name}"
                        )
                    }
                    val digest = if (
                        !rereadEveryTarget &&
                        canReuseMigrationTargetDigest(
                            expectedSizeBytes = receipt.targetEntry.sizeBytes,
                            actualSizeBytes = target.sizeBytes,
                            expectedLastModifiedMs = receipt.targetEntry.lastModifiedMs,
                            actualLastModifiedMs = target.lastModifiedMs
                        )
                    ) {
                        receipt.targetDigest
                    } else {
                        readMigrationTargetDigest(context, target)
                    }
                    if (!digest.equals(receipt.targetDigest, ignoreCase = true)) {
                        throw ManagedDownloadMigrationException.targetChanged(
                            "迁移清理凭据目标内容已变化: ${receipt.targetEntry.name}"
                        )
                    }
                    onTargetChecked(receipt.targetEntry.name)
                }
            }
        }.awaitAll()
    }

    internal suspend fun collectChangedMigrationCleanupTargetsImpl(
        context: Context,
        targetRoot: RootHandle,
        journal: ManagedMigrationReplacementJournal,
        onTargetVerified: (String, StoredEntry) -> Unit = { _, _ -> },
        onTargetChecked: (String) -> Unit = {}
    ): List<ChangedMigrationCleanupTarget> = coroutineScope {
        if (journal.cleanupReceipts.isEmpty()) return@coroutineScope emptyList()
        val verificationLimiter = Semaphore(
            migrationRewriteParallelism(targetRoot).coerceAtLeast(1)
        )
        // 凭据里的文档不见了时按名字在目标目录里找：修复写入换了文档身份、还没记进凭据就被杀，
        // 正式文件其实还在原名下。整个目录只列一次
        val targetIndex by lazy {
            migrationScan.buildMigrationTargetIndex(context, targetRoot, skipMetadataParsing = true)
        }
        journal.cleanupReceipts.map { receipt ->
            async(Dispatchers.IO) {
                verificationLimiter.withPermit {
                    if (targetRoot is RootHandle.FileRoot && ManagedDownloadTreeNaming.isMetadataName(receipt.sourceName)) {
                        // 不支持硬链接时的独占创建写到一半被杀：先清掉自己留下的半截文件，名字空出来再按缺失处理
                        moe.ouom.neriplayer.core.download.storage.commit.recoverInterruptedExclusiveCreate(
                            java.io.File(targetRoot.dir, receipt.targetEntry.name)
                        )
                    }
                    val target = when (
                        val lookup = lookupMigrationTargetEntry(context, targetRoot, receipt.targetEntry)
                    ) {
                        is MigrationTargetLookup.Found -> lookup.entry
                        // 只有 Provider 明确回答"不存在"的元数据目标（旧版回滚时停在改写半路，只剩备份）
                        // 才交给修复：修复只做"名字空着才创建"的写入，内容摘要还必须等于首次校验
                        MigrationTargetLookup.Missing ->
                            if (ManagedDownloadTreeNaming.isMetadataName(receipt.sourceName)) {
                                onTargetChecked(receipt.targetEntry.name)
                                val sameName = receipt.targetEntry.name
                                    .takeUnless { name ->
                                        name in targetIndex.ambiguousNamesBySubdirectory[null].orEmpty()
                                    }
                                    ?.let { name -> targetIndex.rootEntriesByName[name] }
                                    ?.takeUnless(StoredEntry::isDirectory)
                                // 原名下有唯一一份文件：内容就是首次校验的字节时只更新凭据；否则当作身份换过的目标
                                // 交给修复，修复先按内容核对再决定。名字空着才按缺失处理
                                val verified = sameName != null &&
                                    readMigrationTargetDigest(context, sameName)
                                        .equals(receipt.targetDigest, ignoreCase = true)
                                return@withPermit ChangedMigrationCleanupTarget(
                                    receipt,
                                    currentTarget = sameName,
                                    documentMissing = true,
                                    alreadyVerified = verified
                                )
                            } else {
                                throw ManagedDownloadMigrationException.transient(
                                    "迁移清理凭据目标文件暂时不可用: ${receipt.targetEntry.name}"
                                )
                            }
                        // 查询失败、没有权限、改了名或变成目录都不能当作"不存在"
                        MigrationTargetLookup.Unavailable -> throw ManagedDownloadMigrationException.transient(
                            "迁移清理凭据目标文件暂时不可用: ${receipt.targetEntry.name}"
                        )
                    }
                    if (!areEquivalentMigrationTargetIdentity(receipt.targetEntry, target)) {
                        throw ManagedDownloadMigrationException.targetChanged(
                            "迁移清理凭据目标文档已变化: ${receipt.targetEntry.name}"
                        )
                    }
                    // 救援前必须重新读取每个目标，不按大小和时间复用旧摘要
                    val digest = readMigrationTargetDigest(context, target)
                    onTargetChecked(receipt.targetEntry.name)
                    if (digest.equals(receipt.targetDigest, ignoreCase = true)) {
                        onTargetVerified(receipt.sourceReference.trim(), target)
                        null
                    } else {
                        ChangedMigrationCleanupTarget(receipt, currentTarget = target)
                    }
                }
            }
        }.awaitAll().filterNotNull()
    }

    internal suspend fun verifyCommittedMigrationReplacementJournal(
        context: Context,
        targetRoot: RootHandle,
        journal: ManagedMigrationReplacementJournal
    ) {
        persistedMigrationJournalTargetNames(journal)
        if (journal.replacements.isEmpty()) {
            if (!hasCompleteMigrationCleanupReceipts(journal)) {
                throw ManagedDownloadMigrationException.transient(
                    "迁移事务没有可验证的目标清单"
                )
            }
            return
        }
        if (
            journal.phase == ManagedMigrationReplacementJournalPhase.DIRECTORY_COMMITTED &&
            journal.cleanupComplete &&
            hasCompleteMigrationCleanupReceipts(journal)
        ) {
            // 所有替换备份都确认删除后才写入 cleanupComplete，重新打开目标无需再列举目录
            return
        }
        val targetIndex = migrationScan.buildMigrationTargetIndex(context, targetRoot)
        journal.replacements.forEach { replacement ->
            val target = targetIndex.entryFor(
                replacement.subdirectory,
                replacement.targetName
            )
            if (target == null || target.isDirectory) {
                throw ManagedDownloadMigrationException.transient(
                    "迁移替换事务目标文件暂时不可用: ${replacement.targetName}"
                )
            }
            if (targetIndex.entryFor(replacement.subdirectory, replacement.backupName) != null) {
                throw ManagedDownloadMigrationException.transient(
                    "迁移替换事务备份尚未清理: ${replacement.backupName}"
                )
            }
        }
    }

    internal suspend fun buildMigrationCleanupReceipts(
        context: Context,
        copiedEntries: List<CopiedMigrationEntry>
    ): List<ManagedMigrationCleanupReceipt> {
        return copiedEntries.map { copied ->
            val targetDigest = if (
                !ManagedDownloadTreeNaming.isMetadataName(copied.original.entry.name)
            ) {
                copied.verifiedTargetDigest?.takeIf(String::isNotBlank)
                    ?: copied.sourceDigest?.takeIf(String::isNotBlank)
                    ?: readMigrationTargetDigest(context, copied.copiedEntry)
            } else {
            // 元数据引用在计算源摘要后才会改写，因此只有最终目标字节才是权威内容
                readMigrationTargetDigest(context, copied.copiedEntry)
            }
            ManagedMigrationCleanupReceipt(
                sourceReference = copied.original.entry.reference,
                sourceName = copied.original.entry.name,
                sourceSubdirectory = copied.original.subdirectory,
                targetEntry = copied.copiedEntry,
                targetDigest = targetDigest,
                sourceLogicalCreatedAtMs = copied.original.logicalCreatedAtMs(),
                sourceCreatedAtSource = copied.original.logicalCreatedAtSource(),
                sourceCreatedAtConfidence = copied.original.logicalCreatedAtConfidence()
            )
        }
    }

    internal suspend fun readMigrationTargetDigest(
        context: Context,
        entry: StoredEntry
    ): String {
        return when (val result = migrationEntryReader.read(context, entry) { input ->
            sha256MigrationContent(input)
        }) {
            is StorageLookupResult.Found -> result.value.getOrElse { error ->
                throw ManagedDownloadMigrationException.transient(
                    "迁移目标校验暂时失败: ${entry.name}",
                    error
                )
            }
            StorageLookupResult.Missing,
            StorageLookupResult.PermissionLost,
            StorageLookupResult.OutOfScope,
            is StorageLookupResult.Unsupported,
            is StorageLookupResult.ProviderFailure -> {
                throw ManagedDownloadMigrationException.transient(
                    "迁移目标文件暂时不可用: ${entry.name}"
                )
            }
        }
    }

    internal fun verifyPreviouslyCommittedMigrationTarget(
        context: Context,
        targetRoot: RootHandle,
        toDirectoryUri: String?,
        minimumAudioCount: Int
    ) {
        if (minimumAudioCount <= 0) return
        val targetEntries = migrationScan.collectManagedMigrationEntries(
            context = context,
            root = targetRoot,
            allowMetadataLessAudio = directoryAccess.shouldIndexMetadataLessAudio(toDirectoryUri)
        )
        val targetAudioCount = targetEntries.count { migrationEntry ->
            migrationEntry.subdirectory == null &&
                migrationEntry.entry.extension in audioExtensions
        }
        if (targetAudioCount < minimumAudioCount) {
            throw ManagedDownloadMigrationException.transient(
                "已提交的目标下载目录文件不足: " +
                    "expected=$minimumAudioCount, actual=$targetAudioCount"
            )
        }
    }
}

/** 救援路径看到的不一致目标：摘要对不上；currentTarget 是刚核对过文档身份的那份目标，null 表示原名下没有元数据目标 */
internal data class ChangedMigrationCleanupTarget(
    val receipt: ManagedMigrationCleanupReceipt,
    val currentTarget: StoredEntry?,
    /** 凭据里的文档已经不在，currentTarget 是按名字重新找到的文件（或名字空着） */
    val documentMissing: Boolean = false,
    /** 按名字找到的文件内容就是首次校验的字节：只需把新身份记进凭据，不用写 */
    val alreadyVerified: Boolean = false
)

internal fun isRestoredMigrationReplacementTarget(
    expectedTarget: StoredEntry,
    actualTarget: StoredEntry,
    replacementBackup: StoredEntry,
    targetDigest: String? = null,
    expectedTargetDigest: String? = null
): Boolean {
    return isRestoredMigrationReplacementTargetImpl(expectedTarget, actualTarget, replacementBackup, targetDigest, expectedTargetDigest)
}

internal fun mergeMigrationCopyReceiptsForRecovery(
    persisted: Map<String, ManagedMigrationCopyReceipt>,
    current: Iterable<ManagedMigrationCopyReceipt>
): Map<String, ManagedMigrationCopyReceipt> {
    return mergeMigrationCopyReceiptsForRecoveryImpl(persisted, current)
}

internal suspend fun restoreManagedMigrationEntriesFromJournal(
    root: RootHandle,
    journal: ManagedMigrationReplacementJournal,
    persistedTargetNames: Map<String, String>
): RestoredMigrationManifest? = restoreManagedMigrationEntriesFromJournalImpl(root, journal, persistedTargetNames)

internal suspend fun restoreManagedMigrationEntriesFromJournalImpl(
    root: RootHandle,
    journal: ManagedMigrationReplacementJournal,
    persistedTargetNames: Map<String, String>
): RestoredMigrationManifest? = coroutineScope {
    if (!journal.sourceEntryCountKnown) return@coroutineScope null
    val manifest = linkedMapOf<String, ManagedMigrationSourceEntry>()
    journal.sourceEntries.forEach { rawEntry ->
        val reference = rawEntry.sourceReference.trim()
        if (reference.isBlank()) return@coroutineScope null
        val entry = rawEntry.copy(sourceReference = reference)
        val previous = manifest[reference]
        if (previous != null && previous != entry) return@coroutineScope null
        manifest[reference] = entry
    }
    journal.cleanupReceipts.forEach { receipt ->
        val reference = receipt.sourceReference.trim()
        if (reference.isBlank()) return@coroutineScope null
        val receiptEntry = ManagedMigrationSourceEntry(
            sourceReference = reference,
            sourceName = receipt.sourceName,
            sourceSubdirectory = receipt.sourceSubdirectory,
            sizeBytes = receipt.targetEntry.sizeBytes.coerceAtLeast(0L),
            lastModifiedMs = receipt.targetEntry.lastModifiedMs.coerceAtLeast(0L),
            logicalCreatedAtMs = receipt.sourceLogicalCreatedAtMs,
            createdAtSource = receipt.sourceCreatedAtSource,
            createdAtConfidence = receipt.sourceCreatedAtConfidence
        )
        val previous = manifest[reference]
        if (previous != null && (
                previous.sourceName != receiptEntry.sourceName ||
                    previous.sourceSubdirectory != receiptEntry.sourceSubdirectory
                )
        ) {
            return@coroutineScope null
        }
        manifest.putIfAbsent(reference, receiptEntry)
    }
    if (manifest.size != journal.sourceEntryCount) return@coroutineScope null
    if (manifest.keys.any { reference -> reference !in persistedTargetNames }) {
        return@coroutineScope null
    }
    if (manifest.values.any { entry -> !isMigrationSourceEntryBoundToRoot(root, entry) }) {
        return@coroutineScope null
    }
    val sourceEntries = manifest.values.sortedWith(
        compareBy(
            { it.sourceSubdirectory.orEmpty() },
            { it.sourceName },
            { it.sourceReference }
        )
    )
    // 持久清单只是结构恢复线索，不能证明所有源文件仍存在
    // 复制 Worker 会读取源文件并区分 Missing、PermissionLost 和 ProviderFailure
    // 重启时不再完整扫描 SAF
    val entries = sourceEntries.map { sourceEntry ->
        val reference = sourceEntry.sourceReference.trim()
        ManagedMigrationEntry(
            subdirectory = sourceEntry.sourceSubdirectory,
            entry = StoredEntry(
                name = sourceEntry.sourceName,
                reference = reference,
                mediaUri = reference,
                localFilePath = reference.takeIf { it.startsWith("/") },
                sizeBytes = sourceEntry.sizeBytes.coerceAtLeast(0L),
                lastModifiedMs = sourceEntry.lastModifiedMs.coerceAtLeast(0L),
                isDirectory = false
            ),
            metadata = DownloadedAudioMetadata(
                createdAtMs = sourceEntry.logicalCreatedAtMs,
                createdAtSource = sourceEntry.createdAtSource,
                createdAtConfidence = sourceEntry.createdAtConfidence
            )
        )
    }
    RestoredMigrationManifest(
        entries = entries
    )
}

internal fun isRestoredMigrationReplacementTargetImpl(
    expectedTarget: StoredEntry,
    actualTarget: StoredEntry,
    replacementBackup: StoredEntry,
    targetDigest: String? = null,
    expectedTargetDigest: String? = null
): Boolean {
    if (actualTarget.isDirectory || actualTarget.name != expectedTarget.name) {
        return false
    }
    val sameExpectedIdentity = sameManagedMigrationStoredEntryIdentity(
        expectedTarget,
        actualTarget
    )
    val sameBackupIdentity = sameManagedMigrationStoredEntryIdentity(
        replacementBackup,
        actualTarget
    )
    if (sameBackupIdentity && !sameExpectedIdentity) {
        return true
    }
    if (!sameExpectedIdentity) {
        return false
    }
    if (
        replacementBackup.localFilePath.isNullOrBlank() ||
        actualTarget.localFilePath.isNullOrBlank() ||
        replacementBackup.sizeBytes <= 0L ||
        actualTarget.sizeBytes <= 0L ||
        replacementBackup.sizeBytes != actualTarget.sizeBytes ||
        replacementBackup.lastModifiedMs <= 0L ||
        actualTarget.lastModifiedMs <= 0L ||
        replacementBackup.lastModifiedMs != actualTarget.lastModifiedMs
    ) {
        return false
    }
    return !targetDigest.isNullOrBlank() &&
        !expectedTargetDigest.isNullOrBlank() &&
        !targetDigest.equals(expectedTargetDigest, ignoreCase = true)
}

internal fun mergeMigrationCopyReceiptsForRecoveryImpl(
    persisted: Map<String, ManagedMigrationCopyReceipt>,
    current: Iterable<ManagedMigrationCopyReceipt>
): Map<String, ManagedMigrationCopyReceipt> {
    val currentReceipts = current.toList()
    if (currentReceipts.isEmpty()) return persisted
    return mergePersistedMigrationCopyReceipts(
        current = currentReceipts,
        checkpoints = listOf(persisted.values)
    )
}

internal fun isMigrationSourceEntryBoundToRoot(
    root: RootHandle,
    entry: ManagedMigrationSourceEntry
): Boolean {
    return isMigrationReferenceBoundToRoot(root, entry.sourceReference)
}

internal fun isMigrationReferenceBoundToRoot(
    root: RootHandle,
    rawReference: String
): Boolean {
    val reference = rawReference.trim()
    return when (root) {
        is RootHandle.FileRoot -> {
            val rootPath = root.dir.absolutePath.trimEnd(File.separatorChar)
            reference == rootPath || reference.startsWith(rootPath + File.separator)
        }

        is RootHandle.TreeRoot -> {
            val referenceUri = runCatching { reference.toUri() }.getOrNull()
                ?: return false
            if (
                !referenceUri.scheme.equals("content", ignoreCase = true) ||
                !referenceUri.authority.equals(
                    root.tree.uri.authority,
                    ignoreCase = true
                )
            ) {
                return false
            }
            val treeDocumentId = runCatching {
                DocumentsContract.getTreeDocumentId(root.tree.uri)
            }.getOrNull() ?: return false
            val referenceTreeDocumentId = runCatching {
                DocumentsContract.getTreeDocumentId(referenceUri)
            }.getOrNull()
            if (referenceTreeDocumentId != null) {
                return referenceTreeDocumentId == treeDocumentId
            }
            val documentId = runCatching {
                DocumentsContract.getDocumentId(referenceUri)
            }.getOrNull() ?: return false
            isMigrationDocumentIdWithinTree(
                treeDocumentId = treeDocumentId,
                documentId = documentId
            )
        }
    }
}

internal suspend fun statMigrationReceiptTarget(
    context: Context,
    targetRoot: RootHandle,
    receipt: ManagedMigrationCopyReceipt
): StoredEntry? {
    val reference = receipt.targetEntry.reference.trim()
    if (!isMigrationReferenceBoundToRoot(targetRoot, reference)) return null
    val backendTarget = backendReference(context, reference) ?: return null
    return when (val result = backendTarget.backend.stat(backendTarget.reference)) {
        is StorageLookupResult.Found -> {
            val actual = result.value.toStoredEntryForBackend(
                (targetRoot as? RootHandle.FileRoot)?.dir
            )
            actual.takeUnless { entry ->
                entry.isDirectory ||
                    entry.name != receipt.targetEntry.name ||
                    !sameManagedMigrationStoredEntryIdentity(receipt.targetEntry, entry)
            }
        }
        StorageLookupResult.Missing,
        StorageLookupResult.PermissionLost,
        StorageLookupResult.OutOfScope,
        is StorageLookupResult.ProviderFailure,
        is StorageLookupResult.Unsupported -> null
    }
}

internal suspend fun statMigrationReceiptSource(
    context: Context,
    sourceRoot: RootHandle,
    sourceEntry: StoredEntry
): StorageLookupResult<StorageStat> {
    return try {
        val reference = sourceEntry.reference.trim()
        if (!isMigrationReferenceBoundToRoot(sourceRoot, reference)) {
            return StorageLookupResult.OutOfScope
        }
        val backendSource = backendReference(context, reference)
            ?: return StorageLookupResult.OutOfScope
        backendSource.backend.stat(backendSource.reference)
    } catch (error: CancellationException) {
        throw error
    } catch (error: Throwable) {
        StorageLookupResult.ProviderFailure(error)
    }
}

internal suspend fun statMigrationTargetEntry(
    context: Context,
    targetRoot: RootHandle,
    expected: StoredEntry
): StoredEntry? {
    val reference = expected.reference.trim()
    if (!isMigrationReferenceBoundToRoot(targetRoot, reference)) return null
    val backendTarget = backendReference(context, reference) ?: return null
    return when (val result = backendTarget.backend.stat(backendTarget.reference)) {
        is StorageLookupResult.Found -> {
            result.value.toStoredEntryForBackend(
                (targetRoot as? RootHandle.FileRoot)?.dir
            ).takeUnless { entry ->
                entry.isDirectory || entry.name != expected.name
            }
        }
        StorageLookupResult.Missing,
        StorageLookupResult.PermissionLost,
        StorageLookupResult.OutOfScope,
        is StorageLookupResult.ProviderFailure,
        is StorageLookupResult.Unsupported -> null
    }
}

internal sealed interface MigrationTargetLookup {
    data class Found(val entry: StoredEntry) : MigrationTargetLookup
    /** Provider 明确回答这个文档不存在 */
    data object Missing : MigrationTargetLookup
    /** 查询失败、权限丢失、越界、改了名或变成目录 */
    data object Unavailable : MigrationTargetLookup
}

/** 和 statMigrationTargetEntry 相同，但把"明确不存在"和"查不到"分开 */
internal suspend fun lookupMigrationTargetEntry(
    context: Context,
    targetRoot: RootHandle,
    expected: StoredEntry
): MigrationTargetLookup {
    val reference = expected.reference.trim()
    if (!isMigrationReferenceBoundToRoot(targetRoot, reference)) return MigrationTargetLookup.Unavailable
    val backendTarget = backendReference(context, reference) ?: return MigrationTargetLookup.Unavailable
    return when (val result = backendTarget.backend.stat(backendTarget.reference)) {
        is StorageLookupResult.Found -> result.value.toStoredEntryForBackend(
            (targetRoot as? RootHandle.FileRoot)?.dir
        ).takeUnless { entry -> entry.isDirectory || entry.name != expected.name }
            ?.let(MigrationTargetLookup::Found)
            ?: MigrationTargetLookup.Unavailable
        StorageLookupResult.Missing -> MigrationTargetLookup.Missing
        StorageLookupResult.PermissionLost,
        StorageLookupResult.OutOfScope,
        is StorageLookupResult.ProviderFailure,
        is StorageLookupResult.Unsupported -> MigrationTargetLookup.Unavailable
    }
}

internal fun areEquivalentMigrationTargetIdentity(
    expected: StoredEntry,
    actual: StoredEntry
): Boolean {
    if (
        expected.reference == actual.reference ||
        expected.mediaUri == actual.mediaUri ||
        expected.localFilePath != null &&
            expected.localFilePath == actual.localFilePath
    ) {
        return true
    }
    val expectedSafIdentity = migrationSafDocumentIdentity(expected.reference)
        ?: migrationSafDocumentIdentity(expected.mediaUri)
    val actualSafIdentity = migrationSafDocumentIdentity(actual.reference)
        ?: migrationSafDocumentIdentity(actual.mediaUri)
    return expectedSafIdentity != null && expectedSafIdentity == actualSafIdentity
}

internal fun migrationSafDocumentIdentity(value: String?): String? {
    val normalized = value?.trim()?.takeIf(String::isNotBlank) ?: return null
    val uri = runCatching { normalized.toUri() }.getOrNull()
    if (
        uri != null &&
        (!uri.scheme.equals("content", ignoreCase = true) || uri.authority.isNullOrBlank())
    ) {
        return null
    }
    val authority = uri?.authority ?: rawMigrationSafAuthority(normalized) ?: return null
    val documentId = rawMigrationSafDocumentId(normalized)
        ?: uri?.let { parsed ->
            runCatching { DocumentsContract.getDocumentId(parsed) }.getOrNull()
                ?: parsed.pathSegments.migrationDocumentIdFromSafPath()
                ?: parsed.pathSegments
                    .takeIf { segments -> segments.firstOrNull() == "tree" }
                    ?.let { segments ->
                        runCatching { DocumentsContract.getTreeDocumentId(parsed) }.getOrNull()
                            ?: segments.getOrNull(1)
                    }
        }
        ?: return null
    return "${authority.lowercase(Locale.ROOT)}\u0000$documentId"
}

internal fun rawMigrationSafAuthority(value: String): String? {
    val schemeEnd = value.indexOf("://")
    if (schemeEnd <= 0 || !value.regionMatches(0, "content", 0, schemeEnd, true)) {
        return null
    }
    val authorityStart = schemeEnd + 3
    val authorityEnd = value.indexOfAny(charArrayOf('/', '?', '#'), authorityStart)
    return value.substring(
        authorityStart,
        if (authorityEnd >= 0) authorityEnd else value.length
    ).takeIf(String::isNotBlank)
}

internal fun rawMigrationSafDocumentId(value: String): String? {
    val schemeEnd = value.indexOf("://")
    if (schemeEnd <= 0) return null
    val pathStart = value.indexOf('/', schemeEnd + 3)
    if (pathStart < 0) return null
    val pathEnd = value.indexOfAny(charArrayOf('?', '#'), pathStart)
        .let { end -> if (end >= 0) end else value.length }
    val segments = value.substring(pathStart, pathEnd)
        .split('/')
        .filter(String::isNotEmpty)
    return when {
        segments.size >= 4 && segments[0] == "tree" && segments[2] == "document" -> segments[3]
        segments.size >= 2 && segments[0] == "document" -> segments[1]
        segments.size >= 2 && segments[0] == "tree" -> segments[1]
        else -> null
    }
}
