package moe.ouom.neriplayer.core.mod

import android.content.Context
import java.io.IOException
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.locale.LanguageManager
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.audio.ModSongs
import moe.ouom.neriplayer.mod.broker.ModClosest
import moe.ouom.neriplayer.mod.broker.ModPlatform
import moe.ouom.neriplayer.mod.broker.ModPlatformPlaylist
import moe.ouom.neriplayer.mod.broker.ModPlatforms
import moe.ouom.neriplayer.mod.broker.ModSignedOutException
import moe.ouom.neriplayer.mod.broker.ModSongFacts
import moe.ouom.neriplayer.mod.broker.ModSongMatch
import moe.ouom.neriplayer.platform.bilibili.api.client.BiliClient
import moe.ouom.neriplayer.platform.library.AccountLibrary
import moe.ouom.neriplayer.platform.library.AccountShelf
import moe.ouom.neriplayer.platform.library.BiliAccountLibrary
import moe.ouom.neriplayer.platform.library.NeteaseAccountLibrary
import moe.ouom.neriplayer.platform.library.YouTubeAccountLibrary
import moe.ouom.neriplayer.platform.library.biliAccountShelf
import moe.ouom.neriplayer.platform.library.closestSong
import moe.ouom.neriplayer.platform.library.neteaseAccountShelf
import moe.ouom.neriplayer.platform.library.youTubeAccountShelf
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient
import moe.ouom.neriplayer.platform.playlistimport.match.ImportTrackCandidate
import moe.ouom.neriplayer.platform.youtube.api.client.YouTubeMusicClient
import moe.ouom.neriplayer.platform.youtube.config.YouTubeFeatureGate

internal val ModPlatformNames = mapOf(
    ModSongs.SOURCE_NETEASE to CoreCommonR.string.cd_netease,
    ModSongs.SOURCE_BILIBILI to CoreCommonR.string.cd_bilibili,
    ModSongs.SOURCE_YOUTUBE to CoreCommonR.string.lyrics_match_source_youtube_music
)

/** 模组眼里的一个内置平台。[library] 和 [shelf] 用到时才取，没有模组来问就不创建客户端 */
internal class AppModPlatform(
    val id: String, val available: () -> Boolean = { true }, val shelf: () -> AccountShelf,
    val library: () -> AccountLibrary
)

internal fun builtInPlatforms(
    netease: () -> NeteaseClient, bilibili: () -> BiliClient, youtube: () -> YouTubeMusicClient
): List<AppModPlatform> = listOf(
    AppModPlatform(ModSongs.SOURCE_NETEASE, shelf = { neteaseAccountShelf(netease()) }) {
        NeteaseAccountLibrary(netease())
    },
    AppModPlatform(ModSongs.SOURCE_BILIBILI, shelf = { biliAccountShelf(bilibili()) }) {
        BiliAccountLibrary(bilibili())
    },
    AppModPlatform(
        ModSongs.SOURCE_YOUTUBE, YouTubeFeatureGate::isEnabled,
        shelf = { youTubeAccountShelf(youtube()) }
    ) { YouTubeAccountLibrary(youtube()) }
)

/** 用户没有开的平台当作没有 */
internal fun List<AppModPlatform>.named(id: String): AppModPlatform {
    val usable = filter { it.available() }
    return usable.firstOrNull { it.id == id }
        ?: throw IOException("there is no platform called $id, use one of ${usable.joinToString { it.id }}")
}

/** 把用户登录的内置平台账号交给模组用。模组拿到的只有歌单和歌曲，登录凭据留在各平台的客户端里 */
internal class AppModPlatforms(private val context: Context, private val known: List<AppModPlatform>) : ModPlatforms {
    override suspend fun all(): List<ModPlatform> {
        val strings = LanguageManager.applyLanguage(context)
        return known.filter { it.available() }.map { ModPlatform(it.id, strings.getString(ModPlatformNames.getValue(it.id)), it.library().signedIn) }
    }

    override suspend fun playlists(platform: String): List<ModPlatformPlaylist> = account(platform).playlists().map {
        ModPlatformPlaylist(it.id, it.title, it.songCount, it.liked, it.coverUrl)
    }

    override suspend fun songs(platform: String, playlistId: String): List<SongItem> = account(platform).songs(playlistId)
    override suspend fun find(platform: String, playlistId: String, songs: List<SongItem>): List<SongItem> =
        account(platform).find(playlistId, songs)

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

    override suspend fun remove(platform: String, playlistId: String, songs: List<SongItem>): Int =
        account(platform).remove(playlistId, songs)

    override suspend fun setLiked(platform: String, song: SongItem, liked: Boolean) = account(platform).setLiked(song, liked)

    private fun account(id: String): AccountLibrary = library(id).also { if (!it.signedIn) throw ModSignedOutException(id) }

    private fun library(id: String): AccountLibrary = known.named(id).library()

    private fun ModSongFacts.asCandidate() = ImportTrackCandidate(title, artist, album, durationMs)
}
