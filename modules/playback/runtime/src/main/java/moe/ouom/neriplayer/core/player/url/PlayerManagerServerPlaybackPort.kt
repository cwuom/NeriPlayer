package moe.ouom.neriplayer.core.player.url

import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.model.playback.PlayerEvent

internal object PlayerManagerServerPlaybackPort : ServerPlaybackPort {
    override fun postPlayerEvent(event: PlayerEvent) = PlayerManager.postPlayerEvent(event)
    override fun getLocalizedString(resId: Int): String = PlayerManager.getLocalizedString(resId)

    /** 出错后自己停下不是用户的操作，不能让大屏正在等待的点播作废 */
    override fun pause() = PlayerManager.pauseImpl()
}
