package moe.ouom.neriplayer.ui.screen.playlist.sourcesync

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.local.playlist.sourcesync.PlaylistSourceSyncManager

/**
 * 第一次取管理器要打开两个平台账号的加密存储，从旧版升级上来还要搬数据，画界面时不能等它
 *
 * 准备好以前返回 null，歌单照常显示和播放。打不开也只记日志，不能带着页面一起崩
 */
@Composable
internal fun rememberPlaylistSourceSyncManager(
    ready: () -> PlaylistSourceSyncManager? = {
        if (AppContainer.isInitialized()) AppContainer.playlistSourceSyncManagerIfReady else null
    },
    load: () -> PlaylistSourceSyncManager? = {
        if (AppContainer.isInitialized()) AppContainer.playlistSourceSyncManager else null
    }
): PlaylistSourceSyncManager? {
    val manager by produceState(initialValue = ready()) {
        if (value != null) return@produceState
        value = withContext(Dispatchers.IO) {
            runCatching(load)
                .onFailure { error -> NPLogger.e("PlaylistSourceSync", "The source sync manager could not be opened", error) }
                .getOrNull()
        }
    }
    return manager
}
