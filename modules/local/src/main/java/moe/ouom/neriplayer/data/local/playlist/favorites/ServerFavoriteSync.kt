package moe.ouom.neriplayer.data.local.playlist.favorites

import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.playlist.history.LocalPlaylistHistoryHint
import moe.ouom.neriplayer.platform.subsonic.repository.ServerSongStar

/**
 * 让音乐服务器上喜欢的歌曲和「我喜欢的音乐」保持一致，默认关闭，由用户在账号页开启
 *
 * 往服务器上只写用户亲手点的喜欢和取消，再补上两边各自多出来的歌；从本机移除之前先向服务器逐首核实
 */
class ServerFavoriteSync(
    private val enabled: Flow<Boolean>,
    private val server: ServerFavorites,
    private val records: ServerFavoriteRecords,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
    private val local: () -> LocalPlaylistRepository
) {
    /** [HELD]：服务器上一次少了很多喜欢的歌，本机没有跟着删，等用户决定 */
    enum class Status { IDLE, SYNCING, SYNCED, HELD, FAILED }

    private class Outcome(val local: Set<String>, val complete: Boolean)

    private val mutex = Mutex()
    private val mutableStatus = MutableStateFlow(Status.IDLE)
    val status: StateFlow<Status> = mutableStatus.asStateFlow()

    // 以下由 mutex 保护
    private var settled: ServerFavoriteIds = emptyMap()
    private var seenProfiles = emptySet<String>()
    private var lastSyncAt: Long? = null

    // 服务器上已经没有的歌曲，重新收藏或重启应用之前不再重复提交
    private val unknown = mutableMapOf<String, Set<String>>()

    /** 随应用一直运行：开关打开、账号变化或本地收藏变化后同步 */
    @OptIn(FlowPreview::class)
    suspend fun observe() = enabled.distinctUntilChanged().collectLatest { on ->
        if (!on) {
            // 关掉期间两边各自变化，之前的记录不能再用来判断哪边取消了收藏
            reset()
            return@collectLatest
        }
        withContext(Dispatchers.IO) { records.start() }
        val repository = local()
        // 歌单一时读不出来就等它恢复，否则直到重启应用都不再监听
        while (!repository.awaitInitialized()) {
            mutableStatus.value = Status.FAILED
            delay(RETRY_DELAY_MS)
        }
        combine(repository.playlists.map(::serverFavoriteIds), server.profileIds) { ids, profiles -> ids to profiles }
            .distinctUntilChanged()
            .flowOn(Dispatchers.Default)
            .debounce(LOCAL_CHANGE_DELAY_MS)
            .retryWhen { error, _ ->
                NPLogger.w(TAG, "音乐服务器账号不可用，收藏同步稍后重试", error)
                mutableStatus.value = Status.FAILED
                delay(RETRY_DELAY_MS)
                true
            }
            .collect { (ids, profiles) ->
                syncAll(profiles) {
                    seenProfiles != profiles.toSet() || profiles.any { ids[it].orEmpty() != settled[it] || records.read(it).taps.isNotEmpty() }
                }
            }
    }

    /** 回到前台时调用；刚同步过就跳过 */
    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun refresh() {
        // 同步到一半关掉开关时立即停下，不再往服务器写
        enabled.distinctUntilChanged().transformLatest { on -> if (on) refreshNow(); emit(Unit) }.first()
    }

    private suspend fun refreshNow() {
        try {
            syncAll(server.profileIds.first()) { lastSyncAt?.let { clock() - it >= REFRESH_INTERVAL_MS } != false }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            NPLogger.w(TAG, "音乐服务器账号不可用，跳过收藏同步", error)
            mutableStatus.value = Status.FAILED
        }
    }

    // 用户会靠关掉再打开来重新合并，关掉后马上又打开时也要清完
    private suspend fun reset() = withContext(NonCancellable + Dispatchers.IO) {
        mutex.withLock {
            records.clear()
            settled = emptyMap()
            seenProfiles = emptySet()
            unknown.clear()
            lastSyncAt = null
            mutableStatus.value = Status.IDLE
        }
    }

    private suspend fun syncAll(profileIds: List<String>, needed: () -> Boolean) = withContext(Dispatchers.IO) {
        mutex.withLock {
            // 关掉开关时记录已经清空，还在排队的那次同步不能再写回去
            if (!records.isActive() || !needed()) return@withLock
            val repository = local()
            if (!repository.awaitInitialized()) return@withLock
            mutableStatus.value = Status.SYNCING
            var failed = false
            val expected = mutableMapOf<String, Set<String>>()
            for (profileId in profileIds) {
                try {
                    val outcome = reconcile(profileId, repository)
                    expected[profileId] = outcome.local
                    failed = failed || !outcome.complete
                } catch (error: Exception) {
                    // 账号改动会取消共用的目录请求，那只算这台服务器失败；自己被取消时才停下
                    if (!currentCoroutineContext().isActive) {
                        mutableStatus.value = Status.IDLE
                        throw error
                    }
                    NPLogger.w(TAG, "音乐服务器收藏同步失败: profile=$profileId", error)
                    failed = true
                }
            }
            settled = expected
            // 连不上的服务器也算在内，移除它之后才会重新算出状态
            seenProfiles = profileIds.toSet()
            // 没成功的下次回到前台就重试，不受间隔限制
            lastSyncAt = if (failed) null else clock()
            // 等用户决定的提示不能被别的歌或别的服务器的失败盖住
            val held = profileIds.any { records.read(it).held }
            mutableStatus.value = when {
                profileIds.isEmpty() -> Status.IDLE
                held -> Status.HELD
                failed -> Status.FAILED
                else -> Status.SYNCED
            }
        }
    }

    /**
     * 给出同步后本地应有的歌曲
     *
     * 每一步的结果都马上记下，中途失败时没做完的下次接着做，做完的不会重来，也不会被当成新的改动。
     * 核实要逐首联网，最容易失败，所以放在最后
     */
    private suspend fun reconcile(profileId: String, repository: LocalPlaylistRepository): Outcome {
        val remoteSongs = starredSongs(profileId)
        val remote = remoteSongs.keys
        // 先读列表再读记录：点击总是先记下再公开，不会只看到歌没了却不知道是用户取消的
        val local = serverFavorites(repository, profileId).keys
        val record = records.read(profileId)
        val plan = planServerFavorites(local, remote, record)
        NPLogger.i(TAG, "音乐服务器收藏: profile=$profileId, local=${local.size}, remote=${remote.size}, known=${record.known.size}, " +
            "taps=${record.taps.size}, addLocal=${plan.addLocal.size}, lost=${plan.lost.size}, " +
            "star=${plan.star.size}, unstar=${plan.unstar.size}, held=${plan.held}")
        if (plan.held != record.held) records.save(profileId, record.known, plan.held)

        if (plan.addLocal.isNotEmpty()) withContext(FROM_SERVER) {
            repository.addSongsToPlaylist(favorites(repository).id, plan.addLocal.mapNotNull(remoteSongs::get))
        }
        records.save(profileId, remote + record.known, plan.held)
        records.settle(profileId, remote intersect record.taps.filterValues { it }.keys, liked = true)

        val push = pushToServer(profileId, repository, plan, remote)
        // 用户可能刚把缺的歌补齐了。拖到下次再看，中间又取消一首就永远等不到齐的时候
        if (plan.held) records.read(profileId).let { now -> if (now.missingFrom(push.remote).isEmpty()) records.save(profileId, now.known, held = false) }
        val removed = checkLost(profileId, repository, plan.lost - push.remote)
        return Outcome(local + plan.addLocal - removed, complete = push.refused.isEmpty())
    }

    private class Push(val remote: Set<String>, val refused: Set<String>)

    /** 把本机多出来的歌和用户的取消写到服务器，再以重新读到的列表为准 */
    private suspend fun pushToServer(
        profileId: String,
        repository: LocalPlaylistRepository,
        plan: ServerFavoritePlan,
        remote: Set<String>
    ): Push {
        val liked = records.read(profileId).taps.filterValues { it }.keys
        val star = plan.star - (unknown[profileId].orEmpty() - liked)
        if (star.isEmpty() && plan.unstar.isEmpty()) return Push(remote, refused = emptySet())
        val written = mapOf(true to mutableSetOf<String>(), false to mutableSetOf())
        val refused = mutableSetOf<String>()
        for ((starred, songIds) in listOf(true to star, false to plan.unstar)) {
            val done = written.getValue(starred)
            val result = server.setStarred(profileId, songIds, starred,
                // 写很多首要花些时间，用户可能又改了主意
                stillWanted = { ids -> serverFavorites(repository, profileId).keys.let { now -> ids.filter { (it in now) == starred } } },
                accepted = { ids -> done += ids; records.settle(profileId, ids, starred) })
            done += result.unknown
            records.settle(profileId, result.unknown, liked = starred, starred = false)
            refused += result.refused
        }
        val remoteNow = starredSongs(profileId, reread = false).keys
        // 有的服务器对没有的歌也答成功。没加上星标的歌不能算服务器有过，否则下次会当成被取消，把本机的收藏删掉
        val absent = written.getValue(true) - remoteNow
        records.forget(profileId, absent)
        unknown[profileId] = (unknown[profileId].orEmpty() - remoteNow + absent) intersect serverFavorites(repository, profileId).keys
        // 收下了取消却还列着的，不能当成服务器上新加的收藏再搬回本机
        records.settle(profileId, written.getValue(false) intersect remoteNow, liked = true)
        return Push(remoteNow, refused)
    }

    /**
     * 逐首核实服务器列表里不见了的歌，返回从本机移除的
     *
     * 星标可能还在，只是文件暂时读不到，这样的歌两边都不动；没问到的留到下次
     */
    private suspend fun checkLost(profileId: String, repository: LocalPlaylistRepository, lost: Set<String>): Set<String> {
        val answers = mutableMapOf<String, ServerSongStar>()
        // 每次换个顺序，前面总有问不出结果的歌时，后面的也能轮到
        val failure = runCatching {
            for (id in lost.shuffled().take(MAX_CHECKED_SONGS)) answers[id] = server.starOf(profileId, id)
        }.exceptionOrNull()
        if (failure is CancellationException) throw failure
        val songs = serverFavorites(repository, profileId)
        // 核实期间用户又点了喜欢的歌要留下
        val removed = (answers.filterValues { it == ServerSongStar.UNSTARRED }.keys intersect songs.keys) - records.read(profileId).taps.keys
        if (removed.isNotEmpty()) withContext(FROM_SERVER) {
            repository.removeSongsFromPlaylistByIdentity(favorites(repository).id, removed.flatMap { songs[it].orEmpty() })
        }
        records.forget(profileId, answers.filterValues { it == ServerSongStar.UNSTARRED || it == ServerSongStar.GONE }.keys)
        failure?.let { throw it }
        return removed
    }

    private suspend fun starredSongs(profileId: String, reread: Boolean = true): Map<String, SongItem> =
        server.starred(profileId, reread).mapNotNull { song -> song.serverRef()?.let { it.songId to song } }.toMap()

    private fun favorites(repository: LocalPlaylistRepository): LocalPlaylist =
        checkNotNull(FavoritesPlaylist.firstOrNull(repository.playlists.value)) { "Local favorites unavailable" }

    private fun serverFavorites(repository: LocalPlaylistRepository, profileId: String): Map<String, List<SongItem>> =
        favorites(repository).songs.mapNotNull { song -> song.serverRef()?.takeIf { it.profileId == profileId }?.let { it.songId to song } }
            .groupBy({ it.first }, { it.second })

    private companion object {
        const val TAG = "ServerFavoriteSync"
        const val LOCAL_CHANGE_DELAY_MS = 800L
        const val REFRESH_INTERVAL_MS = 60_000L
        const val RETRY_DELAY_MS = 60_000L

        /** 标明是同步带来的改动：不算用户点的，操作记录里也能分辨和撤销 */
        val FROM_SERVER = LocalPlaylistHistoryHint(action = null, fromSync = true)
    }
}
