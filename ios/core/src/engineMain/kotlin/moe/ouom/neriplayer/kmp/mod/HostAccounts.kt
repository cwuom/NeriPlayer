package moe.ouom.neriplayer.kmp.mod

import java.io.IOException
import kotlinx.serialization.json.JsonObject
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.bilibili.collection.FavResourceId
import moe.ouom.neriplayer.data.model.extension.ModSongRef
import moe.ouom.neriplayer.engine.account.AccountShelf
import moe.ouom.neriplayer.engine.account.AccountVideo
import moe.ouom.neriplayer.engine.account.BiliAccount
import moe.ouom.neriplayer.engine.account.BiliAccountRequests
import moe.ouom.neriplayer.engine.account.NeteaseAccount
import moe.ouom.neriplayer.engine.account.NeteaseAccountEdits
import moe.ouom.neriplayer.engine.account.NeteaseAccountRequests
import moe.ouom.neriplayer.engine.account.YouTubeAccountPlaylists
import moe.ouom.neriplayer.engine.account.YouTubeAccountRequests
import moe.ouom.neriplayer.engine.account.biliShelf
import moe.ouom.neriplayer.engine.account.neteaseShelf
import moe.ouom.neriplayer.engine.account.youTubeShelf
import moe.ouom.neriplayer.kmp.app.toOutcome
import moe.ouom.neriplayer.kmp.bilibili.BiliApi
import moe.ouom.neriplayer.kmp.bilibili.BiliVideoId
import moe.ouom.neriplayer.kmp.model.CollectionKind
import moe.ouom.neriplayer.kmp.model.CollectionRef
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.SearchKind
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.LenientJson
import moe.ouom.neriplayer.kmp.net.requireSuccess
import moe.ouom.neriplayer.kmp.netease.NeteaseApi
import moe.ouom.neriplayer.kmp.netease.NeteaseLibrary
import moe.ouom.neriplayer.kmp.netease.NeteaseLogin
import moe.ouom.neriplayer.kmp.youtube.YouTubeAccount
import moe.ouom.neriplayer.kmp.youtube.YouTubeApi
import moe.ouom.neriplayer.kmp.youtube.YouTubeCatalog
import moe.ouom.neriplayer.mod.audio.ModSongs
import moe.ouom.neriplayer.mod.broker.ModClosest
import moe.ouom.neriplayer.mod.broker.ModPlatform
import moe.ouom.neriplayer.mod.broker.ModPlatformPlaylist
import moe.ouom.neriplayer.mod.broker.ModPlatforms
import moe.ouom.neriplayer.mod.broker.ModSignedOutException
import moe.ouom.neriplayer.mod.broker.ModSongFacts
import moe.ouom.neriplayer.mod.broker.ModSongMatch
import moe.ouom.neriplayer.platform.library.AccountLibrary
import moe.ouom.neriplayer.platform.library.AccountPlaylist
import moe.ouom.neriplayer.platform.library.AccountShelf as PlatformShelf
import moe.ouom.neriplayer.platform.library.closestSong
import moe.ouom.neriplayer.platform.netease.playlist.NeteasePlaylistAddOutcome
import moe.ouom.neriplayer.platform.playlistimport.match.ImportTrackCandidate

/** 模组眼里的一个内置平台，[name] 是平台自己的名字，各种语言里都一样 */
internal class HostAccount(
    val id: String, val name: String, val library: AccountLibrary, val shelf: PlatformShelf, val isAvailable: () -> Boolean = { true }
)

/** 用户没有开的平台当作没有 */
internal fun List<HostAccount>.named(id: String): HostAccount {
    val usable = filter { it.isAvailable() }
    return usable.firstOrNull { it.id == id } ?: throw IOException("there is no platform called $id, use one of ${usable.joinToString { it.id }}")
}

/** 把用户登录的内置平台账号交给模组用。模组拿到的只有歌单和歌曲，登录凭据留在各平台的客户端里 */
internal class HostPlatforms(private val platforms: List<HostAccount>) : ModPlatforms {
    override suspend fun all(): List<ModPlatform> = platforms.filter { it.isAvailable() }.map { ModPlatform(it.id, it.name, it.library.signedIn) }

    override suspend fun playlists(platform: String): List<ModPlatformPlaylist> = account(platform).playlists().map {
        ModPlatformPlaylist(it.id, it.title, it.songCount, it.liked, it.coverUrl)
    }

    override suspend fun songs(platform: String, playlistId: String): List<SongItem> = account(platform).songs(playlistId)

    override suspend fun find(platform: String, playlistId: String, songs: List<SongItem>): List<SongItem> = account(platform).find(playlistId, songs)

    override suspend fun search(platform: String, query: String): List<SongItem> = account(platform).search(query)

    override suspend fun match(platform: String, song: SongItem): ModSongMatch? {
        library(platform)
        // 本来就是这个平台的歌，不用再找，没登录也一样
        if (ModSongs.sourceOf(song) == platform) return ModSongMatch(song, score = 100, sure = true)
        val wanted = ImportTrackCandidate(song.customName ?: song.name, song.customArtist ?: song.artist, song.album, song.durationMs)
        return account(platform).match(wanted)?.let { ModSongMatch(it.song, it.score, it.sure) }
    }

    override fun closest(song: ModSongFacts, candidates: List<ModSongFacts>): ModClosest? =
        closestSong(song.asCandidate(), candidates.map { it.asCandidate() })?.let { ModClosest(it.index, it.score, it.sure) }

    override suspend fun create(platform: String, title: String): String = account(platform).create(title)

    override suspend fun add(platform: String, playlistId: String, songs: List<SongItem>): Int = account(platform).add(playlistId, songs)

    override suspend fun remove(platform: String, playlistId: String, songs: List<SongItem>): Int = account(platform).remove(playlistId, songs)

    override suspend fun setLiked(platform: String, song: SongItem, liked: Boolean) = account(platform).setLiked(song, liked)

    private fun account(id: String): AccountLibrary = library(id).also { if (!it.signedIn) throw ModSignedOutException(id) }

    private fun library(id: String): AccountLibrary = platforms.named(id).library

    private fun ModSongFacts.asCandidate() = ImportTrackCandidate(title, artist, album, durationMs)
}

/** 三个平台的账号。[neteaseLogin] 和 [biliUser] 是登录着的那个账号，没登录时是 null。[video] 只凭编号查一个 YouTube 视频的名字 */
internal fun hostAccounts(
    songs: SongBridge, netease: NeteaseApi, cloud: NeteaseLibrary, neteaseLogin: () -> NeteaseLogin?,
    bili: BiliApi, biliUser: () -> Long?, youtube: YouTubeApi, catalog: YouTubeCatalog, youtubeAccount: YouTubeAccount,
    video: suspend (String) -> Song?
): List<HostAccount> = listOf(
    HostAccount(
        ModSongs.SOURCE_NETEASE, "NetEase", NeteaseAccount(NeteaseRequests(songs, netease, cloud, neteaseLogin)),
        neteaseShelf(NeteaseShelfReads(songs, netease, cloud) { neteaseLogin()?.userId })
    ),
    HostAccount(ModSongs.SOURCE_BILIBILI, "Bilibili", BiliAccount(BiliRequests(bili, biliUser)), biliShelf(BiliShelfReads(bili, biliUser))),
    HostAccount(
        ModSongs.SOURCE_YOUTUBE, "YouTube Music", YouTubeAccountPlaylists(YouTubeRequests(songs, youtube, catalog, youtubeAccount)),
        youTubeShelf(YouTubeShelfReads(songs, catalog, youtubeAccount, video))
    ) { youtube.preferences?.isEnabled != false }
)

internal class NeteaseRequests(
    private val songs: SongBridge, private val netease: NeteaseApi, private val cloud: NeteaseLibrary, private val login: () -> NeteaseLogin?
) : NeteaseAccountRequests {
    override val signedIn: Boolean get() = login() != null

    private fun requireLogin(): NeteaseLogin = login() ?: throw IOException("not signed in to NetEase")

    override suspend fun playlists(): List<AccountPlaylist> = forMods {
        cloud.editablePlaylists(requireLogin().userId).map { (list, liked) -> AccountPlaylist(list.id, list.title, list.trackCount, liked, list.coverUrl) }
    }

    override suspend fun songIds(playlist: Long): List<Long> = forMods { cloud.wholeTrackIds(playlist.toString()) }

    override suspend fun songs(ids: List<Long>): List<SongItem> = forMods { songs.items(netease.songDetails(ids)) }

    override suspend fun search(query: String): List<SongItem> = forMods { songs.items(netease.search(query, SearchKind.SONGS, 0).songs) }

    override suspend fun edits(): NeteaseAccountEdits {
        val login = requireLogin()
        val session = login.session
        return object : NeteaseAccountEdits {
            override suspend fun likedPlaylist(): Long? = forMods { cloud.likedPlaylistId(login.userId, session)?.toLongOrNull() }

            override suspend fun create(title: String): Long = forMods { cloud.createPlaylist(title, session) }

            override suspend fun add(playlist: Long, ids: List<Long>): NeteasePlaylistAddOutcome =
                forMods { cloud.addTracks(playlist.toString(), ids, session).toOutcome() }

            override suspend fun remove(playlist: Long, ids: List<Long>) = forMods { cloud.removeTracks(playlist.toString(), ids, session) }

            override suspend fun setLiked(id: Long, liked: Boolean) = forMods { netease.setLiked(id.toString(), liked, session) }
        }
    }
}

internal class BiliRequests(private val bili: BiliApi, private val user: () -> Long?) : BiliAccountRequests {
    override val signedIn: Boolean get() = user() != null

    override suspend fun folders(): List<AccountPlaylist> = forMods {
        bili.favoriteFolders(user() ?: throw IOException("not signed in to Bilibili")).map { AccountPlaylist(it.id, it.title, it.trackCount, coverUrl = it.coverUrl) }
    }

    override suspend fun videos(folder: Long): List<AccountVideo> = forMods {
        val ref = CollectionRef(Platform.BILIBILI, CollectionKind.FAVORITE_FOLDER, folder.toString(), "")
        bili.favoriteFolder(ref, isWhole = true).songs.mapNotNull { it.toVideo(null) }
    }

    override suspend fun resourceIds(folder: Long): List<FavResourceId> = forMods { bili.favoriteIds(folder).map { (type, id) -> FavResourceId(type, id) } }

    override suspend fun videoIds(folder: Long): List<Long> = forMods { bili.favoriteVideoIds(folder) }

    override suspend fun search(query: String, songsOnly: Boolean): List<AccountVideo> = forMods {
        val short = if (songsOnly) find(query, SHORT_VIDEOS) else emptyList()
        short.ifEmpty { find(query, ANY_LENGTH) }
    }

    private suspend fun find(query: String, duration: Int): List<AccountVideo> =
        bili.searchVideos(query, 0, duration).first.mapNotNull { (song, plays) -> song.toVideo(plays) }

    override fun aid(bvid: String): Long? = BiliVideoId.toAid(bvid)

    override suspend fun create(title: String): Long = forMods { bili.createFavorites(title) }

    override suspend fun add(folder: Long, aid: Long): Boolean = forMods { bili.addFavorite(folder, aid) }

    override suspend fun remove(folder: Long, aids: List<Long>) = forMods { bili.removeFavorites(folder, aids) }

    private fun Song.toVideo(plays: Long?): AccountVideo? = BiliVideoId.toAid(id)?.let { AccountVideo(it, id, title, artist, durationMs, coverUrl, plays) }

    private companion object {
        const val ANY_LENGTH = 0
        const val SHORT_VIDEOS = 1
    }
}

internal class YouTubeRequests(
    private val songs: SongBridge, private val api: YouTubeApi, private val catalog: YouTubeCatalog, private val login: YouTubeAccount
) : YouTubeAccountRequests {
    override val account: String? get() = login.identity

    override suspend fun shelves(): List<AccountShelf> = forMods { catalog.shelves() }

    override suspend fun songs(playlistId: String): List<SongItem> = forMods { songs.items(catalog.wholePlaylist(playlistId)) }

    override suspend fun search(query: String): List<SongItem> = forMods { songs.items(catalog.search(query, SearchKind.SONGS, null).songs) }

    override suspend fun send(account: String, endpoint: String, payload: String): String = forMods {
        val pass = login.pass(renew = false)?.takeIf { it.identity == account } ?: throw IOException("YouTube Music account changed")
        val fields = LenientJson.parseToJsonElement(payload) as? JsonObject ?: throw IOException("invalid request")
        val response = api.music(endpoint, pass) { fields.forEach { (name, value) -> if (name != "context") put(name, value) } }
        val text = if (response.status == 401 || response.status == 403) null else response.requireSuccess("youtube").text()
        if (text == null || YouTubeApi.saysSignedOut(text)) throw IOException("the YouTube Music login has expired, sign in again")
        text
    }
}
