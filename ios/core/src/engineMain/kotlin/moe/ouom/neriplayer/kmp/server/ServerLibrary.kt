package moe.ouom.neriplayer.kmp.server

import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.model.playback.SongUrlResult
import moe.ouom.neriplayer.data.model.server.ServerSongRef
import moe.ouom.neriplayer.engine.network.TrafficCount
import moe.ouom.neriplayer.engine.network.TrafficSource
import moe.ouom.neriplayer.kmp.playback.Subscription
import moe.ouom.neriplayer.kmp.model.CollectionKind
import moe.ouom.neriplayer.kmp.model.CollectionRef
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.ResolvedStream
import moe.ouom.neriplayer.kmp.model.SearchPage
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.net.guarded
import moe.ouom.neriplayer.kmp.subsonic.SubsonicApi
import moe.ouom.neriplayer.kmp.together.RoomSongs
import moe.ouom.neriplayer.platform.subsonic.api.SubsonicClient
import moe.ouom.neriplayer.platform.subsonic.api.SubsonicCoverReference
import moe.ouom.neriplayer.platform.subsonic.auth.SubsonicAccounts
import moe.ouom.neriplayer.platform.subsonic.repository.ServerAlbum
import moe.ouom.neriplayer.platform.subsonic.repository.ServerArtist
import moe.ouom.neriplayer.platform.subsonic.repository.ServerCollectionKind
import moe.ouom.neriplayer.platform.subsonic.repository.ServerLibraryCategory
import moe.ouom.neriplayer.platform.subsonic.repository.SubsonicRepository
import moe.ouom.neriplayer.platform.subsonic.repository.isServerShareDisabled
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient

/** 歌手页下面的几栏。资料来自服务器连接的外部服务，取得慢，也常常没有 */
data class ServerArtistAbout(val biography: String, val songs: List<Song>, val similar: List<CollectionRef>)

/** 另一台设备存到服务器上的播放列表，[savedBy] 是那个应用的名字 */
data class ServerQueue(val songs: List<Song>, val index: Int, val positionMs: Long, val savedBy: String)

/** 在这里改过服务器上的东西。[isPlaylists] 是歌单，否则是喜欢的歌曲、专辑或歌手；[playlistKey] 是里面的歌变了的那张 */
data class ServerChange(val serverId: String, val isPlaylists: Boolean, val playlistKey: String?)

/**
 * 音乐服务器上除了浏览和放歌以外的事：歌单、星标、评分、电台、跨设备的播放列表和公开链接。
 *
 * 写入、电台和歌词都用安卓那套代码，规则只有一份；列表自己取，歌曲上才带得着专辑和歌手的链接
 */
class ServerLibrary internal constructor(
    private val scope: CoroutineScope,
    private val api: SubsonicApi,
    client: OkHttpClient = TrafficCount.client(TrafficSource.CONTENT).build()
) {
    internal val accounts = SubsonicAccounts()
    internal val repository = SubsonicRepository(accounts, SubsonicClient(client))
    private val editor get() = repository.editor
    private val session get() = repository.session

    fun observeChanges(onChange: (ServerChange) -> Unit): Subscription = Subscription(scope.launch {
        editor.changes.collect { change ->
            val playlist = change.playlistId?.let { CollectionRef(Platform.SUBSONIC, CollectionKind.PLAYLIST, "${change.profileId}/$it", "").key }
            onChange(ServerChange(change.profileId, change.category == ServerLibraryCategory.PLAYLISTS, playlist))
        }
    })

    // region 歌单

    /** 当前账号能往里加歌的歌单 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun ownPlaylists(serverId: String): List<CollectionRef> = ask { api.playlists(serverId).filter { it.isEditable } }

    /** 只有这台服务器自己的歌能放进去 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun createPlaylist(serverId: String, name: String, songs: List<Song>) =
        ask { editor.createPlaylist(serverId, named(name), items(songs)) }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun renamePlaylist(ref: CollectionRef, name: String) = ask { editor.renamePlaylist(ref.toAlbum(), named(name)) }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun setPlaylistPublic(ref: CollectionRef, isPublic: Boolean) = ask { editor.setPlaylistPublic(ref.toAlbum(), isPublic) }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun deletePlaylist(ref: CollectionRef) = ask { editor.deletePlaylist(ref.toAlbum()) }

    /** 返回新加了几首，已经有的不重复加 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun addToPlaylist(ref: CollectionRef, songs: List<Song>): Int = ask { editor.addToPlaylist(ref.toAlbum(), items(songs)) }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun removeFromPlaylist(ref: CollectionRef, songs: List<Song>): Int = ask { editor.removeFromPlaylist(ref.toAlbum(), items(songs)) }

    private fun named(name: String): String = name.trim().ifEmpty { throw NeriException(ErrorKind.NAME_INVALID, "playlist name is empty") }

    // endregion

    // region 星标和评分

    /** 专辑或歌手有没有加星标 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun isStarred(ref: CollectionRef): Boolean = ask {
        if (ref.kind == CollectionKind.ARTIST) editor.isStarred(ref.toArtist()) else editor.isStarred(ref.toAlbum())
    }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun setStarred(ref: CollectionRef, starred: Boolean) = ask {
        if (ref.kind == CollectionKind.ARTIST) editor.setStarred(ref.toArtist(), starred) else editor.setStarred(ref.toAlbum(), starred)
    }

    /** 当前账号打的分，一到五，没打过是零 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun rating(song: Song): Int = ask { editor.rating(song.reference()) }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun setRating(song: Song, rating: Int) = ask { editor.setRating(song.reference(), rating) }

    // endregion

    // region 流派、喜欢的专辑和歌手、相似的歌

    @Throws(NeriException::class, CancellationException::class)
    suspend fun genres(serverId: String): List<CollectionRef> = ask { api.genres(serverId) }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun starredAlbums(serverId: String): List<CollectionRef> = ask { api.starred(serverId).albums }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun starredArtists(serverId: String): List<CollectionRef> = ask { api.starred(serverId).artists }

    /** 和一首歌、一张专辑或一位歌手相似的歌。服务器没有连接外部服务时是空的 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun similarSongs(song: Song): List<Song> = ask {
        if (song.isStation) emptyList() else api.similarSongs(song.id, ofArtist = false).filter { it.key != song.key }
    }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun similarSongs(ref: CollectionRef): List<Song> = ask {
        if (ref.kind == CollectionKind.ARTIST) return@ask api.similarSongs(ref.id, ofArtist = true)
        // 协议只保证认得歌曲的编号，所以从专辑的第一首出发。没有外部数据时，服务器可能只拿这一首来凑数
        val seed = api.detail(ref).songs.firstOrNull() ?: return@ask emptyList()
        api.similarSongs(seed.id, ofArtist = false).filter { it.key != seed.key }
    }

    /** 哪一样取不到就空着哪一样，两样都取不到才算失败 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun about(artist: CollectionRef): ServerArtistAbout = ask {
        coroutineScope {
            val songs = async { settled { api.topSongs(artist) } }
            val info = settled { repository.artistInfo(artist.toArtist()) }
            val top = songs.await()
            if (info.isFailure && top.isFailure) info.getOrThrow()
            ServerArtistAbout(info.getOrNull()?.biography.orEmpty(), top.getOrNull().orEmpty(), info.getOrNull()?.similar.orEmpty().map { it.toRef() })
        }
    }

    private suspend fun <T> settled(block: suspend () -> T): Result<T> = try {
        Result.success(block())
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Result.failure(error)
    }

    // endregion

    // region 电台

    @Throws(NeriException::class, CancellationException::class)
    suspend fun stations(serverId: String): List<Song> = ask {
        repository.catalog(serverId, ServerLibraryCategory.RADIO, force = true).songs.map(RoomSongs::toSong)
    }

    /** 地址可能被管理员改过，每次放之前都重新问 */
    internal suspend fun stationStream(station: Song): ResolvedStream = asking {
        when (val found = repository.playback(RoomSongs.convert(station))) {
            is SongUrlResult.Success -> ResolvedStream(url = found.url, mimeType = found.mimeType, cacheKey = station.key, isLive = true)
            is SongUrlResult.RequiresLogin -> throw NeriException(ErrorKind.LOGIN_REQUIRED, "music server account is gone")
            else -> throw NeriException(ErrorKind.UNAVAILABLE, "the station has no address")
        }
    }

    // endregion

    // region 跨设备的播放列表、公开链接和扫描

    /** 没有存过时为空 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun savedQueue(serverId: String): ServerQueue? = ask {
        session.playQueue(serverId)?.let { queue -> ServerQueue(queue.songs.map(RoomSongs::toSong), queue.currentIndex, queue.positionMs, queue.changedBy) }
    }

    /** 只有这台服务器的歌能存上去，返回存了几首 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun saveQueue(serverId: String, songs: List<Song>, index: Int, positionMs: Long): Int =
        ask { session.savePlayQueue(serverId, songs.map(RoomSongs::convert), index, positionMs) }

    /** 拿到链接的人不登录也能听 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun shareLink(song: Song): String = ask { sharing { session.share(song.reference()) } }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun shareLink(ref: CollectionRef): String = ask { sharing { session.share(ref.toAlbum()) } }

    private suspend fun sharing(block: suspend () -> String): String = try {
        block()
    } catch (error: Exception) {
        if (isServerShareDisabled(error)) throw NeriException(ErrorKind.SHARING_OFF, "sharing is off on this server", error)
        throw error
    }

    /** 要管理员账号。服务器在后台慢慢扫，这里不等 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun startScan(serverId: String) = ask { session.startScan(serverId) }

    // endregion

    /** 服务器带逐字时间的歌词，没有逐字的也照样给 */
    internal suspend fun lyrics(song: Song): List<LyricEntry> = asking { repository.lyrics(RoomSongs.convert(song)) }

    /** 安卓同步来的封面写着服务器的地址，但不带登录信息，直接请求会被拒绝。不是这种写法时返回空 */
    internal fun coverReference(url: String): String? {
        val reference = url.takeIf { COVER_MARK in it }?.toHttpUrlOrNull()?.let(SubsonicCoverReference::parse) ?: return null
        return accounts.coverOwner(reference)?.let { "${SubsonicApi.COVER_SCHEME}${it.id}/${reference.coverArtId}" }
    }

    private suspend fun <T> ask(block: suspend () -> T): T = guarded { withContext(Dispatchers.Default) { asking { block() } } }

    private fun items(songs: List<Song>): List<SongItem> = songs.filter { it.platform == Platform.SUBSONIC && !it.isStation }.map(RoomSongs::convert)

    private fun Song.reference(): ServerSongRef = ServerSongRef(id.substringBefore('/'), id.substringAfter('/'))

    private fun CollectionRef.toAlbum() = ServerAlbum(
        id.substringBefore('/'), id.substringAfter('/'), title, subtitle, null, trackCount,
        if (kind == CollectionKind.PLAYLIST) ServerCollectionKind.PLAYLIST else ServerCollectionKind.ALBUM
    )

    private fun CollectionRef.toArtist() = ServerArtist(id.substringBefore('/'), id.substringAfter('/'), title, null, trackCount)

    private fun ServerArtist.toRef() = CollectionRef(
        Platform.SUBSONIC, CollectionKind.ARTIST, "$profileId/$id", name, coverUrl = imageUrl?.let { coverReference(it) ?: it }, trackCount = albumCount
    )

    private companion object {
        const val COVER_MARK = "#neri-cover="
    }
}
