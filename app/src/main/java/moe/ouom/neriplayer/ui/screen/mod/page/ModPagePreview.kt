package moe.ouom.neriplayer.ui.screen.mod.page

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.mod.ModPageLink
import moe.ouom.neriplayer.ui.navigation.LocalMiniPlayerHeight
import moe.ouom.neriplayer.ui.navigation.modPageSourceRoute
import moe.ouom.neriplayer.ui.network.rememberOfflineModeState
import moe.ouom.neriplayer.ui.screen.mod.source.ModPlaylistDetailScreen
import moe.ouom.neriplayer.ui.screen.server.MusicServerDialogSystemBars

/** 一个地址对应的界面：模组自己的页面，或者模组音源里的歌单 */
@Composable
internal fun ModLinkScreen(link: ModPageLink, onBack: () -> Unit, offlineMode: Boolean) {
    val given = link.target.playlist ?: return ModPageScreen(link, onBack, offlineMode)
    val playlist = remember(link) { AppContainer.mods.catalog.playlistOf(link.modId, given) } ?: return
    val player = LocalPageSongPlayer.current
    ModPlaylistDetailScreen(playlist, onBack, { songs, index -> player?.play?.invoke(songs, index, modPageSourceRoute(link)) }, offlineMode)
}

/** 试看时打开的一层。各自保管内容，返回时上一层还是原来的样子 */
private class PreviewLevel(val number: Int, val link: ModPageLink) : ViewModelStoreOwner {
    override val viewModelStore = ViewModelStore()
}

/** 编辑器里打开真正的页面，从里面打开的下一页也留在这里，不会跑到编辑器后面 */
@Composable
internal fun ModPagePreview(first: ModPageLink, onClose: () -> Unit) {
    val levels = remember(first) { mutableStateListOf(PreviewLevel(0, first)) }
    DisposableEffect(levels) { onDispose { levels.forEach { it.viewModelStore.clear() } } }
    ModPageOpener { link -> if (levels.last().link != link) levels += PreviewLevel(levels.last().number + 1, link) }
    val kept = rememberSaveableStateHolder()
    val back = {
        if (levels.size == 1) onClose()
        else levels.removeAt(levels.lastIndex).let { left ->
            left.viewModelStore.clear()
            kept.removeState(left.number)
        }
    }
    val offlineMode by rememberOfflineModeState()
    Dialog(back, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        MusicServerDialogSystemBars()
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            val level = levels.last()
            kept.SaveableStateProvider(level.number) {
                CompositionLocalProvider(LocalViewModelStoreOwner provides level, LocalMiniPlayerHeight provides 0.dp) {
                    ModLinkScreen(level.link, back, offlineMode)
                }
            }
        }
    }
}
