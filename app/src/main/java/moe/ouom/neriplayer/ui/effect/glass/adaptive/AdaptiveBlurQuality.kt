package moe.ouom.neriplayer.ui.effect.glass.adaptive

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import androidx.annotation.VisibleForTesting
import androidx.annotation.WorkerThread
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.settings.appearance.AdvancedBlurQuality
import moe.ouom.neriplayer.data.settings.appearance.AdvancedBlurQualityPreference

private const val TAG = "AdaptiveBlur"

/** 和画质有关的设置与设备状态 */
internal data class BlurConditions(
    /** 设置里的画质，没选过时是设备默认 */
    val storedQuality: AdvancedBlurQuality,
    /** 设置还没读完时为空 */
    val chosenByUser: Boolean?,
    val lens: Boolean,
    val enhanced: Boolean,
    val powerPressure: Boolean
) {
    /** 透镜只能画在整屏模糊上，换成更省的画质它就没了，所以开着透镜时不换 */
    val adaptable: Boolean
        get() = chosenByUser != true && !lens && storedQuality == AdvancedBlurQuality.Default

    /** 省电和过热时系统压着 GPU 频率，量出来的不是平时的样子 */
    val measurable: Boolean
        get() = adaptable && chosenByUser == false && !powerPressure
}

/** 要量到什么程度才算数 */
internal data class BlurLoad(
    val maxRefreshRateHz: Float,
    /** 开着高级模糊时，要模糊的地方多得多 */
    val enhanced: Boolean
)

/** 实测的结论；[provenHz] 为 0 表示 [quality] 还没有确认跟得上 */
internal data class MeasuredBlur(
    val quality: AdvancedBlurQuality = AdvancedBlurQuality.Default,
    val provenHz: Float = 0f,
    val provenEnhanced: Boolean = false
) {
    fun provenHzFor(load: BlurLoad): Float = if (provenEnhanced || !load.enhanced) provenHz else 0f
}

/** 只描述这台设备，不进同步和配置导出 */
internal class MeasuredBlurStore(context: Context, systemBuild: String = Build.VERSION.INCREMENTAL) {
    // 这一份和进程一样久，不能带着界面的 Context
    private val application = context.applicationContext

    // 光是打开也要访问磁盘，等真的要读写时再打开
    private val preferences by lazy { openPreferences(application) }
    private val basis = "$MEASURING_RULES/$systemBuild"

    /** 要等磁盘，不能在主线程调 */
    @WorkerThread
    fun load(): MeasuredBlur {
        // 系统升级可能换了显卡驱动，判断办法改过以后旧结论也不作数，都重新量
        if (preferences.getString(KEY_BASIS, null) != basis) return MeasuredBlur()
        return MeasuredBlur(
            quality = AdvancedBlurQualityPreference.fromStorage(preferences.getString(KEY_QUALITY, null).orEmpty()),
            provenHz = preferences.getFloat(KEY_PROVEN_HZ, 0f),
            provenEnhanced = preferences.getBoolean(KEY_PROVEN_ENHANCED, false)
        )
    }

    fun save(measured: MeasuredBlur) = preferences.edit {
        putString(KEY_BASIS, basis)
        putString(KEY_QUALITY, measured.quality.storageValue)
        putFloat(KEY_PROVEN_HZ, measured.provenHz)
        putBoolean(KEY_PROVEN_ENHANCED, measured.provenEnhanced)
    }

    companion object {
        /** 判断办法或各档画质的开销变了就加一 */
        private const val MEASURING_RULES = 2
        private const val KEY_BASIS = "basis"
        private const val KEY_QUALITY = "quality"
        private const val KEY_PROVEN_HZ = "proven_hz"
        private const val KEY_PROVEN_ENHANCED = "proven_enhanced"

        @VisibleForTesting
        fun openPreferences(context: Context): SharedPreferences =
            context.applicationContext.getSharedPreferences("adaptive_blur", Context.MODE_PRIVATE)
    }
}

/**
 * 没选过模糊画质时，按这台机器实测的速度决定用哪一档
 *
 * 一次只降一档，降了再量；不会自己升回去。只在主线程用
 */
@Stable
internal class AdaptiveBlurQuality(private val store: MeasuredBlurStore, private val saved: Deferred<MeasuredBlur>) {
    /** 上次的结论读好了没有；首帧时还没读好就先按设备默认来，不让主线程等磁盘 */
    private var restored = saved.isCompleted

    @OptIn(ExperimentalCoroutinesApi::class)
    private var measured = if (restored) saved.getCompleted() else MeasuredBlur()
    private var judge: GpuFrameJudge? = null
    private var judgedLoad: BlurLoad? = null
    private var gpuTimeReported = true

    /** 正在用的画质；量出更合适的也先不动，等界面看不见了再换 */
    private var inUse by mutableStateOf(measured.quality)

    /** 等上次的结论读好；首帧没赶上的话画面已经出来了，还是等界面看不见了再换 */
    suspend fun awaitRestored() {
        val result = saved.await()
        if (restored) return
        measured = result
        restored = true
    }

    fun qualityFor(conditions: BlurConditions): AdvancedBlurQuality =
        if (conditions.adaptable) inUse else conditions.storedQuality

    /**
     * 模糊露在外面时一直量下去
     *
     * 放着歌不动时屏幕会降到 60 Hz，或者只有播放条在动，看多久也说明不了什么，[measure] 就先停下。
     * 等 [nextScroll] 等到界面又滚起来，而且刷新率高过已经确认的，再接着看
     */
    suspend fun keepMeasuring(
        load: BlurLoad,
        nextScroll: suspend (provenHz: Float) -> Unit,
        watch: suspend (GpuFrameJudge) -> GpuVerdict
    ) {
        measure(load, watch)
        while (needsMeasuring(load)) {
            nextScroll(measured.provenHzFor(load))
            measure(load, watch)
        }
    }

    /** 量到有结论，或者没有东西可看为止；[watch] 把看到的每一帧交给判断器 */
    suspend fun measure(load: BlurLoad, watch: suspend (GpuFrameJudge) -> GpuVerdict) {
        while (needsMeasuring(load)) {
            when (val verdict = watch(judgeFor(load))) {
                GpuVerdict.TooSlow -> record(MeasuredBlur(inUse.cheaper() ?: return))
                is GpuVerdict.FastEnough -> record(MeasuredBlur(inUse, verdict.refreshRateHz, load.enhanced))
                GpuVerdict.Unknown -> return
                GpuVerdict.NotReported -> gpuTimeReported = false
            }
        }
    }

    /** 界面已经看不见，这时换画质没人看得出来 */
    fun switchWhileHidden() {
        if (inUse == measured.quality) return
        NPLogger.i(TAG, "Blur quality switched: $inUse -> ${measured.quality}")
        inUse = measured.quality
    }

    /** 用户自己选了画质，量过的就不再需要 */
    fun forget() {
        if (measured == MeasuredBlur()) return
        record(MeasuredBlur())
        inUse = measured.quality
    }

    private fun needsMeasuring(load: BlurLoad): Boolean =
        gpuTimeReported && inUse == measured.quality && inUse.cheaper() != null &&
            measured.provenHzFor(load) < load.maxRefreshRateHz - SAME_RATE_TOLERANCE_HZ

    /** 量到一半被播放页盖住或退到后台，回来接着量 */
    private fun judgeFor(load: BlurLoad): GpuFrameJudge {
        judge?.takeIf { judgedLoad == load }?.let { return it }
        judgedLoad = load
        return GpuFrameJudge(measured.provenHzFor(load)).also { judge = it }
    }

    private fun record(result: MeasuredBlur) {
        NPLogger.i(TAG, "Measured blur: using=$inUse, result=$result")
        measured = result
        judge = null
        store.save(result)
    }

    companion object {
        @Volatile
        private var preloaded: Deferred<MeasuredBlur>? = null

        @Volatile
        private var instance: AdaptiveBlurQuality? = null

        /** 首帧就要知道用哪档模糊，应用一启动就先读起来 */
        fun preload(context: Context): Deferred<MeasuredBlur> =
            preloaded ?: loadMeasuredBlur(context).also { preloaded = it }

        /** 界面重建时接着用同一份，否则重建也会让画质当着用户的面变 */
        fun shared(context: Context): AdaptiveBlurQuality = instance ?: synchronized(this) {
            instance ?: AdaptiveBlurQuality(MeasuredBlurStore(context), preload(context)).also { instance = it }
        }
    }
}

private val loadingScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

/** 在后台读上次的结论。整屏模糊从安卓 13 开始才有，更早的系统不用量，什么也不去碰 */
internal fun loadMeasuredBlur(context: Context): Deferred<MeasuredBlur> =
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
        CompletableDeferred(MeasuredBlur())
    } else {
        loadingScope.async { runCatching { MeasuredBlurStore(context).load() }.getOrDefault(MeasuredBlur()) }
    }

private fun AdvancedBlurQuality.cheaper(): AdvancedBlurQuality? = when (this) {
    AdvancedBlurQuality.Default -> AdvancedBlurQuality.Low
    AdvancedBlurQuality.Low -> AdvancedBlurQuality.UltraLow
    // 高画质只能是用户自己选的，最省的一档没有更省的了
    AdvancedBlurQuality.High, AdvancedBlurQuality.UltraLow -> null
}
