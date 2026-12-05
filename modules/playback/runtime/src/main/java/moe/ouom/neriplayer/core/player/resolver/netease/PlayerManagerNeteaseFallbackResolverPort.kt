package moe.ouom.neriplayer.core.player.resolver.netease

import moe.ouom.neriplayer.core.player.PlayerManager

internal object PlayerManagerNeteaseFallbackResolverPort : NeteaseFallbackResolverPort {
    override fun getLocalizedString(resId: Int): String = PlayerManager.getLocalizedString(resId)
}
