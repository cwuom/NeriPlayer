package moe.ouom.neriplayer.core.player.spatial.fit

import java.io.IOException
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.host.PlayerDependencies
import moe.ouom.neriplayer.core.player.spatial.SpatialAudio
import moe.ouom.neriplayer.core.player.spatial.SpatialNativeBridge
import moe.ouom.neriplayer.core.player.spatial.calibration.CalibrationSweep
import moe.ouom.neriplayer.core.player.spatial.calibration.TuningDeck
import moe.ouom.neriplayer.core.player.spatial.calibration.TuningLoop
import moe.ouom.neriplayer.core.player.spatial.calibration.TuningMixer
import moe.ouom.neriplayer.data.model.playback.spatial.SpatialTastesCodec
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema

/** 现在该放的：哪一边，当作头有多大；每 [STEP] 一档，拖得再快也只换这么多次 */
data class FitSound(val onLeft: Boolean, val step: Int) {
    internal val size: Double get() = step * STEP

    companion object {
        private const val STEP = 0.02
        fun of(round: FitRound, at: Float) = FitSound(round.onLeft, (round.sizeAt(at) / STEP).roundToInt())
    }
}

/** 由应用渲染时，按每个人的头调两侧声音的位置。戴着耳机自己拖，不用麦克风 */
object HeadFit {
    private const val TAG = "HeadFit"

    /** 约 1.4 秒一遍 */
    private const val FRAMES = 65_536

    /** 现在接着耳机没有 */
    val onHeadphones: Flow<Boolean> get() = SpatialAudio.onHeadphones

    private val deck by lazy { TuningDeck(PlayerDependencies.applicationContext, Dispatchers.IO) }

    /** 一直放到取消为止；放不出来，或者被别的声音打断时才返回 */
    suspend fun play(sound: StateFlow<FitSound>) {
        if (PlayerManager.isPlayingFlow.value) PlayerManager.pause()
        try {
            deck.play(TuningMixer(FitLoops { size -> SpatialNativeBridge.nativeBesideEar(size, FRAMES, CalibrationSweep.RATE) }::of), sound)
        } catch (error: IOException) {
            NPLogger.w(TAG, "fitting stopped", error)
        }
    }

    /** 头只有一个，每副耳机的那套都一起改 */
    suspend fun keep(head: Float) {
        val settings = PlayerDependencies.repositories.settingsRepo
        val setting = AutoSettingsSchema.playback.spatialTaste
        settings.setSetting(setting, SpatialTastesCodec.encode(SpatialTastesCodec.decode(settings.settingFlow(setting).first()).withHead(head)))
    }
}

/** 按需要算声音。拖动时来回经过同一档，留着最近的一份就够 */
internal class FitLoops(private val beside: (size: Double) -> FloatArray?) {
    private var last: Pair<FitSound, TuningLoop>? = null

    fun of(sound: FitSound): TuningLoop {
        last?.let { (known, loop) -> if (known == sound) return loop }
        val left = beside(sound.size) ?: throw IOException("no sound to fit with")
        val loop = TuningLoop(if (sound.onLeft) left else FloatArray(left.size) { left[it xor 1] }, spatial = false)
        last = sound to loop
        return loop
    }
}
