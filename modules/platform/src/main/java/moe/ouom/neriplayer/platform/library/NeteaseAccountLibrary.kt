package moe.ouom.neriplayer.platform.library

import java.io.IOException
import kotlinx.coroutines.CancellationException
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.netease.playlist.NeteaseRemotePlaylist
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient
import moe.ouom.neriplayer.platform.netease.api.client.neteaseApiFailureOrNull
import moe.ouom.neriplayer.platform.netease.mapping.parseNeteaseSearchSongs
import moe.ouom.neriplayer.platform.netease.mapping.parseNeteaseSongDetails
import moe.ouom.neriplayer.platform.netease.playlist.NETEASE_PLAYLIST_ADD_BATCH_SIZE
import moe.ouom.neriplayer.platform.netease.playlist.NeteasePlaylistSync
import moe.ouom.neriplayer.platform.netease.playlist.NeteasePlaylistSyncMessage
import moe.ouom.neriplayer.platform.netease.playlist.NeteasePlaylistsRefusedException
import moe.ouom.neriplayer.platform.netease.playlist.parseNeteaseTrackIdsFromPlaylistDetail
import moe.ouom.neriplayer.platform.netease.playlist.resolveLikedNeteasePlaylistId
import moe.ouom.neriplayer.platform.netease.playlist.resolveNeteaseSongId
import moe.ouom.neriplayer.platform.playlistimport.match.ImportTrackCandidate
import moe.ouom.neriplayer.platform.playlistimport.match.scoreImportTrack
import org.json.JSONObject

private const val PLATFORM = "NetEase"
private const val DETAIL_BATCH = 100

class NeteaseAccountLibrary(private val client: NeteaseClient, private val pauseMs: Long = WRITE_PAUSE_MS) : AccountLibrary {
    private val sync = NeteasePlaylistSync(Thread::sleep, once = true, message = ::refusal)

    override val signedIn: Boolean get() = client.hasLogin()

    override suspend fun playlists(): List<AccountPlaylist> = ask {
        ownPlaylists().map { AccountPlaylist(it.id.toString(), it.name, it.trackCount, it.liked, it.coverUrl) }
    }

    /** 界面上直接显示网易云的原话，给模组的只有状态码 */
    private suspend fun ownPlaylists(): List<NeteaseRemotePlaylist> = try {
        sync.fetchNeteaseRemotePlaylists(client)
    } catch (refused: NeteasePlaylistsRefusedException) {
        throw IOException("$PLATFORM refused the request with code ${refused.code}", refused)
    }

    override suspend fun songs(playlistId: String): List<SongItem> = ask { details(songIds(playlistNumber(playlistId))) }

    override suspend fun find(playlistId: String, songs: List<SongItem>): List<SongItem> = ask {
        val present = songIds(playlistNumber(playlistId)).toHashSet()
        details(songs.map(::songId).distinct().filter(present::contains))
    }

    /** 已经从网易云下架的歌查不到详情，只有它们可以少。整批没查到时不能当作歌单里没有这些歌 */
    private suspend fun details(ids: List<Long>): List<SongItem> = ids.chunked(DETAIL_BATCH).flatMap { some ->
        val answer = client.getSongDetailCancellable(some)
        neteaseApiFailureOrNull(JSONObject(answer))?.let { throw it }
        val known = parseNeteaseSongDetails(answer).associateBy(SongItem::id)
        some.mapNotNull(known::get)
    }

    override suspend fun search(query: String): List<SongItem> = ask {
        parseNeteaseSearchSongs(client.searchSongsCancellable(query))
    }

    override suspend fun match(wanted: ImportTrackCandidate): AccountSongMatch? =
        bestMatch(wanted, ::search, { entry, song -> scoreImportTrack(entry, song.asCandidate()).score }, { it })

    override suspend fun create(title: String): String = ask { session().createPlaylist(title).toString() }

    override suspend fun add(playlistId: String, songs: List<SongItem>): Int = ask {
        val result = sync.syncSongsToNeteasePlaylist(client, playlistNumber(playlistId), songs)
        result.message?.let { throw IOException(it) }
        if (result.added == 0 && result.failed > 0) throw IOException(neteaseSongsNotAdded(result.rejectionCode))
        result.added
    }

    /** “我喜欢的音乐”不能当普通歌单删，要一首首取消喜欢。先定下是哪个账号再去读，读的时候换了账号就写不进去 */
    override suspend fun remove(playlistId: String, songs: List<SongItem>): Int = ask {
        val session = session()
        val playlist = playlistNumber(playlistId)
        val present = songIds(playlist).toHashSet()
        val ids = songs.map(::songId).distinct().filter(present::contains)
        if (ids.isEmpty()) return@ask 0
        val liked = resolveLikedNeteasePlaylistId(client) ?: throw IOException("the list of liked songs could not be found, try again later")
        if (liked == playlist) inSteps(ids, 1, pauseMs) { session.setLiked(it.single(), false) }
        else inSteps(ids, NETEASE_PLAYLIST_ADD_BATCH_SIZE, pauseMs) { session.removeFromPlaylist(playlist, it) }
    }

    override suspend fun setLiked(song: SongItem, liked: Boolean): Unit = ask {
        val session = session()
        if (liked) likeNeteaseSong(client, session, songId(song), once = true) else session.setLiked(songId(song), false)
    }

    private suspend fun songIds(playlist: Long): List<Long> {
        val parsed = parseNeteaseTrackIdsFromPlaylistDetail(client.getPlaylistDetailCancellable(playlist))
        if (!parsed.success || (parsed.trackIds.isEmpty() && parsed.trackCount > 0)) throw IOException("the playlist $playlist could not be read")
        return parsed.trackIds
    }

    private fun songId(song: SongItem): Long =
        resolveNeteaseSongId(song) ?: throw IOException("${song.name} is not a song from $PLATFORM")

    private fun session(): NeteaseClient.FavoriteSession =
        client.openFavoriteSession(once = true) ?: throw IOException("not signed in to $PLATFORM")

    /** 请求进行到一半换了账号时，会话抛的是 IllegalStateException */
    private suspend fun <T> ask(request: suspend () -> T): T = accountRequest(PLATFORM) {
        requireSignedIn(signedIn, PLATFORM)
        try {
            request()
        } catch (changed: IllegalStateException) {
            if (changed is CancellationException) throw changed
            throw IOException("$PLATFORM could not be asked: ${changed.message}", changed)
        }
    }
}

/** 全都已经在里面不算出错 */
private fun refusal(message: NeteasePlaylistSyncMessage): String? = when (message) {
    NeteasePlaylistSyncMessage.ALL_SYNCED, NeteasePlaylistSyncMessage.EMPTY_SONGS -> null
    NeteasePlaylistSyncMessage.NO_SUPPORTED_SONGS -> "none of these songs can be added on $PLATFORM"
    NeteasePlaylistSyncMessage.LOGIN_REQUIRED -> "not signed in to $PLATFORM"
}
