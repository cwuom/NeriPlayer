package moe.ouom.neriplayer.data.local.playlist.sourcesync

import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSourceFetchResult

/** 没核对成的来源不留签名，下次从头再读 */
private const val UNCONFIRMED_SIGNATURE = ""

/**
 * 来源里少了上次还有的歌时，向平台再核对一次；要删歌都得先过这里，所有来源走同一处
 *
 * 平时不多发请求。前后两次列出的歌一首不差，才证明得了少的那几首已经移出；
 * 对不上、没问到或没登录就改成只加不删，等下次再说
 */
internal suspend fun confirmSourceRemovals(
    snapshots: Map<String, PlaylistSourceFetchResult>,
    previousKeysBySource: Map<String, Collection<String>>,
    listMembers: suspend (sourceKey: String) -> List<SongItem>?
): Map<String, PlaylistSourceFetchResult> = snapshots.mapValues { (sourceKey, snapshot) ->
    if (snapshot !is PlaylistSourceFetchResult.Updated || !snapshot.complete) return@mapValues snapshot
    val members = (snapshot.songs + snapshot.unavailableSongs).keys()
    val lostSongs = !members.containsAll(previousKeysBySource[sourceKey].orEmpty())
    if (lostSongs && listMembers(sourceKey)?.keys() != members) {
        snapshot.copy(complete = false, snapshotSignature = UNCONFIRMED_SIGNATURE)
    } else {
        snapshot
    }
}

private fun List<SongItem>.keys(): Set<String> = mapTo(HashSet()) { it.stableKey() }
