package moe.ouom.neriplayer.core.player.dlna.session

import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.model.SongItem

internal object PlayerManagerDlnaSessionHostPort : DlnaSessionPlayerHost {
    override fun isYouTubeMusicTrack(song: SongItem): Boolean = PlayerManager.isYouTubeMusicTrack(song)

    override fun isBiliTrack(song: SongItem): Boolean = PlayerManager.isBiliTrack(song)

    override fun effectiveBiliQuality(): String = PlayerManager.trafficAwarePlaybackQuality.effectiveBiliQuality()

    override fun effectiveNeteaseQuality(): String = PlayerManager.trafficAwarePlaybackQuality.effectiveNeteaseQuality()

    override fun isUsbPlaybackActiveForKeepAlive(): Boolean =
        PlayerManager.isUsbExclusivePlaybackActiveForForegroundService()

    override fun isAppInForeground(): Boolean = PlayerManager.usbExclusiveAppInForeground
}
