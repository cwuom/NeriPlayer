package moe.ouom.neriplayer.data.local.playlist.editing

import moe.ouom.neriplayer.data.identity.identity
import moe.ouom.neriplayer.data.identity.sameIdentityAs
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.local.playlist.SongDuplicateIndex
import moe.ouom.neriplayer.data.model.SongIdentity
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist

/** 一批 [count] 首歌里最上面那首的时间，往下每首早 1 毫秒 */
internal fun nextPlaylistSongAddedAt(playlist: LocalPlaylist, now: Long, count: Int): Long {
    val latestExistingMembershipAt = playlist.songs.maxOfOrNull { song ->
        maxOf(song.membershipAddedAtMs ?: 0L, song.addedAt)
    } ?: 0L
    // 最下面那首也要比旧歌新。两次导入挨得很近，或者旧歌来自时钟更快的设备时，新歌会夹进旧歌中间
    return maxOf(now, latestExistingMembershipAt + count)
}

internal fun stampSongsForDisplayOrder(
    songs: List<SongItem>,
    newestAt: Long
): MutableList<SongItem> {
    return songs.mapIndexedTo(mutableListOf()) { index, song ->
        song.copy(addedAt = (newestAt - index).coerceAtLeast(1L))
    }
}

internal fun mergeNewSongsFirst(
    existingSongs: List<SongItem>,
    newSongs: List<SongItem>
): MutableList<SongItem> {
    return (newSongs + existingSongs).toMutableList()
}

internal fun hasExistingSong(
    existingSongs: List<SongItem>,
    candidate: SongItem,
    includeLocalMetadataFallback: Boolean = false
): Boolean {
    return existingSongs.any { existing ->
        existing.sameIdentityAs(candidate) ||
            LocalSongSupport.hasSameLocalSource(
                first = existing,
                second = candidate,
                includeMetadataFallback = includeLocalMetadataFallback
            )
    }
}

internal fun distinctPlaylistSongs(
    songs: List<SongItem>,
    includeLocalMetadataFallback: Boolean = false
): MutableList<SongItem> {
    val duplicateIndex = SongDuplicateIndex(includeLocalMetadataFallback)
    val distinct = mutableListOf<SongItem>()
    songs.forEach { song ->
        if (duplicateIndex.contains(song)) return@forEach
        duplicateIndex.add(song)
        distinct += song
    }
    return distinct
}

internal fun filterNewSongs(
    existingSongs: List<SongItem>,
    candidates: List<SongItem>,
    includeLocalMetadataFallback: Boolean = false
): List<SongItem> {
    val accepted = SongDuplicateIndex(includeLocalMetadataFallback).apply {
        existingSongs.forEach(::add)
    }
    return candidates.filter { candidate ->
        if (accepted.contains(candidate)) {
            false
        } else {
            accepted.add(candidate)
            true
        }
    }
}

internal fun nextPlaylistId(existing: List<LocalPlaylist>): Long {
    val usedIds = existing.mapTo(HashSet(existing.size)) { it.id }
    var candidate = System.currentTimeMillis()
    while (candidate in usedIds) {
        candidate++
    }
    return candidate
}

internal fun songSet(songs: List<SongItem>): Set<SongIdentity> = songs.map { it.identity() }.toSet()
