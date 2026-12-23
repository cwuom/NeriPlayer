package moe.ouom.neriplayer.core.mod.source

import java.io.IOException
import moe.ouom.neriplayer.data.playlist.favorite.FavoritePlaylistRepository
import moe.ouom.neriplayer.mod.source.ModCollections
import moe.ouom.neriplayer.mod.source.ModTarget

/**
 * 收藏模组平台的歌单和专辑、关注歌手
 *
 * 先改应用里的收藏，和内置平台放在一起，再告诉平台。平台那边没成时调用 [onRefused]，应用里的照样算数
 */
internal class ModSaves(
    private val collections: ModCollections, private val open: () -> FavoritePlaylistRepository,
    private val onRefused: (ModTarget, IOException) -> Unit
) {
    /** [tellPlatform] 为 false 时只改应用里的，例如用户自己的歌单 */
    suspend fun set(target: ModTarget, saved: Boolean, tellPlatform: Boolean = true) {
        keep(target, saved)
        if (!tellPlatform) return
        try {
            tell(target, saved)
        } catch (error: IOException) {
            onRefused(target, error)
        }
    }

    /** 应用里已经改好了，只告诉平台 */
    suspend fun tell(target: ModTarget, saved: Boolean) {
        if (collections.canSave(target)) collections.save(target, saved)
    }

    /** 收藏过的才换上新的名字和封面 */
    suspend fun refresh(target: ModTarget) = with(target.toFavorite()) {
        open().updateFavoriteMeta(id, name, coverUrl, trackCount, source, browseId, subtitle = subtitle, songs = songs)
    }

    suspend fun forget(target: ModTarget) = with(target.toFavorite()) { open().removeFavorite(id, source) }

    private suspend fun keep(target: ModTarget, saved: Boolean) {
        val repository = open()
        if (!repository.awaitInitialized()) throw IOException("the library could not be read")
        with(target.toFavorite()) {
            if (saved) repository.addFavorite(id, name, coverUrl, trackCount, source, browseId, subtitle = subtitle, songs = songs)
            else repository.removeFavorite(id, source)
            if (repository.isFavorite(id, source) != saved) throw IOException("the library could not be changed")
        }
    }
}
