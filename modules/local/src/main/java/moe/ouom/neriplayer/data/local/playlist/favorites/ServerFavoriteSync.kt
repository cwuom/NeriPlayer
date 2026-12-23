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
import moe.ouom.neriplayer.data.identity.identity
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.model.server.ServerSongRef

/** 每台服务器上被喜欢的歌曲 ID */
internal typealias ServerFavoriteIds = Map<String, Set<String>>

/**
 * 让音乐服务器上喜欢的歌曲和「我喜欢的音乐」保持一致，默认关闭，由用户在账号页开启
 *
 * 不拦截每个收藏按钮，只看「我喜欢的音乐」里服务器歌曲的变化，所以播放页、通知栏、多选和其他设备同步过来的改动都会生效
 */
class ServerFavoriteSync(
    private val enabled: Flow<Boolean>,
    private val server: ServerFavorites,
    private val shared: ServerFavoriteSharedStore,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
    private val local: () -> LocalPlaylistRepository
) {
    /** [HELD]：一边突然少了很多收藏，这部分没有跟着删，等用户决定 */
    enum class Status { IDLE, SYNCING, SYNCED, HELD, FAILED }

    private class Outcome(val local: Set<String>, val held: Boolean)

    private val mutex = Mutex()
    private val mutableStatus = MutableStateFlow(Status.IDLE)
    val status: StateFlow<Status> = mutableStatus.asStateFlow()

    // 以下由 mutex 保护
    private var settled: ServerFavoriteIds = emptyMap()
    private var lastSyncAt: Long? = null

    // 服务器不接受的歌曲（多半已从曲库移除），重新收藏之前不再重复请求
    private val rejected = mutableMapOf<String, Set<String>>()

    // 不在喜欢列表里、但没有被取消的歌曲，多半是文件暂时读不到；重新出现之前不再逐首询问
    private val unavailable = mutableMapOf<String, Set<String>>()

    // 上一轮正在标星、正在取消，还没确认结果的歌曲
    private val starring = mutableMapOf<String, Set<String>>()
    private val removing = mutableMapOf<String, Set<String>>()

    /** 随应用一直运行：开关打开、账号变化或本地收藏变化后同步 */
    @OptIn(FlowPreview::class)
    suspend fun observe() = enabled.distinctUntilChanged().collectLatest { on ->
        if (!on) {
            // 关掉期间两边各自变化，之前的共同记录不能再用来判断谁取消了收藏
            reset()
            return@collectLatest
        }
        val repository = local()
        if (!repository.awaitInitialized()) return@collectLatest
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
            .collect { (ids, profiles) -> syncAll(profiles) { profiles.any { ids[it].orEmpty() != settled[it] } } }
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
            shared.clear()
            settled = emptyMap()
            listOf(rejected, unavailable, starring, removing).forEach { it.clear() }
            lastSyncAt = null
            mutableStatus.value = Status.IDLE
        }
    }

    private suspend fun syncAll(profileIds: List<String>, needed: () -> Boolean) = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (profileIds.isEmpty() || !needed()) return@withLock
            val repository = local()
            if (!repository.awaitInitialized()) return@withLock
            mutableStatus.value = Status.SYNCING
            var failed = false
            var held = false
            val expected = mutableMapOf<String, Set<String>>()
            for (profileId in profileIds) {
                try {
                    reconcile(profileId, repository).let { expected[profileId] = it.local; held = held || it.held }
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
            lastSyncAt = clock()
            mutableStatus.value = if (failed) Status.FAILED else if (held) Status.HELD else Status.SYNCED
        }
    }

    /** 给出同步后本地应有的歌曲；中途失败时保留原来的共同记录，下次会接着做完 */
    private suspend fun reconcile(profileId: String, repository: LocalPlaylistRepository): Outcome {
        val remoteSongs = starredSongs(profileId)
        val favorites = checkNotNull(FavoritesPlaylist.firstOrNull(repository.playlists.value)) { "Local favorites unavailable" }
        val localSongs = favorites.serverSongs(profileId)
        val known = knownShared(profileId, localSongs.keys, remoteSongs.keys)
        rejected.keep(profileId) { it in localSongs }
        unavailable.keep(profileId) { it !in remoteSongs }
        val planned = planServerFavoriteChanges(localSongs.keys, remoteSongs.keys, known,
            rejected[profileId].orEmpty(), unavailable[profileId].orEmpty())
        // 文件暂时读不到的歌也会从列表里消失，确认是被取消的才从本机删除
        val (unstarred, missing) = planned.removeLocal.partition { server.isUnstarred(profileId, it) }
        unavailable[profileId] = unavailable[profileId].orEmpty() + missing
        val changes = planned.copy(removeLocal = unstarred.toSet())
        NPLogger.i(TAG, "音乐服务器收藏: profile=$profileId, local=${localSongs.size}, remote=${remoteSongs.size}, shared=${known.size}, " +
            "addLocal=${changes.addLocal.size}, removeLocal=${changes.removeLocal.size}, addRemote=${changes.addRemote.size}, " +
            "removeRemote=${changes.removeRemote.size}, missing=${missing.size}, held=${changes.held}")
        if (changes.addLocal.isNotEmpty()) {
            repository.addSongsToPlaylist(favorites.id, changes.addLocal.mapNotNull(remoteSongs::get))
        }
        if (changes.removeLocal.isNotEmpty()) {
            repository.removeSongsFromPlaylistByIdentity(favorites.id, changes.removeLocal.flatMap { localSongs[it].orEmpty() })
        }
        fun localNow() = FavoritesPlaylist.firstOrNull(repository.playlists.value)?.serverSongs(profileId)?.keys.orEmpty()
        // 用户在同步途中可能又改了主意，以发出请求前的本地收藏为准
        val star = changes.addRemote intersect localNow()
        starring[profileId] = star
        server.setStarred(profileId, star, true)
        val unstar = changes.removeRemote - localNow()
        val removed = changes.removeLocal + unstar
        removing[profileId] = removed
        server.setStarred(profileId, unstar, false)
        val expectedLocal = localSongs.keys + changes.addLocal - changes.removeLocal
        // 以重新读到的列表为准：没生效的歌一旦记成两边共有，下次就会把本地收藏当成被取消而删掉
        val remoteNow = if (star.isEmpty() && unstar.isEmpty()) remoteSongs.keys
            else starredSongs(profileId).keys
        rejected[profileId] = rejected[profileId].orEmpty() + (star - remoteNow)
        val localAfter = localNow()
        // 同步途中用户又取消的歌要继续记为共有，下一轮才会同步到服务器，而不是被当成新歌加回来；重新收藏的歌则相反
        val agreed = known - (removed intersect localAfter) + (expectedLocal intersect remoteNow)
        shared.write(profileId, agreed intersect (localAfter + remoteNow))
        starring.remove(profileId)
        removing.remove(profileId)
        return Outcome(expectedLocal, changes.held)
    }

    /** 上次同步后两边都有的歌，加上上一轮没收到答复、现在才看得出结果的改动 */
    private fun knownShared(profileId: String, local: Set<String>, remote: Set<String>): Set<String> {
        // 取消到一半的歌又出现在本机，是用户重新收藏了它，不能再当成被服务器取消
        val readded = removing[profileId].orEmpty() intersect local
        // 标星其实已经生效的歌，本机又没有了，是用户取消了它，不能再加回来
        val starred = starring[profileId].orEmpty() intersect remote
        val recorded = shared.read(profileId)
        return (recorded - readded + starred).also { if (it != recorded) shared.write(profileId, it) }
    }

    private inline fun MutableMap<String, Set<String>>.keep(profileId: String, wanted: (String) -> Boolean) {
        this[profileId] = this[profileId].orEmpty().filterTo(mutableSetOf(), wanted)
    }

    private suspend fun starredSongs(profileId: String): Map<String, SongItem> =
        server.starred(profileId).mapNotNull { song -> song.serverRef()?.let { it.songId to song } }.toMap()

    private companion object {
        const val TAG = "ServerFavoriteSync"
        const val LOCAL_CHANGE_DELAY_MS = 800L
        const val REFRESH_INTERVAL_MS = 60_000L
        const val RETRY_DELAY_MS = 60_000L
    }
}

/** 重新导入的下载文件只在来源标记里留着服务器身份，歌单去重也把它当成同一首 */
private fun SongItem.serverRef(): ServerSongRef? = ServerSongRef.fromMediaUri(identity().mediaUri)

private fun LocalPlaylist.serverSongs(profileId: String): Map<String, List<SongItem>> = songs.mapNotNull { song ->
    song.serverRef()?.takeIf { it.profileId == profileId }?.let { it.songId to song }
}.groupBy({ it.first }, { it.second })

internal fun serverFavoriteIds(playlists: List<LocalPlaylist>): ServerFavoriteIds =
    FavoritesPlaylist.firstOrNull(playlists)?.songs.orEmpty().mapNotNull(SongItem::serverRef)
        .groupBy({ it.profileId }, { it.songId }).mapValues { it.value.toSet() }
