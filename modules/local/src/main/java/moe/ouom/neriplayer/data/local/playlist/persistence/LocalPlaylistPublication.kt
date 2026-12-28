package moe.ouom.neriplayer.data.local.playlist.persistence

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.logging.logFailure
import moe.ouom.neriplayer.data.local.database.store.LocalPlaylistRoomStore
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistStateStore
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistStorage
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistSyncMutation
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistSyncMutationStore
import moe.ouom.neriplayer.data.local.playlist.favorites.ServerFavoriteRecords
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.local.playlist.system.LocalFilesPlaylist
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.playlist.history.LocalPlaylistHistoryAction
import moe.ouom.neriplayer.data.playlist.history.LocalPlaylistHistoryHint
import moe.ouom.neriplayer.data.playlist.history.LocalPlaylistHistoryRecorder

internal class LocalPlaylistPublication(
    private val context: Context,
    private val state: LocalPlaylistStateStore,
    private val writePolicy: LocalPlaylistWritePolicy,
    private val normalization: LocalPlaylistNormalization,
    private val storage: LocalPlaylistStorage,
    private val legacyStorage: LocalPlaylistLegacyStorage,
    private val roomStore: LocalPlaylistRoomStore?,
    lazySyncMutationStore: Lazy<LocalPlaylistSyncMutationStore>,
    private val outbox: LocalPlaylistOutbox,
    private val autoSyncEnabled: Boolean,
    private val history: LocalPlaylistHistoryRecorder?,
    private val serverFavorites: ServerFavoriteRecords?
) {
    private val syncMutationStore by lazySyncMutationStore

    suspend fun publishLocked(
        playlists: List<LocalPlaylist>,
        triggerSync: Boolean = true,
        syncMutation: LocalPlaylistSyncMutation = LocalPlaylistSyncMutation(),
        markLocalMutation: Boolean = triggerSync
    ) {
        val versioned = if (markLocalMutation) keepSeenVersions(playlists) else playlists
        val normalized = normalization.normalizePlaylistOrder(versioned)
        val stateChanged = normalized != state.playlists.value
        if (markLocalMutation) {
            // 先确认用户意图，让已经捕获的同步结果在墓碑确认失败时也失效
            syncMutationStore.markSyncMutation()
        }
        if (!stateChanged && syncMutation.isEmpty) {
            if (triggerSync && autoSyncEnabled) {
                outbox.scheduleAutoSync()
            }
            return
        }

        val nextDomainDigest = LocalPlaylistRoomStore.domainDigest(normalized)
        val legacyPrimaryText = if (!writePolicy.roomStorageEnabled) {
            storage.readPrimary()
        } else {
            null
        }
        val roomWasEnabledBeforeOutbox = writePolicy.roomStorageEnabled
        val pendingOutbox = try {
            val prepared = outbox.preparePendingSyncMutationUpdate(
                currentDomainDigest = { LocalPlaylistRoomStore.domainDigest(state.playlists.value) },
                legacyPrimaryText = legacyPrimaryText,
                nextDomainDigest = nextDomainDigest,
                syncMutation = syncMutation
            )
            if (prepared != null || !syncMutation.isEmpty) {
                outbox.writePendingSyncMutation(prepared)
            }
            prepared
        } catch (error: Exception) {
            if (roomWasEnabledBeforeOutbox) writePolicy.resumeRoomStorage()
            throw error
        }
        var committedToRoom = false
        var roomFallbackRequired = roomWasEnabledBeforeOutbox && !writePolicy.roomStorageEnabled
        if (stateChanged && writePolicy.roomStorageEnabled && roomStore != null) {
            val activeRoomStore = roomStore
            runCatching {
                activeRoomStore.writeIncremental(
                    previous = state.playlists.value,
                    next = normalized,
                    sourceDigest = nextDomainDigest
                )
            }.onSuccess {
                committedToRoom = true
            }.onFailure { error ->
                if (error is CancellationException) {
                    outbox.invalidatePendingSyncMutationBaseline(error)
                    throw error
                }
                roomFallbackRequired = true
                writePolicy.disableRoomStorage()
                NPLogger.e(
                    "LocalPlaylistRepo",
                    "Room playlist commit failed; falling back to legacy JSON",
                    error
                )
            }
        }
        if (stateChanged && !committedToRoom) {
            persistLegacyPlaylistFallback(normalized, nextDomainDigest, roomFallbackRequired)
        }
        if (stateChanged) {
            val previous = state.playlists.value
            val hint = currentCoroutineContext()[LocalPlaylistHistoryHint]
            runCatching {
                serverFavorites?.record(previous, normalized, byUser = markLocalMutation && hint?.fromSync != true &&
                    hint?.action != LocalPlaylistHistoryAction.IMPORT_BACKUP)
            }.logFailure("LocalPlaylistRepo") { "Could not note the favorite change for the server sync" }
            state.publishPlaylists(normalized)
            // 记录本机操作和云同步合并；元数据自动补全这类后台整理不进记录
            logPublishedPlaylists(previous, normalized, committedToRoom, markLocalMutation, hint)
            if (markLocalMutation || hint?.fromSync == true) {
                history?.record(
                    before = previous,
                    after = normalized,
                    hint = hint,
                    displayName = { historyDisplayName(context, it) }
                )
            }
        }
        if (pendingOutbox != null) {
            val settled = runCatching {
                outbox.settlePendingSyncMutation(pendingOutbox, triggerSync)
            }.onFailure { error ->
                if (error is CancellationException) throw error
                state.setSyncMutationPending(true)
                NPLogger.e(
                    "LocalPlaylistRepo",
                    "Playlist saved; sync mutation will be retried",
                    error
                )
            }.isSuccess
            if (!settled) return
        } else if (triggerSync && autoSyncEnabled) {
            outbox.scheduleAutoSync()
        }
    }

    // 时钟落后时编辑过的歌单不能退回见过的版本之前，否则早先的删除记录会再次生效
    private fun keepSeenVersions(playlists: List<LocalPlaylist>): List<LocalPlaylist> {
        val seen = state.playlists.value.associate { it.id to it.modifiedAt }
        return playlists.map { playlist ->
            val version = seen[playlist.id] ?: return@map playlist
            if (version > playlist.modifiedAt) playlist.copy(modifiedAt = version) else playlist
        }
    }

    private suspend fun persistLegacyPlaylistFallback(
        playlists: List<LocalPlaylist>,
        domainDigest: String,
        roomFallbackRequired: Boolean
    ) {
        try {
            if (roomFallbackRequired) {
                requireNotNull(roomStore).commitLegacyFallback(domainDigest) { legacyStorage.persistToDisk(playlists) }
            } else {
                legacyStorage.persistToDisk(playlists)
            }
        } catch (error: Exception) {
            // 主存切换未提交时 Room 仍是权威来源，重试必须再次确认切换
            if (roomFallbackRequired) writePolicy.resumeRoomStorage()
            outbox.invalidatePendingSyncMutationBaseline(error)
            throw error
        }
    }
}

/** 歌单的增删改都从这里落盘，只列出条数或名字变了的歌单，整理元数据这类内容更新只留一行概况 */
private fun logPublishedPlaylists(
    previous: List<LocalPlaylist>,
    current: List<LocalPlaylist>,
    committedToRoom: Boolean,
    localEdit: Boolean,
    hint: LocalPlaylistHistoryHint?
) {
    val before = previous.associateBy { it.id }
    val currentIds = current.mapTo(HashSet()) { it.id }
    val changes = current.mapNotNull { playlist ->
        val old = before[playlist.id] ?: return@mapNotNull "created ${playlist.id}(${playlist.songs.size})"
        when {
            old.songs.size != playlist.songs.size -> "${playlist.id}(${old.songs.size}->${playlist.songs.size})"
            old.name != playlist.name -> "renamed ${playlist.id}"
            else -> null
        }
    } + previous.filterNot { it.id in currentIds }.map { "deleted ${it.id}(${it.songs.size})" }
    val summary = "Playlists saved: storage=${if (committedToRoom) "room" else "json"}, localEdit=$localEdit, " +
        "fromSync=${hint?.fromSync == true}, action=${hint?.action}, total=${current.size}, changed=${changes.size}" +
        changes.take(MAX_LOGGED_PLAYLIST_CHANGES).joinToString(prefix = " [", postfix = "]")
    if (changes.isEmpty()) NPLogger.d("LocalPlaylistRepo", summary) else NPLogger.i("LocalPlaylistRepo", summary)
}

private const val MAX_LOGGED_PLAYLIST_CHANGES = 8

/** 系统歌单在记录里用当前语言的名字，切换语言后旧记录仍显示存储时的名字 */
internal fun historyDisplayName(context: Context, playlist: LocalPlaylist): String = when {
    FavoritesPlaylist.isSystemPlaylist(playlist, context) -> context.getString(CoreCommonR.string.favorite_my_music)
    LocalFilesPlaylist.isSystemPlaylist(playlist, context) -> context.getString(CoreCommonR.string.local_files)
    else -> playlist.name
}
