package moe.ouom.neriplayer.kmp.library

import androidx.sqlite.SQLiteStatement
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoNumber
import moe.ouom.neriplayer.data.model.SongIdentity
import moe.ouom.neriplayer.data.model.sync.SyncPlaylistSongDeletion
import moe.ouom.neriplayer.data.model.sync.SyncSong
import moe.ouom.neriplayer.data.sync.engine.SyncSystemPlaylists
import moe.ouom.neriplayer.data.sync.identity.identity
import moe.ouom.neriplayer.data.sync.identity.stableKey
import moe.ouom.neriplayer.data.sync.merge.playlist.SyncPlaylistDeletionPolicy
import moe.ouom.neriplayer.data.sync.model.SyncCausalToken
import moe.ouom.neriplayer.kmp.library.Database.Companion.FAVORITES_ID
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.NeriException

/*
 * 歌单在数据库里的增删改排，都在调用方的事务里执行。
 *
 * 同步靠这里留下的加入编号、删除记录和修改时间认出本机做过什么，所以界面操作和撤销都必须走这几个函数
 */

/** 与安卓相同，名字太长在它的列表里会显示不全 */
private const val MAX_NAME_LENGTH = 10

/** [knownId] 是它在别处已有的编号，没人用过就接着用，不然和别的设备同步以后会变成两张。新给的编号避开 [reserved] */
internal fun Database.Session.insertPlaylist(title: String, now: Long, knownId: Long = 0, reserved: Set<Long> = emptySet()): Long {
    // 编号就是创建时间，和安卓一样；同一毫秒里连建几张时往后顺延。删掉的编号也不能再用，否则下次同步会把新歌单当成删掉的那张。
    // 撤销导入时拿掉的没有删除记录，靠数据库自己记的用过的最大编号避开
    val last = queryOne(
        "SELECT MAX(id) FROM (SELECT id FROM playlists UNION ALL SELECT playlist_id FROM playlist_deletions UNION ALL SELECT seq FROM sqlite_sequence WHERE name = 'playlists')"
    ) { it.getLong(0) }
    val isFree = knownId > 0 && queryOne("SELECT 1 FROM (SELECT id FROM playlists UNION ALL SELECT playlist_id FROM playlist_deletions) WHERE id = ?", knownId) { true } == null
    val id = if (isFree) knownId else generateSequence(maxOf(now, (last ?: 0L) + 1)) { it + 1 }.first { it !in reserved }
    execute(
        "INSERT INTO playlists(id, name, position, created_at, updated_at) " +
            "VALUES (?, ?, (SELECT COALESCE(MAX(position), 0) + 1 FROM playlists), ?, ?)",
        id, title, id, now
    )
    return id
}

internal fun Database.Session.deletePlaylistRows(ids: List<Long>, now: Long) {
    // 留下删除记录，否则下次同步又会从别的设备回来。时间不能早于歌单已有的版本，别的设备时钟可能更快
    executeEach(
        "INSERT OR REPLACE INTO playlist_deletions(playlist_id, deleted_at) " +
            "VALUES (?, MAX(?, COALESCE((SELECT updated_at FROM playlists WHERE id = ?), 0), " +
            "COALESCE((SELECT deleted_at FROM playlist_deletions WHERE playlist_id = ?), 0)))", ids
    ) { arrayOf(it, now, it, it) }
    forgetPlaylists(ids)
}

/** 只从这台设备拿掉，云端还有的话下次同步会回来 */
internal fun Database.Session.forgetPlaylists(ids: List<Long>) = executeEach("DELETE FROM playlists WHERE id = ?", ids) { arrayOf(it) }

/** 参数是现在的时间。本机时钟比别的设备慢时，改动也要排在同步来的版本后面，否则会被旧版本盖掉 */
internal const val NEXT_VERSION = "updated_at = MAX(updated_at + 1, ?)"

internal fun Database.Session.touchPlaylist(id: Long, now: Long) = execute("UPDATE playlists SET $NEXT_VERSION WHERE id = ?", now, id)

/** 建好以后还没有动过，例如刚装好时的“我喜欢的音乐” */
internal fun Database.Session.isUntouched(id: Long): Boolean = version(id) == 0L

internal fun Database.Session.version(id: Long): Long = queryOne("SELECT updated_at FROM playlists WHERE id = ?", id) { it.getLong(0) } ?: 0L

internal fun Database.Session.setVersion(id: Long, time: Long) = execute("UPDATE playlists SET updated_at = ? WHERE id = ?", time, id)

internal fun Database.Session.isNameTaken(title: String, exceptId: Long): Boolean = SyncSystemPlaylists.isReservedName(title) ||
    query("SELECT name FROM playlists WHERE id != ?", exceptId) { it.getText(0) }.any { it.trim().equals(title, ignoreCase = true) }

internal fun Database.Session.checkedPlaylistName(name: String, exceptId: Long): String {
    val title = name.trim()
    if (title.isEmpty() || title.length > MAX_NAME_LENGTH) throw NeriException(ErrorKind.NAME_INVALID, "invalid playlist name")
    if (isNameTaken(title, exceptId)) throw NeriException(ErrorKind.NAME_TAKEN, "playlist name is taken")
    return title
}

/** 太长会截短，重名会加上序号 */
/** [others] 是马上也要用的名字，编号时绕开它们 */
internal fun Database.Session.freePlaylistName(name: String, exceptId: Long = 0, others: Set<String> = emptySet()): String {
    val base = name.trim().ifEmpty { "歌单" }
    return generateSequence(1) { it + 1 }
        .map { number -> if (number == 1) base.take(MAX_NAME_LENGTH) else "${base.take(MAX_NAME_LENGTH - number.toString().length - 1).trim()} $number" }
        .withIndex().first { (index, title) -> (index == 0 || title.trim() !in others) && !isNameTaken(title.trim(), exceptId) }.value.trim()
}

internal fun Database.Session.playlistKeys(id: Long): List<String> =
    query("SELECT song_key FROM playlist_items WHERE playlist_id = ? ORDER BY position", id) { it.getText(0) }

/** 新加的排在最前，几首一起加时保持它们之间的顺序。已经在歌单里的会跳过，返回真正加进去的数量。[records] 是从备份里带来的同步记录 */
internal fun Database.Session.insertOnTop(id: Long, songs: List<Song>, now: Long, records: Map<String, ByteArray> = emptyMap()): Int {
    queryOne("SELECT id FROM playlists WHERE id = ?", id) { it.getLong(0) } ?: throw NeriException(ErrorKind.STORAGE, "playlist does not exist")
    val existing = playlistKeys(id).toHashSet()
    val added = songs.filter { existing.add(it.key) }
    if (records.isEmpty()) saveSongUpdates(added)
    if (added.isEmpty()) return 0
    val top = queryOne("SELECT COALESCE(MIN(position), 1) FROM playlist_items WHERE playlist_id = ?", id) { it.getLong(0) } ?: 1L
    // 其他设备按加入时间排序，所以整批都要晚于歌单里现有的歌，哪怕上一首是同一毫秒加的
    val latest = queryOne("SELECT COALESCE(MAX(added_at), 0) FROM playlist_items WHERE playlist_id = ?", id) { it.getLong(0) } ?: 0L
    val newest = maxOf(now, latest + added.size)
    insertItems(id, added.mapIndexed { index, song ->
        NewItem(song, top - added.size + index, addedAt = (newest - index).coerceAtLeast(1L), joinedAt = (newest - index).coerceAtLeast(1L), sync = records[song.key])
    })
    touchPlaylist(id, now)
    return added.size
}

/** [addedAt] 决定同步时的先后，手动排序会改写；[joinedAt] 是真正加进来的时间 */
internal class NewItem(val song: Song, val position: Long, val addedAt: Long, val joinedAt: Long, val sync: ByteArray?)

internal fun Database.Session.insertItems(id: Long, items: List<NewItem>) {
    val tokens = nextMembershipTokens(items.size)
    executeEach(
        "INSERT INTO playlist_items(playlist_id, song_key, position, added_at, joined_at, tokens, sync) VALUES (?, ?, ?, ?, ?, ?, ?)",
        items.withIndex().toList()
    ) { (index, item) -> arrayOf(id, item.song.key, item.position, item.addedAt, item.joinedAt, listOf(tokens[index]).toText(), item.sync) }
    val songs = items.map { it.song }
    keepEdits(songs)
    // 只撤掉没有编号的旧删除记录。带编号的说的是“那一次加入已经取消”，删了它，云端那一次又会合并回来
    removeSyncRows(SyncRowKind.SONG_DELETION, songs.mapNotNull { SongMapping.toSync(it) }.map { "$id|${it.stableKey()}" })
}

/** 改过的歌刚放进歌单或历史，要把改动写进它的同步记录 */
internal fun Database.Session.keepEdits(songs: List<Song>) {
    val edited = editedKeys()
    if (edited.isEmpty()) return
    songs.filter { it.key in edited }.forEach { song -> storedEdit(song.key)?.let { writeEditToRows(song.key, it) } }
}

internal fun Database.Session.removeItems(id: Long, keys: List<String>, now: Long) {
    recordRemoval(id, keys.associateWith { null }, now)
    executeEach("DELETE FROM playlist_items WHERE playlist_id = ? AND song_key = ?", keys) { arrayOf(id, it) }
    touchPlaylist(id, now)
}

/** 歌留在歌单里，只收回 [taken] 里的这几个加入编号，其余的是别处加的 */
internal fun Database.Session.takeBackTokens(id: Long, taken: Map<String, List<SyncCausalToken>>, now: Long) {
    if (taken.isEmpty()) return
    recordRemoval(id, taken, now)
    taken.forEach { (key, tokens) ->
        val kept = playlistJoin(id, key)?.tokens.orEmpty() - tokens.toSet()
        execute("UPDATE playlist_items SET tokens = ? WHERE playlist_id = ? AND song_key = ?", kept.toText(), id, key)
    }
    touchPlaylist(id, now)
}

/** 留下删除记录。值是取消了哪几次加入，为空时就是现有的全部 */
private fun Database.Session.recordRemoval(id: Long, removed: Map<String, List<SyncCausalToken>?>, now: Long) {
    val device = syncDeviceId()
    val deletions = removed.mapNotNull { (key, tokens) ->
        queryOne(
            "SELECT s.payload, i.tokens, i.sync FROM playlist_items i JOIN songs s ON s.song_key = i.song_key " +
                "WHERE i.playlist_id = ? AND i.song_key = ?",
            id, key
        ) { row ->
            RemovedItem(row.syncIdentity(2)?.let {
                SyncPlaylistSongDeletion(id, it.id, it.album, it.mediaUri, now, device, tokens ?: row.getText(1).toMembershipTokens())
            })
        }?.deletion
    }
    val earlier = deletions.mapNotNull { syncRow(SyncRowKind.SONG_DELETION, it.rowKey, SyncPlaylistSongDeletion.serializer()) }
    val merged = SyncPlaylistDeletionPolicy.mergeDeletions(earlier, deletions)
    putSyncRows(SyncRowKind.SONG_DELETION, SyncPlaylistSongDeletion.serializer(), merged, SyncPlaylistSongDeletion::rowKey)
}

/** 现在歌单里的这一首是什么时候加的，有哪几个加入编号 */
internal class PlaylistJoin(val joinedAt: Long, val tokens: List<SyncCausalToken>)

internal fun Database.Session.playlistJoin(id: Long, key: String): PlaylistJoin? =
    queryOne("SELECT joined_at, tokens FROM playlist_items WHERE playlist_id = ? AND song_key = ?", id, key) {
        PlaylistJoin(it.getLong(0), it.getText(1).toMembershipTokens())
    }

/** 本地文件不参与同步，删掉时没有要告诉其他设备的 */
private class RemovedItem(val deletion: SyncPlaylistSongDeletion?)

/** 其他设备按这个身份认歌。从别处同步来的歌用原来的身份，自己换算的可能对不上 */
internal fun SQLiteStatement.syncIdentity(syncColumn: Int): SongIdentity? = syncSong(syncColumn)?.identity()

/** 只带认歌要用的几项，旧版本留下的原始编号也在里面 */
internal fun SQLiteStatement.syncSong(syncColumn: Int): SyncSong? =
    blobOrNull(syncColumn)?.let { SyncIdentity.serializer().unpack(it)?.song() } ?: readSong(this)?.let(SongMapping::toSync)

/** 一首歌的记录里大半是歌词，认出是哪首只要这几项 */
@Serializable
private class SyncIdentity(
    @ProtoNumber(1) val id: Long = 0L,
    @ProtoNumber(4) val album: String = "",
    @ProtoNumber(8) val mediaUri: String? = null,
    @ProtoNumber(23) val channelId: String? = null,
    @ProtoNumber(24) val audioId: String? = null,
    @ProtoNumber(25) val subAudioId: String? = null
) {
    fun song() = SyncSong(id = id, album = album, mediaUri = mediaUri, channelId = channelId, audioId = audioId, subAudioId = subAudioId)
}

/** [keys] 里没提到的歌留在末尾 */
internal fun Database.Session.writeOrder(id: Long, keys: List<String>, now: Long) {
    val current = playlistKeys(id)
    val known = current.toHashSet()
    val ordered = (keys.filter(known::contains) + current).distinct()
    // 顺序在同步数据里就是加入时间从新到旧，手动排序也要改写它，和安卓一样
    executeEach("UPDATE playlist_items SET position = ?, added_at = ? WHERE playlist_id = ? AND song_key = ?", ordered.withIndex().toList()) { (index, key) ->
        arrayOf(index + 1L, (now - index).coerceAtLeast(1L), id, key)
    }
    touchPlaylist(id, now)
}

internal val Long.isSystemPlaylist: Boolean get() = this == FAVORITES_ID || this == Database.LOCAL_FILES_ID
