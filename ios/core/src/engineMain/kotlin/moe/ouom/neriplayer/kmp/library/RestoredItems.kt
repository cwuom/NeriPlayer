package moe.ouom.neriplayer.kmp.library

import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import moe.ouom.neriplayer.data.model.stableKey
import moe.ouom.neriplayer.data.model.sync.SyncData
import moe.ouom.neriplayer.data.model.sync.SyncFavoritePlaylist
import moe.ouom.neriplayer.data.model.sync.SyncRecentPlayDeletion
import moe.ouom.neriplayer.data.sync.engine.SyncSystemPlaylists
import moe.ouom.neriplayer.data.sync.identity.stableKey
import moe.ouom.neriplayer.data.sync.merge.history.SyncRecentPlayDeletionIndex
import moe.ouom.neriplayer.kmp.library.Database.Companion.FAVORITES_ID
import moe.ouom.neriplayer.kmp.net.LenientJson

/**
 * 从备份里恢复了哪些东西、什么时候恢复的。
 *
 * 别的设备可能在那之前就删掉了它们，只是还没告诉这台。恢复是后来的决定，照着删等于没恢复
 */
private const val KEY_RESTORED = "restored"
private val RESTORED = MapSerializer(String.serializer(), Long.serializer())

internal fun restoredPlaylist(id: Long): String = "playlist:$id"
internal fun restoredCollection(item: SyncFavoritePlaylist): String = "collection:${item.source}:${item.id}"
internal fun restoredPlay(songKey: String): String = "play:$songKey"

private fun Database.Session.restoredAt(): Map<String, Long> =
    value(KEY_RESTORED)?.let { runCatching { LenientJson.decodeFromString(RESTORED, it) }.getOrNull() }.orEmpty()

internal fun Database.Session.noteRestored(names: Collection<String>, time: Long) {
    if (names.isNotEmpty()) setValue(KEY_RESTORED, LenientJson.encodeToString(RESTORED, restoredAt() + names.associateWith { time }))
}

/** 恢复备份会把“我喜欢的音乐”的修改时间退回到备份那时，里面的歌在那之前改过的歌名、歌手、封面和偏移，记下各自原来的时间 */
private const val KEY_OWN_EDITS = "edits_before_restore"

private fun Database.Session.ownEditTimes(): Map<String, Long> =
    value(KEY_OWN_EDITS)?.let { runCatching { LenientJson.decodeFromString(RESTORED, it) }.getOrNull() }.orEmpty()

internal fun Database.Session.noteOwnEdits(keys: Collection<String>, time: Long) {
    if (keys.isEmpty()) return
    val known = ownEditTimes()
    setValue(KEY_OWN_EDITS, LenientJson.encodeToString(RESTORED, known + keys.associateWith { maxOf(time, known[it] ?: time) }))
}

/** 本来比云端新、只因为恢复过备份才会输给它的改动。只在恢复后第一次写回时用，之后哪边改过由同步的记录来分 */
internal fun Database.Session.takeOwnEdits(data: SyncData): Map<String, StoredEdit> {
    val times = ownEditTimes().ifEmpty { return emptyMap() }
    setValue(KEY_OWN_EDITS, null)
    val merged = data.playlists.firstOrNull { !it.isDeleted && SyncSystemPlaylists.isFavorites(it.id, it.name) } ?: return emptyMap()
    return times.filterValues { it > merged.modifiedAt }.keys.mapNotNull { key -> storedEdit(key)?.let { key to it } }.toMap()
}

/** 歌词有版本号，合并时分得出谁新，照合并好的来。这里没填的，只有自己恢复原样的才算数，没改过的不能把别处填的清掉 */
private fun StoredEdit.onto(merged: StoredEdit?): StoredEdit = merged?.copy(edit = merged.edit.let { theirs ->
    fun source(part: EditedPart) = if (part.isIn(edit) || part in cleared) edit else theirs
    theirs.copy(
        title = source(EditedPart.TITLE).title, artist = source(EditedPart.ARTIST).artist,
        coverUrl = source(EditedPart.COVER).coverUrl, lyricOffsetMs = source(EditedPart.OFFSET).lyricOffsetMs
    )
}) ?: this

internal fun Database.Session.losesAny(edits: Map<String, StoredEdit>): Boolean = edits.any { (key, own) -> storedEdit(key).let { own.onto(it) != it } }

internal fun Database.Session.putBack(edits: Map<String, StoredEdit>, now: Long) {
    for ((key, own) in edits) {
        val merged = storedEdit(key)
        val kept = own.onto(merged)
        if (kept == merged) continue
        putEdit(key, kept)
        rewriteSong(key, kept)
        writeEditToRows(key, kept)
    }
    touchPlaylist(FAVORITES_ID, now)
}

/** 把 [times] 里被 [deletions] 删过的挪到删除之后。先后顺序不能变，排在后面的也跟着往后让。返回要挪的和新的时间 */
internal fun movedPast(deletions: Map<String, Long>, times: Map<String, Long>): List<Pair<String, Long>> {
    var latest = Long.MIN_VALUE
    return times.entries.sortedBy { it.value }.mapNotNull { (key, time) ->
        val floor = maxOf(latest, deletions[key] ?: Long.MIN_VALUE)
        if (floor < time) return@mapNotNull null
        latest = floor.nextMoment()
        key to latest
    }
}

/** 恢复回来、又会被合并结果删掉的，各自要排到的新时间 */
internal class OverruledDeletions(
    private val playlists: List<Pair<Long, Long>>, private val collections: List<SyncFavoritePlaylist>, private val plays: List<Pair<String, Long>>
) {
    val isEmpty: Boolean get() = playlists.isEmpty() && collections.isEmpty() && plays.isEmpty()

    fun write(session: Database.Session) = with(session) {
        playlists.forEach { (id, time) -> touchPlaylist(id, time) }
        putSavedCollections(collections)
        executeEach("UPDATE history SET last_played_at = MAX(last_played_at, ?) WHERE song_key = ?", plays) { (key, time) -> arrayOf(time, key) }
    }
}

internal fun Database.Session.overruledDeletions(data: SyncData): OverruledDeletions? {
    val restored = restoredAt().ifEmpty { return null }
    fun isOverruled(name: String, deletedAt: Long) = (restored[name] ?: Long.MIN_VALUE) > deletedAt
    val playlists = data.playlists.filter { it.isDeleted && isOverruled(restoredPlaylist(it.id), it.modifiedAt) }.mapNotNull { deletion ->
        queryOne("SELECT id FROM playlists WHERE id = ? AND updated_at <= ?", deletion.id, deletion.modifiedAt) { it.getLong(0) to deletion.modifiedAt.nextMoment() }
    }
    val collections = data.favoritePlaylists.filter { it.isDeleted && isOverruled(restoredCollection(it), it.modifiedAt) }.mapNotNull { deletion ->
        queryOne("SELECT payload FROM saved_collections WHERE source = ? AND id = ? AND is_deleted = 0", deletion.source, deletion.id) { it.getBlob(0) }
            ?.let { SyncFavoritePlaylist.serializer().unpack(it) }?.takeIf { it.modifiedAt <= deletion.modifiedAt }?.copy(modifiedAt = deletion.modifiedAt.nextMoment())
    }
    val isPlayOverruled = data.recentPlayDeletions.any { isOverruled(restoredPlay(it.stableKey()), it.deletedAt) }
    return OverruledDeletions(playlists, collections, if (isPlayOverruled) playsMovedPast(data.recentPlayDeletions, restored) else emptyList()).takeUnless { it.isEmpty }
}

private class RestoredPlay(val key: String, val playedAt: Long, val restoredAt: Long, val deletedAt: Long?)

/**
 * 同一次恢复的歌才一起挪。别的歌时间改晚了，别处还没传过来的删除就不作数了：
 * 早先恢复的也一样，那之后、这次恢复之前的删除对它们仍然有效
 */
private fun Database.Session.playsMovedPast(deletions: List<SyncRecentPlayDeletion>, restored: Map<String, Long>): List<Pair<String, Long>> {
    val index = SyncRecentPlayDeletionIndex(deletions)
    return query("SELECT s.payload, h.sync, h.song_key, h.last_played_at FROM history h JOIN songs s ON s.song_key = h.song_key") { row ->
        val song = row.syncSong(1) ?: return@query null
        val restoredAt = song.deletionKeys().mapNotNull { restored[restoredPlay(it)] }.maxOrNull() ?: return@query null
        val deletedAt = index.of(song).maxOfOrNull { it.deletedAt }
        // 恢复之后才删的，本来就该删掉
        if (deletedAt != null && deletedAt >= restoredAt) null else RestoredPlay(row.getText(2), row.getLong(3), restoredAt, deletedAt)
    }.filterNotNull().groupBy { it.restoredAt }.values.flatMap { batch ->
        movedPast(batch.mapNotNull { play -> play.deletedAt?.let { play.key to it } }.toMap(), batch.associate { it.key to it.playedAt })
    }
}
