package moe.ouom.neriplayer.data.local.playlist.favorites

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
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
import moe.ouom.neriplayer.platform.netease.mapping.parseNeteaseSongDetails

class NeteaseFavoriteSync(
    private val settings: SettingsRepository,
    private val client: () -> NeteaseClient,
    private val local: () -> LocalPlaylistRepository
) {
    data class FavoriteState(val account: Long, val ids: Set<Long>)

    private companion object {
        const val TAG = "NeteaseFavoriteSync"
    }

    private data class Snapshot(
        val session: NeteaseClient.FavoriteSession,
        val account: Long,
        val ids: Set<Long>
    )

    private val mutex = Mutex()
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

    suspend fun refresh(): Boolean = perform {
        val target = settings.favoriteTargetFlow.first()
        if (target == FavoriteTarget.LOCAL) return@perform
        val current = loadSnapshot()
        if (target == FavoriteTarget.BOTH) reconcile(current)
    }

    suspend fun setLiked(song: SongItem, like: Boolean, expectedAccount: Long?): Boolean = perform {
        val id = FavoritesPlaylist.originalNeteaseSongId(song) ?: error("Missing NetEase song ID")
        val target = settings.favoriteTargetFlow.first()
        check(target != FavoriteTarget.LOCAL)
        NPLogger.i(TAG, "Set NetEase favorite: song=$id, like=$like, target=$target")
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
        if (repository != null && shared != null) {
            check(current.session.isCurrent)
            if (like) repository.addToFavorites(song) else repository.removeFromFavorites(song)
            val savedLocally = id in localSongs(repository).keys
            check(savedLocally == like) { "Could not update local favorite" }
            settings.setSharedNeteaseFavoriteIds(current.account, if (like) shared + id else shared - id)
        }
    }

    private suspend fun perform(action: suspend () -> Unit): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            try {
                action()
                true
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                NPLogger.w(TAG, "NetEase favorite sync failed", error)
                invalidateAccount()
                false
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
        if (target == FavoriteTarget.BOTH) reconcile(loaded)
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

    private suspend fun reconcile(current: Snapshot) {
        val repository = requireLocalFavorites()
        val local = localSongs(repository)
        val shared = settings.sharedNeteaseFavoriteIds(current.account).toMutableSet()
        val changes = planNeteaseFavoriteChanges(local.keys, current.ids, shared)
        NPLogger.i(TAG, "NetEase favorites: local=${local.size}, remote=${current.ids.size}, shared=${shared.size}, " +
            "addLocal=${changes.addLocal.size}, removeLocal=${changes.removeLocal.size}, " +
            "addRemote=${changes.addRemote.size}, removeRemote=${changes.removeRemote.size}")
        val remote = current.ids.toMutableSet()
        val favorites = FavoritesPlaylist.firstOrNull(repository.playlists.value)
        var allDetailsLoaded = true
        try {
            for (ids in changes.addLocal.chunked(100)) {
                val songs = parseNeteaseSongDetails(client().getSongDetailCancellable(ids))
                    .filter { it.id in ids }
                if (songs.size != ids.size) allDetailsLoaded = false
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
            for (id in changes.addRemote intersect latestLocal.keys) {
                currentCoroutineContext().ensureActive()
                current.session.setLiked(id, true)
                remote.add(id)
            }
            applyNeteaseRemoteFavoriteRemovals(
                candidates = changes.removeRemote,
                remote = remote,
                previouslyShared = shared,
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
            withContext(NonCancellable) {
                if (current.session.isCurrent) {
                    publish(current.copy(ids = remote.toSet()))
                    val localIds = localSongs(repository).keys
                    val confirmed = (shared intersect (localIds + remote)) + (localIds intersect remote)
                    settings.setSharedNeteaseFavoriteIds(current.account, confirmed)
                }
            }
        }
        check(allDetailsLoaded) { "NetEase returned an incomplete song list" }
    }
}
