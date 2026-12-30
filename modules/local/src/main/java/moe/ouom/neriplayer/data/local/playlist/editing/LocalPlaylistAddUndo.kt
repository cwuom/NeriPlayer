package moe.ouom.neriplayer.data.local.playlist.editing

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistStateStore
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistSyncMutation
import moe.ouom.neriplayer.data.local.playlist.persistence.LocalPlaylistBootstrap
import moe.ouom.neriplayer.data.local.playlist.persistence.LocalPlaylistPublication
import moe.ouom.neriplayer.data.local.playlist.system.SystemLocalPlaylists
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.DISPLAY_ORDER_SONG_ORDER_VERSION
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.sync.model.SyncCausalToken

/**
 * 撤销一次加歌。每次加歌都会给歌曲写上新的成员标识，这里只认那一次的标识，
 * 后来又加进去的歌、别的设备加的歌都留着
 */
internal class LocalPlaylistAddUndo(
    private val context: Context,
    private val state: LocalPlaylistStateStore,
    private val bootstrap: LocalPlaylistBootstrap,
    private val publication: LocalPlaylistPublication,
    private val membership: LocalPlaylistMembership
) {
    /** 返回歌单里有没有少掉歌；全都另有别处也加过时一首都不会少 */
    suspend fun undoAddedSongs(playlistId: Long, added: List<SongItem>): Boolean = undo(playlistId, marksOf(added), created = null)

    /** 从操作记录撤销；旧记录没存标识，由 [unmarked] 挑出能确认是那一次加的歌 */
    suspend fun undoRecordedSongs(playlistId: Long, marks: Set<SyncCausalToken>, unmarked: (SongItem) -> Boolean): Boolean =
        undo(playlistId, marks, created = null, unmarked)

    /** 新建的歌单里只有那一次加的歌时连歌单一起删掉，之后又动过的只拿掉那一次加的歌 */
    suspend fun undoCreatedPlaylist(created: LocalPlaylist): Boolean = undo(created.id, marksOf(created.songs), created)

    private fun marksOf(added: List<SongItem>): Set<SyncCausalToken> =
        added.flatMapTo(HashSet()) { it.syncMembershipTokens.orEmpty() }

    private suspend fun undo(
        playlistId: Long,
        marks: Set<SyncCausalToken>,
        created: LocalPlaylist?,
        unmarked: (SongItem) -> Boolean = { false }
    ): Boolean =
        withContext(Dispatchers.IO) {
            bootstrap.commitPlaylistMutation {
                val playlist = state.playlists.value.firstOrNull { it.id == playlistId }
                playlist != null && undoLocked(playlist, splitAddedSongs(playlist.songs, marks, unmarked), created)
            }
        }

    private suspend fun undoLocked(playlist: LocalPlaylist, split: AddedSongSplit, created: LocalPlaylist?): Boolean {
        val now = System.currentTimeMillis().coerceAtLeast(1L)
        if (created != null && split.kept.isEmpty() && isStillAsCreated(playlist, created)) {
            deletePlaylist(playlist, now)
            return true
        }
        return split.taken.isNotEmpty() && takeOut(playlist, split, now)
    }

    private suspend fun deletePlaylist(playlist: LocalPlaylist, now: Long) = publication.publishLocked(
        playlists = state.playlists.value.filterNot { it.id == playlist.id },
        syncMutation = playlistDeletionMutation(listOf(playlist), now)
    )

    /** 返回歌单里有没有少掉歌；都另有别处也加过时只去掉标识，歌还在 */
    private suspend fun takeOut(playlist: LocalPlaylist, split: AddedSongSplit, now: Long): Boolean {
        val remaining = playlist.copy(
            songs = split.kept.toMutableList(),
            modifiedAt = now,
            songOrderVersion = DISPLAY_ORDER_SONG_ORDER_VERSION
        )
        publication.publishLocked(
            playlists = state.playlists.value.map { if (it.id == playlist.id) remaining else it },
            syncMutation = membership.buildPlaylistSongDeletionMutation(playlist.id, split.taken, now)
        )
        return split.kept.size < playlist.songs.size
    }

    /** 改过名字或封面的歌单已经是用户自己的了，不能跟着撤销消失 */
    private fun isStillAsCreated(playlist: LocalPlaylist, created: LocalPlaylist): Boolean =
        playlist.name == created.name && playlist.customCoverUrl == created.customCoverUrl &&
            !SystemLocalPlaylists.isSystemPlaylist(playlist, context)
}

/** @param taken 要拿掉的部分，只带那一次加歌的标识，同步时别的设备加的不会被一起删掉 */
internal class AddedSongSplit(val kept: List<SongItem>, val taken: List<SongItem>)

/** 同一首歌还有别的标识时，说明别处也加过它，歌留下，只去掉 [marks] 里的标识 */
internal fun splitAddedSongs(
    songs: List<SongItem>,
    marks: Set<SyncCausalToken>,
    unmarked: (SongItem) -> Boolean = { false }
): AddedSongSplit {
    val taken = ArrayList<SongItem>()
    val kept = songs.mapNotNull { song ->
        val (mine, others) = song.syncMembershipTokens.orEmpty().partition { it in marks }
        if (mine.isEmpty() && !unmarked(song)) return@mapNotNull song
        if (mine.isEmpty()) {
            taken += song
            return@mapNotNull null
        }
        taken += song.copy(syncMembershipTokens = mine)
        song.copy(syncMembershipTokens = others).takeIf { others.isNotEmpty() }
    }
    return AddedSongSplit(kept, taken)
}

/** 重放待提交事务时不能把删除时间推到其他设备后来的编辑之后 */
internal fun playlistDeletionMutation(deleted: List<LocalPlaylist>, now: Long): LocalPlaylistSyncMutation {
    val deletedIds = deleted.map { it.id }
    return LocalPlaylistSyncMutation(
        deletedPlaylistIds = deletedIds,
        clearedPlaylistDeletionIds = deletedIds,
        deletedPlaylistTimestamps = deleted.associate { it.id to maxOf(now, it.modifiedAt) }
    )
}
