@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.service.lifecycle

import moe.ouom.neriplayer.core.player.PlayerManager

internal object PlayerManagerPlaybackServiceRestartPort : PlaybackServiceRestartPort {
    override fun isTransportActiveWithoutInitialization(): Boolean =
        PlayerManager.isTransportActiveWithoutInitialization()

    override fun stopProgressUpdates() =
        PlayerManager.progressUpdates.stopProgressUpdatesImpl()
}
