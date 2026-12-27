package moe.ouom.neriplayer.data.local.playlist.favorites

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseApiException
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseRiskControlException
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseThrottledException

/** 网易云要求重新登录的业务码，继续写入其他歌曲没有意义 */
internal val NETEASE_LOGIN_REQUIRED_CODES = setOf(301, 401)

/** 服务繁忙的业务码，NeteaseThrottledException 没有覆盖它们 */
private val NETEASE_BUSY_CODES = setOf(429, 503)

private fun NeteaseApiException.shouldPauseSync(): Boolean =
    this is NeteaseRiskControlException || this is NeteaseThrottledException || code in NETEASE_BUSY_CODES

internal data class NeteaseFavoriteChanges(
    val addLocal: Set<Long>,
    val removeLocal: Set<Long>,
    val addRemote: Set<Long>,
    val removeRemote: Set<Long>
) {
    /** 去掉 [skipped] 里同一方向的网易云请求；歌曲换了方向说明状态已变，仍需处理，只改本地的移除也不受影响 */
    fun withoutRequestsIn(skipped: NeteaseFavoriteChanges) = copy(
        addLocal = addLocal - skipped.addLocal,
        addRemote = addRemote - skipped.addRemote,
        removeRemote = removeRemote - skipped.removeRemote
    )

    /** [ids] 的收藏只看本机：不往网易云加，在网易云取消了也不动本机 */
    fun keptOnThisDevice(ids: Set<Long>) = copy(addRemote = addRemote - ids, removeLocal = removeLocal - ids)

    val requestedIds: Set<Long>
        get() = addLocal + addRemote + removeRemote

    /** 只保留 [ids] 对应的网易云请求 */
    fun requestsFor(ids: Set<Long>) = NeteaseFavoriteChanges(
        addLocal = addLocal intersect ids,
        removeLocal = emptySet(),
        addRemote = addRemote intersect ids,
        removeRemote = removeRemote intersect ids
    )
}

// 与 FavoritesPlaylist.matchesSong 使用同一身份，去重后保留的本地匹配副本仍算作该网易云曲目
internal fun localNeteaseFavoriteSongs(songs: List<SongItem>): Map<Long, List<SongItem>> =
    songs.mapNotNull { song -> FavoritesPlaylist.neteaseFavoriteSongId(song)?.let { it to song } }
        .groupBy({ it.first }, { it.second })

internal fun planNeteaseFavoriteChanges(
    local: Set<Long>,
    remote: Set<Long>,
    previouslyShared: Set<Long>
): NeteaseFavoriteChanges {
    val localOnly = local - remote
    val remoteOnly = remote - local
    // Only an ID observed on both sides can have been removed from one side.
    return NeteaseFavoriteChanges(
        addLocal = remoteOnly - previouslyShared,
        removeLocal = localOnly intersect previouslyShared,
        addRemote = localOnly - previouslyShared,
        removeRemote = remoteOnly intersect previouslyShared
    )
}

internal suspend fun applyNeteaseRemoteFavoriteRemovals(
    candidates: Set<Long>,
    remote: MutableSet<Long>,
    previouslyShared: MutableSet<Long>,
    report: NeteaseFavoriteSyncReport,
    isLocallyFavorited: (Long) -> Boolean,
    removeRemote: (Long) -> Unit
) {
    val queue = candidates.toList()
    for ((index, id) in queue.withIndex()) {
        currentCoroutineContext().ensureActive()
        if (isLocallyFavorited(id)) continue

        try {
            removeRemote(id)
        } catch (error: NeteaseApiException) {
            if (error.code in NETEASE_LOGIN_REQUIRED_CODES) throw error
            if (error.shouldPauseSync()) {
                report.postpone(queue.drop(index).filterNot(isLocallyFavorited))
                return
            }
            report.skip(listOf(id), error.serverMessage ?: "code ${error.code}")
            continue
        }
        remote.remove(id)
        // A confirmed removal ends the shared membership. A new local favorite can sync back.
        previouslyShared.remove(id)
    }
}
