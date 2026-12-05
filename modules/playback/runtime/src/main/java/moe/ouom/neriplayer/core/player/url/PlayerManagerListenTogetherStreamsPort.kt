package moe.ouom.neriplayer.core.player.url

import moe.ouom.neriplayer.core.player.PlayerManager

internal object PlayerManagerListenTogetherStreamsPort : ListenTogetherStreamsPort {
    override fun getLocalizedString(resId: Int, vararg formatArgs: Any): String =
        PlayerManager.getLocalizedString(resId, *formatArgs)
}
