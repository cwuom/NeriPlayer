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
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient
import moe.ouom.neriplayer.platform.netease.api.client.neteaseApiFailureOrNull
import moe.ouom.neriplayer.platform.netease.mapping.parseNeteaseSongDetails
import moe.ouom.neriplayer.platform.netease.playlist.NeteasePlaylistBatchAddResult
import moe.ouom.neriplayer.platform.netease.playlist.addNeteaseLikedSongIds
import org.json.JSONObject

class NeteaseFavoriteSync(
    private val settings: SettingsRepository,
    private val client: () -> NeteaseClient,
    private val addLikedSongs: suspend (
        NeteaseClient,
        NeteaseClient.FavoriteSession,
        List<Long>
    ) -> NeteasePlaylistBatchAddResult? = { client, session, ids ->
        addNeteaseLikedSongIds(client, ids, pause = { Thread.sleep(it) }, isSameAccount = session::isCurrent)
    },
    private val local: () -> LocalPlaylistRepository
) {
    data class FavoriteState(val account: Long, val ids: Set<Long>)

    private data class Snapshot(
        val session: NeteaseClient.FavoriteSession,
        val account: Long,
        val ids: Set<Long>
    )

    private data class SkippedSongs(val session: NeteaseClient.FavoriteSession, val ids: Set<Long>)

    private val mutex = Mutex()

    // 每次回到前台都会自动同步，网易云已经拒绝过的歌曲只在手动同步时重试；由 mutex 保护
    private var skippedSongs: SkippedSongs? = null
    private val snapshot = MutableStateFlow<Snapshot?>(null)

    val favorites = snapshot.map {
        it?.takeIf { value -> value.session.isCurrent }?.let { value -> FavoriteState(value.account, value.ids) }
    }

    fun invalidateAccount() {
        snapshot.update { it?.takeIf { value -> value.session.isCurrent } }
    }

    suspend fun setTarget(target: FavoriteTarget) {
        mutex.withLock {
            if (settings.favoriteTargetFlow.first() != target) {
                settings.setFavoriteTarget(target)
                snapshot.value = null
            }
        }
    }

    /** [retrySkipped] 为 true 时，之前被网易云拒绝的歌曲也会重新尝试 */
    suspend fun refresh(retrySkipped: Boolean = false): NeteaseFavoriteSyncResult =
        perform<NeteaseFavoriteSyncResult>(NeteaseFavoriteSyncResult.Failed) {
            val target = settings.favoriteTargetFlow.first()
            if (target == FavoriteTarget.LOCAL) return@perform NeteaseFavoriteSyncResult.Synced()
            val current = loadSnapshot()
            if (target == FavoriteTarget.BOTH) reconcile(current, retrySkipped) else NeteaseFavoriteSyncResult.Synced()
        }

    suspend fun setLiked(song: SongItem, like: Boolean, expectedAccount: Long?): Boolean = perform(false) {
        val id = FavoritesPlaylist.originalNeteaseSongId(song) ?: error("Missing NetEase song ID")
        val target = settings.favoriteTargetFlow.first()
        check(target != FavoriteTarget.LOCAL)
        val current = resolveSnapshotForWrite(target, expectedAccount)
        val repository = if (target == FavoriteTarget.BOTH) requireLocalFavorites() else null
        val shared = repository?.let { settings.sharedNeteaseFavoriteIds(current.account) }
        if (repository != null && shared != null && !like && id in localSongs(repository)) {
            settings.setSharedNeteaseFavoriteIds(current.account, shared + id)
        }
        if ((id in current.ids) != like) {
            current.session.setLiked(id, like)
            publish(current.copy(ids = if (like) current.ids + id else current.ids - id))
        }
        skippedSongs = skippedSongs?.let { it.copy(ids = it.ids - id) }
        if (repository != null && shared != null) {
            check(current.session.isCurrent)
            if (like) repository.addToFavorites(song) else repository.removeFromFavorites(song)
            val savedLocally = id in localSongs(repository).keys
            check(savedLocally == like) { "Could not update local favorite" }
            settings.setSharedNeteaseFavoriteIds(current.account, if (like) shared + id else shared - id)
        }
        true
    }

    private suspend fun <T> perform(onFailure: T, action: suspend () -> T): T = withContext(Dispatchers.IO) {
        mutex.withLock {
            try {
                action()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                NPLogger.w(TAG, "NetEase favorite sync failed: ${error.message}", error)
                invalidateAccount()
                onFailure
            }
        }
    }

    private suspend fun resolveSnapshotForWrite(target: FavoriteTarget, expectedAccount: Long?): Snapshot {
        val active = snapshot.value?.takeIf { it.session.isCurrent }
        if (expectedAccount != null) {
            return checkNotNull(active?.takeIf { it.account == expectedAccount })
        }
        if (active != null) return active
        val loaded = loadSnapshot()
        if (target == FavoriteTarget.BOTH) reconcile(loaded, retrySkipped = false)
        return checkNotNull(snapshot.value?.takeIf { it.session.isCurrent && it.account == loaded.account })
    }

    private fun loadSnapshot(): Snapshot {
        val session = client().openFavoriteSession() ?: error("NetEase login required")
        val account = session.accountId()
        return Snapshot(session, account, session.likedIds(account)).also(::publish)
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
        val ignored = skippedSongs?.takeIf { !retrySkipped && it.session === current.session }?.ids.orEmpty()
        val changes = planNeteaseFavoriteChanges(local.keys, current.ids, shared).withoutRequestsFor(ignored)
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
            addRemoteFavorites(current, changes.addRemote intersect latestLocal.keys, remote, report)
            applyNeteaseRemoteFavoriteRemovals(
                candidates = changes.removeRemote,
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
            skippedSongs = SkippedSongs(current.session, ignored + report.skipped)
            withContext(NonCancellable) {
                if (current.session.isCurrent) {
                    publish(current.copy(ids = remote.toSet()))
                    val localIds = localSongs(repository).keys
                    val confirmed = (shared intersect (localIds + remote)) + (localIds intersect remote)
                    settings.setSharedNeteaseFavoriteIds(current.account, confirmed)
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

    private suspend fun addRemoteFavorites(
        current: Snapshot,
        ids: Set<Long>,
        remote: MutableSet<Long>,
        report: NeteaseFavoriteSyncReport
    ) {
        if (ids.isEmpty()) return
        val result = checkNotNull(addLikedSongs(client(), current.session, ids.toList())) {
            "NetEase liked playlist unavailable"
        }
        check(result.rejections.values.none { it.code in NETEASE_LOGIN_REQUIRED_CODES }) { "NetEase login required" }
        // 以重新读到的收藏为准：没生效的歌曲一旦记为两边共有，下次同步会把本地收藏当成已取消而删掉
        val confirmed = current.session.likedIds(current.account)
        remote.clear()
        remote += confirmed
        report.recordAdded(ids, confirmed, result)
    }

    private companion object {
        const val TAG = "NeteaseFavoriteSync"
    }
}
