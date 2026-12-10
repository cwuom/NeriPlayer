package moe.ouom.neriplayer.core.player

import moe.ouom.neriplayer.data.model.playback.PlayerEvent

/**
 * app 层向播放器转交一条轻提示的窄入口。
 *
 * 为什么不直接加在 [PlayerManager] 上：该类已顶到 `god_objects` 的行数预算，
 * 再添公开方法会把预算撑破；提示本身仍走统一的 `playerEventFlow`，
 * 与播放页、Activity 现有的接收链路保持一致。
 */
object PlaybackUserNotice {
    fun show(message: String) {
        PlayerManager.postPlayerEvent(PlayerEvent.ShowNotice(message))
    }
}
