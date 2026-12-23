package moe.ouom.neriplayer.core.mod

import android.content.Context
import java.io.IOException
import kotlinx.coroutines.flow.first
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.locale.LanguageManager
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.player.ltw.PlayerListenTogetherSongMapper
import moe.ouom.neriplayer.data.identity.sameIdentityAs
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModSongRef
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.model.settings.playback.FavoriteTarget
import moe.ouom.neriplayer.mod.broker.ModLibrary
import moe.ouom.neriplayer.mod.broker.ModLibraryPlaylist
import moe.ouom.neriplayer.mod.broker.ModRemoval

/** 用户的本地歌单。写入走平时那条路，历史记录里能看到，也能撤销。[syncedSources] 是正在同步收藏的模组音源 */
internal class PlaylistModLibrary(
    private val context: Context,
    private val syncedSources: () -> Set<String> = { emptySet() },
    private val target: suspend () -> FavoriteTarget = { AppContainer.settingsRepo.favoriteTargetFlow.first() }
) : ModLibrary {
    private val repository get() = LocalPlaylistRepository.getInstance(context)

    private suspend fun loaded(): List<LocalPlaylist> {
        if (!repository.awaitInitialized()) throw IOException("the library could not be read")
        return repository.playlists.value
    }

    override fun rebuild(track: ListenTogetherTrack): SongItem = with(PlayerListenTogetherSongMapper) { track.toSongItem() }

    override suspend fun playlists(): List<ModLibraryPlaylist> = loaded().map {
        ModLibraryPlaylist(it.id, it.name, it.songs.size, FavoritesPlaylist.isSystemPlaylist(it, context))
    }

    override suspend fun songs(playlistId: Long): List<SongItem>? = loaded().firstOrNull { it.id == playlistId }?.songs

    override suspend fun isFavorite(song: SongItem): Boolean =
        loaded().firstOrNull { FavoritesPlaylist.isSystemPlaylist(it, context) }?.songs
            ?.any { FavoritesPlaylist.matchesSong(it, song) } == true

    override suspend fun setFavorite(song: SongItem, favorite: Boolean) {
        loaded()
        if (favorite) repository.addToFavorites(song) else repository.removeFromFavorites(song)
    }

    override suspend fun create(title: String, songs: List<SongItem>): Long {
        loaded()
        return repository.createPlaylistWithSongs(title, songs).id
    }

    override suspend fun add(playlistId: Long, songs: List<SongItem>): Int {
        requirePlaylist(playlistId)
        return repository.addSongsToPlaylistAndCount(playlistId, songs)
    }

    override suspend fun remove(playlistId: Long, songs: List<SongItem>) {
        requirePlaylist(playlistId)
        repository.removeSongsFromPlaylistByIdentity(playlistId, songs)
    }

    override suspend fun syncedRemoval(playlistId: Long?, songs: List<SongItem>): ModRemoval? {
        val favorites = FavoritesPlaylist.firstOrNull(loaded(), context)?.takeIf { playlistId == null || it.id == playlistId } ?: return null
        val strings = LanguageManager.applyLanguage(context)
        val onMods = syncedModFavorites(favorites.songs, songs, syncedSources())
        val onNetease = if (target() == FavoriteTarget.BOTH) syncedFavorites(favorites.songs, songs) else emptyList()
        if (onMods.isEmpty() && onNetease.isEmpty()) return null
        val platform = if (onNetease.isEmpty()) CoreCommonR.string.mod_source else CoreCommonR.string.cd_netease
        return ModRemoval(strings.getString(platform), null, onNetease + onMods)
    }

    override suspend fun isSynced(playlistId: Long?): Boolean = anySynced() &&
        (playlistId == null || FavoritesPlaylist.firstOrNull(loaded(), context)?.id == playlistId)

    /** 这时还不知道要加的是哪个平台的歌，有一个在同步就算 */
    private suspend fun anySynced(): Boolean = target() == FavoriteTarget.BOTH || syncedSources().isNotEmpty()

    private suspend fun requirePlaylist(id: Long) {
        if (loaded().none { it.id == id }) throw IOException("there is no such playlist")
    }
}

/** [songs] 移出收藏时，网易云账号里也会跟着取消喜欢的那些。认歌的方法和双向同步用的一样 */
internal fun syncedFavorites(favorites: List<SongItem>, songs: List<SongItem>): List<SongItem> {
    val ids = songs.mapNotNullTo(HashSet(), FavoritesPlaylist::neteaseFavoriteSongId)
    val files = songs.filter { LocalSongSupport.isLocalSong(it, null) }
    return favorites.filter { favorite ->
        val id = FavoritesPlaylist.neteaseFavoriteSongId(favorite) ?: return@filter false
        id in ids || (LocalSongSupport.isLocalSong(favorite, null) && files.any(favorite::sameIdentityAs))
    }
}

/** [songs] 移出收藏时，[sources] 这些模组音源的账号里也会跟着取消喜欢的那些 */
internal fun syncedModFavorites(favorites: List<SongItem>, songs: List<SongItem>, sources: Set<String>): List<SongItem> {
    if (sources.isEmpty()) return emptyList()
    val leaving = songs.mapNotNullTo(HashSet(), ModSongRef::from)
    return favorites.filter { favorite -> ModSongRef.from(favorite)?.let { it.modId in sources && it in leaving } == true }
}
