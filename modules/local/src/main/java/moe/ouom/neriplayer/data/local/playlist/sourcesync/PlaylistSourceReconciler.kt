package moe.ouom.neriplayer.data.local.playlist.sourcesync

import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSourceFetchResult
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncTrackState

/** 某个来源里每首歌的状态，键为 [stableKey] */
internal typealias PlaylistSourceTracks = Map<String, PlaylistSyncTrackState>

internal data class PlaylistSourceReconcilePlan(
    val songsToAdd: List<SongItem>,
    val songsToRemove: List<SongItem>,
    val nextTracksBySource: Map<String, PlaylistSourceTracks>
) {
    val hasPlaylistChanges: Boolean
        get() = songsToAdd.isNotEmpty() || songsToRemove.isNotEmpty()
}

/**
 * 计算本地歌单与已绑定来源之间要增删的歌曲：
 * - 每个来源都记下自己有哪些歌，暂停、拉取失败和没有变化的来源沿用上次的记录。
 * - 只删由同步加进来、且所有来源都不再包含的歌；同步前就在歌单里的歌始终归用户。
 * - 用户从歌单里移出的歌，在同一来源里一直存在就不会再加回来。
 */
internal fun computePlaylistSourceReconcilePlan(
    currentSongs: List<SongItem>,
    enabledSourceKeys: List<String>,
    snapshots: Map<String, PlaylistSourceFetchResult>,
    previousTracksBySource: Map<String, PlaylistSourceTracks>
): PlaylistSourceReconcilePlan {
    val presentKeys = currentSongs.mapTo(HashSet(currentSongs.size)) { it.stableKey() }
    val incoming = LinkedHashMap<String, SongItem>()
    val membersBySource = LinkedHashMap<String, Set<String>>()
    previousTracksBySource.mapValuesTo(membersBySource) { (_, tracks) -> tracks.keys }

    enabledSourceKeys.forEach { sourceKey ->
        val snapshot = snapshots[sourceKey] as? PlaylistSourceFetchResult.Updated ?: return@forEach
        val previous = previousTracksBySource[sourceKey].orEmpty()
        val songsByKey = snapshot.songs.associateByTo(LinkedHashMap()) { it.stableKey() }
        songsByKey.forEach { (key, song) ->
            val wanted = previous[key].let { it == null || it == PlaylistSyncTrackState.ADDING }
            if (wanted && key !in presentKeys) incoming.putIfAbsent(key, song)
        }
        membersBySource[sourceKey] = songsByKey.keys + snapshot.keptKeys(previous.keys)
    }

    val syncedKeys = HashSet<String>()
    previousTracksBySource.values.forEach { tracks ->
        tracks.forEach { (key, state) -> if (state != PlaylistSyncTrackState.DETACHED) syncedKeys.add(key) }
    }
    val retainedKeys = membersBySource.values.flatMapTo(HashSet()) { it }

    return PlaylistSourceReconcilePlan(
        songsToAdd = incoming.values.toList(),
        songsToRemove = currentSongs.filter { song ->
            song.stableKey().let { it in syncedKeys && it !in retainedKeys }
        },
        nextTracksBySource = membersBySource.mapValues { (sourceKey, members) ->
            val previous = previousTracksBySource[sourceKey].orEmpty()
            members.associateWith { key ->
                when {
                    key in incoming -> PlaylistSyncTrackState.SYNCED
                    key in presentKeys && key in syncedKeys -> PlaylistSyncTrackState.SYNCED
                    // 上次没写成的歌这次又拿不到详情，留着下次再加
                    key !in presentKeys && previous[key] == PlaylistSyncTrackState.ADDING ->
                        PlaylistSyncTrackState.ADDING
                    else -> PlaylistSyncTrackState.DETACHED
                }
            }
        }
    )
}

/** 这次没列出、但不能当作已被移出来源的歌 */
private fun PlaylistSourceFetchResult.Updated.keptKeys(previousKeys: Set<String>): Set<String> =
    if (complete) {
        unavailableSongs.mapNotNullTo(HashSet()) { song -> song.stableKey().takeIf { it in previousKeys } }
    } else {
        previousKeys
    }
