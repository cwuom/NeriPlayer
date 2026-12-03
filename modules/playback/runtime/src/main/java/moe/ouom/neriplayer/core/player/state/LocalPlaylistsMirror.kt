package moe.ouom.neriplayer.core.player.state

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist

/** 本地歌单的只读镜像，供收藏状态和歌单选择弹窗使用；ready 表示已收到仓库的首份数据 */
internal class LocalPlaylistsMirror {
    private val playlistsState = MutableStateFlow<List<LocalPlaylist>>(emptyList())
    private val readyState = MutableStateFlow(false)

    val playlists: StateFlow<List<LocalPlaylist>> = playlistsState.asStateFlow()
    val ready: StateFlow<Boolean> = readyState.asStateFlow()

    /** 收藏操作先行更新镜像，不改变 ready */
    fun publishPlaylists(value: List<LocalPlaylist>) {
        playlistsState.value = value
    }

    /** 仓库推送的快照：先写数据再置 ready，观察者看到 ready 时数据已就绪 */
    fun publishFromRepository(value: List<LocalPlaylist>) {
        playlistsState.value = value
        readyState.value = true
    }

    fun markNotReady() {
        readyState.value = false
    }
}
