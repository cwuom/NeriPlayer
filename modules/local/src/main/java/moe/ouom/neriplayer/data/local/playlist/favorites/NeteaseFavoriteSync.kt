package moe.ouom.neriplayer.data.local.playlist.favorites

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.model.settings.playback.FavoriteTarget
import moe.ouom.neriplayer.data.settings.SettingsRepository
import moe.ouom.neriplayer.platform.library.likeNeteaseSong
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient
import moe.ouom.neriplayer.platform.netease.api.client.neteaseApiFailureOrNull
import moe.ouom.neriplayer.platform.netease.mapping.parseNeteaseSongDetails
import moe.ouom.neriplayer.platform.netease.playlist.NeteasePlaylistBatchAddResult
import moe.ouom.neriplayer.platform.netease.playlist.addNeteaseLikedSongIds
import org.json.JSONObject
import java.io.IOException

class NeteaseFavoriteSync(
    private val settings: SettingsRepository,
    private val client: () -> NeteaseClient,
    private val addLikedSongs: suspend (
        NeteaseClient,
        NeteaseClient.FavoriteSession,
        List<Long>
    ) -> NeteasePlaylistBatchAddResult? = { client, session, ids ->
        addNeteaseLikedSongIds(
            client = client,
            songIds = ids,
            pause = { Thread.sleep(it) },
            isSameAccount = session::isCurrent,
            addToPlaylist = session::addToPlaylist
        )
    },
    private val likeSong: suspend (NeteaseClient, NeteaseClient.FavoriteSession, Long) -> Unit =
        { client, session, id -> likeNeteaseSong(client, session, id) },
    private val local: () -> LocalPlaylistRepository
) {
    data class FavoriteState(val account: Long, val ids: Set<Long>)

    private companion object {
        const val TAG = "NeteaseFavoriteSync"
    }

    private data class Snapshot(
        val session: NeteaseClient.FavoriteSession,
        val account: Long,
        val ids: Set<Long>,
        // 网易云已接受、但 ids 里还没读到的歌曲：红心照常亮着，但不能当作云端已有
        val pending: Set<Long> = emptySet()
    ) {
        val visibleIds: Set<Long>
            get() = ids + pending
    }

    private data class SkippedRequests(val account: Long, val requests: NeteaseFavoriteChanges)

    private val mutex = Mutex()

    // 每次回到前台都会自动同步，没有成功过的请求只在手动同步时重试；由 mutex 保护
    private var skippedRequests: SkippedRequests? = null

    // 网易云已接受、但还没在云端收藏里读到的歌曲，留给之后的同步确认；由 mutex 保护。
    // 每次打开的 FavoriteSession 都是新对象，按账号记录才能在多次同步之间生效
    private val acceptedSongs = mutableMapOf<Long, Set<Long>>()
    private val snapshot = MutableStateFlow<Snapshot?>(null)

    val favorites = snapshot.map {
        it?.takeIf { value -> value.session.isCurrent }?.let { value -> FavoriteState(value.account, value.visibleIds) }
    }

    fun invalidateAccount() {
        snapshot.update { it?.takeIf { value -> value.session.isCurrent } }
    }

    suspend fun setTarget(target: FavoriteTarget) {
        mutex.withLock {
            if (settings.favoriteTargetFlow.first() != target) {
                settings.setFavoriteTarget(target)
                snapshot.value = null
                acceptedSongs.clear()
            }
        }
    }

    /** [retrySkipped] 为 true 时，之前被网易云拒绝的歌曲也会重新尝试 */
    suspend fun refresh(retrySkipped: Boolean = false): NeteaseFavoriteSyncResult =
        perform<NeteaseFavoriteSyncResult>({ NeteaseFavoriteSyncResult.Failed }) {
            val target = settings.favoriteTargetFlow.first()
            if (target == FavoriteTarget.LOCAL) NeteaseFavoriteSyncResult.Synced() else synchronize(target, retrySkipped)
        }

    suspend fun setLiked(
        song: SongItem,
        like: Boolean,
        expectedAccount: Long?
    ): NeteaseFavoriteWriteResult = perform<NeteaseFavoriteWriteResult>({
        NeteaseFavoriteWriteResult.Failed(neteaseFavoriteRejectionReason(it))
    }) {
        val id = FavoritesPlaylist.originalNeteaseSongId(song) ?: error("Missing NetEase song ID")
        val target = settings.favoriteTargetFlow.first()
        check(target != FavoriteTarget.LOCAL)
        NPLogger.i(TAG, "Set NetEase favorite: song=$id, like=$like, target=$target")
        val current = resolveSnapshotForWrite(target, expectedAccount)
        val repository = if (target == FavoriteTarget.BOTH) requireLocalFavorites() else null
        val shared = repository?.let { settings.sharedNeteaseFavoriteIds(current.account) }
        // 取消前先记为两边共有：中途意外退出时，下次同步会接着移除本地收藏
        val before = shared?.takeIf { !like && repository != null && id in localSongs(repository) }
        if (before != null) settings.setSharedNeteaseFavoriteIds(current.account, before + id)
        if ((id in current.visibleIds) != like) {
            publish(restoringShared(current.account, before) { writeLiked(current, id, like) })
        }
        skippedRequests = skippedRequests?.let {
            it.copy(requests = it.requests.withoutRequestsIn(it.requests.requestsFor(setOf(id))))
        }
        if (repository != null && shared != null) {
            check(current.session.isCurrent)
            if (like) repository.addToFavorites(song) else repository.removeFromFavorites(song)
            val savedLocally = id in localSongs(repository).keys
            check(savedLocally == like) { "Could not update local favorite" }
            // 没有在云端收藏里确认过的歌曲不能记为两边共有，否则下次同步读不到它时会删掉本地收藏
            val confirmed = like && id !in acceptedIds(current.account)
            settings.setSharedNeteaseFavoriteIds(current.account, if (confirmed) shared + id else shared - id)
        }
        NeteaseFavoriteWriteResult.Saved
    }

    /** [write] 失败时恢复 [shared]，否则下次同步读不到这首歌时会删掉没能取消的本地收藏 */
    private suspend fun <T> restoringShared(account: Long, shared: Set<Long>?, write: suspend () -> T): T = try {
        write()
    } catch (error: Exception) {
        if (shared != null) withContext(NonCancellable) { settings.setSharedNeteaseFavoriteIds(account, shared) }
        throw error
    }

    private suspend fun writeLiked(current: Snapshot, id: Long, like: Boolean): Snapshot {
        if (like) {
            likeSong(client(), current.session, id)
            // 已经接受就先亮起红心，不等重新读取
            publish(current.copy(pending = current.pending + id))
        } else {
            current.session.setLiked(id, false)
        }
        // 接口回成功但没有写进去的歌曲一旦记为两边共有，下次同步会当成在网易云取消了而删掉本地收藏
        val unconfirmed = like && !isListedByNetease(current, id)
        fun Set<Long>.withSong(included: Boolean) = if (included) this + id else this - id
        acceptedSongs[current.account] = acceptedIds(current.account).withSong(unconfirmed)
        return current.copy(
            ids = current.ids.withSong(like && !unconfirmed),
            pending = current.pending.withSong(unconfirmed)
        )
    }

    /** 网易云已经接受，读取失败不算收藏失败，留给之后的同步确认 */
    private fun isListedByNetease(current: Snapshot, id: Long): Boolean = try {
        id in current.session.likedIds(current.account)
    } catch (error: Exception) {
        // 换了账号就不是读取失败：歌曲进的是原来的账号，不能当作现在的账号收藏成功
        if (!current.session.isCurrent) throw error
        NPLogger.w(TAG, "Could not read the added favorite back: song=$id", error)
        false
    }

    private suspend fun <T> perform(onFailure: (Exception) -> T, action: suspend () -> T): T = withContext(Dispatchers.IO) {
        mutex.withLock {
            try {
                action()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                NPLogger.w(TAG, "NetEase favorite sync failed", error)
                invalidateAccount()
                onFailure(error)
            }
        }
    }

    private suspend fun resolveSnapshotForWrite(target: FavoriteTarget, expectedAccount: Long?): Snapshot {
        val active = snapshot.value?.takeIf { it.session.isCurrent }
        if (expectedAccount != null) {
            return checkNotNull(active?.takeIf { it.account == expectedAccount })
        }
        if (active != null) return active
        synchronize(target, retrySkipped = false)
        return checkNotNull(snapshot.value?.takeIf { it.session.isCurrent })
    }

    private suspend fun synchronize(target: FavoriteTarget, retrySkipped: Boolean): NeteaseFavoriteSyncResult.Synced {
        val current = loadSnapshot()
        if (target == FavoriteTarget.BOTH) return reconcile(current, retrySkipped)
        forgetConfirmed(current)
        return NeteaseFavoriteSyncResult.Synced()
    }

    private fun loadSnapshot(): Snapshot {
        val session = client().openFavoriteSession() ?: error("NetEase login required")
        val account = session.accountId()
        val ids = session.likedIds(account)
        return Snapshot(session, account, ids, pending = acceptedIds(account) - ids).also(::publish)
    }

    private fun publish(value: Snapshot) {
        snapshot.update { if (value.session.isCurrent) value else it }
    }

    private suspend fun requireLocalFavorites(): LocalPlaylistRepository = local().also {
        check(it.awaitInitialized()) { "Local favorites unavailable" }
    }

    private fun localSongs(repository: LocalPlaylistRepository): Map<Long, List<SongItem>> =
        localSongs(repository.playlists.value)

    private fun localSongs(playlists: List<LocalPlaylist>): Map<Long, List<SongItem>> =
        localNeteaseFavoriteSongs(FavoritesPlaylist.firstOrNull(playlists)?.songs.orEmpty())

    private suspend fun reconcile(current: Snapshot, retrySkipped: Boolean): NeteaseFavoriteSyncResult.Synced {
        val repository = requireLocalFavorites()
        val local = localSongs(repository)
        val shared = settings.sharedNeteaseFavoriteIds(current.account).toMutableSet()
        // 已接受的歌曲在云端出现后算两边共有，这样期间在本地取消的收藏才会同步到网易云
        shared += acceptedIds(current.account) intersect current.ids
        val planned = planNeteaseFavoriteChanges(local.keys, current.ids, shared)
        val ignored = skippedRequests?.takeIf { !retrySkipped && it.account == current.account }?.requests
        val changes = if (ignored == null) planned else planned.withoutRequestsIn(ignored)
        NPLogger.i(TAG, "NetEase favorites: local=${local.size}, remote=${current.ids.size}, shared=${shared.size}, " +
            "addLocal=${changes.addLocal.size}, removeLocal=${changes.removeLocal.size}, " +
            "addRemote=${changes.addRemote.size}, removeRemote=${changes.removeRemote.size}")
        val report = NeteaseFavoriteSyncReport()
        val remote = current.ids.toMutableSet()
        val favorites = FavoritesPlaylist.firstOrNull(repository.playlists.value)
        try {
            for (ids in changes.addLocal.chunked(100)) {
                val songs = loadSongDetails(ids)
                // 已从网易云删除的歌曲查不到详情，跳过它们，不影响其他收藏
                report.skip(ids - songs.mapTo(mutableSetOf()) { it.id })
                check(current.session.isCurrent)
                if (favorites != null) repository.addSongsToPlaylist(favorites.id, songs)
            }
            if (favorites != null && changes.removeLocal.isNotEmpty()) {
                check(current.session.isCurrent)
                repository.removeSongsFromPlaylistByIdentity(
                    favorites.id,
                    changes.removeLocal.flatMap { local[it].orEmpty() }
                )
            }
            var observedPlaylists = repository.playlists.value
            var latestLocal = localSongs(observedPlaylists)
            val throttled = addRemoteFavorites(current, changes.addRemote intersect latestLocal.keys, remote, report)
            // 添加时已被限流，本轮不再继续发送取消收藏
            if (throttled) report.postpone(changes.removeRemote - localSongs(repository).keys)
            applyNeteaseRemoteFavoriteRemovals(
                candidates = if (throttled) emptySet() else changes.removeRemote,
                remote = remote,
                previouslyShared = shared,
                report = report,
                isLocallyFavorited = { id ->
                    val playlists = repository.playlists.value
                    if (playlists !== observedPlaylists) {
                        observedPlaylists = playlists
                        latestLocal = localSongs(playlists)
                    }
                    id in latestLocal
                },
                removeRemote = { id -> current.session.setLiked(id, false) }
            )
        } finally {
            val stillIgnored = planned.requestedIds - changes.requestedIds
            skippedRequests = SkippedRequests(current.account, planned.requestsFor(stillIgnored + report.skipped))
            withContext(NonCancellable) {
                if (current.session.isCurrent) {
                    val localIds = localSongs(repository).keys
                    val pending = acceptedIds(current.account) intersect (localIds - remote)
                    publish(current.copy(ids = remote.toSet(), pending = pending))
                    val confirmed = (shared intersect (localIds + remote)) + (localIds intersect remote)
                    settings.setSharedNeteaseFavoriteIds(current.account, confirmed)
                    // 共有关系保存后才能忘掉：中途换账号时留着它们，换回来还能继续取消
                    forgetConfirmed(current)
                }
            }
        }
        return report.toResult()
    }

    private suspend fun loadSongDetails(ids: List<Long>): List<SongItem> {
        val response = client().getSongDetailCancellable(ids)
        neteaseApiFailureOrNull(JSONObject(response))?.let { throw it }
        return parseNeteaseSongDetails(response).filter { it.id in ids }
    }

    /** 返回 true 表示网易云已经限流，本轮不应再发送其他写入 */
    private suspend fun addRemoteFavorites(
        current: Snapshot,
        ids: Set<Long>,
        remote: MutableSet<Long>,
        report: NeteaseFavoriteSyncReport
    ): Boolean {
        if (ids.isEmpty()) return false
        val result = checkNotNull(addLikedSongs(client(), current.session, ids.toList())) {
            "NetEase liked playlist unavailable"
        }
        val accepted = acceptedIds(current.account) + result.addedIds
        acceptedSongs[current.account] = accepted
        check(result.rejections.values.none { it.code in NETEASE_LOGIN_REQUIRED_CODES }) { "NetEase login required" }
        // 以重新读到的收藏为准：没生效的歌曲一旦记为两边共有，下次同步会把本地收藏当成已取消而删掉
        val confirmed = ids intersect current.session.likedIds(current.account)
        remote += confirmed
        acceptedSongs[current.account] = accepted - confirmed
        report.recordAdded(ids, confirmed, result)
        val (lost, throttled) = result.interruptions.entries.partition { it.value.isNetworkFailure }
        // 响应丢失但云端已保存的歌曲不算失败
        lost.firstOrNull { it.key !in confirmed }?.let {
            throw IOException("NetEase favorites upload interrupted: ${it.value.message}")
        }
        return throttled.isNotEmpty()
    }

    private fun acceptedIds(account: Long): Set<Long> = acceptedSongs[account].orEmpty()

    /** 不再等待这次已经在云端读到的歌曲 */
    private fun forgetConfirmed(current: Snapshot) {
        acceptedSongs[current.account] = acceptedIds(current.account) - current.ids
    }
}
