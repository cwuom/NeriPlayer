package moe.ouom.neriplayer.core.player.spatial

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.audio.effects.AudioEffectsRuntimeState
import moe.ouom.neriplayer.core.player.host.PlayerDependencies
import moe.ouom.neriplayer.core.player.karaoke.KaraokeRuntimeState
import moe.ouom.neriplayer.core.player.lan.LanPlaybackBinding
import moe.ouom.neriplayer.core.player.spatial.calibration.HeadphoneCalibration
import moe.ouom.neriplayer.data.model.playback.effects.AudioOutputRoute
import moe.ouom.neriplayer.data.model.playback.spatial.SpatialTaste
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema

/** 从播放器的状态看现在能不能铺开 */
internal object PlayerManagerSpatialPort {
    val headphones = setOf(AudioOutputRoute.BLUETOOTH, AudioOutputRoute.WIRED, AudioOutputRoute.USB)

    /** 一起听时要和别人对齐，独占输出只认双声道，正在消除人声或重新混过左右声道时摆法对不上 */
    fun allowed(): Boolean = allowedWhen(PlayerManager.playerPreferences.output.spatialAudioEnabled)

    /** [allowed] 变了没有 */
    val allowedFlow: Flow<Boolean>
        get() = combine(
            PlayerDependencies.repositories.settingsRepo.settingFlow(AutoSettingsSchema.playback.spatialAudioEnabled),
            AudioEffectsRuntimeState.stats,
            AudioEffectsRuntimeState.remixing,
            LanPlaybackBinding.activeFlow,
            KaraokeRuntimeState.stats
        ) { enabled, _, _, _, _ -> allowedWhen(enabled) }.distinctUntilChanged()

    /** 声音现在真的会铺开；[systemPlays] 是系统能不能放 */
    fun usedFlow(systemPlays: Flow<Boolean>): Flow<Boolean> {
        val inApp = PlayerDependencies.repositories.settingsRepo.settingFlow(AutoSettingsSchema.playback.spatialAppRenderEnabled)
        return combine(allowedFlow, inApp, systemPlays) { allowed, app, system -> allowed && (app || system) }.distinctUntilChanged()
    }

    private fun allowedWhen(enabled: Boolean): Boolean = enabled &&
        AudioEffectsRuntimeState.current().let { it.route in headphones && !it.remixesChannels } &&
        !LanPlaybackBinding.active &&
        !KaraokeRuntimeState.current().separates

    fun rendersInApp(): Boolean = PlayerManager.playerPreferences.output.spatialAppRenderEnabled

    fun taste(): SpatialTaste = PlayerManager.playerPreferences.output.spatialTastes.of(HeadphoneCalibration.nameNow())
}
