package moe.ouom.neriplayer.core.download.storage.migration.plan

import moe.ouom.neriplayer.core.download.MigrationCleanupStep
import moe.ouom.neriplayer.core.download.storage.migration.progress.ManagedDownloadMigrationProgressTracker
import moe.ouom.neriplayer.core.download.storage.migration.progress.ManagedMigrationProgressEntry
import java.io.IOException
import java.util.Locale
import moe.ouom.neriplayer.data.model.download.DownloadedAudioMetadata
import moe.ouom.neriplayer.core.download.MigrationProgress
import moe.ouom.neriplayer.core.download.StoredEntry

class ManagedDownloadMigrationException(
    message: String,
    val retryable: Boolean,
    val retryWithinEntry: Boolean = retryable,
    cause: Throwable? = null
) : IOException(message, cause) {
    companion object {
        fun permanent(message: String, cause: Throwable? = null): ManagedDownloadMigrationException {
            return ManagedDownloadMigrationException(message, retryable = false, cause = cause)
        }

        fun transient(message: String, cause: Throwable? = null): ManagedDownloadMigrationException {
            return ManagedDownloadMigrationException(message, retryable = true, cause = cause)
        }

        fun targetChanged(message: String, cause: Throwable? = null): ManagedDownloadMigrationException {
            return ManagedDownloadMigrationException(
                message = message,
                retryable = true,
                retryWithinEntry = false,
                cause = cause
            )
        }
    }
}

internal data class ManagedMigrationEntry(
    val subdirectory: String?,
    val entry: StoredEntry,
    val metadata: DownloadedAudioMetadata? = null
) {
    fun logicalCreatedAtMs(): Long? {
        return metadata?.createdAtMs?.takeIf { it > 0L }
            ?: metadata?.sourceCreatedAtMs?.takeIf { it > 0L }
            ?: entry.lastModifiedMs.takeIf { it > 0L }
    }

    fun logicalCreatedAtSource(): String? {
        return metadata?.createdAtSource?.trim()?.takeIf(String::isNotBlank)
            ?: metadata?.sourceCreatedAtMs?.takeIf { it > 0L }?.let {
                "PROVIDER_CREATED_AT"
            }
            ?: logicalCreatedAtMs()?.let {
                if (entry.reference.startsWith("content://", ignoreCase = true)) {
                    "SAF_LAST_MODIFIED"
                } else {
                    "MTIME"
                }
            }
    }

    fun logicalCreatedAtConfidence(): String? {
        return metadata?.createdAtConfidence?.trim()?.takeIf(String::isNotBlank)
            ?: logicalCreatedAtSource()?.let(::resolveMigrationCreatedAtConfidence)
    }

    fun toRef(): ManagedMigrationEntryRef {
        return ManagedMigrationEntryRef(
            subdirectory = subdirectory,
            entry = entry
        )
    }

    fun toProgressEntry(): ManagedMigrationProgressEntry {
        return ManagedMigrationProgressEntry(
            reference = entry.reference,
            name = entry.name,
            sizeBytes = entry.sizeBytes
        )
    }
}

data class ManagedMigrationReplacementPlan(
    val sourceReference: String,
    val groupIdentity: String,
    val subdirectory: String?,
    val targetName: String,
    val targetEntry: StoredEntry,
    val backupName: String
)

/**
 * 源文件删除前已经完成校验的目标凭据
 */
data class ManagedMigrationCleanupReceipt(
    val sourceReference: String,
    val sourceName: String,
    val sourceSubdirectory: String?,
    val targetEntry: StoredEntry,
    val targetDigest: String,
    val sourceLogicalCreatedAtMs: Long? = null,
    val sourceCreatedAtSource: String? = null,
    val sourceCreatedAtConfidence: String? = null
)

/**
 * 迁移进入批次校验前，某个源条目已经复制到计划目标的持久凭据
 */
internal data class ManagedMigrationCopyReceipt(
    val sourceReference: String,
    val sourceName: String,
    val sourceSubdirectory: String?,
    val sourceSizeBytes: Long,
    val sourceLastModifiedMs: Long,
    val targetEntry: StoredEntry,
    val sourceDigest: String? = null,
    val verifiedTargetDigest: String? = null,
    val createdNew: Boolean,
    val sourceAuthoritative: Boolean,
    val replacementBackup: StoredEntry? = null,
    val sourceLogicalCreatedAtMs: Long? = null,
    val sourceCreatedAtSource: String? = null,
    val sourceCreatedAtConfidence: String? = null
)

/**
 * 迁移开始复制前记录的稳定源身份
 */
data class ManagedMigrationSourceEntry(
    val sourceReference: String,
    val sourceName: String,
    val sourceSubdirectory: String?,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
    val logicalCreatedAtMs: Long? = null,
    val createdAtSource: String? = null,
    val createdAtConfidence: String? = null
)

enum class ManagedMigrationReplacementJournalPhase {
    PLANNED,
    TARGETS_VERIFIED,
    DIRECTORY_COMMITTED
}

data class ManagedMigrationReplacementJournal(
    val version: Int = CURRENT_MANAGED_MIGRATION_REPLACEMENT_JOURNAL_VERSION,
    val workId: String,
    val fromDirectoryUri: String?,
    val toDirectoryUri: String?,
    val backupNamespace: String,
    val phase: ManagedMigrationReplacementJournalPhase,
    val replacements: List<ManagedMigrationReplacementPlan>,
    val targetNamesByReference: Map<String, String> = emptyMap(),
    val cleanupReceipts: List<ManagedMigrationCleanupReceipt> = emptyList(),
    val cleanupComplete: Boolean = false,
    val sourceEntryCount: Int = 0,
    val sourceEntries: List<ManagedMigrationSourceEntry> = emptyList(),
    /** 完整源扫描后确认已经不存在的音频来源 */
    val deletedSourceAudioCount: Int = 0,
    /** 区分完整空源扫描和旧版本的未知数量 */
    val sourceEntriesComplete: Boolean =
        sourceEntryCount > 0 || sourceEntries.isNotEmpty() || deletedSourceAudioCount > 0,
    /**
     * 恢复收尾在删除前发现复制后被别的应用改过、决定留在旧目录的源引用。先落盘再删别的源文件，
     * 之后的重试不再把它们当作"和计划不一致"交回完整恢复，也不再删除它们
     */
    val retainedSourceReferences: Set<String> = emptySet(),
    /**
     * 恢复收尾要按源文件重建缺失的目标前置位并先落盘。之后每次删源前都逐个核对剩余源文件的内容摘要，
     * 重启后也一样：重建以后就不能再靠"目标缺失时整批停下"保护被改过内容的源文件
     */
    val sourceContentCheckRequired: Boolean = false
) {
    /**
     * v1 日志没有记录完整源集合，不能用之后可能不完整的 Provider 扫描推断数量
     */
    val sourceEntryCountKnown: Boolean
        get() = version >= CURRENT_MANAGED_MIGRATION_REPLACEMENT_JOURNAL_VERSION &&
            (sourceEntriesComplete ||
                // 旧内存日志的标记可能仍是默认值，但清单本身已经包含完整内容
                sourceEntryCount > 0 ||
                sourceEntries.isNotEmpty() ||
                deletedSourceAudioCount > 0)
}

/**
 * 持久化一次迁移的完整输入，进程被杀后可重新创建同一迁移任务
 */
data class ManagedMigrationRequest(
    val workId: String,
    val fromDirectoryUri: String?,
    val toDirectoryUri: String?,
    val targetLabel: String,
    val releasePreviousPermission: Boolean,
    val minimumSourceEntryCount: Int,
    val checkpointWorkId: String? = null,
    val autoResume: Boolean = true,
    /** 启动恢复期间被替换 Worker 消耗的重试次数 */
    val retryAttemptOffset: Int = 0
) {
    fun normalized(): ManagedMigrationRequest {
        return copy(
            workId = workId.trim(),
            fromDirectoryUri = fromDirectoryUri?.trim()?.takeIf(String::isNotBlank),
            toDirectoryUri = toDirectoryUri?.trim()?.takeIf(String::isNotBlank),
            targetLabel = targetLabel.trim(),
            minimumSourceEntryCount = minimumSourceEntryCount.coerceAtLeast(0),
            checkpointWorkId = checkpointWorkId?.trim()?.takeIf(String::isNotBlank),
            retryAttemptOffset = retryAttemptOffset.coerceAtLeast(0)
        )
    }
}

internal const val CURRENT_MANAGED_MIGRATION_REPLACEMENT_JOURNAL_VERSION = 2

internal data class CopiedMigrationEntry(
    val original: ManagedMigrationEntry,
    val copiedEntry: StoredEntry,
    val createdNew: Boolean,
    val sourceDigest: String? = null,
    val verifiedTargetDigest: String? = null,
    val replacementBackup: StoredEntry? = null,
    val sourceAuthoritative: Boolean = false,
    /** 当前进程刚完成原子写入，可在本轮校验复用摘要，重启后仍会重新读取目标 */
    val targetContentMatchesSource: Boolean = false,
    /** 进程停止期间，复用凭据的目标文件可能已经发生变化 */
    val reusedFromReceipt: Boolean = false,
    /** 本轮新建的元数据已经按改写后的最终内容写成，改写阶段用完整引用表核对一致后跳过 */
    val metadataFinalized: Boolean = false,
    /** 写成最终内容时读到的源元数据，只在本进程内用于核对，不进凭据 */
    val finalizedFromSourceText: String? = null
) {
    fun toCopyReceipt(): ManagedMigrationCopyReceipt {
        return ManagedMigrationCopyReceipt(
            sourceReference = original.entry.reference,
            sourceName = original.entry.name,
            sourceSubdirectory = original.subdirectory,
            sourceSizeBytes = original.entry.sizeBytes.coerceAtLeast(0L),
            sourceLastModifiedMs = original.entry.lastModifiedMs.coerceAtLeast(0L),
            targetEntry = copiedEntry,
            sourceDigest = sourceDigest,
            verifiedTargetDigest = verifiedTargetDigest,
            createdNew = createdNew,
            sourceAuthoritative = sourceAuthoritative,
            replacementBackup = replacementBackup,
            sourceLogicalCreatedAtMs = original.logicalCreatedAtMs(),
            sourceCreatedAtSource = original.logicalCreatedAtSource(),
            sourceCreatedAtConfidence = original.logicalCreatedAtConfidence()
        )
    }

    fun toVerificationProgressEntry(): ManagedMigrationProgressEntry {
        val sourceBytes = if (sourceDigest.isNullOrBlank()) {
            original.entry.sizeBytes.coerceAtLeast(0L)
        } else {
            0L
        }
        val targetBytes = copiedEntry.sizeBytes.coerceAtLeast(0L)
        val logicalBytes = if (sourceBytes > Long.MAX_VALUE - targetBytes) {
            Long.MAX_VALUE
        } else {
            sourceBytes + targetBytes
        }
        return ManagedMigrationProgressEntry(
            reference = copiedEntry.reference,
            name = copiedEntry.name,
            sizeBytes = logicalBytes
        )
    }
}

internal fun resolveMigrationCreatedAtConfidence(source: String?): String {
    return when (source?.trim()?.uppercase(Locale.ROOT)) {
        "CORE_COMMIT", "MANAGED_COMMIT", "MIGRATION_LOGICAL" -> "EXACT"
        "FILESYSTEM_BIRTH" -> "EXACT"
        "MEDIASTORE_DATE_ADDED", "PROVIDER_CREATED_AT", "PROVIDER_NATIVE" ->
            "PROVIDER_REPORTED"
        "SAF_LAST_MODIFIED", "MEDIASTORE_DATE_MODIFIED", "MTIME", "MTIME_FALLBACK",
        "INDEX_PREVIEW", "LEGACY_V15", "DOWNLOAD_TIME", "IMPORT_TIME" -> "INFERRED"
        else -> "UNKNOWN"
    }
}

internal fun isValidMigrationCreatedAtMetadata(
    timestampMs: Long?,
    source: String?,
    confidence: String?
): Boolean {
    if (timestampMs != null && timestampMs <= 0L) return false
    if (source != null && (source.isBlank() || source.length > 64)) return false
    if (confidence != null && (confidence.isBlank() || confidence.length > 32)) return false
    return true
}

internal fun ManagedMigrationCopyReceipt.toCopiedMigrationEntry(
    original: ManagedMigrationEntry,
    targetEntry: StoredEntry = this.targetEntry,
    reusedFromReceipt: Boolean = false
): CopiedMigrationEntry {
    return CopiedMigrationEntry(
        original = original,
        copiedEntry = targetEntry,
        createdNew = createdNew,
        sourceDigest = sourceDigest,
        verifiedTargetDigest = verifiedTargetDigest,
        replacementBackup = replacementBackup,
        sourceAuthoritative = sourceAuthoritative,
        reusedFromReceipt = reusedFromReceipt
    )
}

internal data class ManagedMigrationMetadataRewriteResult(
    val copiedEntries: List<CopiedMigrationEntry>,
    val failedFiles: Int,
    val error: ManagedDownloadMigrationException? = null
)

internal data class ManagedMigrationVerificationResult(
    val failedFiles: Int,
    val error: ManagedDownloadMigrationException? = null,
    val verifiedEntries: List<CopiedMigrationEntry> = emptyList()
)

internal data class ManagedMigrationCleanupResult(
    val failedFiles: Int,
    val retryableFailedFiles: Int,
    /** 删除前发现复制后被别的应用改过、因此留在旧目录没删的源文件数；不算失败 */
    val sourceChangedFiles: Int = 0
)

internal fun resolveMinimumMigrationAudioCount(
    requestedMinimum: Int,
    discoveredSourceAudioCount: Int,
    deletedSourceAudioCount: Int = 0
): Int {
    return adjustMinimumMigrationAudioCountForDeletedSources(
        minimumAudioCount = maxOf(requestedMinimum, discoveredSourceAudioCount),
        deletedSourceAudioCount = deletedSourceAudioCount
    )
}

internal fun adjustMinimumMigrationAudioCountForDeletedSources(
    minimumAudioCount: Int,
    deletedSourceAudioCount: Int
): Int {
    return (minimumAudioCount.toLong() - deletedSourceAudioCount.coerceAtLeast(0).toLong())
        .coerceIn(0L, Int.MAX_VALUE.toLong())
        .toInt()
}

internal data class StoredWriteResult(
    val entry: StoredEntry,
    val createdNew: Boolean,
    /**
     * 源文件仍是权威时保留确定性备份，等待替换目标校验完成
     * 备份最终由迁移日志负责删除
     */
    val replacementBackup: StoredEntry? = null,
    val sourceAuthoritative: Boolean = false,
    /** 原子写入已完成且提交长度与实际输出一致，可复用源摘要 */
    val targetContentMatchesSource: Boolean = false
)

internal class ManagedMigrationProgressReporter(
    totalFiles: Int,
    totalBytes: Long,
    metadataFilesTotal: Int,
    onProgress: (MigrationProgress) -> Unit,
    initialProgress: MigrationProgress? = null
) {
    private val delegate = ManagedDownloadMigrationProgressTracker(
        totalFiles = totalFiles,
        totalBytes = totalBytes,
        metadataFilesTotal = metadataFilesTotal,
        onProgress = onProgress,
        initialProgress = initialProgress
    )

    fun startPreparing(fileName: String? = null) {
        delegate.startPreparing(fileName)
    }

    fun startCopy(entry: ManagedMigrationEntry) {
        delegate.startCopy(entry.toProgressEntry())
    }

    fun onCopyProgress(entry: ManagedMigrationEntry, copiedBytes: Long) {
        delegate.onCopyProgress(entry.toProgressEntry(), copiedBytes)
    }

    fun seedCompletedCopies(entries: Collection<ManagedMigrationEntry>) {
        delegate.seedCompletedCopies(entries.map(ManagedMigrationEntry::toProgressEntry))
    }

    fun unseedCopy(entry: ManagedMigrationEntry) {
        delegate.unseedCopy(entry.toProgressEntry())
    }

    fun completeCopy(entry: ManagedMigrationEntry) {
        delegate.completeCopy(entry.toProgressEntry())
    }

    fun failCopy(entry: ManagedMigrationEntry) {
        delegate.failCopy(entry.toProgressEntry())
    }

    fun startRewrite(fileName: String?) {
        delegate.startRewrite(fileName)
    }

    fun finishRewrite(fileName: String?) {
        delegate.finishRewrite(fileName)
    }

    fun startVerification(entries: List<CopiedMigrationEntry>) {
        delegate.startVerification(entries.map(CopiedMigrationEntry::toVerificationProgressEntry))
    }

    fun seedVerifiedEntries(entries: Collection<CopiedMigrationEntry>) {
        delegate.seedVerifiedEntries(entries.map(CopiedMigrationEntry::toVerificationProgressEntry))
    }

    fun startVerificationEntry(entry: CopiedMigrationEntry) {
        delegate.startVerificationEntry(entry.toVerificationProgressEntry())
    }

    fun onVerificationProgress(entry: CopiedMigrationEntry, verifiedBytes: Long) {
        delegate.onVerificationProgress(
            entry = entry.toVerificationProgressEntry(),
            verifiedBytes = verifiedBytes
        )
    }

    fun finishVerification(entry: CopiedMigrationEntry) {
        delegate.finishVerification(entry.toVerificationProgressEntry())
    }

    fun startCleanup(totalEntries: Int, fileName: String?) {
        delegate.startCleanup(totalEntries, fileName)
    }

    fun finishCleanup(fileName: String?) {
        delegate.finishCleanup(fileName)
    }

    fun startCleanupStep(step: MigrationCleanupStep, totalEntries: Int) {
        delegate.startCleanupStep(step, totalEntries)
    }

    fun advanceCleanupStep(fileName: String?) {
        delegate.advanceCleanupStep(fileName)
    }

    fun finishAll() {
        delegate.finishAll()
    }
}
