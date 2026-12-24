package moe.ouom.neriplayer.platform.library

import java.io.IOException
import java.security.MessageDigest
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicPlaylistTrack
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicSearchResult
import moe.ouom.neriplayer.platform.playlistimport.match.ImportTrackCandidate
import moe.ouom.neriplayer.platform.playlistimport.match.scoreImportTrack
import moe.ouom.neriplayer.platform.youtube.api.client.YOUTUBE_MUSIC_LIKED_PLAYLIST
import moe.ouom.neriplayer.platform.youtube.api.client.YouTubeMusicClient
import moe.ouom.neriplayer.platform.youtube.api.client.YouTubeMusicPlaylistEdits
import moe.ouom.neriplayer.platform.youtube.api.client.YouTubeMusicPlaylistRow
import moe.ouom.neriplayer.platform.youtube.api.transport.buildYouTubeMusicMediaUri
import moe.ouom.neriplayer.platform.youtube.api.transport.stableYouTubeMusicId
import moe.ouom.neriplayer.platform.youtube.api.transport.youtubeMusicThumbnailUrl

private const val PLATFORM = "YouTube Music"

class YouTubeAccountLibrary(private val client: YouTubeMusicClient, private val pauseMs: Long = WRITE_PAUSE_MS) : AccountLibrary {
    /** 一次修改从读歌单到最后一批写入都用同一份，只认开始时的那个账号 */
    private fun edits(account: String = client.account) = YouTubeMusicPlaylistEdits(client.signedInRequests(account))

    override val signedIn: Boolean get() = client.signedIn

    override suspend fun playlists(): List<AccountPlaylist> = reading { account ->
        client.getLibraryPlaylists(resolveMissingTrackCounts = false, requireAll = true).mapNotNull {
            val id = it.playlistId.ifBlank { it.browseId.removePrefix("VL") }
            val liked = id == YOUTUBE_MUSIC_LIKED_PLAYLIST
            if (it.saved && !liked) null
            else AccountPlaylist(if (liked) likedId(account) else id, it.title, it.trackCount ?: 0, liked, it.coverUrl.ifBlank { null })
        }
    }

    /**
     * “喜欢”在每个账号里都叫 LM，所以交出去的编号带着账号的标记。换过账号以后旧编号就认不出来了，
     * 存着它的模组不会把歌加到另一个账号里。标记由登录信息算出来，倒推不回去
     */
    private fun likedId(account: String): String =
        "$YOUTUBE_MUSIC_LIKED_PLAYLIST-" + MessageDigest.getInstance("SHA-256").digest(account.toByteArray())
            .take(MARK_BYTES).joinToString("") { "%02x".format(it) }

    private fun listId(playlistId: String, account: String): String = when {
        playlistId == likedId(account) -> YOUTUBE_MUSIC_LIKED_PLAYLIST
        playlistId.substringBefore('-') != YOUTUBE_MUSIC_LIKED_PLAYLIST -> playlistId
        else -> throw IOException("$playlistId is not a playlist of the account that is signed in now, look it up again")
    }

    /** 读到一半换了账号时，读到的说不清是谁的 */
    private suspend fun <T> reading(request: suspend (account: String) -> T): T = ask {
        val account = client.account
        request(account).also { if (client.account != account) throw IOException("$PLATFORM account changed") }
    }

    override suspend fun songs(playlistId: String): List<SongItem> = reading { account ->
        // 用户选择不在界面上显示的歌也在歌单里，少了它们，照着这份名单同步就会出错
        val playlist = client.getPlaylistDetail(listId(playlistId, account), includeHiddenTracks = true)
        if (!playlist.fullyLoaded) throw IOException("the playlist $playlistId could not be read completely, try again later")
        playlist.tracks.map(YouTubeMusicPlaylistTrack::toAccountSong)
    }

    override suspend fun find(playlistId: String, songs: List<SongItem>): List<SongItem> {
        val wanted = songs.map(::videoId).toHashSet()
        return songs(playlistId).filter { it.audioId in wanted }
    }

    override suspend fun search(query: String): List<SongItem> = ask {
        client.search(query).map(YouTubeMusicSearchResult::toAccountSong)
    }

    override suspend fun match(wanted: ImportTrackCandidate): AccountSongMatch? =
        bestMatch(wanted, ::search, { entry, song -> scoreImportTrack(entry, song.asCandidate()).score }, { it })

    override suspend fun create(title: String): String = ask { edits().create(title) }

    override suspend fun add(playlistId: String, songs: List<SongItem>): Int = editing(playlistId) { edits, list ->
        val present = edits.rows(list).mapTo(HashSet(), YouTubeMusicPlaylistRow::videoId)
        val wanted = songs.map(::videoId).distinct().filterNot(present::contains)
        if (list == YOUTUBE_MUSIC_LIKED_PLAYLIST) inSteps(wanted, 1, pauseMs) { edits.setLiked(it.single(), true) }
        else inSteps(wanted, YouTubeMusicPlaylistEdits.MAX_ACTIONS, pauseMs) { edits.add(list, it) }
    }

    /** 加过几遍就删几遍 */
    override suspend fun remove(playlistId: String, songs: List<SongItem>): Int = editing(playlistId) { edits, list ->
        val unwanted = songs.map(::videoId).toHashSet()
        val rows = edits.rows(list).filter { it.videoId in unwanted }
        val done = if (list == YOUTUBE_MUSIC_LIKED_PLAYLIST) inSteps(rows, 1, pauseMs) { edits.setLiked(it.single().videoId, false) }
        else inSteps(rows, YouTubeMusicPlaylistEdits.MAX_ACTIONS, pauseMs) { edits.remove(list, it) }
        rows.take(done).distinctBy(YouTubeMusicPlaylistRow::videoId).size
    }

    private suspend fun editing(playlistId: String, change: suspend (YouTubeMusicPlaylistEdits, list: String) -> Int): Int = ask {
        val account = client.account
        change(edits(account), listId(playlistId, account))
    }

    override suspend fun setLiked(song: SongItem, liked: Boolean) = ask { edits().setLiked(videoId(song), liked) }

    private fun videoId(song: SongItem): String = song.audioId.orEmpty()

    private suspend fun <T> ask(request: suspend () -> T): T = accountRequest(PLATFORM) {
        requireSignedIn(signedIn, PLATFORM)
        request()
    }

    private companion object {
        const val MARK_BYTES = 6
    }
}

private fun YouTubeMusicSearchResult.toAccountSong(): SongItem =
    youTubeSong(videoId, title, artist, album, durationMs, coverUrl).copy(youtubeContentLabel = contentLabel)

private fun YouTubeMusicPlaylistTrack.toAccountSong(): SongItem =
    youTubeSong(videoId, title, artist, album, durationMs, coverUrl).copy(youtubeContentLabel = contentLabel)

internal fun youTubeSong(
    videoId: String, title: String, artist: String, album: String, durationMs: Long, coverUrl: String
): SongItem = SongItem(
    id = stableYouTubeMusicId(videoId),
    name = title,
    artist = artist,
    album = album,
    albumId = stableYouTubeMusicId("$videoId|$album"),
    durationMs = durationMs,
    coverUrl = coverUrl.ifBlank { youtubeMusicThumbnailUrl(videoId) },
    mediaUri = buildYouTubeMusicMediaUri(videoId),
    channelId = "youtubeMusic",
    audioId = videoId
)
