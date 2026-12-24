package moe.ouom.neriplayer.core.mod.data

import java.io.IOException
import moe.ouom.neriplayer.core.mod.AppModPlatform
import moe.ouom.neriplayer.core.mod.named
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.broker.ModLyrics
import moe.ouom.neriplayer.mod.broker.ModSignedOutException
import moe.ouom.neriplayer.mod.broker.data.ModCollection
import moe.ouom.neriplayer.mod.broker.data.ModCollectionKind
import moe.ouom.neriplayer.mod.broker.data.ModPlatformShelves
import moe.ouom.neriplayer.platform.library.AccountShelf

/** 平台账号里只能看的那些。平台没有的那几样直接说没有，不给一份空名单 */
internal class AppModShelves(private val platforms: List<AppModPlatform>) : ModPlatformShelves {
    override suspend fun offers(platform: String): List<String> = platforms.named(platform).shelf().offers

    override suspend fun collections(platform: String, what: String): List<ModCollection> {
        val shelf = shelf(platform)
        val kind = when (what) {
            AccountShelf.ALBUMS -> ModCollectionKind.Album
            AccountShelf.ARTISTS -> ModCollectionKind.Artist
            else -> ModCollectionKind.Playlist
        }
        val read = shelf.collections[what] ?: throw missing(platform, what, shelf.collections.keys)
        return read().map { ModCollection(platform, kind, it.id, it.title, it.creator, it.songCount, it.coverUrl) }
    }

    override suspend fun tracks(platform: String, what: String): List<SongItem> {
        val shelf = shelf(platform)
        val read = shelf.tracks[what] ?: throw missing(platform, what, shelf.tracks.keys)
        return read()
    }

    override suspend fun songs(item: ModCollection): List<SongItem> {
        val platform = signedIn(item.platform)
        // 带冒号的不是普通歌单的编号，例如视频合集
        if (item.kind == ModCollectionKind.Playlist && ':' !in item.id) return platform.library().songs(item.id)
        val read = platform.shelf().contents["${item.kind.id}s"]
            ?: throw IOException("the songs of ${item.kind.id}s on ${item.platform} cannot be listed")
        return read(item.id)
    }

    override suspend fun song(platform: String, id: String): SongItem? = shelf(platform).song(id)

    override suspend fun lyrics(platform: String, id: String): ModLyrics? {
        val read = shelf(platform).lyrics ?: throw IOException("$platform has no lyrics")
        return read(id)?.let { ModLyrics(it.lyric, it.translated, it.romanized) }
    }

    suspend fun origin(platform: String, id: String): String? = shelf(platform).origin(id)

    private fun shelf(platform: String): AccountShelf = signedIn(platform).shelf()

    private fun signedIn(platform: String): AppModPlatform =
        platforms.named(platform).also { if (!it.library().signedIn) throw ModSignedOutException(platform) }

    private fun missing(platform: String, what: String, offered: Set<String>) = IOException(
        "$platform has no $what to list" + if (offered.isEmpty()) "" else ", use one of ${offered.joinToString()}"
    )
}
