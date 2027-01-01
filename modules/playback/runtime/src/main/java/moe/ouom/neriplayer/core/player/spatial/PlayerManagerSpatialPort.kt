package moe.ouom.neriplayer.core.player.spatial

import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.audio.effects.AudioEffectsRuntimeState
import moe.ouom.neriplayer.core.player.karaoke.KaraokeRuntimeState
import moe.ouom.neriplayer.core.player.lan.LanPlaybackBinding
import moe.ouom.neriplayer.data.model.playback.effects.AudioOutputRoute

/** 从播放器的状态看现在能不能铺开 */
internal object PlayerManagerSpatialPort {
    val headphones = setOf(AudioOutputRoute.BLUETOOTH, AudioOutputRoute.WIRED, AudioOutputRoute.USB)

    /** 一起听时要和别人对齐，独占输出只认双声道，正在消除人声或重新混过左右声道时摆法对不上 */
    fun allowed(): Boolean = PlayerManager.playerPreferences.output.spatialAudioEnabled &&
        AudioEffectsRuntimeState.current().let { it.route in headphones && !it.remixesChannels } &&
        !LanPlaybackBinding.active &&
        !KaraokeRuntimeState.current().separates
}
