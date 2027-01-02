package moe.ouom.neriplayer.data.local.playlist.favorites

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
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
import moe.ouom.neriplayer.data.model.settings.appearance.FavoriteHeartSource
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
    /** 已登录网易云账号的 (accountId, cookies) 列表，用于「同步到所有账号」 */
    private val accountCookies: () -> List<Pair<String, Map<String, String>>> = { emptyList() },
    /** 用给定 Cookie 造一个独立会话，避免「同步到所有账号」时改动全局当前账号 */
    private val newClient: (Map<String, String>) -> NeteaseClient = { cookies ->
        NeteaseClient.withCookies(cookies)
    },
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

    /** 点了一下红心。[login] 和 [account] 是点的时候的账号，[account] 为 null 表示那时还没读到 */
    private class Tap(val song: Long, val like: Boolean, val login: NeteaseClient.FavoriteSession?, val account: Long?) {
        fun belongsTo(current: Snapshot): Boolean =
            if (account == null) login?.isCurrent == true else account == current.account
    }

    private data class SkippedRequests(val account: Long, val requests: NeteaseFavoriteChanges)

    private val mutex = Mutex()

    /** 多账号上传只和另一次多账号上传互斥，不占用点心/普通同步的 [mutex] */
    private val refreshAllMutex = Mutex()

    /** 点红心存本机时按先后排队，和 [mutex] 分开，存本机不用等网易云 */
    private val localTaps = Mutex()

    // 本机已经改好、还没轮到发给网易云的点按，按先后排着；同步时先不动它们，否则会按旧的状态改回去
    private val waitingTaps = MutableStateFlow(emptyList<Tap>())

    // 本机改好了、但没能发给网易云的歌曲，点的时候的账号下次同步时按本机现在的样子补上；由 mutex 保护
    private var unsentTaps = emptyMap<Long, Tap>()

    // 发过请求又没收到明确的结果，或者该读的时候跳过了，snapshot 可能和网易云对不上了，下次用之前重新读一遍；由 mutex 保护
    private var snapshotIsStale = false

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
                // 改成只收藏到本机以后不会再写网易云，读到的收藏留给歌单里的红心标记
                if (target != FavoriteTarget.LOCAL) snapshot.value = null
                acceptedSongs.clear()
                unsentTaps = emptyMap()
            }
        }
    }

    /** [retrySkipped] 为 true 时，之前被网易云拒绝的歌曲也会重新尝试 */
    suspend fun refresh(retrySkipped: Boolean = false): NeteaseFavoriteSyncResult =
        reporting<NeteaseFavoriteSyncResult>({ NeteaseFavoriteSyncResult.Failed }) {
            withContext(Dispatchers.IO) { mutex.withLock { synchronize(settings.favoriteTargetFlow.first(), retrySkipped) } }
        }

    /**
     * 把本机收藏单向同步到所有已登录的网易云账号。
     *
     * 只做「本机 → 云端」的上传，不反向取消云端已有的收藏，避免不同账号或其它设备的收藏被误删。
     * 仅收藏目标为 [FavoriteTarget.BOTH] 且账号不少于两个时可用；任何账号失败整次返回失败。
     */
    suspend fun refreshAll(retrySkipped: Boolean = false): NeteaseFavoriteSyncResult =
        reporting<NeteaseFavoriteSyncResult>({ NeteaseFavoriteSyncResult.Failed }) {
            val target = settings.favoriteTargetFlow.first()
            if (target == FavoriteTarget.LOCAL) {
                NeteaseFavoriteSyncResult.Synced()
            } else {
                val accounts = accountCookies()
                if (accounts.size <= 1) {
                    withContext(Dispatchers.IO) {
                        mutex.withLock { synchronize(target, retrySkipped) }
                    }
                } else if (target != FavoriteTarget.BOTH) {
                    NeteaseFavoriteSyncResult.Failed
                } else {
                    val localIds = withContext(Dispatchers.IO) {
                        mutex.withLock {
                            val repository = requireLocalFavorites()
                            val local = localSongs(repository)
                            local.keys - podcastEpisodeIds(local)
                        }
                    }
                    refreshAllMutex.withLock {
                        withContext(Dispatchers.IO) { syncLocalIdsToAllAccounts(accounts, localIds) }
                    }
                }
            }
        }

    private suspend fun syncLocalIdsToAllAccounts(
        accounts: List<Pair<String, Map<String, String>>>,
        localIds: Set<Long>
    ): NeteaseFavoriteSyncResult {
        var skipped = 0
        var pending = 0
        var reason: String? = null
        var syncedAccounts = 0
        var failedAccounts = 0
        for ((_, cookies) in accounts) {
            currentCoroutineContext().ensureActive()
            var accountClient: NeteaseClient? = null
            try {
                val clientForAccount = newClient(cookies)
                accountClient = clientForAccount
                val session = clientForAccount.openFavoriteSession()
                if (session == null) {
                    failedAccounts++
                } else {
                    try {
                        val account = session.accountId()
                        val remote = session.likedIds(account)
                        val toAdd = (localIds - remote).toList()
                        if (toAdd.isNotEmpty()) {
                            val result = checkNotNull(addLikedSongs(clientForAccount, session, toAdd)) {
                                "NetEase liked playlist unavailable"
                            }
                            check(result.rejections.values.none { it.code in NETEASE_LOGIN_REQUIRED_CODES }) {
                                "NetEase login required"
                            }
                            // 以重新读到的收藏为准，接口返回成功但云端没出现不算同步成功
                            val confirmed = toAdd.toSet() intersect session.likedIds(account)
                            val accountReport = NeteaseFavoriteSyncReport()
                            accountReport.recordAdded(toAdd.toSet(), confirmed, result)
                            val (lost, _) = result.interruptions.entries.partition { it.value.isNetworkFailure }
                            lost.firstOrNull { it.key !in confirmed }?.let {
                                throw IOException("NetEase favorites upload interrupted: ${it.value.message}")
                            }
                            val accountResult = accountReport.toResult() as NeteaseFavoriteSyncResult.Synced
                            skipped += accountResult.skipped
                            pending += accountResult.pending
                            if (reason == null) reason = accountResult.reason
                        }
                        syncedAccounts++
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        failedAccounts++
                        NPLogger.w(TAG, "refreshAll: sync to one account failed", error)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                failedAccounts++
                NPLogger.w(TAG, "refreshAll: prepare account failed", error)
            } finally {
                accountClient?.evictConnections()
            }
        }
        return if (failedAccounts > 0 || syncedAccounts == 0) {
            NeteaseFavoriteSyncResult.Failed
        } else {
            NeteaseFavoriteSyncResult.Synced(skipped, pending, reason)
        }
    }

    /**
     * 一直看着设置：红心标记变成要看网易云时，收藏没读过或者可能旧了就马上读一次，不用等下次回到前台
     *
     * 在设置页里改、恢复备份带来的改动都算。刚启动时不读，那时回到前台的同步会读
     */
    suspend fun readWhenHeartsNeedIt() {
        heartsFollowNetease().distinctUntilChanged().drop(1).collect { needed ->
            if (needed && (favorites.first() == null || mutex.withLock { snapshotIsStale })) refresh()
        }
    }

    /** 现在登录的账号，没登录时为 0，没问到时为 null。只问账号，不读收藏 */
    suspend fun signedInAccount(): Long? = reporting<Long?>({ null }) {
        withContext(Dispatchers.IO) { client().openFavoriteSession()?.accountId() ?: 0L }
    }

    /**
     * 点红心。两边都存时先存本机，存好红心就亮，网易云随后跟上；网易云没有收下时本机照样保留，下次同步再发。
     *
     * 点了就做完，中途离开播放页也不会停在一半。[onSavedHere] 在本机存好时调用，只存网易云时不调用
     */
    suspend fun setLiked(
        song: SongItem,
        like: Boolean,
        expectedAccount: Long?,
        onSavedHere: () -> Unit = {}
    ): NeteaseFavoriteWriteResult = withContext(NonCancellable) {
        reporting<NeteaseFavoriteWriteResult>({
            NeteaseFavoriteWriteResult.Failed(neteaseFavoriteRejectionReason(it))
        }) {
            val id = FavoritesPlaylist.originalNeteaseSongId(song) ?: error("Missing NetEase song ID")
            val tap = Tap(id, like, client().openFavoriteSession(), expectedAccount)
            waitingTaps.update { it + tap }
            try {
                // 切换线程之前就排好队，连点几下时按点的先后保存
                val savedHere = localTaps.withLock { withContext(Dispatchers.IO) { saveTap(song, id, like) } }
                if (savedHere) onSavedHere()
                withContext(Dispatchers.IO) {
                    mutex.withLock { sendTap(tap, savedHere) }
                }
            } finally {
                waitingTaps.update { it - tap }
            }
            NeteaseFavoriteWriteResult.Saved
        }
    }

    /** 返回 true 表示已经存进本机；只收藏到网易云时没有要存的 */
    private suspend fun saveTap(song: SongItem, id: Long, like: Boolean): Boolean {
        val target = settings.favoriteTargetFlow.first()
        check(target != FavoriteTarget.LOCAL)
        NPLogger.i(TAG, "Set NetEase favorite: song=$id, like=$like, target=$target")
        if (target != FavoriteTarget.BOTH) return false
        val repository = requireLocalFavorites()
        if (like) repository.addToFavorites(song) else repository.removeFromFavorites(song)
        check((id in localSongs(repository)) == like) { "Could not update local favorite" }
        return true
    }

    private suspend fun sendTap(tap: Tap, savedHere: Boolean) {
        val id = tap.song
        // 后面又点了这首歌，留给最后一次发，免得被拒绝时同一首歌连着发好几遍
        if (waitingTaps.value.last { it.song == id } !== tap) return
        val target = settings.favoriteTargetFlow.first()
        // 排队时改成了只收藏到本机，存好的就不用再发
        if (target == FavoriteTarget.LOCAL && savedHere) return
        try {
            check(target != FavoriteTarget.LOCAL)
            val current = resolveSnapshotForWrite(target, tap)
            skippedRequests = skippedRequests?.let {
                it.copy(requests = it.requests.withoutRequestsIn(it.requests.requestsFor(setOf(id))))
            }
            if (savedHere) sendLocalState(current, id)
            else if ((id in current.visibleIds) != tap.like) publish(writeLiked(current, id, tap.like))
            unsentTaps -= id
        } catch (error: Exception) {
            if (savedHere) unsentTaps += id to tap
            snapshotIsStale = true
            throw error
        }
    }

    /** 让网易云和本机一致 */
    private suspend fun sendLocalState(current: Snapshot, id: Long) {
        val like = id in localSongs(requireLocalFavorites())
        val shared = settings.sharedNeteaseFavoriteIds(current.account)
        val changed = (id in current.visibleIds) != like
        if (changed) {
            // 中途意外退出时，下次同步靠它判断方向：取消的记为两边共有才会接着去网易云取消，收藏的不能记，否则会被当成已在网易云取消
            settings.setSharedNeteaseFavoriteIds(current.account, if (like) shared - id else shared + id)
            publish(writeLiked(current, id, like))
        }
        check(current.session.isCurrent)
        val isShared = if (like) {
            // 没有在云端收藏里确认过的歌曲不能记为两边共有，否则下次同步读不到它时会删掉本地收藏
            id !in acceptedIds(current.account)
        } else {
            // 上次收藏没收到响应，可能晚一点才在云端出现，记为共有才会接着取消
            !changed && id in unsentTaps
        }
        settings.setSharedNeteaseFavoriteIds(current.account, if (isShared) shared + id else shared - id)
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

    private suspend fun <T> reporting(onFailure: (Exception) -> T, action: suspend () -> T): T = try {
        action()
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        NPLogger.w(TAG, "NetEase favorite sync failed", error)
        invalidateAccount()
        onFailure(error)
    }

    private suspend fun resolveSnapshotForWrite(target: FavoriteTarget, tap: Tap): Snapshot {
        // 只读云端收藏，其他歌曲留给之后的同步：这里整个同步一遍，会按还没发出去的本机状态改动这首歌
        val current = snapshot.value?.takeIf { it.session.isCurrent && !snapshotIsStale } ?: loadSnapshot().also {
            // 两边都存时要留给同步记为共有
            if (target == FavoriteTarget.NETEASE) forgetConfirmed(it)
        }
        check(current.session.isCurrent && tap.belongsTo(current)) { "NetEase account changed" }
        return current
    }

    private suspend fun synchronize(target: FavoriteTarget, retrySkipped: Boolean): NeteaseFavoriteSyncResult.Synced {
        if (target == FavoriteTarget.LOCAL) {
            if (heartsNeedNetease()) loadSnapshot() else snapshotIsStale = true
            return NeteaseFavoriteSyncResult.Synced()
        }
        val current = loadSnapshot()
        if (target == FavoriteTarget.BOTH) return reconcile(current, retrySkipped)
        forgetConfirmed(current)
        return NeteaseFavoriteSyncResult.Synced()
    }

    /** 只收藏到本机时两边都不改，歌单里的红心标记要看网易云、又登录了，才去读一遍 */
    private suspend fun heartsNeedNetease(): Boolean =
        heartsFollowNetease().first() && client().openFavoriteSession() != null

    private fun heartsFollowNetease(): Flow<Boolean> =
        combine(settings.favoriteHeartEnabledFlow, settings.favoriteHeartSourceFlow) { enabled, source ->
            enabled && source != FavoriteHeartSource.LOCAL
        }

    private fun loadSnapshot(): Snapshot {
        val session = client().openFavoriteSession() ?: error("NetEase login required")
        val account = session.accountId()
        val ids = session.likedIds(account)
        snapshotIsStale = false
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

    private fun tappedSongs(): Set<Long> = waitingTaps.value.mapTo(mutableSetOf()) { it.song }

    private fun podcastEpisodeIds(local: Map<Long, List<SongItem>>): Set<Long> =
        local.filterValues { songs -> songs.any(FavoritesPlaylist::isNeteasePodcastEpisode) }.keys

    private suspend fun reconcile(current: Snapshot, retrySkipped: Boolean): NeteaseFavoriteSyncResult.Synced {
        val repository = requireLocalFavorites()
        val local = localSongs(repository)
        val shared = settings.sharedNeteaseFavoriteIds(current.account).toMutableSet()
        // 已接受的歌曲在云端出现后算两边共有，这样期间在本地取消的收藏才会同步到网易云
        shared += acceptedIds(current.account) intersect current.ids
        val waiting = tappedSongs()
        val unsent = unsentTaps.filterValues { it.belongsTo(current) }.keys - waiting
        shared -= unsent intersect local.keys
        shared += unsent - local.keys
        val episodes = podcastEpisodeIds(local)
        val planned = planNeteaseFavoriteChanges(local.keys - waiting, current.ids - waiting, shared).keptOnThisDevice(episodes)
        val ignored = skippedRequests?.takeIf { !retrySkipped && it.account == current.account }?.requests
        val changes = if (ignored == null) planned else planned.withoutRequestsIn(ignored)
        NPLogger.i(TAG, "NetEase favorites: local=${local.size}, remote=${current.ids.size}, shared=${shared.size}, " +
            "addLocal=${changes.addLocal.size}, removeLocal=${changes.removeLocal.size}, " +
            "addRemote=${changes.addRemote.size}, removeRemote=${changes.removeRemote.size}")
        val report = NeteaseFavoriteSyncReport()
        val remote = current.ids.toMutableSet()
        val favorites = FavoritesPlaylist.firstOrNull(repository.playlists.value)
        snapshotIsStale = changes.addRemote.isNotEmpty() || changes.removeRemote.isNotEmpty()
        try {
            for (ids in changes.addLocal.chunked(100)) {
                val songs = loadSongDetails(ids)
                // 已从网易云删除的歌曲查不到详情，跳过它们，不影响其他收藏
                report.skip(ids - songs.mapTo(mutableSetOf()) { it.id })
                check(current.session.isCurrent)
                // 取详情的时候可能又点了红心，以点的为准
                val tapped = tappedSongs()
                if (favorites != null) repository.addSongsToPlaylist(favorites.id, songs.filterNot { it.id in tapped })
            }
            val removeLocal = changes.removeLocal - tappedSongs()
            if (favorites != null && removeLocal.isNotEmpty()) {
                check(current.session.isCurrent)
                repository.removeSongsFromPlaylistByIdentity(favorites.id, removeLocal.flatMap { local[it].orEmpty() })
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
                    unsentTaps -= unsent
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
