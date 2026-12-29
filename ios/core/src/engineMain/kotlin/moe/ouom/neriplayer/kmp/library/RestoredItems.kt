package moe.ouom.neriplayer.kmp.library

import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import moe.ouom.neriplayer.data.model.stableKey
import moe.ouom.neriplayer.data.model.sync.SyncData
import moe.ouom.neriplayer.data.model.sync.SyncFavoritePlaylist
import moe.ouom.neriplayer.data.model.sync.SyncRecentPlay
import moe.ouom.neriplayer.data.sync.identity.stableKey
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
    val deletedPlays = data.recentPlayDeletions.associate { it.stableKey() to it.deletedAt }.filter { (key, deletedAt) -> isOverruled(restoredPlay(key), deletedAt) }
    return OverruledDeletions(playlists, collections, if (deletedPlays.isEmpty()) emptyList() else playsMovedPast(deletedPlays, restored.keys)).takeUnless { it.isEmpty }
}

/** 恢复的歌才跟着挪。别的歌时间改晚了，别处还没传过来的删除就不作数了 */
private fun Database.Session.playsMovedPast(deletions: Map<String, Long>, restored: Set<String>): List<Pair<String, Long>> {
    val rows = query("SELECT s.payload, h.sync, h.song_key, h.last_played_at FROM history h JOIN songs s ON s.song_key = h.song_key") { row ->
        row.syncIdentity(1)?.stableKey()?.takeIf { restoredPlay(it) in restored }?.let { Triple(it, row.getText(2), row.getLong(3)) }
    }.filterNotNull()
    return movedPast(rows.mapNotNull { (identity, key) -> deletions[identity]?.let { key to it } }.toMap(), rows.associate { (_, key, time) -> key to time })
}
