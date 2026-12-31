package moe.ouom.neriplayer.data.history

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
 * File: moe.ouom.neriplayer.data.history/PlayHistoryRepository
 * Updated: 2026/3/23
 */

import moe.ouom.neriplayer.data.sync.mapping.toSongItem
import moe.ouom.neriplayer.data.sync.mapping.fromSongItemOrNull
import moe.ouom.neriplayer.data.model.sync.SyncSong
import moe.ouom.neriplayer.data.model.history.PlayedEntry
import android.annotation.SuppressLint
import android.content.Context
import androidx.annotation.VisibleForTesting
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.data.identity.sameIdentityAs
import moe.ouom.neriplayer.data.identity.samePlaybackSourceAs
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.local.database.store.PlayHistoryRoomImportStatus
import moe.ouom.neriplayer.data.local.database.store.PlayHistoryRoomStore
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.local.media.preferredLocalMediaReference
import moe.ouom.neriplayer.data.local.playlist.editing.withInfoFrom
import moe.ouom.neriplayer.data.model.SongIdentity
import moe.ouom.neriplayer.data.sync.store.preferences.PlayHistoryUpdateMode
import moe.ouom.neriplayer.data.sync.store.preferences.SyncPreferences
import moe.ouom.neriplayer.data.sync.github.GitHubSyncWorker
import moe.ouom.neriplayer.data.sync.store.github.SecureTokenStorage
import moe.ouom.neriplayer.data.sync.store.secure.SyncStorageUnavailableException
import moe.ouom.neriplayer.data.local.database.maintenance.LegacyJsonCleanupRequests
import moe.ouom.neriplayer.common.io.writeTextAtomically
import moe.ouom.neriplayer.data.model.sync.SyncRecentPlayDeletion
import moe.ouom.neriplayer.data.sync.webdav.WebDavSyncWorker
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.SongLabels
import moe.ouom.neriplayer.common.logging.NPLogger
import java.io.File
import java.io.IOException
import kotlin.time.Duration.Companion.milliseconds

internal fun SongItem.toPlayedEntry(now: Long): PlayedEntry {
    return PlayedEntry(
        id = id,
        name = name,
        subtitle = subtitle,
        artist = artist,
        album = album,
        albumId = albumId,
        durationMs = durationMs,
        coverUrl = coverUrl,
        mediaUri = mediaUri,
        matchedLyric = matchedLyric,
        matchedTranslatedLyric = matchedTranslatedLyric,
        matchedRomanizedLyric = matchedRomanizedLyric,
        originalRomanizedLyric = originalRomanizedLyric,
        matchedLyricSource = matchedLyricSource,
        matchedSongId = matchedSongId,
        userLyricOffsetMs = userLyricOffsetMs,
        lyricSyncRevision = lyricSyncRevision,
        lyricSyncEdited = lyricSyncEdited,
        customCoverUrl = customCoverUrl,
        customName = customName,
        customArtist = customArtist,
        originalName = originalName,
        originalArtist = originalArtist,
        originalCoverUrl = originalCoverUrl,
        originalLyric = originalLyric,
        originalTranslatedLyric = originalTranslatedLyric,
        localFileName = localFileName,
        localFilePath = localFilePath,
        channelId = channelId,
        audioId = audioId,
        subAudioId = subAudioId,
        sourceStableKey = sourceStableKey,
        explicitLocalSourceReference = LocalSongSupport.validExplicitLocalSourceReference(this),
        playedAt = now,
        youtubeContentLabel = youtubeContentLabel,
        modInfo = modInfo
    )
}

fun PlayedEntry.toSongItem(): SongItem {
    return SongItem(
        id = id,
        name = name,
        subtitle = subtitle,
        artist = artist,
        albumId = albumId,
        album = album,
        durationMs = durationMs,
        coverUrl = coverUrl,
        mediaUri = preferredLocalMediaReference(localFilePath, mediaUri) ?: mediaUri,
        matchedLyric = matchedLyric,
        matchedTranslatedLyric = matchedTranslatedLyric,
        matchedRomanizedLyric = matchedRomanizedLyric,
        originalRomanizedLyric = originalRomanizedLyric,
        matchedLyricSource = matchedLyricSource,
        matchedSongId = matchedSongId,
        userLyricOffsetMs = userLyricOffsetMs,
        lyricSyncRevision = lyricSyncRevision,
        lyricSyncEdited = lyricSyncEdited,
        customCoverUrl = customCoverUrl,
        customName = customName,
        customArtist = customArtist,
        originalName = originalName,
        originalArtist = originalArtist,
        originalCoverUrl = originalCoverUrl,
        originalLyric = originalLyric,
        originalTranslatedLyric = originalTranslatedLyric,
        localFileName = localFileName,
        localFilePath = localFilePath,
        channelId = channelId,
        audioId = audioId,
        subAudioId = subAudioId,
        sourceStableKey = sourceStableKey,
        explicitLocalSourceReference = LocalSongSupport.validExplicitLocalSourceReference(
            localFilePath, mediaUri, explicitLocalSourceReference
        ),
        youtubeContentLabel = youtubeContentLabel,
        modInfo = modInfo
    )
}

internal enum class PlayHistorySyncUrgency {
    SETTLED,
    IMMEDIATE
}

internal fun playHistoryAutoSyncDelayMillis(urgency: PlayHistorySyncUrgency): Long {
    return when (urgency) {
        PlayHistorySyncUrgency.SETTLED -> 15_000L
        PlayHistorySyncUrgency.IMMEDIATE -> 0L
    }
}

/** 列表里最近放过的一首，[song] 是它在列表里的那一行。[whole] 为假时放的只是一部分，比如视频的某一P */
data class LastPlayedInList(val song: SongItem, val whole: Boolean = true)

class PlayHistoryRepository private constructor(
    private val app: Context,
    private val roomStore: PlayHistoryRoomStore? = null,
    storageFactory: (Context) -> SecureTokenStorage = ::SecureTokenStorage,
    syncPreferencesFactory: (Context) -> SyncPreferences = ::SyncPreferences
) {
    private var scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val gson = Gson()
    private val file: File by lazy { File(app.filesDir, "play_history.json") }
    @Volatile
    private var roomStorageEnabled = roomStore != null
    @Volatile
    private var initialized = false
    private var initialLoadFailure: Exception? = null
    private val _history = MutableStateFlow(emptyList<PlayedEntry>())
    @Volatile
    private var persistedHistory = _history.value
    @Volatile
    private var baselineTrusted = false
    private var pendingUiChanges = false
    // 播放中的位置已经写进数据库，但还没并回列表；只会属于列表第一首
    @Volatile
    private var checkpointedEntry: PlayedEntry? = null
    @Volatile
    private var snapshotTaken = false
    val historyFlow: StateFlow<List<PlayedEntry>> = _history
    private val storage by lazy { storageFactory(app) }
    private val syncPreferences by lazy { syncPreferencesFactory(app) }
    private var lastBatchSyncTime = 0L
    @VisibleForTesting
    internal fun setLastBatchSyncTimeForTest(timeMillis: Long) {
        lastBatchSyncTime = timeMillis
    }

    private val historyMutex = Mutex()
    private val withheld = WithheldPlays()
    @VisibleForTesting
    internal fun historyMutexForTest(): Mutex = historyMutex

    private var pendingSettledSyncJob: Job? = null
    // 首次访问常在主线程，读取放到后台；写入都在同一把锁内先完成加载再叠加
    private val initialLoad: Job = scope.launch {
        historyMutex.withLock { ensureInitializedLocked() }
    }

    internal suspend fun awaitInitialLoad() = initialLoad.join()

    /** 测试用：换掉后台作用域并返回旧值，旧作用域是否取消由调用方决定 */
    @VisibleForTesting
    internal fun replaceScopeForTest(replacement: CoroutineScope): CoroutineScope {
        val previous = scope
        scope = replacement
        return previous
    }

    /** 冷启动时历史在后台加载，加载完成前 [rememberedPlaybackPosition] 只能返回 0 */
    val isHistoryLoaded: Boolean
        get() = initialized

    suspend fun awaitHistoryLoaded(): Boolean {
        initialLoad.join()
        return initialized
    }

    private suspend fun loadTrustedHistory(): List<PlayedEntry> {
        if (roomStorageEnabled && roomStore != null) {
            val activeRoomStore = roomStore
            // 读取失败不能证明 Room 尚未接管，旧 JSON 可能已经过时或被清理
            val roomEntries = activeRoomStore.readIfRoomPrimary()
            if (roomEntries != null) {
                LegacyJsonCleanupRequests.schedule(app, "play-history-room-load")
                return roomEntries
            }
        }

        val legacyEntries = loadLegacyFromDisk()
        if (roomStorageEnabled && roomStore != null) {
            val activeRoomStore = roomStore
            val imported = runCatching {
                activeRoomStore.importLegacyAndPromote(legacyEntries)
            }.onFailure { error ->
                if (error is CancellationException) throw error
                roomStorageEnabled = false
                NPLogger.e(
                    "PlayHistoryRepo",
                    "Failed to promote legacy history to Room",
                    error
                )
            }.getOrNull()
            if (imported?.status == PlayHistoryRoomImportStatus.SKIPPED_NOT_EQUIVALENT) {
                roomStorageEnabled = false
                NPLogger.w(
                    "PlayHistoryRepo",
                    "Room history mapper is not equivalent; keep legacy JSON"
                )
            } else if (imported?.status == PlayHistoryRoomImportStatus.IMPORTED) {
                LegacyJsonCleanupRequests.schedule(app, "play-history-import")
            }
        }
        return legacyEntries
    }

    private fun loadLegacyFromDisk(): List<PlayedEntry> {
        if (!file.exists()) return emptyList()
        val type = object : TypeToken<List<PlayedEntry>>() {}.type
        return (gson.fromJson<List<PlayedEntry>>(file.readText(), type)
            ?: throw IOException("Play history JSON has no valid list"))
            .sortedByDescending { it.playedAt }
            .distinctBy { it.identityKey() }
    }

    private suspend fun tryLoadHistory(): List<PlayedEntry>? = try {
        loadTrustedHistory().also { initialLoadFailure = null }
    } catch (error: Exception) {
        if (error is CancellationException) throw error
        initialLoadFailure = error
        NPLogger.e("PlayHistoryRepo", "History unavailable; preserving storage for retry", error)
        null
    }

    private suspend fun ensureInitializedLocked(): Boolean {
        if (initialized) {
            foldCheckpointLocked()
            return recoverBaselineLocked()
        }
        val loaded = tryLoadHistory() ?: return false
        _history.value = loaded
        persistedHistory = loaded
        baselineTrusted = true
        pendingUiChanges = false
        initialized = true
        NPLogger.i("PlayHistoryRepo", "History loaded: entries=${loaded.size}, roomEnabled=$roomStorageEnabled")
        return true
    }

    /** 数据库里已经是这个位置，并回列表后，后面的增量写入才有正确的基线 */
    private fun foldCheckpointLocked() {
        val checkpoint = checkpointedEntry ?: return
        val folded = persistedHistory.withCheckpoint(checkpoint)
        persistedHistory = folded
        _history.value = folded
        checkpointedEntry = null
    }

    private fun List<PlayedEntry>.withCheckpoint(checkpoint: PlayedEntry?): List<PlayedEntry> {
        val first = firstOrNull()
        if (checkpoint == null || first == null || first.playedAt >= checkpoint.playedAt) return this
        if (first.identityKey() != checkpoint.identityKey()) return this
        return listOf(checkpoint) + drop(1)
    }

    /** 含播放中还没并回列表的位置；只需要歌曲本身的地方用 [historyFlow] */
    fun historyWithLatestPosition(): List<PlayedEntry> {
        // 先读位置再读列表，两者正好在中间合并时也不会漏掉
        val checkpoint = checkpointedEntry
        return _history.value.withCheckpoint(checkpoint)
    }

    private suspend fun recoverBaselineLocked(): Boolean = try {
        if (!baselineTrusted) {
            // 事务可能已经提交后才通知取消，必须重新读取实际主存再计算增量
            val roomHistory = roomStore?.readIfRoomPrimary()
            val actual = roomHistory ?: loadLegacyFromDisk()
            currentCoroutineContext().ensureActive()
            persistedHistory = actual
            roomStorageEnabled = roomHistory != null
            baselineTrusted = true
        }
        if (!pendingUiChanges) _history.value = persistedHistory
        true
    } catch (error: Exception) {
        if (error is CancellationException) throw error
        initialLoadFailure = error
        NPLogger.e("PlayHistoryRepo", "History authority unavailable; refusing an uncertain baseline", error)
        false
    }

    private fun publishUiHistory(history: List<PlayedEntry>) {
        pendingUiChanges = true
        _history.value = history
    }

    private fun confirmPersistedHistory(history: List<PlayedEntry>) {
        persistedHistory = history
        baselineTrusted = true
        if (_history.value == history) pendingUiChanges = false
    }

    suspend fun awaitInitialized(): Boolean = withContext(Dispatchers.IO) {
        historyMutex.withLock {
            ensureInitializedLocked() && flushPendingWritesLocked()
        }
    }

    fun syncSnapshot(): List<PlayedEntry> {
        if (!initialized || !baselineTrusted) throw IOException("Play history has no trusted snapshot", initialLoadFailure)
        // 先登记再读位置：之后写入的位置会更新同步版本，合并结果就不会盖掉它
        snapshotTaken = true
        val checkpoint = checkpointedEntry
        val current = _history.value
        if (current != persistedHistory || !baselineTrusted) throw IOException("Play history still has uncommitted changes")
        return current.withCheckpoint(checkpoint)
    }

    private suspend fun flushPendingWritesLocked(): Boolean = try {
        persistSnapshotChecked(_history.value)
        true
    } catch (error: Exception) {
        if (error is CancellationException) throw error
        NPLogger.e("PlayHistoryRepo", "History changes remain pending until persistence recovers", error)
        false
    }

    private suspend fun persistSnapshot(next: List<PlayedEntry>) {
        try {
            persistSnapshotChecked(next)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            NPLogger.e("PlayHistoryRepo", "Failed to persist play history", error)
        }
    }

    private suspend fun persistSnapshotChecked(next: List<PlayedEntry>) {
        currentCoroutineContext().ensureActive()
        if (!initialized || !baselineTrusted) throw IOException("Cannot write unknown play history", initialLoadFailure)
        if (next == persistedHistory) {
            confirmPersistedHistory(next)
            return
        }
        baselineTrusted = false
        if (roomStorageEnabled && roomStore != null) {
            val activeRoomStore = roomStore
            try {
                activeRoomStore.writeIncremental(previous = persistedHistory, next = next)
                confirmPersistedHistory(next)
                return
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                roomStorageEnabled = false
                NPLogger.e(
                    "PlayHistoryRepo",
                    "Failed to write Room history; falling back to legacy JSON",
                    error
                )
            }
        }

        currentCoroutineContext().ensureActive()
        val snapshot = gson.toJson(next)
        if (roomStore == null) file.writeTextAtomically(snapshot)
        else roomStore.commitLegacyFallback { file.writeTextAtomically(snapshot) }
        confirmPersistedHistory(next)
    }

    private fun markSyncMutation() {
        runCatching {
            storage.markSyncMutation()
        }.onFailure { error ->
            NPLogger.e("PlayHistoryRepo", "Failed to mark sync mutation", error)
        }
    }

    private fun triggerSyncIfNeeded(
        urgency: PlayHistorySyncUrgency = PlayHistorySyncUrgency.IMMEDIATE,
        markMutation: Boolean = true
    ) {
        if (markMutation) {
            markSyncMutation()
        }
        try {
            val mode = syncPreferences.getUpdateMode(storage.getLegacyPlayHistoryUpdateModeName())
            val now = System.currentTimeMillis()
            when (mode) {
                PlayHistoryUpdateMode.IMMEDIATE -> triggerAutoSync(urgency)
                else -> {
                    if (now - lastBatchSyncTime >= mode.intervalMillis) {
                        lastBatchSyncTime = now
                        triggerAutoSync(urgency)
                    }
                }
            }
        } catch (error: Exception) {
            NPLogger.w("PlayHistoryRepo", "Failed to decide whether play history should sync", error)
        }
    }

    private fun triggerAutoSync(urgency: PlayHistorySyncUrgency) {
        val delayMs = playHistoryAutoSyncDelayMillis(urgency)
        if (delayMs > 0L) {
            pendingSettledSyncJob?.cancel()
            pendingSettledSyncJob = scope.launch {
                delay(delayMs.milliseconds)
                triggerAutoSyncNow()
            }
            return
        }
        pendingSettledSyncJob?.cancel()
        pendingSettledSyncJob = null
        triggerAutoSyncNow()
    }

    private fun triggerAutoSyncNow() {
        try {
            if (!storage.isAutoSyncEnabled()) {
                NPLogger.d("PlayHistoryRepo", "Auto sync is disabled, skipping sync")
            }
            GitHubSyncWorker.scheduleDelayedSync(app, triggerByUserAction = false)
            WebDavSyncWorker.scheduleDelayedSync(app, triggerByUserAction = false)
            NPLogger.d("PlayHistoryRepo", "Sync scheduled after play history change")
        } catch (e: Exception) {
            NPLogger.e("PlayHistoryRepo", "Failed to trigger sync", e)
        }
    }

    private fun launchHistoryMutation(block: suspend () -> Unit) {
        scope.launch {
            try {
                block()
            } catch (error: SyncStorageUnavailableException) {
                NPLogger.w("PlayHistoryRepo", "Secure sync storage unavailable; local history and sync metadata retained", error)
            }
        }
    }

    /**
     * 这一首不进最近播放，直到 [record] 记下它。记播放位置时也不会替它补一条，或者把旧的那条顶到最前
     *
     * 返回这一次播放的编号，准许记下时交给 [record]
     */
    fun withhold(shown: SongItem): Long = withheld.add(SongLabels.original(shown).identityKey())

    /** [withheldPlay] 是 [withhold] 给的编号。它可能来得很晚，同一首歌后来又放过的话，不能把那一次的结果盖掉 */
    fun record(shown: SongItem, now: Long = System.currentTimeMillis(), withheldPlay: Long? = null) {
        val song = SongLabels.original(shown)
        val reachedMs = withheld.release(song.identityKey(), withheldPlay)
        launchHistoryMutation {
            historyMutex.withLock {
                if (!ensureInitializedLocked()) return@withLock
                NPLogger.d("PlayHistoryRepo", "record() called: songId=${song.id}, name=${song.name}")
                val current = _history.value
                NPLogger.d("PlayHistoryRepo", "Current history size: ${current.size}")

                val songIdentityKey = song.identityKey()
                val existingIndex = current.indexOfFirst { it.identityKey() == songIdentityKey }
                // 模组放行得晚，那次播放算在开始放的时候，不能顶到后来放的歌前面
                val playedAt = song.timeOutlivingDeletion(if (withheldPlay == null) current.timeForNewPlay(now) else now)
                val latestEntry = if (existingIndex >= 0) {
                    NPLogger.d("PlayHistoryRepo", "Updating existing entry at index $existingIndex")
                    val before = current[existingIndex]
                    before.mergeSongMetadata(song, playedAt = if (withheldPlay == null) playedAt else maxOf(before.playedAt, playedAt))
                } else {
                    NPLogger.d("PlayHistoryRepo", "Creating new entry")
                    song.toPlayedEntry(playedAt).copy(
                        resumePositionMs = reachedMs,
                        youtubeContentLabel = song.newPlayLabel(current)
                    )
                }

                val updated = buildList {
                    add(latestEntry)
                    current.forEachIndexed { index, entry ->
                        if (index != existingIndex) {
                            add(entry)
                        }
                    }
                }
                    .sortedByDescending { it.playedAt }
                    .distinctBy { it.identityKey() }

                markSyncMutation()
                NPLogger.d("PlayHistoryRepo", "Updated history size: ${updated.size}, latest: ${updated.firstOrNull()?.name}")
                publishUiHistory(updated)
                persistSnapshot(updated)

                if (!LocalSongSupport.isLocalSong(song.album, song.mediaUri, song.albumId, app)) {
                    storage.removeRecentPlayDeletion(song.identityKey())
                }
                triggerSyncIfNeeded(
                    urgency = PlayHistorySyncUrgency.SETTLED,
                    markMutation = false
                )
            }
        }
    }

    fun rememberedPlaybackPosition(song: SongItem): Long {
        val songIdentityKey = song.identityKey()
        return historyWithLatestPosition()
            .firstOrNull { it.identityKey() == songIdentityKey }
            ?.resumePositionMs
            ?.coerceAtLeast(0L)
            ?: 0L
    }

    /** 要查一整个列表时用：历史只看一遍，查完的位置留在返回的函数里 */
    fun rememberedPlaybackPositions(): (SongItem) -> Long {
        val positions = historyWithLatestPosition().filter { it.resumePositionMs > 0L }
            .associate { it.identityKey() to it.resumePositionMs }
        return { song -> positions[song.identityKey()] ?: 0L }
    }

    /**
     * 这组歌里最近放过的一首；同一首歌出现几次时给第一次出现的。
     *
     * 历史里的一条和列表里的一行 [rowKey] 相同就算同一行，得到 null 或者没给时要完全是同一首。
     *
     * 列表还没加载完时，[toCome] 说历史里的一首是不是也属于这个列表。最近放的那首还没加载出来时返回 null，不拿更早的顶替
     */
    fun lastPlayedAmong(
        songs: List<SongItem>,
        rowKey: ((SongItem) -> Any?)? = null,
        toCome: ((SongItem) -> Boolean)? = null
    ): LastPlayedInList? {
        val rows = HashMap<Any, SongItem>()
        songs.forEach { rows.putIfAbsent(rowKey?.invoke(it) ?: it.identityKey(), it) }
        fun rowOf(entry: PlayedEntry) = rows[rowKey?.invoke(entry.toSongItem()) ?: entry.identityKey()]
        val last = historyWithLatestPosition()
            .filter { it.playedAt > 0L && (rowOf(it) != null || toCome?.invoke(it.toSongItem()) == true) }
            .maxByOrNull { it.playedAt } ?: return null
        return rowOf(last)?.let { row -> LastPlayedInList(row, whole = row.identityKey() == last.identityKey()) }
    }

    fun updateRememberedPlaybackPosition(
        shown: SongItem,
        positionMs: Long,
        now: Long = System.currentTimeMillis()
    ) {
        val song = SongLabels.original(shown)
        launchHistoryMutation {
            historyMutex.withLock {
                writeRememberedPositionLocked(song, positionMs.coerceAtLeast(0L), now)
            }
        }
    }

    /**
     * 长音频播放中每隔十几秒记一次位置，只改这首歌那一行，不重排、不发布整份历史。
     * 暂停、切歌和停止走 [updateRememberedPlaybackPosition]，这里条件不满足时也退回它。
     */
    fun checkpointRememberedPlaybackPosition(
        shown: SongItem,
        positionMs: Long,
        now: Long = System.currentTimeMillis()
    ) {
        val song = SongLabels.original(shown)
        val normalizedPositionMs = positionMs.coerceAtLeast(0L)
        launchHistoryMutation {
            historyMutex.withLock {
                if (!checkpointPositionLocked(song, normalizedPositionMs, now)) {
                    writeRememberedPositionLocked(song, normalizedPositionMs, now)
                }
            }
        }
    }

    private suspend fun checkpointPositionLocked(song: SongItem, positionMs: Long, now: Long): Boolean {
        val store = roomStore?.takeIf { roomStorageEnabled } ?: return false
        if (!baselineTrusted || _history.value != persistedHistory) return false
        // 模组还没准许记下的歌只能更新位置，播放时间不能动
        if (song.identityKey() in withheld) return false
        val listed = checkpointedEntry ?: _history.value.firstOrNull() ?: return false
        // 排在最前且歌曲资料没变，这一轮才只有位置和时间不同，列表顺序也不会变
        if (listed.identityKey() != song.identityKey() || listed.mergeSongMetadata(song) != listed) return false
        val playedAt = listOf(listed).timeForNewPlay(now)
        if (listed.playedAt >= playedAt || listed.resumePositionMs == positionMs) return false
        val updated = listed.copy(resumePositionMs = positionMs, playedAt = playedAt)
        if (!saveCheckpointRow(store, updated)) return false
        checkpointedEntry = updated
        if (snapshotTaken) {
            snapshotTaken = false
            markSyncMutation()
        }
        triggerSyncIfNeeded(urgency = PlayHistorySyncUrgency.SETTLED, markMutation = false)
        return true
    }

    private suspend fun saveCheckpointRow(store: PlayHistoryRoomStore, entry: PlayedEntry): Boolean {
        var saved = false
        try {
            saved = store.saveResumePosition(entry)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            NPLogger.e("PlayHistoryRepo", "Failed to checkpoint the playback position", error)
        } finally {
            // 行不在或结果不明，下一次写入必须先重读数据库
            if (!saved) baselineTrusted = false
        }
        return saved
    }

    private suspend fun writeRememberedPositionLocked(song: SongItem, normalizedPositionMs: Long, now: Long) {
        if (!ensureInitializedLocked()) return
        val current = _history.value
        val songIdentityKey = song.identityKey()
        val existingIndex = current.indexOfFirst { it.identityKey() == songIdentityKey }
        val existingEntry = current.getOrNull(existingIndex)
        // 来晚了的旧进度不要；那一条的时间比现在还晚时分不出先后，照样记下
        if (existingEntry != null && existingEntry.playedAt > now && !existingEntry.playedAt.isAheadOfClock()) {
            return
        }
        val isWithheld = songIdentityKey in withheld
        if (existingEntry == null && isWithheld) withheld.keep(songIdentityKey, normalizedPositionMs)
        if (existingEntry == null && (normalizedPositionMs == 0L || isWithheld)) {
            return
        }
        if (existingEntry?.resumePositionMs == normalizedPositionMs) {
            return
        }

        // 时间也要往后走，和已经同步的那条一样的话，合并会留下位置更大的，往回拖的进度就丢了
        val playedAt = existingEntry?.playedAt?.takeIf { isWithheld }
            ?: song.timeOutlivingDeletion(current.timeForNewPlay(now))
        val latestEntry = existingEntry?.mergeSongMetadata(song, playedAt = playedAt)
            ?.copy(resumePositionMs = normalizedPositionMs)
            ?: song.toPlayedEntry(playedAt).copy(
                resumePositionMs = normalizedPositionMs,
                youtubeContentLabel = song.newPlayLabel(current)
            )
        val updated = buildList {
            add(latestEntry)
            current.forEachIndexed { index, entry ->
                if (index != existingIndex) {
                    add(entry)
                }
            }
        }
            .sortedByDescending { it.playedAt }
            .distinctBy { it.identityKey() }

        markSyncMutation()
        publishUiHistory(updated)
        persistSnapshot(updated)
        if (!LocalSongSupport.isLocalSong(song.album, song.mediaUri, song.albumId, app)) {
            storage.removeRecentPlayDeletion(song.identityKey())
        }
        triggerSyncIfNeeded(
            urgency = PlayHistorySyncUrgency.SETTLED,
            markMutation = false
        )
    }

    fun updateSongMetadata(originalSong: SongItem, updatedSong: SongItem, triggerSync: Boolean = true) =
        updateSongsMetadata(listOf(originalSong to updatedSong), triggerSync)

    /** 每一对是改之前和改之后的样子；整批只落盘一次 */
    fun updateSongsMetadata(updates: List<Pair<SongItem, SongItem>>, triggerSync: Boolean = true) {
        val edited = updates.map { (originalSong, updatedSong) -> originalSong to SongLabels.original(updatedSong) }
        launchHistoryMutation {
            historyMutex.withLock {
                if (!ensureInitializedLocked()) return@withLock
                NPLogger.d("PlayHistoryRepo", "updateSongsMetadata() called: songIds=${edited.map { it.first.id }}")
                val lyricEdits = edited.map { it.second }
                    .filter { it.lyricSyncEdited != null && it.lyricSyncRevision > 0L }
                    .mapNotNull { SyncSong.fromSongItemOrNull(it, app) }
                if (lyricEdits.isNotEmpty()) storage.recordLyricOverrides(lyricEdits)

                val current = _history.value
                val changes = edited.associate { (originalSong, updatedSong) -> originalSong.identityKey() to updatedSong }
                val merged = current.map { entry -> changes[entry.identityKey()]?.let { entry.withEditOf(it) } ?: entry }
                if (merged == current) return@withLock
                val updated = merged.sortedByDescending { it.playedAt }.distinctBy { it.identityKey() }

                publishUiHistory(updated)
                persistSnapshot(updated)
                if (triggerSync) {
                    triggerSyncIfNeeded(PlayHistorySyncUrgency.SETTLED)
                }
            }
        }
    }

    fun clear() {
        launchHistoryMutation {
            historyMutex.withLock {
                if (!ensureInitializedLocked()) return@withLock
                val current = _history.value
                if (current.isEmpty()) {
                    return@withLock
                }

                val deletedAt = current.timeToDelete(System.currentTimeMillis())
                val deviceId = storage.getOrCreateDeviceId()
                val deletions = current
                    .filterNot { LocalSongSupport.isLocalSong(it.album, it.mediaUri, it.albumId, app) }
                    .map { it.toRecentPlayDeletion(deletedAt, deviceId) }
                if (deletions.isNotEmpty()) {
                    storage.addRecentPlayDeletions(deletions)
                } else {
                    markSyncMutation()
                }

                publishUiHistory(emptyList())
                persistSnapshot(emptyList())
                triggerSyncIfNeeded(markMutation = false)
            }
        }
    }

    fun removeSongs(songs: List<SongItem>) {
        if (songs.isEmpty()) {
            return
        }

        launchHistoryMutation {
            historyMutex.withLock {
                if (!ensureInitializedLocked()) return@withLock
                val current = _history.value
                val removalKeys = songs.map { it.identityKey() }.toSet()
                val removedEntries = current.filter { it.identityKey() in removalKeys }
                if (removedEntries.isEmpty()) {
                    return@withLock
                }

                val deletedAt = removedEntries.timeToDelete(System.currentTimeMillis())
                val deviceId = storage.getOrCreateDeviceId()
                val deletions = removedEntries
                    .filterNot { LocalSongSupport.isLocalSong(it.album, it.mediaUri, it.albumId, app) }
                    .map { it.toRecentPlayDeletion(deletedAt, deviceId) }
                if (deletions.isNotEmpty()) {
                    storage.addRecentPlayDeletions(deletions)
                } else {
                    markSyncMutation()
                }

                val updated = current.filterNot { it.identityKey() in removalKeys }
                publishUiHistory(updated)
                persistSnapshot(updated)
                triggerSyncIfNeeded(markMutation = false)
            }
        }
    }

    suspend fun updateHistory(entries: List<PlayedEntry>) {
        historyMutex.withLock {
            if (!ensureInitializedLocked()) throw IOException("Cannot replace unknown play history", initialLoadFailure)
            NPLogger.d("PlayHistoryRepo", "updateHistory() called: entries=${entries.size}")
            val normalized = entries
                .sortedByDescending { it.playedAt }
                .distinctBy { it.identityKey() }
                .withKnownYouTubeLabels(_history.value)
            NPLogger.d("PlayHistoryRepo", "updateHistory() setting history to ${normalized.size} entries, latest: ${normalized.firstOrNull()?.name}")
            publishUiHistory(normalized)
            persistSnapshot(normalized)
        }
    }

    internal suspend fun mergeRestoredHistory(entries: List<PlayedEntry>) = withContext(Dispatchers.IO) {
        historyMutex.withLock {
            if (!ensureInitializedLocked()) throw IOException("Cannot restore unknown play history", initialLoadFailure)
            val restored = entries.restoreInto(_history.value, storage.getRecentPlayDeletions())
            // 备份恢复必须确认主存提交，不能沿用播放记账的暂存容错
            persistSnapshotChecked(restored.history)
            currentCoroutineContext().ensureActive()
            _history.value = restored.history
            pendingUiChanges = false
            forgetOutlivedDeletions(restored.outlived)
        }
    }

    /** 历史存好了再清。清不掉也不要紧，留下的记录比恢复后的时间旧，下次同步会丢掉，不用让整次恢复失败 */
    private fun forgetOutlivedDeletions(outlived: Set<SyncRecentPlayDeletion>) {
        if (outlived.isEmpty()) return
        try {
            storage.removeRecentPlayDeletions(outlived)
        } catch (error: Exception) {
            NPLogger.w("PlayHistoryRepo", "Outlived history deletions remain until the next sync", error)
        }
    }

    suspend fun updateHistoryIfUnchanged(
        entries: List<PlayedEntry>,
        expectedMutationVersion: Long
    ): Boolean {
        return historyMutex.withLock {
            if (!ensureInitializedLocked()) return@withLock false
            if (storage.getSyncMutationVersion() != expectedMutationVersion) {
                return@withLock false
            }
            val normalized = entries
                .sortedByDescending { it.playedAt }
                .distinctBy { it.identityKey() }
                .withKnownYouTubeLabels(_history.value)
            persistSnapshotChecked(normalized)
            currentCoroutineContext().ensureActive()
            _history.value = normalized
            pendingUiChanges = false
            true
        }
    }

    /** 删除记录读不出来也照样记下这次播放，时间就不调了 */
    private fun SongItem.timeOutlivingDeletion(playedAt: Long): Long = try {
        toPlayedEntry(playedAt).timeOutliving(storage.getRecentPlayDeletions())
    } catch (error: Exception) {
        NPLogger.w("PlayHistoryRepo", "History deletions unreadable, keeping the play time", error)
        playedAt
    }

    private fun SongItem.identityKey(): SongIdentity {
        return SongIdentity(id, album, localFilePath ?: mediaUri)
    }

    /** [edited] 可能是同一首歌的另一份，在线的和下载的各占一行。那时只换上新的歌名、封面和歌词，这一行仍指着自己的那一份 */
    private fun PlayedEntry.withEditOf(edited: SongItem): PlayedEntry {
        val own = toSongItem()
        if (!own.sameIdentityAs(edited) || own.samePlaybackSourceAs(edited)) return mergeSongMetadata(edited)
        return mergeSongMetadata(own.withInfoFrom(edited)).copy(mediaUri = mediaUri)
    }

    private fun PlayedEntry.mergeSongMetadata(song: SongItem, playedAt: Long = this.playedAt): PlayedEntry {
        val currentReference = LocalSongSupport.validExplicitLocalSourceReference(
            localFilePath, mediaUri, explicitLocalSourceReference
        )
        val selectedReference = LocalSongSupport.validExplicitLocalSourceReference(song)
            ?: currentReference?.takeIf { it == preferredLocalMediaReference(song.localFilePath, song.mediaUri) }
        return copy(
            name = song.name,
            subtitle = song.subtitle ?: subtitle,
            artist = song.artist,
            album = song.album,
            albumId = song.albumId,
            durationMs = song.durationMs,
            coverUrl = song.coverUrl,
            mediaUri = song.mediaUri,
            matchedLyric = song.matchedLyric,
            matchedTranslatedLyric = song.matchedTranslatedLyric,
            matchedRomanizedLyric = song.matchedRomanizedLyric,
            originalRomanizedLyric = song.originalRomanizedLyric,
            matchedLyricSource = song.matchedLyricSource,
            matchedSongId = song.matchedSongId,
            userLyricOffsetMs = song.userLyricOffsetMs,
            lyricSyncRevision = song.lyricSyncRevision,
            lyricSyncEdited = song.lyricSyncEdited,
            customCoverUrl = song.customCoverUrl,
            customName = song.customName,
            customArtist = song.customArtist,
            originalName = song.originalName,
            originalArtist = song.originalArtist,
            originalCoverUrl = song.originalCoverUrl,
            originalLyric = song.originalLyric,
            originalTranslatedLyric = song.originalTranslatedLyric,
            localFileName = song.localFileName,
            localFilePath = song.localFilePath,
            channelId = song.channelId,
            audioId = song.audioId,
            subAudioId = song.subAudioId,
            sourceStableKey = song.sourceStableKey,
            explicitLocalSourceReference = selectedReference,
            playedAt = playedAt,
            youtubeContentLabel = song.youtubeContentLabel ?: youtubeContentLabel,
            modInfo = song.modInfo ?: modInfo
        )
    }

    private fun PlayedEntry.toRecentPlayDeletion(
        deletedAt: Long,
        deviceId: String
    ): SyncRecentPlayDeletion {
        return SyncRecentPlayDeletion(
            songId = id,
            album = album,
            mediaUri = LocalSongSupport.sanitizeMediaUriForSync(localFilePath ?: mediaUri),
            deletedAt = deletedAt,
            deviceId = deviceId
        )
    }

    companion object {
        @SuppressLint("StaticFieldLeak")
        @Volatile
        private var INSTANCE: PlayHistoryRepository? = null

        @VisibleForTesting
        internal fun createForTest(
            context: Context,
            roomStore: PlayHistoryRoomStore? = null,
            storageFactory: (Context) -> SecureTokenStorage = ::SecureTokenStorage,
            syncPreferencesFactory: (Context) -> SyncPreferences = ::SyncPreferences
        ): PlayHistoryRepository = PlayHistoryRepository(context, roomStore, storageFactory, syncPreferencesFactory)

        fun getInstance(context: Context): PlayHistoryRepository {
            return INSTANCE ?: synchronized(this) {
                val appContext = context.applicationContext
                INSTANCE ?: PlayHistoryRepository(
                    app = appContext,
                    roomStore = PlayHistoryRoomStore(
                        database = NeriUserDataDatabase.getInstance(appContext)
                    )
                ).also { INSTANCE = it }
            }
        }
    }
}
