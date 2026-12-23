package moe.ouom.neriplayer.ui.screen.mod.source

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import moe.ouom.neriplayer.mod.source.ModTarget
import moe.ouom.neriplayer.mod.source.ModTargetKind

/** 打开模组平台的专辑和歌手，由有这两种页面的外层提供。歌单走 [LocalModPlaylistOpener] */
internal val LocalModCollectionOpener = staticCompositionLocalOf<(ModTarget) -> Unit> { {} }

/** 收藏夹、媒体库和贴进来的链接都用它打开，不用管是哪一种 */
@Composable
internal fun rememberModTargetOpener(): (ModTarget) -> Unit {
    val openPlaylist = LocalModPlaylistOpener.current
    val openOther = LocalModCollectionOpener.current
    return remember(openPlaylist, openOther) {
        { target -> if (target.kind == ModTargetKind.Playlist) openPlaylist(target.toPlaylist()) else openOther(target) }
    }
}
