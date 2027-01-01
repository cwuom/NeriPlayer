package moe.ouom.neriplayer.data.local.playlist.sourcesync

import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSourceFetchResult
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncTrackState
import moe.ouom.neriplayer.platform.bilibili.playback.resolver.biliAvidOrNull
import moe.ouom.neriplayer.platform.bilibili.playback.resolver.biliBvidFromAudioIdOrNull
import moe.ouom.neriplayer.platform.bilibili.playback.resolver.biliBvidOrNull

/** 某个来源里每首歌的状态，键为 [stableKey] */
internal typealias PlaylistSourceTracks = Map<String, PlaylistSyncTrackState>

internal data class PlaylistSourceReconcilePlan(
    val songsToAdd: List<SongItem>,
    val subtitlesByKey: Map<String, String>,
    val songsToRemove: List<SongItem>,
    val retainedSharedKeys: Set<String>,
    val nextTracksBySource: Map<String, PlaylistSourceTracks>
) {
    val hasPlaylistChanges: Boolean
        get() = songsToAdd.isNotEmpty() || songsToRemove.isNotEmpty() || subtitlesByKey.isNotEmpty()
}

/**
 * 计算本地歌单与已绑定来源之间要增删的歌曲：
 * - 每个来源都记下自己有哪些歌，暂停、拉取失败和没有变化的来源沿用上次的记录。
 * - 只删由同步加进来、且所有来源都不再包含的歌；主动关联网易云时也跟随双方已确认的共有歌曲
 * - 用户从歌单里移出的歌，在同一来源里一直存在就不会再加回来。
 * - 拿不到详情的歌先只记下来：别的来源加进来的同一首歌不会因此被删，等能拿到详情了再加。
 */
internal fun computePlaylistSourceReconcilePlan(
    currentSongs: List<SongItem>,
    enabledSourceKeys: List<String>,
    snapshots: Map<String, PlaylistSourceFetchResult>,
    previousTracksBySource: Map<String, PlaylistSourceTracks>,
    sharedWithNetease: Set<String> = emptySet(),
    addedLocally: Set<String> = emptySet()
): PlaylistSourceReconcilePlan {
    val presentKeys = currentSongs.mapTo(HashSet(currentSongs.size)) { it.stableKey() }
    val heldKeys = currentSongs.mapNotNullTo(HashSet(presentKeys)) { it.sameVideoKeyOrNull() }
    heldKeys.addAll(addedLocally)
    val incoming = LinkedHashMap<String, SongItem>()
    val subtitles = HashMap<String, String>()
    val membersBySource = LinkedHashMap<String, Set<String>>()
    previousTracksBySource.mapValuesTo(membersBySource) { (_, tracks) -> tracks.keys }

    enabledSourceKeys.forEach { sourceKey ->
        val snapshot = snapshots[sourceKey] as? PlaylistSourceFetchResult.Updated ?: return@forEach
        val previous = previousTracksBySource[sourceKey].orEmpty()
        val songsByKey = snapshot.songs.associateByTo(LinkedHashMap()) { it.stableKey() }
        songsByKey.forEach { (key, song) ->
            song.subtitle?.takeIf(String::isNotBlank)?.let { subtitles.putIfAbsent(key, it) }
            if (!previous[key].notAddedYet() || key in heldKeys) return@forEach
            if (song.desktopVideoKeyOrNull() in presentKeys) heldKeys.add(key) else incoming.putIfAbsent(key, song)
        }
        val unavailableKeys = snapshot.unavailableSongs.map { it.stableKey() }
        // 没列全的来源不能证明少了的歌已被移出
        val keptKeys = if (snapshot.complete) emptySet() else previous.keys
        membersBySource[sourceKey] = songsByKey.keys + unavailableKeys + keptKeys
    }

    val syncedKeys = HashSet<String>()
    // 最后持有它的来源也要跟删，但解绑并选择保留的歌曲已经没有来源记录
    val trackedSharedKeys = HashSet<String>()
    previousTracksBySource.values.forEach { tracks ->
        tracks.forEach { (key, state) ->
            if (state.addedBySync) syncedKeys.add(key)
            if (key in sharedWithNetease) trackedSharedKeys.add(key)
        }
    }
    val retainedKeys = membersBySource.values.flatMapTo(HashSet()) { it }

    return PlaylistSourceReconcilePlan(
        songsToAdd = incoming.values.toList(),
        subtitlesByKey = missingSubtitles(currentSongs, subtitles),
        songsToRemove = currentSongs.filter { song ->
            song.stableKey().let { (it in syncedKeys || it in trackedSharedKeys) && it !in retainedKeys }
        },
        retainedSharedKeys = trackedSharedKeys.intersect(retainedKeys),
        nextTracksBySource = membersBySource.mapValues { (sourceKey, members) ->
            val previous = previousTracksBySource[sourceKey].orEmpty()
            members.associateWith { key ->
                when {
                    key in incoming -> PlaylistSyncTrackState.SYNCED
                    key in presentKeys && key in syncedKeys -> PlaylistSyncTrackState.SYNCED
                    // 该加却没加成的，只能是这次拿不到详情
                    key !in heldKeys && previous[key].notAddedYet() ->
                        previous[key] ?: PlaylistSyncTrackState.UNAVAILABLE
                    else -> PlaylistSyncTrackState.DETACHED
                }
            }
        }
    )
}

/** 已在歌单里的歌只补空缺的副标题，保留原来的成员归属和用户编辑。 */
private fun missingSubtitles(songs: List<SongItem>, subtitles: Map<String, String>): Map<String, String> {
    if (subtitles.isEmpty()) return emptyMap()
    return buildMap {
        for (song in songs) {
            if (!song.subtitle.isNullOrBlank()) continue
            val key = song.stableKey()
            subtitles[key]?.let { put(key, it) }
        }
    }
}

/** 桌面端把整段视频记成 BV 号，收藏夹里给的是 aid；换算过来才知道用户已经有这首，不会再加一份 */
private fun SongItem.sameVideoKeyOrNull(): String? {
    if (biliBvidFromAudioIdOrNull() == null) return null
    return biliAvidOrNull()?.let { copy(audioId = it.toString()).stableKey() }
}

/** 从桌面端来的视频下载或重新扫描后只剩来源标记，里面的 BV 号换不回 aid，要反过来拿收藏夹里的视频去对 */
private fun SongItem.desktopVideoKeyOrNull(): String? =
    biliBvidOrNull()?.let { copy(audioId = it).stableKey() }

private fun PlaylistSyncTrackState?.notAddedYet(): Boolean =
    this == null || this == PlaylistSyncTrackState.ADDING || this == PlaylistSyncTrackState.UNAVAILABLE
