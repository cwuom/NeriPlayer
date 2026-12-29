package moe.ouom.neriplayer.kmp.server

import android.content.SharedPreferences
import android.os.SystemClock
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.favorites.ServerFavoriteRecords
import moe.ouom.neriplayer.data.local.playlist.favorites.ServerFavoriteSync
import moe.ouom.neriplayer.data.local.playlist.favorites.ServerFavorites
import moe.ouom.neriplayer.data.local.playlist.favorites.SubsonicServerFavorites
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.model.server.ServerSongRef
import moe.ouom.neriplayer.kmp.playback.Subscription
import moe.ouom.neriplayer.kmp.library.Database
import moe.ouom.neriplayer.kmp.library.LibraryContext
import moe.ouom.neriplayer.kmp.library.LibraryStore
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.net.guarded
import moe.ouom.neriplayer.kmp.netease.runCatchingApi
import moe.ouom.neriplayer.kmp.subsonic.SubsonicApi
import moe.ouom.neriplayer.kmp.together.RoomSongs

/** [HELD] 是服务器上一下子少了很多喜欢的歌，本机先全部留着，等用户决定 */
enum class ServerLikesStatus { IDLE, SYNCING, SYNCED, HELD, FAILED }

/**
 * “我喜欢的音乐”和音乐服务器上加了星标的歌互相保持一致，默认关闭。
 *
 * 判断和写入都是安卓那套代码，这里给它看 iOS 的曲库，并在曲库提交时记下用户点了什么
 */
class ServerLikes internal constructor(
    private val scope: CoroutineScope,
    private val context: LibraryContext,
    library: LibraryStore,
    server: ServerFavorites,
    preferences: () -> SharedPreferences,
    described: suspend (List<SongItem>) -> List<Song>,
    onChange: suspend () -> Unit,
    clock: () -> Long = SystemClock::elapsedRealtime
) {
    /** 界面还没说开没开之前是空的。先当成关着会把上次的记录清掉 */
    private val enabled = MutableStateFlow<Boolean?>(null)

    /**
     * 刚换过服务器，还可能换回来。对过就改了两边的收藏，换回来也收不回，所以这时当成一台服务器都没有，用户点的只记下。
     * 正对到一半的马上取消：名单是从原来的账号读的，剩下的不能写到换上来的账号里。继续之后从头对一遍
     */
    private val held = MutableStateFlow(false)
    private val records = ServerFavoriteRecords(preferences)
    private val local = LocalPlaylistRepository(library, described, onChange)
    private val sync = ServerFavoriteSync(enabled.filterNotNull(), Settled(server, held), records, clock) { local }

    val isOn: Boolean get() = enabled.value == true

    /** 应用启动时调用一次，之后一直跟着 */
    internal fun start() {
        context.database.onFavoritesChange = ::note
        scope.launch(Dispatchers.Default) { context.revision.collect { if (isOn) runCatchingApi { local.reload() } else local.forget() } }
        scope.launch(Dispatchers.Default) { held.collectLatest { sync.observe() } }
    }

    fun setEnabled(on: Boolean) {
        enabled.value = on
    }

    fun hold(on: Boolean) {
        held.value = on
    }

    /** 回到前台时调用；刚对过就跳过 */
    @Throws(NeriException::class, CancellationException::class)
    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun refresh() = guarded {
        if (enabled.value != null) withContext(Dispatchers.Default) { held.mapLatest { sync.refresh() }.first() }
    }

    fun observe(onChange: (ServerLikesStatus) -> Unit): Subscription = Subscription(scope.launch {
        sync.status.collect { onChange(ServerLikesStatus.valueOf(it.name)) }
    })

    /** 还在曲库的事务里，新的列表公开之前一定已经记下 */
    private fun note(before: List<String>, after: List<String>, byUser: Boolean) {
        val kept = before.toHashSet().also { it.retainAll(after.toHashSet()) }
        records.record(playlist(before - kept), playlist(after - kept), byUser)
    }

    private fun playlist(keys: List<String>): List<LocalPlaylist> =
        listOf(LocalPlaylist(Database.FAVORITES_ID, "", keys.mapTo(mutableListOf(), ::stub), modifiedAt = 0))

    /** 记录只看歌是哪台服务器的哪一首，不用把整首读出来 */
    private fun stub(key: String): SongItem {
        val id = key.removePrefix(SERVER_KEYS).takeIf { it != key && !it.startsWith(Song.STATION) }
        val media = id?.let { ServerSongRef(it.substringBefore('/'), it.substringAfter('/')).mediaUri }
        return SongItem(id = 0, name = "", artist = "", album = "", albumId = 0, durationMs = 0, coverUrl = null, mediaUri = media)
    }

    private class Settled(server: ServerFavorites, held: Flow<Boolean>) : ServerFavorites by server {
        override val profileIds: Flow<List<String>> =
            combine(server.profileIds, held) { ids, isHeld -> if (isHeld) emptyList() else ids }.distinctUntilChanged()
    }

    internal companion object {
        private const val SERVER_KEYS = "subsonic:"

        fun create(
            scope: CoroutineScope, context: LibraryContext, library: LibraryStore, servers: ServerLibrary, api: SubsonicApi,
            preferences: () -> SharedPreferences, onChange: suspend () -> Unit
        ) = ServerLikes(scope, context, library, SubsonicServerFavorites { servers.repository }, preferences, { api.described(it) }, onChange)

        /** 共用代码里的歌没有专辑和歌手的编号，重新取一遍换上带编号的；取不到也不耽误加进来 */
        private suspend fun SubsonicApi.described(items: List<SongItem>): List<Song> {
            val songs = items.map(RoomSongs::toSong)
            val full = songs.filter { it.platform == Platform.SUBSONIC }.map { it.id.substringBefore('/') }.distinct()
                .flatMap { runCatchingApi { starred(it).songs }.orEmpty() }.associateBy { it.key }
            return songs.map { full[it.key] ?: it }
        }
    }
}
