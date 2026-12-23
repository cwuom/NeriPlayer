package moe.ouom.neriplayer.engine.account

import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.platform.library.AccountCollection
import moe.ouom.neriplayer.platform.library.AccountLyrics
import moe.ouom.neriplayer.platform.library.AccountShelf as PlatformShelf
import moe.ouom.neriplayer.platform.library.ShelfException
import moe.ouom.neriplayer.platform.library.ShelfPage
import moe.ouom.neriplayer.platform.library.everyPage
import moe.ouom.neriplayer.platform.library.shelfNumber
import moe.ouom.neriplayer.platform.library.shelfRequest

/*
 * 账号里看得到、改不了的那些。登记哪几样、怎么翻页、什么时候算没读完，
 * 都和安卓的 NeteaseAccountShelf、BiliAccountShelf、YouTubeAccountShelf 一样
 */

/** 一页名单。[rows] 是平台给了几条，认不出来的也算，下一页从它后面接着读 */
class AccountRows<T>(val items: List<T>, val rows: Int, val hasMore: Boolean)

interface NeteaseShelfRequests {
    val signedIn: Boolean

    /** 别人的歌单。平台把自己建的也放在里面，已经挑掉了 */
    suspend fun savedPlaylists(offset: Int): AccountRows<AccountCollection>
    suspend fun savedAlbums(offset: Int): AccountRows<AccountCollection>
    suspend fun followedArtists(offset: Int): AccountRows<AccountCollection>
    suspend fun recommendedPlaylists(): List<AccountCollection>
    suspend fun dailySongs(): List<SongItem>
    suspend fun cloudSongs(offset: Int): AccountRows<SongItem>
    suspend fun albumSongs(album: Long): List<SongItem>
    suspend fun song(id: Long): SongItem?
    suspend fun lyrics(id: Long): AccountLyrics?
}

fun neteaseShelf(requests: NeteaseShelfRequests): PlatformShelf {
    suspend fun <T> ask(request: suspend () -> T): T = shelfRequest(NETEASE, requests::signedIn, request)
    suspend fun <T, K> whole(key: (T) -> K, read: suspend (Int) -> AccountRows<T>): List<T> = ask {
        everyPage(NETEASE, key) { offset -> read(offset).let { ShelfPage(it.items, it.rows, last = !it.hasMore) } }
    }
    return PlatformShelf(
        collections = mapOf(
            PlatformShelf.PLAYLISTS to { whole(AccountCollection::id, requests::savedPlaylists) },
            PlatformShelf.ALBUMS to { whole(AccountCollection::id, requests::savedAlbums) },
            PlatformShelf.ARTISTS to { whole(AccountCollection::id, requests::followedArtists) },
            PlatformShelf.RECOMMENDED to { ask(requests::recommendedPlaylists) }
        ),
        tracks = mapOf(
            PlatformShelf.DAILY to { ask { requests.dailySongs().ifEmpty { throw ShelfException("$NETEASE sent no daily songs") } } },
            PlatformShelf.CLOUD to { whole(SongItem::id, requests::cloudSongs) }
        ),
        contents = mapOf(PlatformShelf.ALBUMS to { id -> ask { requests.albumSongs(shelfNumber(id, "an album")) } }),
        song = { id -> ask { requests.song(shelfNumber(id, "a song")) } },
        lyrics = { id -> ask { requests.lyrics(shelfNumber(id, "a song")) } }
    )
}

/** 收藏的收藏夹或视频合集。[number] 不带前缀，[owner] 是发布者的编号，只用来发请求，不交给模组 */
class AccountFolder(
    val number: Long, val isSeason: Boolean, val title: String, val creator: String, val songCount: Int, val coverUrl: String?, val owner: String
) {
    internal val id: String get() = if (isSeason) "$SEASON$number" else number.toString()
}

interface BiliShelfRequests {
    val signedIn: Boolean
    /** 没能读完整时抛出，下面两个也是 */
    suspend fun savedFolders(): List<AccountFolder>
    suspend fun seasonVideos(season: AccountFolder): List<AccountVideo>
    suspend fun watchLater(): List<AccountVideo>

    /** [id] 是 BV 号或者数字编号 */
    suspend fun video(id: String): AccountVideo?
}

/** 收藏的别人的收藏夹和订阅的视频合集在平台上是同一份名单 */
fun biliShelf(requests: BiliShelfRequests): PlatformShelf {
    suspend fun <T> ask(request: suspend () -> T): T = shelfRequest(BILIBILI, requests::signedIn, request)
    return PlatformShelf(
        collections = mapOf(PlatformShelf.PLAYLISTS to {
            ask(requests::savedFolders).map { folder ->
                AccountCollection(folder.id, folder.title, folder.creator, folder.songCount, folder.coverUrl)
            }
        }),
        tracks = mapOf(PlatformShelf.LATER to { ask(requests::watchLater).map { it.toSongItem() } }),
        contents = mapOf(PlatformShelf.PLAYLISTS to { id ->
            ask {
                val number = shelfNumber(id.removePrefix(SEASON), "a collection")
                val season = requests.savedFolders().firstOrNull { it.isSeason && it.number == number } ?: throw ShelfException("$id is not among the saved collections")
                requests.seasonVideos(season).map { it.toSongItem() }
            }
        }),
        song = { id -> ask { requests.video(if (id.startsWith("BV")) id else shelfNumber(id, "a video").toString())?.toSongItem() } },
        lyrics = null,
        origin = { id -> ask(requests::savedFolders).firstOrNull { it.id == id }?.owner }
    )
}

interface YouTubeShelfRequests {
    /** 见 [YouTubeAccountRequests.account] */
    val account: String?

    /** 没能读完整时抛出，下面也是 */
    suspend fun followedArtists(): List<AccountCollection>
    suspend fun recommendedPlaylists(): List<AccountCollection>
    suspend fun song(id: String): SongItem?
    suspend fun lyrics(id: String): String?
}

/** 收藏的歌单和自己的混在同一份名单里，由 [YouTubeAccountPlaylists.playlists] 给出 */
fun youTubeShelf(requests: YouTubeShelfRequests): PlatformShelf {
    // 读到一半换了账号时，读到的说不清是谁的
    suspend fun <T> ask(request: suspend () -> T): T = shelfRequest(YOUTUBE, { requests.account != null }) {
        val account = requests.account
        request().also { if (requests.account != account) throw ShelfException("$YOUTUBE account changed") }
    }
    return PlatformShelf(
        collections = mapOf(
            PlatformShelf.ARTISTS to { ask(requests::followedArtists) },
            PlatformShelf.RECOMMENDED to { ask(requests::recommendedPlaylists) }
        ),
        tracks = emptyMap(),
        contents = emptyMap(),
        song = { id -> ask { requests.song(id) } },
        lyrics = { id -> ask { requests.lyrics(id) }?.takeIf(String::isNotBlank)?.let { AccountLyrics(it) } }
    )
}

private const val NETEASE = "NetEase"
private const val BILIBILI = "Bilibili"
private const val YOUTUBE = "YouTube Music"
private const val SEASON = "season:"
