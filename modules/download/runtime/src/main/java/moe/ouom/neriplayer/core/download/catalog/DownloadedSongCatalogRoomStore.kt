package moe.ouom.neriplayer.core.download.catalog

import android.content.Context
import androidx.room.withTransaction
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import moe.ouom.neriplayer.common.logging.logFailure
import moe.ouom.neriplayer.data.model.download.DownloadedSong
import moe.ouom.neriplayer.core.download.policy.resolvedLocalFileName
import moe.ouom.neriplayer.core.download.storage.PENDING_AUDIO_WRITE_MARKER
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.local.database.entity.MigrationMetadataEntity
import moe.ouom.neriplayer.common.io.writeTextAtomically
import moe.ouom.neriplayer.common.io.writeUtf8Atomically

internal const val MANAGED_LIBRARY_CATALOG_BACKUP_SUFFIX = ".managed-v1.json"
internal const val CONFIRMED_EMPTY_CATALOG_MARKER_SUFFIX = ".confirmed-empty"

internal fun matchesConfirmedEmptyCatalogMarker(
    markerContent: String?,
    rootKey: String
): Boolean {
    return markerContent?.trim() == rootKey
}

internal class DownloadedSongCatalogRoomStore(
    private val context: Context,
    private val database: NeriUserDataDatabase,
    private val cacheFileName: String,
    private val snapshotCacheKeyProvider: (Context) -> String,
    private val loggerTag: String,
    private val backupPace: DownloadedSongCatalogBackupPace = DownloadedSongCatalogBackupPace()
) : DownloadedSongCatalogPersistenceStore {
    suspend fun restore(): List<DownloadedSong>? {
        globalMutex.withLock {
            val rootKey = snapshotCacheKeyProvider(context)
            val storedRootKey = database.syncMetadataDao()
                .getMigrationMetadata(ROOT_KEY_METADATA_KEY)
                ?.value
            if (storedRootKey != null && storedRootKey != rootKey) {
                NPLogger.i(loggerTag, "数据库里的已下载目录属于其他下载目录，不恢复: stored=$storedRootKey, current=$rootKey")
                return null
            }
            if (isConfirmedEmpty(rootKey)) {
                return emptyList()
            }
            val cutoverState = database.syncMetadataDao()
                .getMigrationMetadata(CUTOVER_STATE_METADATA_KEY)
                ?.value
            val (roomSongs, deletedStableKeys) = database.withTransaction {
                ManagedLibraryItemRoomStore.restore(context, database) to
                    ManagedLibraryItemRoomStore.deletedStableKeys(database, rootKey)
            }
            readManagedCatalogBackup(rootKey)?.let { backupSongs ->
                val mergedSongs = mergeCatalogBackupWithPreviews(
                    backupSongs.withoutDeletedStableKeys(deletedStableKeys),
                    roomSongs.orEmpty()
                )
                if (cutoverState != ROOM_PRIMARY_STATE) {
                    val roomUpdated = try {
                        ManagedLibraryItemRoomStore.replacePreviews(
                            context = context,
                            songs = mergedSongs,
                            database = database
                        )
                        true
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Throwable) {
                        NPLogger.w(
                            loggerTag,
                            "完整下载目录备份写入 Room 失败，保留备份: ${error.message}",
                            error
                        )
                        false
                    }
                    if (roomUpdated) {
                        markRoomPrimary(rootKey)
                    }
                }
                return mergedSongs
            }
            // Room 行只保存轻量预览，升级首次恢复时必须先读取旧完整目录
            readLegacyCatalogWithPending(rootKey)?.let { legacySongs ->
                val mergedSongs = mergeCatalogBackupWithPreviews(
                    backupSongs = legacySongs.withoutDeletedStableKeys(deletedStableKeys),
                    previewSongs = roomSongs.orEmpty()
                )
                val roomUpdated = try {
                    ManagedLibraryItemRoomStore.replacePreviews(
                        context = context,
                        songs = mergedSongs,
                        database = database
                    )
                    true
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Throwable) {
                    NPLogger.w(
                        loggerTag,
                        "旧下载歌曲目录写入 Room 失败，保留完整目录: ${error.message}",
                        error
                    )
                    false
                }
                val backupWritten = writeManagedCatalogBackup(rootKey, mergedSongs)
                if (backupWritten) prunePersistedDeletionMarkers(rootKey, mergedSongs)
                // 任一步提升失败都不能标记 Room 主数据，避免清理器删掉唯一完整载荷
                if (roomUpdated && backupWritten) {
                    markRoomPrimary(rootKey)
                }
                NPLogger.i(
                    loggerTag,
                    "旧版下载歌曲目录导入数据库: legacy=${legacySongs.size}, existing=${roomSongs?.size}, " +
                        "deleted=${deletedStableKeys.size}, merged=${mergedSongs.size}, " +
                        "roomUpdated=$roomUpdated, backupWritten=$backupWritten"
                )
                return mergedSongs
            }
            return roomSongs.withPendingBackup(rootKey, deletedStableKeys)
        }
    }

    suspend fun persist(songs: List<DownloadedSong>) {
        persistCatalog(songs)
    }

    override suspend fun persistCatalog(songs: List<DownloadedSong>) {
        globalMutex.withLock {
            val rootKey = snapshotCacheKeyProvider(context)
            ManagedLibraryItemRoomStore.replacePreviews(
                context = context,
                songs = songs,
                database = database,
                stateForSong = { song ->
                    if (song.filePath.contains(PENDING_AUDIO_WRITE_MARKER)) {
                        "CORE_COMMITTED"
                    } else {
                        "FINALIZED"
                    }
                }
            )
            if (songs.isNotEmpty()) {
                clearConfirmedEmptyMarker(rootKey)
                database.syncMetadataDao().deleteMigrationMetadata(
                    listOf(CONFIRMED_EMPTY_METADATA_KEY)
                )
            }
            if (writeManagedCatalogBackup(rootKey, songs)) {
                prunePersistedDeletionMarkers(rootKey, songs)
                markRoomPrimary(rootKey)
            }
        }
    }

    override suspend fun persistCatalogDelta(
        delta: DownloadedSongCatalogDelta,
        snapshot: List<DownloadedSong>
    ) {
        if (delta.isEmpty) return
        globalMutex.withLock {
            val rootKey = snapshotCacheKeyProvider(context)
            ManagedLibraryItemRoomStore.applyPreviewDelta(
                context = context,
                upserts = delta.upserts,
                removedStableKeys = delta.removedStableKeys,
                database = database,
                stateForSong = { song ->
                    if (song.filePath.contains(PENDING_AUDIO_WRITE_MARKER)) {
                        "CORE_COMMITTED"
                    } else {
                        "FINALIZED"
                    }
                }
            )
            if (snapshot.isNotEmpty()) {
                clearConfirmedEmptyMarker(rootKey)
                database.syncMetadataDao().deleteMigrationMetadata(
                    listOf(CONFIRMED_EMPTY_METADATA_KEY)
                )
            }
            if (deferManagedCatalogBackup(rootKey, delta, snapshot)) return
            // 预览行先以 delta 更新，完整备份只按同一批 snapshot 写一次
            if (writeManagedCatalogBackup(rootKey, snapshot)) {
                prunePersistedDeletionMarkers(rootKey, snapshot)
                markRoomPrimary(rootKey)
            }
        }
    }

    /** 补写间隔内推迟的完整备份，没有待写内容时什么都不做 */
    suspend fun flushPendingBackup() {
        globalMutex.withLock {
            val rootKey = snapshotCacheKeyProvider(context)
            val songs = backupPace.takePending(rootKey) ?: return
            if (writeManagedCatalogBackup(rootKey, songs)) {
                prunePersistedDeletionMarkers(rootKey, songs)
                markRoomPrimary(rootKey)
            }
        }
    }

    /** 全库物理删除确认后清空 Room 行，并留下可跨进程恢复的空目录事实 */
    suspend fun persistConfirmedEmpty() {
        globalMutex.withLock {
            val rootKey = snapshotCacheKeyProvider(context)
            database.withTransaction {
                ManagedLibraryItemRoomStore.clearPreviews(
                    context = context,
                    database = database,
                    libraryId = rootKey
                )
                database.syncMetadataDao().upsertMigrationMetadata(
                    MigrationMetadataEntity(
                        key = CONFIRMED_EMPTY_METADATA_KEY,
                        value = rootKey,
                        updatedAt = System.currentTimeMillis()
                    )
                )
            }
            writeConfirmedEmptyMarker(rootKey)
            val backupWritten = writeManagedCatalogBackup(rootKey, emptyList())
            runCatching {
                writeLegacyCatalog(rootKey, emptyList())
            }.onFailure { error ->
                NPLogger.w(
                    loggerTag,
                    "写入空下载目录旧 JSON 失败，保留 Room 空目录标记: ${error.message}",
                    error
                )
            }
            if (backupWritten) {
                prunePersistedDeletionMarkers(rootKey, emptyList())
                markRoomPrimary(rootKey)
            }
        }
    }

    override suspend fun persistLegacyFallback(songs: List<DownloadedSong>) {
        globalMutex.withLock {
            val rootKey = snapshotCacheKeyProvider(context)
            writeLegacyCatalog(rootKey, songs)
            if (writeManagedCatalogBackup(rootKey, songs)) {
                prunePersistedDeletionMarkers(rootKey, songs)
            }
            if (songs.isNotEmpty()) {
                clearConfirmedEmptyMarker(rootKey)
                database.syncMetadataDao().deleteMigrationMetadata(
                    listOf(CONFIRMED_EMPTY_METADATA_KEY)
                )
            }
            markLegacyJsonPrimary(rootKey)
        }
    }

    private suspend fun isConfirmedEmpty(rootKey: String): Boolean {
        val metadataRoot = database.syncMetadataDao()
            .getMigrationMetadata(CONFIRMED_EMPTY_METADATA_KEY)
            ?.value
        if (metadataRoot == rootKey) return true
        return confirmedEmptyMarkerFile().runCatching {
            isFile && matchesConfirmedEmptyCatalogMarker(
                markerContent = readText(Charsets.UTF_8),
                rootKey = rootKey
            )
        }.getOrDefault(false)
    }

    private fun confirmedEmptyMarkerFile(): File {
        return File(
            context.applicationContext.filesDir,
            "$cacheFileName$CONFIRMED_EMPTY_CATALOG_MARKER_SUFFIX"
        )
    }

    private fun writeConfirmedEmptyMarker(rootKey: String) {
        confirmedEmptyMarkerFile().writeTextAtomically(rootKey)
    }

    private fun clearConfirmedEmptyMarker(rootKey: String) {
        val marker = confirmedEmptyMarkerFile()
        val belongsToRoot = marker.runCatching {
            isFile && matchesConfirmedEmptyCatalogMarker(
                markerContent = readText(Charsets.UTF_8),
                rootKey = rootKey
            )
        }.getOrDefault(false)
        if (belongsToRoot && marker.exists() && !marker.delete()) {
            NPLogger.w(loggerTag, "清理已确认空目录标记失败: ${marker.name}")
        }
    }

    private fun managedCatalogBackupFile(): File {
        return File(
            context.applicationContext.filesDir,
            "$cacheFileName$MANAGED_LIBRARY_CATALOG_BACKUP_SUFFIX"
        )
    }

    private fun writeManagedCatalogBackup(
        rootKey: String,
        songs: List<DownloadedSong>
    ): Boolean {
        val file = managedCatalogBackupFile()
        val written = writeManagedCatalogBackupFile(
            file = file,
            rootKey = rootKey,
            songs = songs
        )
        if (!written) {
            NPLogger.w(
                loggerTag,
                "写入完整下载目录备份失败，保留 Room 目录: ${file.name}"
            )
        }
        backupPace.onBackupWritten(rootKey, written)
        // 新备份已包含这些变化，删不掉也会因为标识不符而不再生效
        if (written) runCatching { pendingCatalogBackupFile(file).delete() }
        return written
    }

    /** 有歌曲被移除或小文件写不进去时不推迟，仍立即重写整份备份 */
    private fun deferManagedCatalogBackup(
        rootKey: String,
        delta: DownloadedSongCatalogDelta,
        snapshot: List<DownloadedSong>
    ): Boolean {
        if (delta.removedStableKeys.isNotEmpty() || !backupPace.shouldDefer(rootKey)) return false
        if (!appendPendingCatalogBackup(managedCatalogBackupFile(), rootKey, delta.upserts)) return false
        backupPace.defer(rootKey, snapshot)
        return true
    }

    private fun readManagedCatalogBackup(rootKey: String): List<DownloadedSong>? {
        val file = managedCatalogBackupFile()
        if (!file.isFile) return null
        return readManagedCatalogBackupWithPending(file, rootKey)
            .also { songs ->
                if (songs == null) {
                    NPLogger.w(loggerTag, "完整下载目录备份无效，回退 Room 预览: ${file.name}")
                }
            }
    }

    private suspend fun prunePersistedDeletionMarkers(
        rootKey: String,
        snapshot: List<DownloadedSong>
    ) {
        if (ManagedLibraryItemRoomStore.deletedStableKeys(database, rootKey).isEmpty()) return
        val legacyFile = File(context.filesDir, cacheFileName)
        val legacySongs = if (legacyFile.exists()) {
            // 旧完整备份仍可能被恢复，无法读取时保留删除凭据
            readLegacyCatalog(rootKey) ?: return
        } else {
            emptyList()
        }
        val backupStableKeys = (snapshot.asSequence() + legacySongs.asSequence())
            .mapNotNull { song -> song.stableKey?.trim()?.takeIf(String::isNotBlank) }
            .toSet()
        ManagedLibraryItemRoomStore.retainDeletedStableKeysPresentInBackups(
            database = database,
            libraryId = rootKey,
            backupStableKeys = backupStableKeys
        )
    }

    private fun List<DownloadedSong>.withoutDeletedStableKeys(
        deletedStableKeys: Set<String>
    ): List<DownloadedSong> {
        if (deletedStableKeys.isEmpty()) return this
        return filterNot { song -> song.stableKey?.trim() in deletedStableKeys }
    }

    private suspend fun markRoomPrimary(rootKey: String) {
        val nowMs = System.currentTimeMillis()
        database.syncMetadataDao().upsertMigrationMetadata(
            MigrationMetadataEntity(
                key = CUTOVER_STATE_METADATA_KEY,
                value = ROOM_PRIMARY_STATE,
                updatedAt = nowMs
            )
        )
        database.syncMetadataDao().upsertMigrationMetadata(
            MigrationMetadataEntity(
                key = ROOT_KEY_METADATA_KEY,
                value = rootKey,
                updatedAt = nowMs
            )
        )
    }

    private suspend fun markLegacyJsonPrimary(rootKey: String) {
        val nowMs = System.currentTimeMillis()
        database.syncMetadataDao().upsertMigrationMetadata(
            MigrationMetadataEntity(
                key = CUTOVER_STATE_METADATA_KEY,
                value = LEGACY_JSON_STATE,
                updatedAt = nowMs
            )
        )
        database.syncMetadataDao().upsertMigrationMetadata(
            MigrationMetadataEntity(
                key = ROOT_KEY_METADATA_KEY,
                value = rootKey,
                updatedAt = nowMs
            )
        )
    }

    private fun writeLegacyCatalog(rootKey: String, songs: List<DownloadedSong>) {
        File(context.filesDir, cacheFileName).writeUtf8Atomically { writer ->
            writeDownloadedSongsCatalog(writer, rootKey, songs)
        }
    }

    private fun readLegacyCatalogWithPending(rootKey: String): List<DownloadedSong>? =
        readLegacyCatalog(rootKey)?.let { mergePendingCatalogBackup(managedCatalogBackupFile(), rootKey, it) }

    /** 只剩 Room 预览时，待写文件里的记录比预览完整 */
    private fun List<DownloadedSong>?.withPendingBackup(
        rootKey: String,
        deletedStableKeys: Set<String>
    ): List<DownloadedSong>? {
        val pending = readPendingCatalogBackup(managedCatalogBackupFile(), rootKey).withoutDeletedStableKeys(deletedStableKeys)
        return if (pending.isEmpty()) this else mergeCatalogBackupWithPreviews(pending, orEmpty())
    }

    private fun readLegacyCatalog(rootKey: String): List<DownloadedSong>? {
        val file = File(context.filesDir, cacheFileName)
        if (!file.exists()) {
            return null
        }
        return runCatching {
            file.bufferedReader(Charsets.UTF_8).use { reader ->
                readDownloadedSongsCatalog(reader, rootKey, includeOriginalLyrics = true)
            }
        }.onFailure { error ->
            NPLogger.w(loggerTag, "读取或解析旧下载歌曲目录失败，保留文件等待下次迁移: ${error.message}", error)
        }.getOrNull()
    }

    companion object {
        const val CUTOVER_STATE_METADATA_KEY = "managed_library_item_cutover_state"
        const val ROOT_KEY_METADATA_KEY = "managed_library_item_root_key"
        const val ROOM_PRIMARY_STATE = "room_primary"
        const val LEGACY_JSON_STATE = "legacy_json"
        const val CONFIRMED_EMPTY_METADATA_KEY = "managed_library_item_confirmed_empty"
        private val globalMutex = Mutex()
    }
}

internal fun writeManagedCatalogBackupFile(
    file: File,
    rootKey: String,
    songs: List<DownloadedSong>
): Boolean {
    return runCatching {
        file.writeUtf8Atomically { writer ->
            writeDownloadedSongsCatalog(writer, rootKey, songs, includeOriginalLyrics = true)
        }
    }.logFailure("DownloadedSongCatalog") { "写入下载目录备份失败: file=${file.name}, songs=${songs.size}" }.isSuccess
}

internal fun readManagedCatalogBackupFile(
    file: File,
    rootKey: String
): List<DownloadedSong>? {
    if (!file.isFile) return null
    return runCatching {
        file.bufferedReader(Charsets.UTF_8).use { reader ->
            readDownloadedSongsCatalog(reader, rootKey, includeOriginalLyrics = true)
        }
    }.logFailure("DownloadedSongCatalog") { "读取下载目录备份失败: file=${file.name}, bytes=${file.length()}" }.getOrNull()
}

internal fun mergeCatalogBackupWithPreviews(
    backupSongs: List<DownloadedSong>,
    previewSongs: List<DownloadedSong>
): List<DownloadedSong> {
    if (backupSongs.isEmpty()) return previewSongs
    val previewsByStableKey = linkedMapOf<String, Int>()
    val previewsByReference = linkedMapOf<String, Int>()
    previewSongs.forEachIndexed { index, preview ->
        preview.stableKey
            ?.trim()
            ?.takeIf(String::isNotBlank)
            ?.let { key -> previewsByStableKey[key] = index }
        preview.filePath
            .trim()
            .takeIf(String::isNotBlank)
            ?.let { reference -> previewsByReference[reference] = index }
        preview.mediaUri
            ?.trim()
            ?.takeIf(String::isNotBlank)
            ?.let { reference -> previewsByReference[reference] = index }
    }

    val consumedPreviewIndices = BooleanArray(previewSongs.size)
    val merged = ArrayList<DownloadedSong>(backupSongs.size + previewSongs.size)
    val mergedStableKeys = hashSetOf<String>()
    val mergedReferences = hashSetOf<String>()

    fun addMergedIdentity(song: DownloadedSong) {
        song.stableKey
            ?.trim()
            ?.takeIf(String::isNotBlank)
            ?.let(mergedStableKeys::add)
        song.filePath
            .trim()
            .takeIf(String::isNotBlank)
            ?.let(mergedReferences::add)
        song.mediaUri
            ?.trim()
            ?.takeIf(String::isNotBlank)
            ?.let(mergedReferences::add)
    }

    backupSongs.forEach { backup ->
        val stableKey = backup.stableKey
            ?.trim()
            ?.takeIf(String::isNotBlank)
        val previewIndex = stableKey
            ?.let(previewsByStableKey::get)
            ?.takeUnless(consumedPreviewIndices::get)
            ?: previewsByReference[backup.filePath.trim()]
                ?.takeUnless(consumedPreviewIndices::get)
            ?: backup.mediaUri
                ?.trim()
                ?.let(previewsByReference::get)
                ?.takeUnless(consumedPreviewIndices::get)
        val preview = previewIndex?.let { index ->
            consumedPreviewIndices[index] = true
            previewSongs[index]
        }
        val mergedSong = if (preview == null) {
            backup
        } else {
            val previewFilePath = preview.filePath.takeIf(String::isNotBlank)
            val previewMediaUri = preview.mediaUri?.takeIf(String::isNotBlank)
            val hasPreviewReference = previewFilePath != null || previewMediaUri != null
            val mergedFilePath = previewFilePath ?: previewMediaUri ?: backup.filePath
            val mergedMediaUri = if (hasPreviewReference) previewMediaUri else backup.mediaUri
            val mergedReference = mergedMediaUri?.takeIf(String::isNotBlank) ?: mergedFilePath
            val backupReference = backup.mediaUri?.takeIf(String::isNotBlank) ?: backup.filePath
            backup.copy(
                filePath = mergedFilePath,
                localFileName = preview.resolvedLocalFileName()
                    ?: backup.resolvedLocalFileName().takeIf { mergedReference == backupReference },
                fileSize = preview.fileSize.takeIf { it > 0L } ?: backup.fileSize,
                downloadTime = preview.downloadTime.takeIf { it > 0L } ?: backup.downloadTime,
                name = backup.name.ifBlank { preview.name },
                artist = backup.artist.ifBlank { preview.artist },
                youtubeContentLabel = preview.youtubeContentLabel?.takeIf { stableKey != null && preview.stableKey == stableKey }
                    ?: backup.youtubeContentLabel,
                album = backup.album.ifBlank { preview.album },
                coverPath = preview.coverPath?.trim()
                    ?.takeIf(String::isNotBlank)
                    ?.takeIf(::isResolvableLocalReference)
                    ?: backup.coverPath,
                mediaUri = mergedMediaUri
            )
        }
        merged += mergedSong
        addMergedIdentity(mergedSong)
    }

    previewSongs.forEachIndexed { index, preview ->
        if (consumedPreviewIndices[index]) return@forEachIndexed
        val stableKey = preview.stableKey
            ?.trim()
            ?.takeIf(String::isNotBlank)
        val alreadyMerged = (stableKey != null && stableKey in mergedStableKeys) ||
            preview.filePath.trim() in mergedReferences ||
            (preview.mediaUri?.trim()?.takeIf(String::isNotBlank) in mergedReferences)
        if (alreadyMerged) return@forEachIndexed
        merged += preview
        addMergedIdentity(preview)
    }
    return merged
}
