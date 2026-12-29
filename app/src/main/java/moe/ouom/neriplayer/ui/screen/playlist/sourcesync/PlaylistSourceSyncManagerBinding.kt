package moe.ouom.neriplayer.ui.screen.playlist.sourcesync

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.local.playlist.sourcesync.PlaylistSourceSyncManager

/** 准备好以前 [manager] 是 null。[failed] 是试过了没打开，和还在打开不是一回事 */
internal data class PlaylistSourceSyncAccess(val manager: PlaylistSourceSyncManager?, val failed: Boolean = false)

/** 数字一变，没打开的地方都再试一次 */
private val attempts = MutableStateFlow(0)

internal fun openPlaylistSourceSyncAgain() = attempts.update { it + 1 }

@Composable
internal fun rememberPlaylistSourceSyncManager(): PlaylistSourceSyncManager? = rememberPlaylistSourceSyncAccess().manager

/**
 * 第一次取管理器要打开两个平台账号的加密存储，从旧版升级上来还要搬数据，画界面时不能等它
 *
 * 准备好以前歌单照常显示和播放。打不开也只记日志，不能带着页面一起崩；
 * 同一页上有好几处要用它，一处后来打开了，别处也跟着能用
 */
@Composable
internal fun rememberPlaylistSourceSyncAccess(
    ready: () -> PlaylistSourceSyncManager? = {
        if (AppContainer.isInitialized()) AppContainer.playlistSourceSyncManagerIfReady else null
    },
    load: () -> PlaylistSourceSyncManager? = {
        if (AppContainer.isInitialized()) AppContainer.playlistSourceSyncManager else null
    }
): PlaylistSourceSyncAccess {
    val access by produceState(initialValue = PlaylistSourceSyncAccess(ready())) {
        while (value.manager == null) {
            val attempt = attempts.value
            val manager = withContext(Dispatchers.IO) { openOrNull(load) }
            value = PlaylistSourceSyncAccess(manager, failed = manager == null)
            if (manager == null) attempts.first { it != attempt } else openPlaylistSourceSyncAgain()
        }
    }
    return access
}

private fun openOrNull(load: () -> PlaylistSourceSyncManager?): PlaylistSourceSyncManager? = runCatching(load)
    .onFailure { error -> NPLogger.e("PlaylistSourceSync", "The source sync manager could not be opened", error) }
    .getOrNull()
