package moe.ouom.neriplayer.kmp.mod

import java.io.IOException
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModSongRef
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack
import moe.ouom.neriplayer.kmp.library.Database
import moe.ouom.neriplayer.kmp.library.LibraryStore
import moe.ouom.neriplayer.kmp.library.LocalPlaylist
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.mod.audio.ModSongs
import moe.ouom.neriplayer.mod.broker.ModLibrary
import moe.ouom.neriplayer.mod.broker.ModLibraryPlaylist
import moe.ouom.neriplayer.mod.broker.ModRemoval

/** 用户改歌单时走的那几步，改完以后界面上的红心和列表跟着更新 */
internal interface LibraryEdits {
    /** “我喜欢的音乐”正在和网易云账号互相同步 */
    val syncsFavorites: Boolean

    /** 和音乐服务器上加了星标的歌互相同步 */
    val syncsServerFavorites: Boolean get() = false

    /** 用户自己改过的名字和封面，比模组改的优先 */
    fun dressed(song: Song): Song

    suspend fun setFavorite(song: Song, favorite: Boolean)
    suspend fun add(playlistId: Long, songs: List<Song>): Int
    suspend fun remove(playlistId: Long, keys: List<String>)
}

/** 用户的本地歌单。写入走平时那条路，历史记录里能看到，也能撤销 */
internal class HostLibrary(
    private val library: LibraryStore, private val songs: SongBridge, private val edits: LibraryEdits,
    /** 正在同步收藏的模组音源 */
    private val syncedSources: () -> Set<String> = { emptySet() }
) : ModLibrary {
    override fun rebuild(track: ListenTogetherTrack): SongItem = songs.rebuild(track)

    override suspend fun playlists(): List<ModLibraryPlaylist> = forMods {
        library.playlists().map { ModLibraryPlaylist(it.id, it.name, it.songCount, it.isFavorites) }
    }

    override suspend fun songs(playlistId: Long): List<SongItem>? = forMods {
        if (find(playlistId) == null) null else songs.items(library.playlistSongs(playlistId))
    }

    override suspend fun isFavorite(song: SongItem): Boolean = forMods { requireSong(song).key in library.favoriteKeys() }

    override suspend fun setFavorite(song: SongItem, favorite: Boolean) = forMods { edits.setFavorite(requireSong(song), favorite) }

    override suspend fun create(title: String, songs: List<SongItem>): Long = forMods {
        library.createPlaylist(title).also { id -> if (songs.isNotEmpty()) edits.add(id, this.songs.songs(songs)) }
    }

    override suspend fun add(playlistId: Long, songs: List<SongItem>): Int = forMods {
        requireEditable(playlistId)
        edits.add(playlistId, this.songs.songs(songs))
    }

    override suspend fun remove(playlistId: Long, songs: List<SongItem>) = forMods {
        requireEditable(playlistId)
        edits.remove(playlistId, this.songs.songs(songs).map { it.key })
    }

    /** 和平台同步着的时候，从收藏里拿走就等于在账号里取消喜欢 */
    override suspend fun syncedRemoval(playlistId: Long?, songs: List<SongItem>): ModRemoval? = forMods {
        if (!isSynced(playlistId)) return@forMods null
        val sources = syncedSources()
        val leaving = this.songs.songs(songs).filter { it.modRef?.modId in sources || it.platform in syncedPlatforms() }.mapTo(HashSet()) { it.key }
        val found = library.playlistSongs(Database.FAVORITES_ID).filter { it.key in leaving }
        if (found.isEmpty()) return@forMods null
        val places = found.map {
            when (it.platform) {
                Platform.NETEASE -> ModSongs.SOURCE_NETEASE
                Platform.SUBSONIC -> ModSongs.SOURCE_SERVER
                else -> ModSongRef.CHANNEL
            }
        }.distinct()
        ModRemoval(places.joinToString("/"), null, this.songs.items(found))
    }

    /** 这时还不知道是哪个平台的歌，有一个在同步就算 */
    override suspend fun isSynced(playlistId: Long?): Boolean =
        (syncedPlatforms().isNotEmpty() || syncedSources().isNotEmpty()) && (playlistId == null || playlistId == Database.FAVORITES_ID)

    private fun syncedPlatforms(): Set<Platform> =
        setOfNotNull(Platform.NETEASE.takeIf { edits.syncsFavorites }, Platform.SUBSONIC.takeIf { edits.syncsServerFavorites })

    private suspend fun requireSong(song: SongItem): Song = songs.song(song) ?: throw IOException("the song is not in the library any more")

    private suspend fun find(id: Long): LocalPlaylist? = library.playlists().firstOrNull { it.id == id }

    private suspend fun requireEditable(id: Long) {
        val playlist = find(id) ?: throw IOException("there is no such playlist")
        if (playlist.isLocalFiles) throw IOException("the list of local files follows the files on this device")
    }
}
