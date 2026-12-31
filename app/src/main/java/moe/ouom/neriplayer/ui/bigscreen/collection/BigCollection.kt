package moe.ouom.neriplayer.ui.bigscreen.collection

import androidx.annotation.PluralsRes
import androidx.compose.runtime.key
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.BiliUploaderSummary
import moe.ouom.neriplayer.data.model.NeteaseArtistSummary
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastRadio
import moe.ouom.neriplayer.mod.audio.ModAlbum
import moe.ouom.neriplayer.mod.audio.ModPlaylist
import moe.ouom.neriplayer.platform.subsonic.repository.ServerAlbum
import moe.ouom.neriplayer.ui.navigation.biliPlaylistSourceRoute
import moe.ouom.neriplayer.ui.navigation.biliUploaderSourceRoute
import moe.ouom.neriplayer.ui.navigation.localPlaylistSourceRoute
import moe.ouom.neriplayer.ui.navigation.neteaseAlbumSourceRoute
import moe.ouom.neriplayer.ui.navigation.neteasePlaylistSourceRoute
import moe.ouom.neriplayer.ui.viewmodel.tab.AlbumSummary
import moe.ouom.neriplayer.ui.viewmodel.tab.BiliPlaylist
import moe.ouom.neriplayer.ui.viewmodel.tab.PlaylistSummary
import moe.ouom.neriplayer.ui.viewmodel.tab.YouTubeMusicPlaylist

/** 能点进去看歌曲的东西：各平台的歌单、专辑，本地歌单，最近播放，或者首页的一组歌 */
internal sealed interface BigCollection {
    val key: String
    val title: String
    val coverUrl: String?
    val sourceRoute: String? get() = null

    /** “共几首”的写法，播客按期算 */
    @get:PluralsRes
    val countText: Int get() = AppR.plurals.library_song_count

    data class Netease(val playlist: PlaylistSummary) : BigCollection {
        override val key get() = "netease:${playlist.id}"
        override val title get() = playlist.name
        override val coverUrl get() = playlist.picUrl
        override val sourceRoute get() = neteasePlaylistSourceRoute(playlist)
    }

    data class NeteaseAlbum(val album: AlbumSummary) : BigCollection {
        override val key get() = "netease_album:${album.id}"
        override val title get() = album.name
        override val coverUrl get() = album.picUrl
        override val sourceRoute get() = neteaseAlbumSourceRoute(album)
    }

    data class YouTube(val playlist: YouTubeMusicPlaylist) : BigCollection {
        override val key get() = "youtube:${playlist.playlistId.ifBlank { playlist.browseId }}"
        override val title get() = playlist.title
        override val coverUrl get() = playlist.coverUrl
    }

    data class Bili(val playlist: BiliPlaylist) : BigCollection {
        override val key get() = "bili:${playlist.kind}:${playlist.mediaId}:${playlist.mid}"
        override val title get() = playlist.title
        override val coverUrl get() = playlist.coverUrl
        override val sourceRoute get() = biliPlaylistSourceRoute(playlist)
    }

    data class Local(
        val playlistId: Long,
        override val title: String,
        override val coverUrl: String?,
        val songCount: Int = 0
    ) : BigCollection {
        override val key get() = "local:$playlistId"
        override val sourceRoute get() = localPlaylistSourceRoute(playlistId)
    }

    data class Server(val album: ServerAlbum) : BigCollection {
        override val key get() = "server:${album.profileId}:${album.kind}:${album.id}"
        override val title get() = album.name
        override val coverUrl get() = album.coverUrl
    }

    data class NeteaseArtist(val artist: NeteaseArtistSummary, override val coverUrl: String? = null) : BigCollection {
        override val key get() = "netease_artist:${artist.id}"
        override val title get() = artist.name
    }

    data class Podcast(val radio: NeteasePodcastRadio) : BigCollection {
        override val key get() = "podcast:${radio.id}"
        override val title get() = radio.name
        override val countText get() = CoreCommonR.plurals.podcast_episode_count
        override val coverUrl get() = radio.coverUrl
    }

    data class BiliUploader(val uploader: BiliUploaderSummary) : BigCollection {
        override val key get() = "bili_uploader:${uploader.mid}"
        override val title get() = uploader.name
        override val coverUrl get() = uploader.avatarUrl
        override val sourceRoute get() = biliUploaderSourceRoute(uploader)
    }

    /** 模组音源的歌单 */
    data class ModList(val playlist: ModPlaylist) : BigCollection {
        override val key get() = "mod:${playlist.modId}:${playlist.id}"
        override val title get() = playlist.title
        override val coverUrl get() = playlist.coverUrl
    }

    data class ModRecord(val album: ModAlbum) : BigCollection {
        override val key get() = "mod_album:${album.modId}:${album.id}"
        override val title get() = album.title
        override val coverUrl get() = album.coverUrl
    }

    data class LocalArtist(override val title: String) : BigCollection {
        override val key get() = "artist:$title"
        override val coverUrl: String? get() = null
    }

    data class Recent(override val title: String) : BigCollection {
        override val key get() = "recent"
        override val coverUrl: String? get() = null
    }

    class Songs(id: String, override val title: String, val songs: List<SongItem>) : BigCollection {
        override val key = "songs:$id"
        override val coverUrl: String? get() = songs.firstOrNull()?.coverUrl
    }
}
