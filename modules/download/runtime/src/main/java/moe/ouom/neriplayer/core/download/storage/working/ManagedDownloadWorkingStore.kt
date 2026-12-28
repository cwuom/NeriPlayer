package moe.ouom.neriplayer.core.download.storage.working

import moe.ouom.neriplayer.common.logging.logFallback
import moe.ouom.neriplayer.data.identity.stableKey

import moe.ouom.neriplayer.core.download.storage.DOWNLOAD_STAGING_DIR_NAME
import moe.ouom.neriplayer.core.download.storage.DOWNLOAD_STAGING_FILE_PREFIX
import moe.ouom.neriplayer.core.download.storage.DOWNLOAD_STAGING_FILE_SUFFIX
import moe.ouom.neriplayer.core.download.storage.DOWNLOAD_STAGING_HLS_CHECKPOINT_SUFFIX
import moe.ouom.neriplayer.core.download.storage.DOWNLOAD_STAGING_MAX_AGE_MS
import moe.ouom.neriplayer.core.download.storage.DOWNLOAD_STAGING_RESUME_METADATA_SUFFIX
import moe.ouom.neriplayer.core.download.storage.ManagedDownloadStorageJsonCodec
import moe.ouom.neriplayer.data.model.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.io.ManagedDownloadAtomicFile
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import moe.ouom.neriplayer.core.download.PendingResumableDownload
import moe.ouom.neriplayer.core.download.StartupRecoveryResult
import moe.ouom.neriplayer.core.download.WorkingResumeFingerprint
import moe.ouom.neriplayer.core.download.storage.operation.content.parseWorkingResumeMetadataSong

internal object ManagedDownloadWorkingStore {
    private const val TAG = "ManagedDownloadStorage"
    private const val LEGACY_OPERATION_MANIFEST_NAME = "operation.json"
    private val legacyPreparedManifestName = Regex(
        "npdl_sidecar_manifest_[0-9a-f]{1,64}\\.json"
    )
    private val legacyPreparedSidecarName = Regex(
        "npdl_sidecar_[0-9a-f]{1,64}_[0-9a-fA-F-]{36}\\.[A-Za-z0-9._-]{1,24}"
    )
    /** 取消时只处理新格式 sidecar，避免把任意 npdl_* 文件当成下载残留 */
    private val managedSidecarName = Regex(
        "npdl_sidecar_([0-9a-fA-F]{64})_" +
            "([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-" +
            "[0-9a-fA-F]{4}-[0-9a-fA-F]{12})" +
            "\\.([A-Za-z0-9._-]{1,24})"
    )
    private val legacyOperationDirectoryName = Regex(
        "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"
    )
    const val MIGRATION_TEMPORARY_SUFFIX = ".migrating"

    fun isMigrationTemporary(name: String): Boolean {
        if (!name.endsWith(MIGRATION_TEMPORARY_SUFFIX)) return false
        val id = name.removeSuffix(MIGRATION_TEMPORARY_SUFFIX).substringAfterLast('.', "")
        return legacyOperationDirectoryName.matches(id)
    }

    // 复制中的目录可能已包含完整的恢复清单，但音频只写了一部分
    private fun stagingEntries(stagingDir: File): Array<out File> =
        stagingDir.listFiles { _, name -> !isMigrationTemporary(name) }.orEmpty()

    fun buildWorkingFileName(
        songKey: String,
        fileName: String,
        operationId: String? = null
    ): String {
        val normalizedKey = operationId
            ?.trim()
            ?.takeIf(String::isNotBlank)
            ?.let(::safeOperationId)
            ?: buildWorkingSongKeyHash(songKey)
        val normalizedPrefix = fileName.substringBeforeLast('.', fileName)
            .ifBlank { "download" }
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .takeLast(48)
            .ifBlank { "download" }
        val extension = fileName.substringAfterLast('.', "")
            .takeIf { it.isNotBlank() }
            ?.replace(Regex("[^A-Za-z0-9]"), "")
            ?.take(8)
            ?.lowercase()
        val fileBody = "${DOWNLOAD_STAGING_FILE_PREFIX}${normalizedKey}_$normalizedPrefix"
        return extension?.let { "$fileBody.$it$DOWNLOAD_STAGING_FILE_SUFFIX" }
            ?: "$fileBody$DOWNLOAD_STAGING_FILE_SUFFIX"
    }

    fun buildWorkingSongKeyHash(songKey: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(songKey.toByteArray(Charsets.UTF_8))
        return digest.digest().joinToString("") { byte -> "%02x".format(byte) }
    }

    fun createWorkingFile(
        cacheDir: File,
        songKey: String,
        fileName: String,
        operationId: String? = null
    ): File {
        val stagingDir = File(cacheDir, DOWNLOAD_STAGING_DIR_NAME).apply { mkdirs() }
        val operationDirectory = operationId
            ?.trim()
            ?.takeIf(String::isNotBlank)
            ?.let { File(stagingDir, safeOperationId(it)).apply { mkdirs() } }
            ?: stagingDir
        return File(
            operationDirectory,
            buildWorkingFileName(songKey, fileName, operationId)
        )
    }

    fun buildWorkingHlsCheckpointFile(workingFile: File): File {
        return File(workingFile.parentFile, workingFile.name + DOWNLOAD_STAGING_HLS_CHECKPOINT_SUFFIX)
    }

    fun buildWorkingResumeMetadataFile(workingFile: File): File {
        return File(workingFile.parentFile, workingFile.name + DOWNLOAD_STAGING_RESUME_METADATA_SUFFIX)
    }

    fun shouldPreserveWorkingFileForResume(
        entry: File,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        if (!isFreshNamedNonEmptyWorkingFile(entry, nowMs)) {
            return false
        }
        return hasFreshValidWorkingResumeMetadata(entry, nowMs)
    }

    fun shouldPreserveWorkingCheckpointForResume(
        entry: File,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        if (!entry.isFile) {
            return false
        }
        if (!entry.name.endsWith(DOWNLOAD_STAGING_HLS_CHECKPOINT_SUFFIX)) {
            return false
        }
        val workingFileName = entry.name.removeSuffix(DOWNLOAD_STAGING_HLS_CHECKPOINT_SUFFIX)
        if (workingFileName.isBlank()) {
            return false
        }
        val ageMs = (nowMs - entry.lastModified().coerceAtLeast(0L)).coerceAtLeast(0L)
        if (ageMs > DOWNLOAD_STAGING_MAX_AGE_MS) {
            return false
        }
        val pairedWorkingFile = File(entry.parentFile, workingFileName)
        return shouldPreserveWorkingFileForResume(pairedWorkingFile, nowMs)
    }

    fun shouldPreserveWorkingResumeMetadataForResume(
        entry: File,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        if (!entry.isFile) {
            return false
        }
        if (!entry.name.endsWith(DOWNLOAD_STAGING_RESUME_METADATA_SUFFIX)) {
            return false
        }
        val workingFileName = entry.name.removeSuffix(DOWNLOAD_STAGING_RESUME_METADATA_SUFFIX)
        if (workingFileName.isBlank()) {
            return false
        }
        val ageMs = (nowMs - entry.lastModified().coerceAtLeast(0L)).coerceAtLeast(0L)
        if (ageMs > DOWNLOAD_STAGING_MAX_AGE_MS) {
            return false
        }
        val pairedWorkingFile = File(entry.parentFile, workingFileName)
        if (!isFreshNamedNonEmptyWorkingFile(pairedWorkingFile, nowMs)) {
            return false
        }
        return hasValidWorkingResumeMetadataFile(entry)
    }

    fun saveWorkingResumeMetadata(
        workingFile: File,
        song: SongItem,
        operationId: String? = null
    ): Boolean {
        val metadataFile = buildWorkingResumeMetadataFile(workingFile)
        return runCatching {
            val existingFingerprint = readWorkingResumeFingerprintFile(metadataFile)
            val existingOperationId = readWorkingOperationIdFile(metadataFile)
            metadataFile.parentFile?.mkdirs()
            val metadataJson = ManagedDownloadStorageJsonCodec.workingResumeMetadataToJson(
                song = song,
                fingerprint = existingFingerprint,
                operationId = operationId ?: existingOperationId
            )
            val content = metadataJson.toString()
            assert(content.isNotBlank()) { "续传元数据序列化为空: ${workingFile.name}" }
            ManagedDownloadAtomicFile.writeTextAtomically(metadataFile, content)
            true
        }.onFailure { error ->
            NPLogger.e(TAG, "写入下载恢复元数据失败: ${metadataFile.name}", error)
        }.getOrDefault(false)
    }

    fun readWorkingResumeFingerprint(
        workingFile: File
    ): WorkingResumeFingerprint? {
        return readWorkingResumeFingerprintFile(buildWorkingResumeMetadataFile(workingFile))
    }

    fun updateWorkingResumeFingerprint(
        workingFile: File,
        fingerprint: WorkingResumeFingerprint
    ): Boolean {
        val metadataFile = buildWorkingResumeMetadataFile(workingFile)
        return runCatching {
            metadataFile.parentFile?.mkdirs()
            val metadataJson = ManagedDownloadStorageJsonCodec.mergeWorkingResumeFingerprint(
                rawJson = metadataFile.takeIf(File::isFile)?.readText(Charsets.UTF_8),
                fingerprint = fingerprint
            )
            val content = metadataJson.toString()
            assert(content.isNotBlank()) { "续传指纹序列化为空: ${workingFile.name}" }
            ManagedDownloadAtomicFile.writeTextAtomically(metadataFile, content)
            true
        }.onFailure { error ->
            NPLogger.e(TAG, "写入下载恢复指纹失败: ${metadataFile.name}", error)
        }.getOrDefault(false)
    }

    fun deleteWorkingResumeMetadata(workingFile: File?) {
        workingFile ?: return
        val metadataFile = buildWorkingResumeMetadataFile(workingFile)
        if (metadataFile.exists()) {
            runCatching {
                metadataFile.delete()
            }
        }
    }

    fun deleteCommittedWorkingMetadata(workingFile: File, operationId: String) {
        deleteWorkingResumeMetadata(workingFile)
        val directory = workingFile.parentFile ?: return
        if (directory.parentFile?.name != DOWNLOAD_STAGING_DIR_NAME ||
            directory.name != safeOperationId(operationId.trim()) || isMigrationTemporary(directory.name)
        ) return
        // 重试可能已写入新文件，只尝试删除空目录
        runCatching { directory.isDirectory && directory.delete() }
    }

    fun resetWorkingTransfer(workingFile: File, deleteArtifacts: (File) -> Unit) {
        val metadata = buildWorkingResumeMetadataFile(workingFile)
        val identity = metadata.takeIf(File::isFile)?.let {
            ManagedDownloadStorageJsonCodec.mergeWorkingResumeFingerprint(it.readText(), null)
        }
        // 旧字节和校验符必须先失效，新响应的指纹写入失败时也不能再沿用
        deleteArtifacts(workingFile)
        if (workingFile.exists()) throw IOException("无法清除旧下载内容: ${workingFile.name}")
        if (identity != null) {
            ManagedDownloadAtomicFile.writeTextAtomically(metadata, identity.toString())
        }
    }

    fun deleteWorkingDownloadArtifacts(workingFile: File?) {
        workingFile ?: return
        deleteWorkingResumeMetadata(workingFile)
        val checkpointFile = buildWorkingHlsCheckpointFile(workingFile)
        if (checkpointFile.exists()) {
            runCatching {
                checkpointFile.delete()
            }
        }
        if (workingFile.exists()) {
            runCatching {
                workingFile.delete()
            }
        }
        workingFile.parentFile?.takeIf { parent ->
            parent.name != DOWNLOAD_STAGING_DIR_NAME &&
                parent.listFiles().orEmpty().isEmpty()
        }?.let { parent ->
            runCatching { parent.delete() }
        }
    }

    fun deletePendingWorkingDownloadArtifactsInDirectory(
        stagingDir: File,
        songKeys: Collection<String>
    ): Set<String> {
        val keys = songKeys.filter(String::isNotBlank).toSet()
        if (keys.isEmpty()) {
            return emptySet()
        }
        val deletedKeys = listPendingResumableDownloadsInDirectory(stagingDir)
            .filter { pendingDownload -> pendingDownload.song.stableKey() in keys }
            .mapNotNullTo(linkedSetOf()) { pendingDownload ->
                val songKey = pendingDownload.song.stableKey()
                deleteWorkingDownloadArtifacts(pendingDownload.workingFile)
                songKey
            }
        val keyHashes = keys.flatMapTo(linkedSetOf()) { key ->
            listOf(buildWorkingSongKeyHash(key), legacyWorkingSongKeyHash(key))
        }
        val canonicalSongKeyByHash = keys.associateBy(::buildWorkingSongKeyHash)
        listManagedStagingFiles(stagingDir).forEach { entry ->
            val songKey = matchingWorkingArtifactSongKey(entry.name, keyHashes)
                ?.let { readWorkingSongKey(entry) }
                ?.takeIf { it in keys }
            if (songKey != null && deleteWorkingArtifactEntry(entry)) {
                deletedKeys += songKey
                deleteEmptyOperationDirectory(entry.parentFile, stagingDir)
                return@forEach
            }
            val sidecarSongKey = matchingManagedSidecarSongKey(
                fileName = entry.name,
                songKeyByHash = canonicalSongKeyByHash
            ) ?: return@forEach
            if (deleteWorkingArtifactEntry(entry)) {
                deletedKeys += sidecarSongKey
                deleteEmptyOperationDirectory(entry.parentFile, stagingDir)
            }
        }
        return deletedKeys
    }

    fun listPendingResumableDownloadsInDirectory(
        stagingDir: File,
        nowMs: Long = System.currentTimeMillis()
    ): List<PendingResumableDownload> {
        val metadataEntries = listResumeMetadataFiles(stagingDir)
        if (metadataEntries.isEmpty()) {
            return emptyList()
        }
        return metadataEntries
            .asSequence()
            .mapNotNull { metadataFile ->
                readPendingResumableDownload(
                    metadataFile = metadataFile,
                    stagingDir = stagingDir,
                    nowMs = nowMs
                )
            }
            .sortedBy { it.workingFile.lastModified() }
            .toList()
    }

    /** 每个恢复清单只读取和解析一次，避免启动时同一小文件被重复读取 */
    private fun readPendingResumableDownload(
        metadataFile: File,
        stagingDir: File,
        nowMs: Long
    ): PendingResumableDownload? {
        if (!metadataFile.isFile) {
            return null
        }
        val ageMs = (nowMs - metadataFile.lastModified().coerceAtLeast(0L)).coerceAtLeast(0L)
        if (ageMs > DOWNLOAD_STAGING_MAX_AGE_MS) {
            return null
        }
        val workingFileName = metadataFile.name.removeSuffix(DOWNLOAD_STAGING_RESUME_METADATA_SUFFIX)
        if (workingFileName.isBlank()) {
            return null
        }
        val workingFile = File(metadataFile.parentFile ?: stagingDir, workingFileName)
        if (!isFreshNamedNonEmptyWorkingFile(workingFile, nowMs)) {
            return null
        }
        val rawJson = runCatching {
            metadataFile.readText(Charsets.UTF_8)
        }.logFallback(TAG) { "读取断点元数据失败，跳过该断点: ${metadataFile.name}" }.getOrNull() ?: return null
        val song = parseWorkingResumeMetadataSong(rawJson)
            ?: return null
        val operationId = runCatching {
            ManagedDownloadStorageJsonCodec.workingResumeOperationIdFromJson(rawJson)
        }.getOrNull()
        return PendingResumableDownload(
            song = song,
            workingFile = workingFile,
            operationId = operationId ?: metadataFile.parentFile
                ?.takeIf { it != stagingDir }
                ?.name
        )
    }

    fun cleanupStagingFilesInDirectory(
        stagingDir: File,
        nowMs: Long = System.currentTimeMillis()
    ): StartupRecoveryResult {
        if (stagingDir.name != DOWNLOAD_STAGING_DIR_NAME) {
            return StartupRecoveryResult()
        }
        val stagingEntries = stagingEntries(stagingDir)
        if (stagingEntries.isEmpty()) {
            return StartupRecoveryResult()
        }

        var cleanedCount = 0
        var failedCount = 0
        var preservedCount = 0

        fun cleanupKnownFile(entry: File, allowOperationManifest: Boolean) {
            if (!entry.isFile) {
                return
            }
            if (isLegacyPreparedResidue(entry, allowOperationManifest)) {
                if (deleteWorkingArtifactEntry(entry)) {
                    cleanedCount++
                } else {
                    failedCount++
                }
                return
            }
            if (
                shouldPreserveWorkingFileForResume(entry, nowMs) ||
                shouldPreserveWorkingCheckpointForResume(entry, nowMs) ||
                shouldPreserveWorkingResumeMetadataForResume(entry, nowMs)
            ) {
                preservedCount++
                return
            }
            if (!isKnownManagedStagingFile(entry)) {
                preservedCount++
                return
            }
            val deleted = deleteWorkingArtifactEntry(entry)
            if (deleted) {
                cleanedCount++
            } else {
                failedCount++
            }
        }

        stagingEntries.forEach { entry ->
            if (entry.isFile) {
                cleanupKnownFile(entry, allowOperationManifest = false)
            }
        }
        stagingEntries
            .asSequence()
            .filter(File::isDirectory)
            .forEach { operationDirectory ->
                operationDirectory.listFiles()
                    .orEmpty()
                    .asSequence()
                    .filter(File::isFile)
                    .forEach { entry ->
                        cleanupKnownFile(
                            entry,
                            allowOperationManifest = legacyOperationDirectoryName.matches(
                                operationDirectory.name
                            )
                        )
                    }
            }
        if (cleanedCount > 0 || failedCount > 0 || preservedCount > 0) {
            NPLogger.d(
                TAG,
                "清理下载临时区完成: cleaned=$cleanedCount, failed=$failedCount, preserved=$preservedCount"
            )
        }
        return StartupRecoveryResult(
            cleanedCount = cleanedCount,
            failedCount = failedCount
        )
    }

    private fun isLegacyPreparedResidue(
        entry: File,
        allowOperationManifest: Boolean
    ): Boolean {
        return (allowOperationManifest && entry.name == LEGACY_OPERATION_MANIFEST_NAME) ||
            legacyPreparedManifestName.matches(entry.name) ||
            legacyPreparedSidecarName.matches(entry.name)
    }

    private fun isKnownManagedStagingFile(entry: File): Boolean {
        if (!entry.isFile) {
            return false
        }
        return entry.name.startsWith(DOWNLOAD_STAGING_FILE_PREFIX) && (
            entry.name.endsWith(DOWNLOAD_STAGING_FILE_SUFFIX) ||
                entry.name.endsWith(DOWNLOAD_STAGING_HLS_CHECKPOINT_SUFFIX) ||
                entry.name.endsWith(DOWNLOAD_STAGING_RESUME_METADATA_SUFFIX)
            )
    }

    private fun isFreshNamedNonEmptyWorkingFile(
        entry: File,
        nowMs: Long
    ): Boolean {
        if (!entry.isFile) {
            return false
        }
        if (!entry.name.startsWith(DOWNLOAD_STAGING_FILE_PREFIX)) {
            return false
        }
        if (!entry.name.endsWith(DOWNLOAD_STAGING_FILE_SUFFIX)) {
            return false
        }
        if (entry.length() <= 0L) {
            return false
        }
        val ageMs = (nowMs - entry.lastModified().coerceAtLeast(0L)).coerceAtLeast(0L)
        return ageMs <= DOWNLOAD_STAGING_MAX_AGE_MS
    }

    private fun hasFreshValidWorkingResumeMetadata(
        workingFile: File,
        nowMs: Long
    ): Boolean {
        val metadataFile = buildWorkingResumeMetadataFile(workingFile)
        if (!metadataFile.isFile) {
            return false
        }
        val ageMs = (nowMs - metadataFile.lastModified().coerceAtLeast(0L)).coerceAtLeast(0L)
        if (ageMs > DOWNLOAD_STAGING_MAX_AGE_MS) {
            return false
        }
        return hasValidWorkingResumeMetadataFile(metadataFile)
    }

    private fun hasValidWorkingResumeMetadataFile(metadataFile: File): Boolean {
        if (!metadataFile.isFile) {
            return false
        }
        return runCatching {
            parseWorkingResumeMetadataSong(metadataFile.readText(Charsets.UTF_8)) != null
        }.getOrDefault(false)
    }

    private fun readWorkingResumeFingerprintFile(
        metadataFile: File
    ): WorkingResumeFingerprint? {
        if (!metadataFile.isFile) {
            return null
        }
        return runCatching {
            ManagedDownloadStorageJsonCodec.workingResumeFingerprintFromJson(
                metadataFile.readText(Charsets.UTF_8)
            )
        }.logFallback(TAG) { "读取续传指纹失败，将整文件重下: ${metadataFile.name}" }.getOrNull()
    }

    private fun readWorkingOperationIdFile(metadataFile: File): String? {
        if (!metadataFile.isFile) return null
        return runCatching {
            ManagedDownloadStorageJsonCodec.workingResumeOperationIdFromJson(
                metadataFile.readText(Charsets.UTF_8)
            )
        }.getOrNull()
    }

    private fun listResumeMetadataFiles(stagingDir: File): List<File> {
        return stagingEntries(stagingDir).flatMap { entry ->
            when {
                entry.isFile && entry.name.endsWith(DOWNLOAD_STAGING_RESUME_METADATA_SUFFIX) -> {
                    listOf(entry)
                }
                entry.isDirectory -> entry.listFiles { _, name ->
                    name.endsWith(DOWNLOAD_STAGING_RESUME_METADATA_SUFFIX)
                }?.toList().orEmpty()
                else -> emptyList()
            }
        }
    }

    private fun safeOperationId(operationId: String): String {
        return operationId
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .take(64)
            .ifBlank { "operation" }
    }

    private fun matchingWorkingArtifactSongKey(
        fileName: String,
        songKeyHashes: Set<String>
    ): String? {
        if (!fileName.startsWith(DOWNLOAD_STAGING_FILE_PREFIX)) {
            return null
        }
        val keyHash = fileName
            .removePrefix(DOWNLOAD_STAGING_FILE_PREFIX)
            .substringBefore('_', missingDelimiterValue = "")
            .takeIf(String::isNotBlank)
            ?: return null
        return keyHash.takeIf { it in songKeyHashes }
    }

    private fun matchingManagedSidecarSongKey(
        fileName: String,
        songKeyByHash: Map<String, String>
    ): String? {
        val match = managedSidecarName.matchEntire(fileName) ?: return null
        return songKeyByHash[match.groupValues[1].lowercase()]
    }

    private fun listManagedStagingFiles(stagingDir: File): List<File> {
        return stagingEntries(stagingDir).flatMap { entry ->
            when {
                entry.isFile -> listOf(entry)
                entry.isDirectory -> entry.listFiles()?.filter(File::isFile).orEmpty()
                else -> emptyList()
            }
        }
    }

    private fun readWorkingSongKey(entry: File): String? {
        val workingFile = when {
            entry.name.endsWith(DOWNLOAD_STAGING_HLS_CHECKPOINT_SUFFIX) ->
                File(entry.parentFile ?: return null, entry.name.removeSuffix(DOWNLOAD_STAGING_HLS_CHECKPOINT_SUFFIX))
            entry.name.endsWith(DOWNLOAD_STAGING_RESUME_METADATA_SUFFIX) ->
                File(entry.parentFile ?: return null, entry.name.removeSuffix(DOWNLOAD_STAGING_RESUME_METADATA_SUFFIX))
            else -> entry
        }
        val metadata = buildWorkingResumeMetadataFile(workingFile)
        return runCatching {
            parseWorkingResumeMetadataSong(
                metadata.readText(Charsets.UTF_8)
            )?.stableKey()
        }.getOrNull()
    }

    private fun legacyWorkingSongKeyHash(songKey: String): String {
        return java.lang.Long.toHexString(songKey.hashCode().toLong() and 0xffffffffL)
    }

    private fun deleteWorkingArtifactEntry(entry: File): Boolean {
        return runCatching {
            if (entry.isDirectory) {
                entry.deleteRecursively()
            } else {
                !entry.exists() || entry.delete()
            }
        }.getOrDefault(false)
    }

    private fun deleteEmptyOperationDirectory(
        parent: File?,
        stagingDir: File
    ) {
        if (parent == null || parent == stagingDir || !parent.isDirectory) {
            return
        }
        if (parent.listFiles()?.isEmpty() == true) {
            runCatching { parent.delete() }
        }
    }
}
