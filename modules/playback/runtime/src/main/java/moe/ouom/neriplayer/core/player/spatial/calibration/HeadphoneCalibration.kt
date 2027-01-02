package moe.ouom.neriplayer.core.player.spatial.calibration

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.host.PlayerDependencies
import moe.ouom.neriplayer.core.player.spatial.PlayerManagerSpatialPort
import moe.ouom.neriplayer.core.player.spatial.SpatialAudio
import moe.ouom.neriplayer.core.player.spatial.SpatialNativeBridge
import moe.ouom.neriplayer.core.player.spatial.tuning.TuningDeck
import moe.ouom.neriplayer.core.player.spatial.tuning.TuningMixer
import moe.ouom.neriplayer.core.player.spatial.tuning.TuningPair
import moe.ouom.neriplayer.core.player.spatial.tuning.TuningSound
import moe.ouom.neriplayer.core.player.spatial.tuning.TuningTone
import moe.ouom.neriplayer.core.player.spatial.tuning.tunedBy
import moe.ouom.neriplayer.data.model.playback.effects.AudioEffectsOutput
import moe.ouom.neriplayer.data.model.playback.spatial.EarTuning
import moe.ouom.neriplayer.data.model.playback.spatial.HeadphoneProfile
import moe.ouom.neriplayer.data.model.playback.spatial.HeadphoneProfileCodec
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema

/** 现在接着的耳机 */
data class HeadphoneStatus(
    /** 认耳机用的；有线耳机认不出型号，都算同一副 */
    val name: String,
    val profile: HeadphoneProfile?,
    val skipped: Boolean,
    /** 给人看的名字，认不出型号时为空 */
    val title: String? = name,
    /** 自己没校准过时，先用的是哪一副的 */
    val borrowed: HeadphoneProfile? = null
) {
    /** 要不要主动请用户校准；头戴的不问，想校准仍可以自己去设置里点 */
    val asks: Boolean get() = profile == null && !skipped && !isOverEar(name)
}

sealed interface HeadphoneResult {
    data class Done(val profile: HeadphoneProfile) : HeadphoneResult
    data class Failed(val problem: CalibrationProblem) : HeadphoneResult
}

/** 认耳机用的名字；扬声器、电视这些不是耳机，为空 */
internal fun headphonesOn(output: AudioEffectsOutput): String? =
    if (output.route in PlayerManagerSpatialPort.headphones) output.displayName ?: output.route.storageValue else null

/** 导入一份校准文件的结果 */
enum class HeadphoneImport { DONE, UNREADABLE, OTHER_PHONE, NOT_SAVED }

/**
 * 每家手机、每副耳机的空间音频会把音色改成不同的样子。用麦克风量一次，播放时按量出来的补回去
 *
 * 由应用渲染时本来就知道音色会变成什么样，不用校准
 */
object HeadphoneCalibration {
    private const val TAG = "HeadphoneCalibration"
    private const val DIRECTORY = "headphones"

    private val context: Context get() = PlayerDependencies.applicationContext
    private val store by lazy { HeadphoneProfileStore(File(context.noBackupFilesDir, DIRECTORY), Build.MODEL) }

    /** 这台手机能不能校准：要有系统的空间音频和麦克风 */
    fun supported(): Boolean = SpatialAudio.systemSupported() && context.packageManager.hasSystemFeature(PackageManager.FEATURE_MICROPHONE)

    /** 现在接着的耳机，没有时为空。调整记在它名下，由谁来渲染都一样 */
    val connected: Flow<HeadphoneStatus?> by lazy {
        combine(PlayerManager.audioEffectsOutputFlow, store.known) { output, known ->
            headphonesOn(output)?.let { HeadphoneStatus(it, known.profiles[it], it in known.skipped, output.displayName, known.borrowedFor(it)) }
        }.distinctUntilChanged().flowOn(Dispatchers.IO)
    }

    /** 现在接着能用系统空间音频的耳机，没有时为空 */
    val headphones: Flow<HeadphoneStatus?> by lazy {
        combine(connected, SpatialAudio.playable) { now, playable -> now.takeIf { playable } }.distinctUntilChanged()
    }

    /** 校准过的每一副，最近量的在前面。和现在接着哪副没有关系 */
    val saved: Flow<List<HeadphoneProfile>> by lazy { store.known.map { it.newestFirst }.distinctUntilChanged() }

    /** 该提示校准的耳机：空间音频开着、交给系统渲染，这副也还要问 */
    val waiting: Flow<HeadphoneStatus?> by lazy {
        val settings = PlayerDependencies.repositories.settingsRepo
        val enabled = settings.settingFlow(AutoSettingsSchema.playback.spatialAudioEnabled)
        val inApp = settings.settingFlow(AutoSettingsSchema.playback.spatialAppRenderEnabled)
        combine(enabled, inApp, headphones) { on, app, now -> now?.takeIf { on && !app && it.asks } }.distinctUntilChanged()
    }

    /** 声音正送到哪副耳机，和 [connected] 是同一副 */
    internal fun nameNow(): String? = headphonesOn(PlayerManager.audioEffectsOutputFlow.value)

    /** 正在听没校准时的样子，只在校准页上开着 */
    @Volatile
    var comparing = false

    /** 播放线程经常问；没校准过时为空，同一份结果每次都是同一个 */
    internal fun earsNow(): List<Float>? {
        if (comparing) return null
        val name = nameNow() ?: return null
        return store.known.value.playedOn(name)
    }

    /** 在界面打开之前先从磁盘读好，播放线程就不会碰到磁盘 */
    internal fun warmUp() {
        store.known.value
    }

    fun skip(headphones: String) = PlayerDependencies.launchBackgroundIo { store.skip(headphones) }

    fun remove(headphones: String) = PlayerDependencies.launchBackgroundIo { store.remove(headphones) }

    private val calibrator by lazy { HeadphoneCalibrator(SystemCalibrationDeck(context, Dispatchers.IO), Dispatchers.Default, PlayerTone) }

    /** 校准走到哪了，[calibrate] 一开始就清空 */
    val progress: StateFlow<CalibrationProgress> get() = calibrator.progress

    /** 正放到第几段，小数是这一段放了几成 */
    val position: StateFlow<Float> get() = calibrator.position

    /** 找麦克风时，耳机离它有多近；最近是 1 */
    val near: StateFlow<Float> get() = calibrator.near

    /** 录音的麦克风在手机的哪条边上，动画照着它画 */
    suspend fun microphone(): MicrophonePlace = withContext(Dispatchers.IO) { microphonePlace(context) }

    /** 不到一分钟，不够响或被吵到会久一点；先停掉正在放的歌。要先有录音权限，中途取消就什么都不留 */
    suspend fun calibrate(headphones: String): HeadphoneResult {
        if (PlayerManager.isPlayingFlow.value) PlayerManager.pause()
        return when (val outcome = calibrator.run()) {
            is CalibrationOutcome.Failed -> HeadphoneResult.Failed(outcome.problem)
            is CalibrationOutcome.Measured -> keep(HeadphoneProfile(Build.MODEL, headphones, System.currentTimeMillis(), outcome.ears, outcome.checked))
        }.also { NPLogger.i(TAG, "calibration ended: ${(it as? HeadphoneResult.Failed)?.problem ?: "done"}, ${calibrator.describe()}") }
    }

    private val tuningDeck by lazy { TuningDeck(context, Dispatchers.IO) }

    /** 戴着听 [pair] 里的两种和原声，一直放到取消为止；放不出来或者被别的声音打断时才返回 */
    suspend fun listen(profile: HeadphoneProfile, pair: TuningPair, choice: StateFlow<TuningSound>) {
        if (PlayerManager.isPlayingFlow.value) PlayerManager.pause()
        try {
            val loops = withContext(Dispatchers.Default) { TuningTone.loops(profile.ears, pair, PlayerTone::placed) } ?: return
            tuningDeck.play(TuningMixer(loops::getValue), choice)
        } catch (error: IOException) {
            NPLogger.w(TAG, "listening stopped", error)
        }
    }

    /** 记下凭耳朵调的；存不下时为空 */
    suspend fun tune(profile: HeadphoneProfile, tuning: EarTuning): HeadphoneProfile? = withContext(Dispatchers.IO) {
        profile.copy(tuned = tuning).takeIf { usable(it.ears.tunedBy(tuning)) && save(it) }
    }

    private suspend fun keep(profile: HeadphoneProfile): HeadphoneResult = withContext(Dispatchers.IO) {
        when {
            !usable(profile.ears) -> HeadphoneResult.Failed(CalibrationProblem.MOVED)
            save(profile) -> HeadphoneResult.Done(profile)
            else -> HeadphoneResult.Failed(CalibrationProblem.NOT_SAVED)
        }
    }

    private fun save(profile: HeadphoneProfile): Boolean = try {
        store.save(profile)
        true
    } catch (error: IOException) {
        NPLogger.w(TAG, "headphone profile is not saved", error)
        false
    }

    fun encode(profile: HeadphoneProfile): String = HeadphoneProfileCodec.encode(profile)

    /** 文件是用户自己选的，内容当作不可信的来核对 */
    suspend fun import(text: String): HeadphoneImport = withContext(Dispatchers.IO) {
        val profile = HeadphoneProfileCodec.decode(text)?.takeIf { usable(it.ears.tunedBy(it.tuned)) }
        when {
            profile == null -> HeadphoneImport.UNREADABLE
            profile.phone != Build.MODEL -> HeadphoneImport.OTHER_PHONE
            save(profile) -> HeadphoneImport.DONE
            else -> HeadphoneImport.NOT_SAVED
        }
    }

    private fun usable(ears: List<Float>): Boolean = SpatialNativeBridge.available && SpatialNativeBridge.nativeEarsUsable(ears.toFloatArray())
}
