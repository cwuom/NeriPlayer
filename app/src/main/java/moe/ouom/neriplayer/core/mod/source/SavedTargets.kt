package moe.ouom.neriplayer.core.mod.source

import moe.ouom.neriplayer.data.model.extension.ModSongRef
import moe.ouom.neriplayer.data.model.playlist.FavoritePlaylist
import moe.ouom.neriplayer.data.playlist.favorite.FAVORITE_SOURCE_MOD_ARTIST
import moe.ouom.neriplayer.mod.source.ModTarget
import moe.ouom.neriplayer.mod.source.ModTargetKind

/** 收藏列表里，来自模组平台的一项。[modId] 是哪个模组的，[kind] 是歌单、专辑还是歌手 */
internal data class SavedSource(val modId: String, val kind: ModTargetKind) {
    val id: String get() = prefixes.getValue(kind) + modId

    companion object {
        private val prefixes = mapOf(
            ModTargetKind.Playlist to "mod-playlist:", ModTargetKind.Album to "mod-album:", ModTargetKind.Artist to FAVORITE_SOURCE_MOD_ARTIST
        )

        /** 不是模组平台的内容时返回 null */
        fun of(source: String): SavedSource? = prefixes.entries.firstOrNull { source.startsWith(it.value) }
            ?.let { (kind, prefix) -> SavedSource(source.removePrefix(prefix), kind) }?.takeIf { it.modId.isNotEmpty() }
    }
}

/** 平台自己的编号可能不是数字，原样放在 `browseId` 里，列表用的数字由它算出来 */
internal fun ModTarget.toFavorite(): FavoritePlaylist = FavoritePlaylist(
    id = ModSongRef(modId, id).numericId, name = title, coverUrl = coverUrl, trackCount = songCount ?: 0,
    source = SavedSource(modId, kind).id, browseId = id, subtitle = subtitle.ifBlank { null }, songs = emptyList()
)

internal fun FavoritePlaylist.toModTarget(): ModTarget? {
    val saved = SavedSource.of(source) ?: return null
    return ModTarget(saved.modId, saved.kind, browseId ?: return null, name, subtitle.orEmpty(), coverUrl, trackCount.takeIf { it > 0 })
}
