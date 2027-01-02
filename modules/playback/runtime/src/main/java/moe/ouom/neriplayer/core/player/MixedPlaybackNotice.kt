package moe.ouom.neriplayer.core.player

import androidx.annotation.VisibleForTesting
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 允许同时播放时，别的应用也开始出声的提示；那时应用多半在后台，先记着，等用户回来再弹
 * 每次启动只提示一次，免得边听歌边刷视频的人反复被打断
 */
object MixedPlaybackNotice {
    private val pendingFlow = MutableStateFlow(false)
    private var offered = false
    val pending: StateFlow<Boolean> = pendingFlow.asStateFlow()

    internal fun offer(playing: Boolean) {
        if (!playing || offered) return
        offered = true
        pendingFlow.value = true
    }

    fun dismiss() {
        pendingFlow.value = false
    }

    @VisibleForTesting
    internal fun resetForTest() {
        offered = false
        dismiss()
    }
}
