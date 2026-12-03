package moe.ouom.neriplayer.core.player.ltw

import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.host.PlayerDependencies
import moe.ouom.neriplayer.core.player.host.PlayerListenTogetherAccess
import moe.ouom.neriplayer.core.player.lan.LanPlaybackBinding
import moe.ouom.neriplayer.data.model.SongItem

internal object PlayerManagerListenTogetherGatePort : ListenTogetherPlaybackGatePort {
    override val listenTogether: PlayerListenTogetherAccess
        get() = PlayerDependencies.listenTogether

    override fun isLanSessionActive(): Boolean = LanPlaybackBinding.active

    override fun isLanHost(): Boolean = LanPlaybackBinding.isHost()

    override fun isPendingMediaLoadActive(): Boolean = PlayerManager.playbackAttempt.isPendingMediaLoadActive()

    override fun isPlayJobActive(): Boolean = PlayerManager.playbackAttempt.isPlayJobActive()

    override fun currentSong(): SongItem? = PlayerManager.currentSongFlow.value
}
