package moe.ouom.neriplayer.data.local.playlist.sourcesync

import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSourceFetchResult
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSource
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceType

/**
 * 一轮同步里和平台的全部往来，几张歌单绑了同一个来源时共用一份结果
 *
 * 平台明确拒绝以后，这一轮不再问它，轮到的来源都按没读到处理
 */
internal class PlaylistSourceSyncRound(
    private val gateway: PlaylistSourceRemoteGateway,
    private val throttleOf: (PlaylistSyncSourceType) -> Semaphore
) {
    private val results = HashMap<String, PlaylistSourceFetchResult>()
    private val confirmed = HashSet<String>()
    private val refusals = HashMap<PlaylistSyncSourceType, PlaylistSourceFetchResult.Failed>()

    suspend fun read(source: PlaylistSyncSource, forceRefresh: Boolean): PlaylistSourceFetchResult {
        results[source.sourceKey]?.let { return it }
        val result = ask(source.sourceType) { gateway.fetchSource(source, forceRefresh) }
        // “没变化”是和这张歌单自己上次的记录比出来的，别的歌单用不上
        if (result !is PlaylistSourceFetchResult.Unchanged) results[source.sourceKey] = result
        return result
    }

    /** 写入会让本轮共用的列表和移除核对一起过期 */
    suspend fun refresh(source: PlaylistSyncSource): PlaylistSourceFetchResult {
        results.remove(source.sourceKey)
        confirmed.remove(source.sourceKey)
        return read(source, forceRefresh = true)
    }

    /**
     * 来源里少了 [previousKeys] 里的歌时再核对一次；要删歌都得先过这里
     *
     * 平时不多发请求。前后两遍列出的歌一首不差，才证明得了少的那几首已经移出。
     * 对不上、没问到或没登录就改成只加不删，核对时提到过的歌也算还在，等下次再说
     */
    suspend fun confirmRemovals(
        source: PlaylistSyncSource,
        snapshot: PlaylistSourceFetchResult,
        previousKeys: Collection<String>
    ): PlaylistSourceFetchResult {
        if (snapshot !is PlaylistSourceFetchResult.Updated || !snapshot.lacksAnyOf(previousKeys) || source.sourceKey in confirmed) return snapshot
        val check = if (gateway.hasLogin(source.sourceType)) ask(source.sourceType) { gateway.listMembers(source) } else null
        if (check.confirms(snapshot)) {
            confirmed += source.sourceKey
            return snapshot
        }
        return snapshot.unconfirmed(check).also { results[source.sourceKey] = it }
    }

    private suspend fun ask(
        type: PlaylistSyncSourceType,
        request: suspend () -> PlaylistSourceFetchResult
    ): PlaylistSourceFetchResult {
        // 没有真的问过，不留原因，下一轮才排得到前面
        refusals[type]?.let { return it.copy(message = null) }
        val answer = throttleOf(type).withPermit { request() }
        answer.failure()?.takeIf { it.refused }?.let { refusals[type] = it }
        return answer
    }
}

/**
 * 从什么时候起就没读过，最久的先读；上次自己出了错的排到最后
 *
 * 不然排在前面的来源一直被拒绝时，同一个平台的其他来源永远轮不到
 */
internal fun PlaylistSyncSource.waitingSinceMs(): Long = if (lastErrorMessage == null) lastSyncedAt else Long.MAX_VALUE

private fun PlaylistSourceFetchResult.failure(): PlaylistSourceFetchResult.Failed? = when (this) {
    is PlaylistSourceFetchResult.Failed -> this
    is PlaylistSourceFetchResult.Updated -> shortfall
    is PlaylistSourceFetchResult.Unchanged -> null
}

private fun PlaylistSourceFetchResult.Updated.lacksAnyOf(previousKeys: Collection<String>): Boolean =
    complete && !memberKeys().containsAll(previousKeys)

private fun PlaylistSourceFetchResult?.confirms(snapshot: PlaylistSourceFetchResult.Updated): Boolean =
    this is PlaylistSourceFetchResult.Updated && complete && memberKeys() == snapshot.memberKeys()

/** 不留签名，下次从头再读 */
private fun PlaylistSourceFetchResult.Updated.unconfirmed(check: PlaylistSourceFetchResult?): PlaylistSourceFetchResult.Updated {
    val known = memberKeys()
    val mentioned = (check as? PlaylistSourceFetchResult.Updated)?.members().orEmpty().filterNot { it.stableKey() in known }
    return copy(
        snapshotSignature = "",
        unavailableSongs = unavailableSongs + mentioned,
        complete = false,
        shortfall = check?.failure()
    )
}

private fun PlaylistSourceFetchResult.Updated.members(): List<SongItem> = songs + unavailableSongs

private fun PlaylistSourceFetchResult.Updated.memberKeys(): Set<String> = members().mapTo(HashSet()) { it.stableKey() }
