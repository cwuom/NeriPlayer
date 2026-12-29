package moe.ouom.neriplayer.engine.account

import java.io.IOException
import java.security.MessageDigest
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.bilibili.collection.FavResourceId
import moe.ouom.neriplayer.platform.bilibili.playback.resolver.buildBiliSongAlbum
import moe.ouom.neriplayer.platform.library.AccountLibrary
import moe.ouom.neriplayer.platform.library.AccountPlaylist
import moe.ouom.neriplayer.platform.library.AccountSongMatch
import moe.ouom.neriplayer.platform.library.WRITE_PAUSE_MS
import moe.ouom.neriplayer.platform.library.accountRequest
import moe.ouom.neriplayer.platform.library.addVideos
import moe.ouom.neriplayer.platform.library.asCandidate
import moe.ouom.neriplayer.platform.library.bestMatch
import moe.ouom.neriplayer.platform.library.inSteps
import moe.ouom.neriplayer.platform.library.neteaseSongsNotAdded
import moe.ouom.neriplayer.platform.library.playlistNumber
import moe.ouom.neriplayer.platform.library.requireSignedIn
import moe.ouom.neriplayer.platform.library.savedAmong
import moe.ouom.neriplayer.platform.library.videoIds
import moe.ouom.neriplayer.platform.netease.playlist.NeteasePlaylistAddOutcome
import moe.ouom.neriplayer.platform.netease.playlist.addNeteasePlaylistSongIdsInBatches
import moe.ouom.neriplayer.platform.playlistimport.match.ImportTrackCandidate
import moe.ouom.neriplayer.platform.playlistimport.match.scoreImportBiliVideo
import moe.ouom.neriplayer.platform.playlistimport.match.scoreImportTrack
import moe.ouom.neriplayer.data.model.bilibili.search.SearchVideoItem
import moe.ouom.neriplayer.platform.youtube.api.client.YOUTUBE_MUSIC_LIKED_PLAYLIST
import moe.ouom.neriplayer.platform.youtube.api.client.YouTubeMusicPlaylistEdits
import moe.ouom.neriplayer.platform.youtube.api.client.YouTubeMusicPlaylistRow
import org.json.JSONObject

/*
 * 三个平台的账号歌单，规则和安卓的 NeteaseAccountLibrary、BiliAccountLibrary、YouTubeAccountLibrary 一一对应：
 * 怎么分批、停多久、什么时候算失败都一样。真正发请求的是曲库那一侧，失败一律抛 IOException
 */

/** 网易云账号里要用到的请求 */
interface NeteaseAccountRequests {
    val signedIn: Boolean
    suspend fun playlists(): List<AccountPlaylist>
    suspend fun songIds(playlist: Long): List<Long>

    /** 下架的歌可以少，整批没查到时要抛出 */
    suspend fun songs(ids: List<Long>): List<SongItem>
    suspend fun search(query: String): List<SongItem>

    /** 之后的写入都只认现在登录的这个账号，换了账号就失败 */
    suspend fun edits(): NeteaseAccountEdits
}

interface NeteaseAccountEdits {
    suspend fun likedPlaylist(): Long?
    suspend fun create(title: String): Long
    suspend fun add(playlist: Long, ids: List<Long>): NeteasePlaylistAddOutcome
    suspend fun remove(playlist: Long, ids: List<Long>)
    suspend fun setLiked(id: Long, liked: Boolean)
}

class NeteaseAccount(private val requests: NeteaseAccountRequests, private val pauseMs: Long = WRITE_PAUSE_MS) : AccountLibrary {
    override val signedIn: Boolean get() = requests.signedIn

    override suspend fun playlists(): List<AccountPlaylist> = ask { requests.playlists() }

    override suspend fun songs(playlistId: String): List<SongItem> = ask { details(requests.songIds(playlistNumber(playlistId))) }

    override suspend fun find(playlistId: String, songs: List<SongItem>): List<SongItem> = ask {
        val present = requests.songIds(playlistNumber(playlistId)).toHashSet()
        details(songs.map(::songId).distinct().filter(present::contains))
    }

    private suspend fun details(ids: List<Long>): List<SongItem> = ids.chunked(DETAIL_BATCH).flatMap { some ->
        val known = requests.songs(some).associateBy(SongItem::id)
        some.mapNotNull(known::get)
    }

    override suspend fun search(query: String): List<SongItem> = ask { requests.search(query) }

    override suspend fun match(wanted: ImportTrackCandidate): AccountSongMatch? =
        bestMatch(wanted, ::search, { entry, song -> scoreImportTrack(entry, song.asCandidate()).score }, { it })

    override suspend fun create(title: String): String = ask { requests.edits().create(title).toString() }

    override suspend fun add(playlistId: String, songs: List<SongItem>): Int = ask {
        val edits = requests.edits()
        val playlist = playlistNumber(playlistId)
        val ids = songs.map(::songId)
        val missing = ids.distinct() - requests.songIds(playlist).toHashSet()
        if (missing.isEmpty()) return@ask 0
        val result = addNeteasePlaylistSongIdsInBatches(missing, WRITE_BATCH, pause = {}, maxRetries = 0) { edits.add(playlist, it) }
        if (result.failedIds.isEmpty()) return@ask result.addedIds.size
        // 没等到答复的那批可能已经加进去了，再看一眼歌单才知道
        val present = requests.songIds(playlist).toHashSet()
        val added = missing.count { it in result.addedIds || it in present }
        if (added == 0) throw IOException(neteaseSongsNotAdded(result.rejections.values.firstOrNull()?.code))
        added
    }

    /** “我喜欢的音乐”不能当普通歌单删，要一首首取消喜欢。先定下是哪个账号再去读，读的时候换了账号就写不进去 */
    override suspend fun remove(playlistId: String, songs: List<SongItem>): Int = ask {
        val edits = requests.edits()
        val playlist = playlistNumber(playlistId)
        val present = requests.songIds(playlist).toHashSet()
        val ids = songs.map(::songId).distinct().filter(present::contains)
        if (ids.isEmpty()) return@ask 0
        val liked = edits.likedPlaylist() ?: throw IOException("the list of liked songs could not be found, try again later")
        if (liked == playlist) inSteps(ids, 1, pauseMs) { edits.setLiked(it.single(), false) }
        else inSteps(ids, WRITE_BATCH, pauseMs) { edits.remove(playlist, it) }
    }

    override suspend fun setLiked(song: SongItem, liked: Boolean) = ask { requests.edits().setLiked(songId(song), liked) }

    private fun songId(song: SongItem): Long = song.id.takeIf { song.channelId == NETEASE_CHANNEL && it > 0L }
        ?: throw IOException("${song.name} is not a song from $NETEASE")

    private suspend fun <T> ask(request: suspend () -> T): T = accountRequest(NETEASE) {
        requireSignedIn(signedIn, NETEASE)
        request()
    }

    private companion object {
        const val NETEASE = "NetEase"
        const val NETEASE_CHANNEL = "netease"
        const val DETAIL_BATCH = 100
        const val WRITE_BATCH = 50
    }
}

/** 哔哩哔哩的一个视频，[aid] 是数字编号 */
class AccountVideo(
    val aid: Long, val bvid: String, val title: String, val author: String, val durationMs: Long, val coverUrl: String?, val plays: Long?
)

internal fun AccountVideo.toSongItem() = SongItem(
    id = aid, name = title, artist = author, albumId = 0L, durationMs = durationMs, coverUrl = coverUrl,
    album = buildBiliSongAlbum(null, bvid), channelId = "bilibili", audioId = aid.toString()
)

interface BiliAccountRequests {
    val signedIn: Boolean
    suspend fun folders(): List<AccountPlaylist>

    /** 没能读完整时抛出 */
    suspend fun videos(folder: Long): List<AccountVideo>

    /** 收藏夹里每一样东西的编号，平台最多给一千个。没说清里面有什么时抛出 */
    suspend fun resourceIds(folder: Long): List<FavResourceId>

    /** 一页页翻出全部视频的编号，失效的也算。没能读完整时抛出 */
    suspend fun videoIds(folder: Long): List<Long>

    /** [songsOnly] 为真时先找十分钟以内的，长视频多半是合集 */
    suspend fun search(query: String, songsOnly: Boolean): List<AccountVideo>

    /** BV 号换成数字编号，认不出来时是 null */
    fun aid(bvid: String): Long?
    suspend fun create(title: String): Long

    /** 已经在收藏夹里时返回 false */
    suspend fun add(folder: Long, aid: Long): Boolean
    suspend fun remove(folder: Long, aids: List<Long>)
}

/** 收藏夹就是歌单，里面的每个视频是一首歌 */
class BiliAccount(private val requests: BiliAccountRequests, private val pauseMs: Long = WRITE_PAUSE_MS) : AccountLibrary {
    override val signedIn: Boolean get() = requests.signedIn

    override suspend fun playlists(): List<AccountPlaylist> = ask { requests.folders() }

    override suspend fun songs(playlistId: String): List<SongItem> = ask { requests.videos(playlistNumber(playlistId)).map { it.toSongItem() } }

    override suspend fun find(playlistId: String, songs: List<SongItem>): List<SongItem> {
        val wanted = songs.map(::videoId).toHashSet()
        return songs(playlistId).filter { it.id in wanted }
    }

    override suspend fun search(query: String): List<SongItem> = ask { requests.search(query, songsOnly = false).map { it.toSongItem() } }

    override suspend fun match(wanted: ImportTrackCandidate): AccountSongMatch? = ask {
        bestMatch(wanted, { requests.search(it, songsOnly = true) }, { entry, video -> scoreImportBiliVideo(entry, video.asResult()).score }, { it.toSongItem() })
    }

    override suspend fun create(title: String): String = ask { requests.create(title).toString() }

    /** 一次只能加一个，太快会被拦下 */
    override suspend fun add(playlistId: String, songs: List<SongItem>): Int = ask {
        val folder = playlistNumber(playlistId)
        val present = requests.resourceIds(folder).videoIds()
        addVideos(songs.map(::videoId).distinct().filterNot(present::contains), pauseMs) { requests.add(folder, it) }
    }

    override suspend fun remove(playlistId: String, songs: List<SongItem>): Int = ask {
        val folder = playlistNumber(playlistId)
        val saved = requests.resourceIds(folder).savedAmong(songs.map(::videoId).distinct()) { requests.videoIds(folder) }
        inSteps(saved, REMOVE_BATCH, pauseMs) { requests.remove(folder, it) }
    }

    override suspend fun setLiked(song: SongItem, liked: Boolean): Unit =
        throw IOException("$BILIBILI has no list of liked songs, use a favorites folder instead")

    private suspend fun <T> ask(request: suspend () -> T): T = accountRequest(BILIBILI) {
        requireSignedIn(signedIn, BILIBILI)
        request()
    }

    /** 模组给的编号可能是 BV 号 */
    private fun videoId(song: SongItem): Long {
        val id = song.audioId ?: song.id.toString()
        return (id.toLongOrNull() ?: requests.aid(id))?.takeIf { it > 0L } ?: throw IOException("${song.name} is not a video from $BILIBILI")
    }

    private fun AccountVideo.asResult() = SearchVideoItem(
        aid = aid, bvid = bvid, titleHtml = title, titlePlain = title, author = author, mid = 0L, coverUrl = coverUrl.orEmpty(),
        durationSec = (durationMs / 1000).toInt(), play = plays, pubdate = null
    )

    private companion object {
        const val BILIBILI = "Bilibili"
        const val REMOVE_BATCH = 50
    }
}

/** 账号里的一张歌单。[saved] 是收藏来的别人的歌单，改不了 */
class AccountShelf(val id: String, val title: String, val songCount: Int, val coverUrl: String?, val saved: Boolean)

interface YouTubeAccountRequests {
    /** 每次登录都不一样的记号，没登录时是 null。同一个账号要一直是同一个，应用重开以后也是 */
    val account: String?
    suspend fun shelves(): List<AccountShelf>

    /** 没能读完整时抛出 */
    suspend fun songs(playlistId: String): List<SongItem>
    suspend fun search(query: String): List<SongItem>

    /** 用 [account] 发一次，不重发；换了账号就失败。[payload] 和返回的都是 JSON 原文 */
    suspend fun send(account: String, endpoint: String, payload: String): String
}

class YouTubeAccountPlaylists(private val requests: YouTubeAccountRequests, private val pauseMs: Long = WRITE_PAUSE_MS) : AccountLibrary {
    override val signedIn: Boolean get() = requests.account != null

    private fun account(): String = requests.account ?: throw IOException("not signed in to $YOUTUBE")

    /** 一次修改从读歌单到最后一批写入都用同一份，只认开始时的那个账号 */
    private fun edits(account: String = account()) =
        YouTubeMusicPlaylistEdits { endpoint, payload -> JSONObject(requests.send(account, endpoint, payload.toString())) }

    override suspend fun playlists(): List<AccountPlaylist> = reading { account ->
        requests.shelves().mapNotNull {
            val liked = it.id == YOUTUBE_MUSIC_LIKED_PLAYLIST
            if (it.saved && !liked) null else AccountPlaylist(if (liked) likedId(account) else it.id, it.title, it.songCount, liked, it.coverUrl)
        }
    }

    /**
     * “喜欢”在每个账号里都叫 LM，所以交出去的编号带着账号的标记。换过账号以后旧编号就认不出来了，
     * 存着它的模组不会把歌加到另一个账号里。标记由登录信息算出来，倒推不回去
     */
    private fun likedId(account: String): String = "$YOUTUBE_MUSIC_LIKED_PLAYLIST-" +
        MessageDigest.getInstance("SHA-256").digest(account.encodeToByteArray()).take(MARK_BYTES)
            .joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }

    private fun listId(playlistId: String, account: String): String = when {
        playlistId == likedId(account) -> YOUTUBE_MUSIC_LIKED_PLAYLIST
        playlistId.substringBefore('-') != YOUTUBE_MUSIC_LIKED_PLAYLIST -> playlistId
        else -> throw IOException("$playlistId is not a playlist of the account that is signed in now, look it up again")
    }

    /** 读到一半换了账号时，读到的说不清是谁的 */
    private suspend fun <T> reading(request: suspend (account: String) -> T): T = ask {
        val account = account()
        request(account).also { if (requests.account != account) throw IOException("$YOUTUBE account changed") }
    }

    override suspend fun songs(playlistId: String): List<SongItem> = reading { account -> requests.songs(listId(playlistId, account)) }

    override suspend fun find(playlistId: String, songs: List<SongItem>): List<SongItem> {
        val wanted = songs.map(::videoId).toHashSet()
        return songs(playlistId).filter { it.audioId in wanted }
    }

    override suspend fun search(query: String): List<SongItem> = ask { requests.search(query) }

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
        val account = account()
        change(edits(account), listId(playlistId, account))
    }

    override suspend fun setLiked(song: SongItem, liked: Boolean) = ask { edits().setLiked(videoId(song), liked) }

    private fun videoId(song: SongItem): String =
        song.audioId?.takeIf { it.isNotEmpty() && song.channelId == "youtubeMusic" } ?: throw IOException("${song.name} is not a song from $YOUTUBE")

    private suspend fun <T> ask(request: suspend () -> T): T = accountRequest(YOUTUBE) {
        requireSignedIn(signedIn, YOUTUBE)
        request()
    }

    private companion object {
        const val YOUTUBE = "YouTube Music"
        const val MARK_BYTES = 6
    }
}
