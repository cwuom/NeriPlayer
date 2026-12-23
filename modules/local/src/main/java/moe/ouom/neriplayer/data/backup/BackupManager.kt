package moe.ouom.neriplayer.data.backup

/*
 * NeriPlayer - A unified Android player for streaming music and videos from multiple online platforms.
 * Copyright (C) 2025-2025 NeriPlayer developers
 * https://github.com/cwuom/NeriPlayer
 *
 * This software is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 3 of the License, or
 * (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this software.
 * If not, see <https://www.gnu.org/licenses/>.
 *
 * File: moe.ouom.neriplayer.data.backup/BackupManager
 * Created: 2025/8/11
 */

import moe.ouom.neriplayer.data.playlist.history.LocalPlaylistHistoryAction
import moe.ouom.neriplayer.data.playlist.history.withLocalPlaylistHistoryAction
import moe.ouom.neriplayer.data.identity.identity
import moe.ouom.neriplayer.data.sync.identity.identity
import android.content.Context
import android.net.Uri
import com.google.gson.Gson
import com.google.gson.stream.JsonWriter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.transfer.TransferArgumentException
import moe.ouom.neriplayer.data.model.transfer.TransferFailureKind
import moe.ouom.neriplayer.data.model.transfer.TransferIOException
import moe.ouom.neriplayer.data.history.PlayHistoryRepository
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.PlaylistRestoreResult
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.local.playlist.system.SystemLocalPlaylists
import moe.ouom.neriplayer.data.sync.SyncCoordinator
import moe.ouom.neriplayer.data.sync.store.github.SecureTokenStorage
import moe.ouom.neriplayer.data.model.sync.SyncPlaybackStatBucket
import moe.ouom.neriplayer.data.model.sync.SyncPlaylist
import moe.ouom.neriplayer.data.model.sync.SyncRecentPlay
import moe.ouom.neriplayer.data.model.sync.SyncTrackStat
import moe.ouom.neriplayer.data.model.sync.SyncSong
import moe.ouom.neriplayer.data.model.sync.SyncData
import moe.ouom.neriplayer.data.model.sync.SyncDislikeDeletion
import moe.ouom.neriplayer.data.model.sync.SyncDislikeEntry
import moe.ouom.neriplayer.data.heartbeat.DislikedSongRepository
import moe.ouom.neriplayer.data.stats.PlaybackStatsRepository
import moe.ouom.neriplayer.data.sync.dataset.disk.FileSyncPlaybackDatasetStore
import moe.ouom.neriplayer.data.sync.runtime.dataset.SyncPlaybackSource
import moe.ouom.neriplayer.common.logging.NPLogger
import java.io.IOException
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 备份管理器
 * 负责歌单的导入导出功能
 */
class BackupManager internal constructor(
    private val context: Context,
    private val jsonLimits: BackupJsonLimits = BackupJsonLimits(),
    private val heapHeadroomBytes: () -> Long = {
        Runtime.getRuntime().run {
            // 已经没人用、还没回收的对象也会算进已用内存，先回收一次再看余量
            gc()
            maxMemory() - (totalMemory() - freeMemory())
        }
    },
    private val playlistRepository: (Context) -> LocalPlaylistRepository = { LocalPlaylistRepository.getInstance(it) },
    private val historyRepository: (Context) -> PlayHistoryRepository = { PlayHistoryRepository.getInstance(it) },
    private val playbackStatsRepository: (Context) -> PlaybackStatsRepository = { PlaybackStatsRepository.getInstance(it) },
    private val storageFactory: (Context) -> SecureTokenStorage
) {
    constructor(context: Context) : this(context, storageFactory = ::SecureTokenStorage)
    private val gson = Gson()
    private val dateFormat = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.getDefault())

    /**
     * 名单仓库。
     *
     * 延迟创建而不是构造参数：BackupManager 在不少测试里用假依赖构造，
     * 硬塞一个需要真实 Context 的仓库会把那些测试一起拖坏。
     */
    private val dislikedSongRepo: DislikedSongRepository by lazy {
        DislikedSongRepository(context.applicationContext)
    }

    private fun backupDislikedSongRepo(): DislikedSongRepository = dislikedSongRepo
    
    companion object {
        private const val TAG = "BackupManager"
        private const val BACKUP_FILE_PREFIX = "neriplayer_backup"
        private const val BACKUP_FILE_EXTENSION = ".json"
        private const val HEAP_ALLOWANCE_PER_TEXT_BYTE = 3L
        private const val HEAP_ALLOWANCE_PER_METADATA_OBJECT = 2048L
    }

    private data class PlaylistLookup(
        val descriptors: MutableList<SystemLocalPlaylists.Descriptor?> = mutableListOf(),
        val bySystemId: MutableMap<Long, Int> = mutableMapOf(),
        val byId: MutableMap<Long, MutableList<Int>> = mutableMapOf(),
        val byName: MutableMap<String, MutableList<Int>> = mutableMapOf(),
        val usedIds: MutableSet<Long> = mutableSetOf()
    )
    
    /**
     * 备份数据结构
     */
    data class BackupData(
        val version: String = "2.0",
        val timestamp: Long = System.currentTimeMillis(),
        val playlists: List<SyncPlaylist>? = emptyList(),
        val recentPlays: List<SyncRecentPlay>? = emptyList(),
        val playbackStats: List<SyncTrackStat>? = emptyList(),
        val playbackStatBuckets: List<SyncPlaybackStatBucket>? = emptyList(),
        val playbackStatsClearedAt: Long = 0L,
        val legacyLyricCandidates: List<SyncSong>? = emptyList(),
        val lyricOverrides: List<SyncSong>? = emptyList(),
        /**
         * 心动模式「不喜欢」名单。
         *
         * 与同步协议用同一份 DTO：导出文件与云端快照保持一种形态，
         * 备份导回来之后再走同步不会出现两套结构互相打架。
         *
         * 默认空列表而非 null：与 [BackupData] 其余集合字段一致。
         * 老备份文件没有这个字段时 Gson 会置 null，读侧用 orEmpty() 兜底，
         * 两种来源在导入分支上等价。
         */
        val dislikeEntries: List<SyncDislikeEntry>? = emptyList(),
        val dislikeDeletions: List<SyncDislikeDeletion>? = emptyList(),
        val exportDate: String? = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.getDefault()).format(Date())
    )
    
    /**
     * 导出歌单到指定URI
     */
    suspend fun exportPlaylists(uri: Uri): Result<String> = withContext(Dispatchers.IO) {
        try {
            val playlistRepo = playlistRepository(context)
            requirePlaylistInitialized(playlistRepo)
            val historyRepo = historyRepository(context)
            if (!historyRepo.awaitInitialized()) {
                throw TransferIOException(TransferFailureKind.PLAY_HISTORY_NOT_READY, "Play history initialization failed")
            }
            val playbackStatsRepo = playbackStatsRepository(context)
            if (!playbackStatsRepo.awaitInitialized()) {
                throw TransferIOException(TransferFailureKind.PLAYBACK_STATS_NOT_READY, "Playback stats initialization failed")
            }
            val playlists = playlistRepo.playlists.value

            // 本地备份保留未确认的旧全文，同步仍只上传明确编辑过的歌词
            val syncPlaylists = playlists.map { playlist ->
                BackupMetadataMapper.toSyncPlaylist(playlist, context)
            }
            val syncStorage = storageFactory(context)
            syncStorage.compactLegacyLyrics()
            val lyricOverrides = syncStorage.getLyricOverrides()
            val legacyLyricCandidates = syncStorage.getLegacyLyricCandidates()
            val recentPlays = historyRepo.syncSnapshot()
                .filter { BackupMetadataMapper.shouldExportHistory(it, context) }
                .map(BackupMetadataMapper::toSyncRecentPlay)
            // 名单与同步用同一份 DTO；这里取一次快照，导出与同步不会互相打架
            val dislikeSnapshot = backupDislikedSongRepo().syncSnapshot()
            val exportContext = currentCoroutineContext()
            context.contentResolver.openOutputStream(uri)?.use { outputStream ->
                JsonWriter(outputStream.writer(Charsets.UTF_8).withBackupJsonBudget(jsonLimits) { exportContext.ensureActive() }).use { writer ->
                    writer.beginObject()
                    // 版本号刻意不升：老版本读到 2.4 会直接判定「不支持的版本」而拒绝整个备份。
                    // 新字段靠读侧的 skipValue 兜住，老版本读新备份只会忽略这两块，其余数据照常恢复
                    writer.name("version").value("2.3")
                    writer.name("timestamp").value(System.currentTimeMillis())
                    writer.name("playlists").beginArray()
                    syncPlaylists.forEach { gson.toJson(it, SyncPlaylist::class.java, writer) }
                    writer.endArray()
                    writer.name("recentPlays").beginArray()
                    recentPlays.forEach { gson.toJson(it, SyncRecentPlay::class.java, writer) }
                    writer.endArray()
                    writer.name("legacyLyricCandidates").beginArray()
                    legacyLyricCandidates.forEach { gson.toJson(it, SyncSong::class.java, writer) }
                    writer.endArray()
                    writer.name("lyricOverrides").beginArray()
                    lyricOverrides.forEach { gson.toJson(it, SyncSong::class.java, writer) }
                    writer.endArray()
                    // 名单写成两个显式数组而不是可缺省字段：读侧对缺失字段按空列表处理，
                    // 但写侧始终给出，便于人工检查备份内容
                    writer.name("dislikeEntries").beginArray()
                    dislikeSnapshot.entries.forEach { gson.toJson(it, SyncDislikeEntry::class.java, writer) }
                    writer.endArray()
                    writer.name("dislikeDeletions").beginArray()
                    dislikeSnapshot.deletions.forEach { gson.toJson(it, SyncDislikeDeletion::class.java, writer) }
                    writer.endArray()
                    val stats = playbackStatsRepo.writeBackupStatistics(writer)
                    writer.name("playbackStatsClearedAt").value(stats.clearedAt)
                    writer.name("exportDate").value(dateFormat.format(Date()))
                    writer.endObject()
                }
            } ?: throw TransferIOException(TransferFailureKind.OUTPUT_UNAVAILABLE, "Cannot open output stream")

            val fileName = "${BACKUP_FILE_PREFIX}_${dateFormat.format(Date())}$BACKUP_FILE_EXTENSION"
            NPLogger.i(TAG, "Backup exported: playlists=${syncPlaylists.size}, songs=${playlists.sumOf { it.songs.size }}, " +
                "recentPlays=${recentPlays.size}, lyricOverrides=${lyricOverrides.size}, legacyLyrics=${legacyLyricCandidates.size}, " +
                "dislikes=${dislikeSnapshot.entries.size}")
            NPLogger.d(TAG, context.getString(CoreCommonR.string.backup_export_success_file, fileName))
            Result.success(fileName)

        } catch (e: Exception) {
            if (e is CancellationException) throw e
            NPLogger.e(TAG, context.getString(CoreCommonR.string.backup_export_failed), e)
            Result.failure(e)
        }
    }
    
    /**
     * 从指定URI导入歌单
     */
    suspend fun importPlaylists(uri: Uri): Result<ImportResult> = withContext(Dispatchers.IO) {
        // 恢复按部分依次落盘，失败时靠它知道前面哪些已经写进去了
        var stage = "read file"
        try {
            readBackup(uri).use { content ->
                val backupData = content.data
                val backupPlaylists = backupData.playlists.orEmpty()
                val backupDislikeEntries = backupData.dislikeEntries.orEmpty()
                val hasDislikeData = backupDislikeEntries.isNotEmpty() ||
                    backupData.dislikeDeletions.orEmpty().isNotEmpty()
                NPLogger.i(TAG, "Backup read: version=${backupData.version}, exportDate=${backupData.exportDate}, " +
                    "playlists=${backupPlaylists.size}, recentPlays=${backupData.recentPlays.orEmpty().size}, " +
                    "lyricOverrides=${backupData.lyricOverrides.orEmpty().size}, dislikes=${backupDislikeEntries.size}")

                // 只有名单、没有歌单的备份也允许导入：导出侧一直两者都写，
                // 但用户可能只想要名单回来，拒掉会让这份数据无处可去
                if (backupPlaylists.isEmpty() && !hasDislikeData) {
                    return@withContext Result.failure(TransferArgumentException(
                        TransferFailureKind.NO_PLAYLIST_DATA, "No playlist data in backup file"))
                }

                stage = "prepare local data"
                SyncCoordinator.withExclusive {
                    val playlistRepo = playlistRepository(context)
                    requirePlaylistInitialized(playlistRepo)
                    val historyRepo = historyRepository(context)
                    if (!historyRepo.awaitInitialized()) {
                        throw TransferIOException(TransferFailureKind.PLAY_HISTORY_NOT_READY, "Play history initialization failed")
                    }
                    val playbackStatsRepo = playbackStatsRepository(context)
                    if (!playbackStatsRepo.awaitInitialized()) {
                        throw TransferIOException(TransferFailureKind.PLAYBACK_STATS_NOT_READY, "Playback stats initialization failed")
                    }
                    stage = "lyrics"
                    val syncStorage = storageFactory(context)
                    syncStorage.retainLegacyLyrics(SyncData(
                        playlists = backupPlaylists,
                        recentPlays = backupData.recentPlays.orEmpty(),
                        lyricOverrides = backupData.legacyLyricCandidates.orEmpty() + backupData.lyricOverrides.orEmpty()
                    ))
                    check(syncStorage.setLyricOverridesIfMutationVersion(syncStorage.getSyncMutationVersion(), backupData.lyricOverrides.orEmpty())) {
                        "Local state changed while restoring lyric overrides"
                    }
                    stage = "playlists"
                    val result = withLocalPlaylistHistoryAction(LocalPlaylistHistoryAction.IMPORT_BACKUP) {
                        playlistRepo.restorePlaylists { current ->
                            mergeRestoredPlaylists(backupData, current, syncStorage)
                        }
                    }
                    stage = "recent plays"
                    importRecentPlays(historyRepo, backupData.recentPlays.orEmpty())
                    stage = "playback statistics"
                    importPlaybackStats(
                        playbackStatsRepo = playbackStatsRepo,
                        statistics = content.statistics,
                        playbackStatsClearedAt = backupData.playbackStatsClearedAt
                    )
                    // 名单放在歌单恢复之后：mergeRestoredPlaylists 内部可能抛错，
                    // 名单写早了会在歌单失败时留下一份「半导入」的数据
                    stage = "dislikes"
                    importDislikeEntries(backupData)

                    NPLogger.i(TAG, "Backup restored: total=${result.totalCount}, created=${result.importedCount}, " +
                        "merged=${result.mergedCount}, unchanged=${result.skippedCount}, dislikes=${result.dislikeCount}")
                    Result.success(result)
                }
            }

        } catch (e: Exception) {
            if (e is CancellationException) throw e
            NPLogger.e(TAG, "${context.getString(CoreCommonR.string.backup_import_failed)} (stage=$stage)", e)
            Result.failure(e)
        }
    }

    private fun mergeRestoredPlaylists(
        backupData: BackupData,
        playlists: List<LocalPlaylist>,
        syncStorage: SecureTokenStorage
    ): PlaylistRestoreResult<ImportResult> {
        val backupPlaylists = backupData.playlists.orEmpty()
        val currentPlaylists = playlists.toMutableList()
        val playlistLookup = buildPlaylistLookup(currentPlaylists)
        var restoreAddedAtFloor = maxOf(
            System.currentTimeMillis(),
            currentPlaylists.asSequence()
                .flatMap { it.songs.asSequence() }
                .maxOfOrNull { it.addedAt }
                ?: 0L,
            syncStorage.getPlaylistSongDeletions()
                .maxOfOrNull { it.deletedAt }
                ?: 0L
        )
        val restoredPlaylistIds = linkedSetOf<Long>()

        var importedCount = 0
        var skippedCount = 0
        var mergedCount = 0

        for (syncPlaylist in backupPlaylists) {
            val importedSystemDescriptor = SystemLocalPlaylists.resolve(
                syncPlaylist.id,
                syncPlaylist.name,
                context
            )
            val importedPlaylistName = importedSystemDescriptor?.currentName ?: syncPlaylist.name
            val importedPlaylistForMatch = LocalPlaylist(
                id = importedSystemDescriptor?.id ?: syncPlaylist.id,
                name = importedPlaylistName
            )

            val existingIndex = findMatchingPlaylistIndex(
                playlists = currentPlaylists,
                lookup = playlistLookup,
                importedPlaylist = importedPlaylistForMatch,
                importedSystemDescriptor = importedSystemDescriptor
            )

            if (existingIndex != -1) {
                // 如果存在同名歌单，进行智能合并
                val existingPlaylist = currentPlaylists[existingIndex]
                val mergeResult = BackupPlaylistRestorePolicy.mergePlaylist(
                    existing = existingPlaylist,
                    imported = syncPlaylist,
                    addedAtFloor = restoreAddedAtFloor,
                    modifiedAt = System.currentTimeMillis(),
                    allocateTokens = syncStorage::nextSyncCausalTokens
                )

                if (mergeResult.hasChanges) {
                    currentPlaylists[existingIndex] = mergeResult.playlist
                    restoreAddedAtFloor = mergeResult.maxAssignedAddedAt
                    restoredPlaylistIds += existingPlaylist.id
                    mergedCount++
                    NPLogger.d(
                        TAG,
                        context.resources.getQuantityString(
                            CoreCommonR.plurals.backup_playlist_merged,
                            mergeResult.addedSongs,
                            importedPlaylistName,
                            mergeResult.addedSongs
                        )
                    )
                } else {
                    skippedCount++
                    NPLogger.d(TAG, context.getString(CoreCommonR.string.backup_playlist_no_update, importedPlaylistName))
                }
            } else {
                // 创建新的歌单
                val newPlaylistId = nextImportedPlaylistId(playlistLookup, importedCount)
                val restoreResult = BackupPlaylistRestorePolicy.createPlaylist(
                    playlistId = newPlaylistId,
                    playlistName = importedPlaylistName,
                    imported = syncPlaylist,
                    addedAtFloor = restoreAddedAtFloor,
                    modifiedAt = System.currentTimeMillis(),
                    allocateTokens = syncStorage::nextSyncCausalTokens
                )
                val newPlaylist = restoreResult.playlist

                currentPlaylists.add(newPlaylist)
                registerPlaylist(playlistLookup, newPlaylist, currentPlaylists.lastIndex)
                restoreAddedAtFloor = restoreResult.maxAssignedAddedAt
                restoredPlaylistIds += newPlaylistId
                importedCount++
                NPLogger.d(
                    TAG,
                    context.resources.getQuantityString(
                        CoreCommonR.plurals.backup_playlist_created,
                        newPlaylist.songs.size,
                        importedPlaylistName,
                        newPlaylist.songs.size
                    )
                )
            }
        }
        return PlaylistRestoreResult(
            playlists = currentPlaylists,
            restoredPlaylistIds = restoredPlaylistIds,
            result = ImportResult(
                importedCount = importedCount,
                skippedCount = skippedCount,
                mergedCount = mergedCount,
                totalCount = backupPlaylists.size,
                backupDate = backupData.exportDate ?: dateFormat.format(Date(backupData.timestamp)),
                dislikeCount = backupData.dislikeEntries.orEmpty().size,
            )
        )
    }

    private suspend fun requirePlaylistInitialized(repository: LocalPlaylistRepository) {
        try {
            repository.requireInitialized()
        } catch (error: IOException) {
            throw TransferIOException(TransferFailureKind.LOCAL_PLAYLIST_NOT_READY,
                "Local playlist initialization failed", error)
        }
    }

    private fun buildPlaylistLookup(playlists: List<LocalPlaylist>): PlaylistLookup {
        val lookup = PlaylistLookup()
        playlists.forEachIndexed { index, playlist ->
            registerPlaylist(lookup, playlist, index)
        }
        return lookup
    }

    private fun registerPlaylist(
        lookup: PlaylistLookup,
        playlist: LocalPlaylist,
        index: Int
    ) {
        val descriptor = SystemLocalPlaylists.resolve(playlist.id, playlist.name, context)
        while (lookup.descriptors.size <= index) {
            lookup.descriptors.add(null)
        }
        lookup.descriptors[index] = descriptor
        descriptor?.let { lookup.bySystemId.putIfAbsent(it.id, index) }
        lookup.byId.getOrPut(playlist.id) { mutableListOf() }.add(index)
        lookup.byName.getOrPut(playlist.name) { mutableListOf() }.add(index)
        lookup.usedIds.add(playlist.id)
    }

    private fun findMatchingPlaylistIndex(
        playlists: List<LocalPlaylist>,
        lookup: PlaylistLookup,
        importedPlaylist: LocalPlaylist,
        importedSystemDescriptor: SystemLocalPlaylists.Descriptor?
    ): Int {
        val candidateIndexes = linkedSetOf<Int>()
        importedSystemDescriptor?.let { descriptor ->
            lookup.bySystemId[descriptor.id]?.let(candidateIndexes::add)
        }
        lookup.byId[importedPlaylist.id]?.let(candidateIndexes::addAll)
        lookup.byName[importedPlaylist.name]?.let(candidateIndexes::addAll)

        return candidateIndexes
            .asSequence()
            .sorted()
            .firstOrNull { index ->
                val existing = playlists.getOrNull(index)
                if (existing == null) {
                    false
                } else {
                    val existingDescriptor = lookup.descriptors.getOrNull(index)
                    when {
                        // 普通歌单可能恰好和某种语言里的系统歌单同名，不能并进去
                        existingDescriptor != null || importedSystemDescriptor != null ->
                            existingDescriptor?.id == importedSystemDescriptor?.id

                        else ->
                            existing.id == importedPlaylist.id || existing.name == importedPlaylist.name
                    }
                }
            }
            ?: -1
    }

    private fun nextImportedPlaylistId(lookup: PlaylistLookup, importedCount: Int): Long {
        var candidate = System.currentTimeMillis() + importedCount
        while (!lookup.usedIds.add(candidate)) {
            candidate++
        }
        return candidate
    }
    private suspend fun importDislikeEntries(backupData: BackupData) {
        val entries = backupData.dislikeEntries.orEmpty()
        val deletions = backupData.dislikeDeletions.orEmpty()
        // 老备份缺少名单时无需打开名单仓库
        if (entries.isEmpty() && deletions.isEmpty()) return
        backupDislikedSongRepo().applySyncedEntries(entries, deletions, fromBackup = true)
    }

    private suspend fun importRecentPlays(
        historyRepo: PlayHistoryRepository,
        recentPlays: List<SyncRecentPlay>
    ) {
        if (recentPlays.isEmpty()) return

        val imported = recentPlays.mapNotNull { BackupMetadataMapper.toPlayedEntry(it, context) }
        if (imported.isEmpty()) return

        historyRepo.mergeRestoredHistory(imported)
    }

    private suspend fun importPlaybackStats(
        playbackStatsRepo: PlaybackStatsRepository,
        statistics: SyncPlaybackSource,
        playbackStatsClearedAt: Long
    ) {
        val hasTracks = statistics.openTracks().use { it.nextPage().isNotEmpty() }
        val hasBuckets = statistics.openBuckets().use { it.nextPage().isNotEmpty() }
        if (!hasTracks && !hasBuckets) return
        playbackStatsRepo.applyMergedStats(
            source = statistics,
            playbackStatsClearedAt = playbackStatsClearedAt.coerceAtLeast(0L),
            respectLocalClear = false
        )
    }

    /** 为导入和差异预览使用本次读取开始时的堆余量 */
    private fun backupReader() = BackupJsonReader(
        FileSyncPlaybackDatasetStore(File(context.cacheDir, "backup-playback")),
        { BackupMetadataMapper.sanitizeTrackStat(it, context) },
        { BackupMetadataMapper.sanitizePlaybackStatBucket(it, context) },
        restoreLimits()
    )

    /** 文字只算去重后的大小，余下的空间留给对象、后续合并和分批写库 */
    private fun restoreLimits(): BackupJsonLimits {
        val headroom = heapHeadroomBytes()
        val textBytes = (headroom / HEAP_ALLOWANCE_PER_TEXT_BYTE).coerceAtLeast(1L)
        val metadataObjects = (headroom / HEAP_ALLOWANCE_PER_METADATA_OBJECT).coerceAtLeast(1L)
        return jsonLimits.copy(
            maxRetainedTextBytes = minOf(jsonLimits.maxRetainedTextBytes ?: textBytes, textBytes),
            maxMetadataObjects = minOf(jsonLimits.maxMetadataObjects, metadataObjects)
        )
    }

    private suspend fun readBackup(uri: Uri): BackupJsonContent {
        val input = context.contentResolver.openInputStream(uri) ?: throw TransferIOException(
            TransferFailureKind.BACKUP_INPUT_UNAVAILABLE, "Cannot open backup input")
        var content: BackupJsonContent? = null
        try {
            return input.reader(Charsets.UTF_8).use { backupReader().read(it).also { parsed -> content = parsed } }
        } catch (failure: Throwable) {
            try { content?.close() } catch (cleanup: Throwable) { failure.addSuppressed(cleanup) }
            throw failure
        }
    }

    private suspend fun readBackupMetadata(uri: Uri): BackupData {
        val input = context.contentResolver.openInputStream(uri) ?: throw TransferIOException(
            TransferFailureKind.BACKUP_INPUT_UNAVAILABLE, "Cannot open backup input")
        return input.reader(Charsets.UTF_8).use { backupReader().readMetadata(it) }
    }
    
    /**
     * 分析备份文件与当前歌单的差异
     */
    suspend fun analyzeDifferences(uri: Uri): Result<DifferenceAnalysis> = withContext(Dispatchers.IO) {
        try {
            val backupData = readBackupMetadata(uri)
            val backupPlaylists = backupData.playlists.orEmpty()

            val playlistRepo = playlistRepository(context)
            requirePlaylistInitialized(playlistRepo)
            val currentPlaylists = playlistRepo.playlists.value
            val playlistLookup = buildPlaylistLookup(currentPlaylists)

            val differences = mutableListOf<PlaylistDifference>()

            for (syncPlaylist in backupPlaylists) {
                val syncSystemDescriptor = SystemLocalPlaylists.resolve(
                    syncPlaylist.id,
                    syncPlaylist.name,
                    context
                )
                val currentPlaylistIndex = findMatchingPlaylistIndex(
                    playlists = currentPlaylists,
                    lookup = playlistLookup,
                    importedPlaylist = LocalPlaylist(
                        id = syncSystemDescriptor?.id ?: syncPlaylist.id,
                        name = syncSystemDescriptor?.currentName ?: syncPlaylist.name
                    ),
                    importedSystemDescriptor = syncSystemDescriptor
                )
                val currentPlaylist = currentPlaylists.getOrNull(currentPlaylistIndex)

                if (currentPlaylist == null) {
                    // 新歌单
                    differences.add(PlaylistDifference(
                        playlistName = syncPlaylist.name,
                        type = DifferenceType.NEW_PLAYLIST,
                        missingSongs = syncPlaylist.songs.size,
                        existingSongs = 0,
                        totalSongs = syncPlaylist.songs.size
                    ))
                } else {
                    // 现有歌单，分析差异
                    val currentSongIds = currentPlaylist.songs.mapTo(
                        HashSet(currentPlaylist.songs.size)
                    ) { it.identity() }
                    val missingSongs = syncPlaylist.songs.count { it.identity() !in currentSongIds }

                    if (missingSongs > 0) {
                        differences.add(PlaylistDifference(
                            playlistName = syncPlaylist.name,
                            type = DifferenceType.MISSING_SONGS,
                            missingSongs = missingSongs,
                            existingSongs = currentPlaylist.songs.size,
                            totalSongs = syncPlaylist.songs.size
                        ))
                    }
                }
            }

            val analysis = DifferenceAnalysis(
                backupDate = backupData.exportDate ?: dateFormat.format(Date(backupData.timestamp)),
                differences = differences,
                totalMissingSongs = differences.sumOf { it.missingSongs }
            )

            Result.success(analysis)
            
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            NPLogger.e(TAG, context.getString(CoreCommonR.string.sync_diff_failed), e)
            Result.failure(e)
        }
    }
    
    /**
     * 生成默认备份文件名
     */
    fun generateBackupFileName(): String {
        return "${BACKUP_FILE_PREFIX}_${dateFormat.format(Date())}$BACKUP_FILE_EXTENSION"
    }
    
    /**
     * 导入结果
     */
    data class ImportResult(
        val importedCount: Int,
        val skippedCount: Int,
        val mergedCount: Int,
        val totalCount: Int,
        val backupDate: String,
        val dislikeCount: Int = 0,
    ) {
        val hasSkipped: Boolean get() = skippedCount > 0
        val hasMerged: Boolean get() = mergedCount > 0
    }
    
    /**
     * 歌单合并结果
     */
    data class MergeResult(
        val mergedPlaylist: LocalPlaylist,
        val hasChanges: Boolean,
        val addedSongs: Int
    )
    
    /**
     * 差异类型
     */
    enum class DifferenceType {
        NEW_PLAYLIST,      // 新歌单
        MISSING_SONGS      // 缺失歌曲
    }
    
    /**
     * 歌单差异信息
     */
    data class PlaylistDifference(
        val playlistName: String,
        val type: DifferenceType,
        val missingSongs: Int,
        val existingSongs: Int,
        val totalSongs: Int
    )
    
    /**
     * 差异分析结果
     */
    data class DifferenceAnalysis(
        val backupDate: String,
        val differences: List<PlaylistDifference>,
        val totalMissingSongs: Int
    )
}
