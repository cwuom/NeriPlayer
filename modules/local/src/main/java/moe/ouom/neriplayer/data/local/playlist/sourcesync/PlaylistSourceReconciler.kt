package moe.ouom.neriplayer.data.local.playlist.sourcesync

import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSourceFetchResult

internal data class PlaylistSourceReconcilePlan(
    val songsToAdd: List<SongItem>,
    val songsToRemove: List<SongItem>,
    val nextManagedKeysBySource: Map<String, Set<String>>
) {
    val hasPlaylistChanges: Boolean
        get() = songsToAdd.isNotEmpty() || songsToRemove.isNotEmpty()
}

/**
 * 计算本地歌单与已绑定远端源的增量同步计划：
 * - 仅对返回完整结果的源更新托管曲目集合；失败或未变更的源保留其旧托管集合，避免误删。
 * - 手动添加、不在任何源旧托管集合中的歌曲始终保留。
 * - 被多个源共同包含的歌曲，仅在所有托管源均移除时才从本地歌单删除。
 */
internal fun computePlaylistSourceReconcilePlan(
    currentSongs: List<SongItem>,
    enabledSourceKeys: List<String>,
    snapshots: Map<String, PlaylistSourceFetchResult>,
    previousManagedKeysBySource: Map<String, Set<String>>
): PlaylistSourceReconcilePlan {
    val currentKeySet = currentSongs.mapTo(HashSet(currentSongs.size)) { it.stableKey() }
    val previouslyManagedKeys = HashSet<String>()
    previousManagedKeysBySource.values.forEach { previouslyManagedKeys.addAll(it) }
    // 已在本地歌单中且未被任何同步源托管的歌曲属于手动添加，绑定同曲目的来源时不得夺取托管权
    val manualKeys = currentKeySet - previouslyManagedKeys

    val nextManagedKeys = LinkedHashMap<String, Set<String>>(previousManagedKeysBySource.size + enabledSourceKeys.size)
    // 未启用（暂停同步）的源保留原托管集合，避免暂停某个源时误删已同步曲目
    previousManagedKeysBySource.forEach { (sourceKey, keys) ->
        if (sourceKey !in enabledSourceKeys) {
            nextManagedKeys[sourceKey] = keys
        }
    }

    val incomingByKey = LinkedHashMap<String, SongItem>()
    enabledSourceKeys.forEach { sourceKey ->
        when (val result = snapshots[sourceKey]) {
            is PlaylistSourceFetchResult.Updated -> {
                val keys = LinkedHashSet<String>(result.songs.size)
                result.songs.forEach { song ->
                    val key = song.stableKey()
                    if (key !in manualKeys) {
                        keys.add(key)
                    }
                    if (key !in currentKeySet) {
                        incomingByKey.putIfAbsent(key, song)
                    }
                }
                nextManagedKeys[sourceKey] = keys
            }
            is PlaylistSourceFetchResult.Unchanged,
            is PlaylistSourceFetchResult.Failed,
            null -> {
                nextManagedKeys[sourceKey] = previousManagedKeysBySource[sourceKey].orEmpty()
            }
        }
    }

    val songsToAdd = incomingByKey.values.toList()

    val protectedKeys = HashSet<String>()
    nextManagedKeys.values.forEach { protectedKeys.addAll(it) }

    val songsToRemove = currentSongs.filter { song ->
        val key = song.stableKey()
        key in previouslyManagedKeys && key !in protectedKeys
    }

    return PlaylistSourceReconcilePlan(
        songsToAdd = songsToAdd,
        songsToRemove = songsToRemove,
        nextManagedKeysBySource = nextManagedKeys
    )
}
