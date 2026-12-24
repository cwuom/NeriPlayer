package moe.ouom.neriplayer.kmp.mod

import java.io.IOException
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.engine.account.AccountFolder
import moe.ouom.neriplayer.engine.account.AccountRows
import moe.ouom.neriplayer.engine.account.AccountVideo
import moe.ouom.neriplayer.engine.account.BiliShelfRequests
import moe.ouom.neriplayer.engine.account.NeteaseShelfRequests
import moe.ouom.neriplayer.engine.account.YouTubeShelfRequests
import moe.ouom.neriplayer.kmp.bilibili.BiliApi
import moe.ouom.neriplayer.kmp.bilibili.BiliCollections
import moe.ouom.neriplayer.kmp.bilibili.BiliVideoId
import moe.ouom.neriplayer.kmp.model.CollectionKind
import moe.ouom.neriplayer.kmp.model.CollectionRef
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.netease.NeteaseApi
import moe.ouom.neriplayer.kmp.netease.NeteaseLibrary
import moe.ouom.neriplayer.kmp.netease.NeteasePage
import moe.ouom.neriplayer.kmp.youtube.YouTubeAccount
import moe.ouom.neriplayer.kmp.youtube.YouTubeCatalog
import moe.ouom.neriplayer.mod.broker.ModLyrics
import moe.ouom.neriplayer.mod.broker.ModSignedOutException
import moe.ouom.neriplayer.mod.broker.data.ModCollection
import moe.ouom.neriplayer.mod.broker.data.ModCollectionKind
import moe.ouom.neriplayer.mod.broker.data.ModPlatformShelves
import moe.ouom.neriplayer.platform.library.AccountCollection
import moe.ouom.neriplayer.platform.library.AccountLyrics
import moe.ouom.neriplayer.platform.library.AccountShelf

/** 平台账号里只能看的那些。平台没有的那几样直接说没有，不给一份空名单 */
internal class HostShelves(private val platforms: List<HostAccount>) : ModPlatformShelves {
    override suspend fun offers(platform: String): List<String> = platforms.named(platform).shelf.offers

    override suspend fun collections(platform: String, what: String): List<ModCollection> {
        val shelf = signedIn(platform).shelf
        val kind = when (what) {
            AccountShelf.ALBUMS -> ModCollectionKind.Album
            AccountShelf.ARTISTS -> ModCollectionKind.Artist
            else -> ModCollectionKind.Playlist
        }
        val read = shelf.collections[what] ?: throw missing(platform, what, shelf.collections.keys)
        return read().map { ModCollection(platform, kind, it.id, it.title, it.creator, it.songCount, it.coverUrl) }
    }

    override suspend fun tracks(platform: String, what: String): List<SongItem> {
        val shelf = signedIn(platform).shelf
        return (shelf.tracks[what] ?: throw missing(platform, what, shelf.tracks.keys))()
    }

    override suspend fun songs(item: ModCollection): List<SongItem> {
        val account = signedIn(item.platform)
        // 带冒号的不是普通歌单的编号，例如视频合集
        if (item.kind == ModCollectionKind.Playlist && ':' !in item.id) return account.library.songs(item.id)
        val read = account.shelf.contents["${item.kind.id}s"] ?: throw IOException("the songs of ${item.kind.id}s on ${item.platform} cannot be listed")
        return read(item.id)
    }

    override suspend fun song(platform: String, id: String): SongItem? = signedIn(platform).shelf.song(id)

    override suspend fun lyrics(platform: String, id: String): ModLyrics? {
        val read = signedIn(platform).shelf.lyrics ?: throw IOException("$platform has no lyrics")
        return read(id)?.let { ModLyrics(it.lyric, it.translated, it.romanized) }
    }

    suspend fun origin(platform: String, id: String): String? = signedIn(platform).shelf.origin(id)

    private fun signedIn(platform: String): HostAccount = platforms.named(platform).also { if (!it.library.signedIn) throw ModSignedOutException(platform) }

    private fun missing(platform: String, what: String, offered: Set<String>) = IOException(
        "$platform has no $what to list" + if (offered.isEmpty()) "" else ", use one of ${offered.joinToString()}"
    )
}

internal class NeteaseShelfReads(
    private val songs: SongBridge, private val netease: NeteaseApi, private val cloud: NeteaseLibrary, private val user: () -> Long?
) : NeteaseShelfRequests {
    override val signedIn: Boolean get() = user() != null

    private fun requireUser(): Long = user() ?: throw IOException("not signed in to NetEase")

    override suspend fun savedPlaylists(offset: Int): AccountRows<AccountCollection> = forMods {
        cloud.savedPlaylists(requireUser(), offset, PLAYLIST_PAGE).toRows { it.asCollection() }
    }

    override suspend fun savedAlbums(offset: Int): AccountRows<AccountCollection> = forMods {
        cloud.savedAlbums(requireUser(), offset, ALBUM_PAGE).toRows { it.asCollection() }
    }

    override suspend fun followedArtists(offset: Int): AccountRows<AccountCollection> = forMods {
        // 副标题是歌手的别名，不是谁建的
        cloud.followedArtists(offset, ARTIST_PAGE).toRows { it.asCollection().copy(creator = "") }
    }

    override suspend fun recommendedPlaylists(): List<AccountCollection> = forMods { netease.dailyPlaylists().map { it.asCollection() } }

    override suspend fun dailySongs(): List<SongItem> = forMods { songs.items(netease.dailySongs().songs) }

    override suspend fun cloudSongs(offset: Int): AccountRows<SongItem> = forMods { cloud.cloudSongs(offset).toRows(songs::item) }

    override suspend fun albumSongs(album: Long): List<SongItem> = forMods {
        songs.items(netease.album(CollectionRef(Platform.NETEASE, CollectionKind.ALBUM, album.toString(), "")).songs)
    }

    override suspend fun song(id: Long): SongItem? = forMods { netease.songDetails(listOf(id)).firstOrNull()?.let(songs::item) }

    override suspend fun lyrics(id: Long): AccountLyrics? = forMods {
        val found = netease.lyrics(id.toString())
        found.lrc?.takeIf(String::isNotBlank)?.let { AccountLyrics(it, found.translation?.ifBlank { null }, found.romanized?.ifBlank { null }) }
    }

    private fun <T, R> NeteasePage<T>.toRows(convert: (T) -> R) = AccountRows(items.map(convert), rows, hasMore)

    private companion object {
        const val PLAYLIST_PAGE = 1000
        const val ALBUM_PAGE = 100
        const val ARTIST_PAGE = 50
    }
}

internal class BiliShelfReads(private val bili: BiliApi, private val user: () -> Long?) : BiliShelfRequests {
    private val folders = BiliCollections(bili)
    override val signedIn: Boolean get() = user() != null

    override suspend fun savedFolders(): List<AccountFolder> = forMods {
        folders.collected(user() ?: throw IOException("not signed in to Bilibili"), isWhole = true).mapNotNull { ref ->
            AccountFolder(ref.id.toLongOrNull() ?: return@mapNotNull null, ref.kind == CollectionKind.SEASON, ref.title, ref.subtitle, ref.trackCount, ref.coverUrl, ref.ownerId)
        }
    }

    override suspend fun seasonVideos(season: AccountFolder): List<AccountVideo> = videos(
        CollectionRef(Platform.BILIBILI, CollectionKind.SEASON, season.number.toString(), season.title, season.creator, ownerId = season.owner)
    )

    override suspend fun watchLater(): List<AccountVideo> = videos(CollectionRef(Platform.BILIBILI, CollectionKind.WATCH_LATER, "0", ""))

    private suspend fun videos(ref: CollectionRef): List<AccountVideo> = forMods { folders.detail(ref, isWhole = true).songs.mapNotNull { it.toVideo() } }

    override suspend fun video(id: String): AccountVideo? = forMods {
        val bvid = if (id.startsWith("BV")) id else BiliVideoId.fromAid(id.toLong())
        val found = bili.video(CollectionRef(Platform.BILIBILI, CollectionKind.VIDEO, bvid, ""))
        // 有几个分 P 时名字和时长都按整个视频算
        found.songs.firstOrNull()?.copy(title = found.ref.title, durationMs = found.songs.sumOf { it.durationMs })?.toVideo()
    }

    private fun Song.toVideo(): AccountVideo? = BiliVideoId.toAid(id)?.let { AccountVideo(it, id, title, artist, durationMs, coverUrl, null) }
}

/** [video] 只凭编号查一个视频的名字，查不到时是 null */
internal class YouTubeShelfReads(
    private val songs: SongBridge, private val catalog: YouTubeCatalog, private val login: YouTubeAccount, private val video: suspend (String) -> Song?
) : YouTubeShelfRequests {
    override val account: String? get() = login.identity

    override suspend fun followedArtists(): List<AccountCollection> = forMods { catalog.followed(isWhole = true).map { AccountCollection(it.id, it.title, coverUrl = it.coverUrl) } }

    override suspend fun recommendedPlaylists(): List<AccountCollection> = forMods {
        catalog.recommended().map {
            AccountCollection(it.playlistId.ifBlank { it.browseId.removePrefix(YouTubeCatalog.PLAYLIST_PREFIX) }, it.title, it.subtitle, it.trackCount, it.coverUrl.ifBlank { null })
        }
    }

    override suspend fun song(id: String): SongItem? = forMods { video(id)?.let(songs::item) }

    override suspend fun lyrics(id: String): String? = forMods { catalog.lyrics(id) }
}

private fun CollectionRef.asCollection() = AccountCollection(id, title, subtitle, trackCount, coverUrl)
