package moe.ouom.neriplayer.data.model.playback.karaoke

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

const val KARAOKE_LEVEL_MIN = 0f
const val KARAOKE_LEVEL_MAX = 1.5f
const val KARAOKE_LEVEL_UNITY = 1f
const val KARAOKE_THREADS_MIN = 1
const val KARAOKE_THREADS_MAX = 8
const val KARAOKE_OVERLAP_PERCENT_MIN = 6
const val KARAOKE_OVERLAP_PERCENT_MAX = 50
const val KARAOKE_LOOKAHEAD_SECONDS_MIN = 10
const val KARAOKE_LOOKAHEAD_SECONDS_MAX = 40
const val KARAOKE_CPU_BUDGET_PERCENT_MIN = 20
const val KARAOKE_CPU_BUDGET_PERCENT_MAX = 100
private const val MAX_MODEL_ID_LENGTH = 64

/** 占用档位：自动档按机型推荐，自定义档使用 [KaraokeSettings.customTuning] */
@Serializable
enum class KaraokePerformanceMode { AUTO, EFFICIENT, BALANCED, QUALITY, CUSTOM }

/**
 * 用哪个处理器做分离；自动档在装好 NPU 版之后使用 NPU，用不了时改用 CPU
 * GPU 还没有在足够多的手机上核对过，只在用户自己选了之后才用
 */
@Serializable
enum class KaraokeCompute { AUTO, NPU, GPU, CPU }

/** 处理器以外能算人声分离的芯片，两种用同一份权重 */
enum class KaraokeAccelerator { NPU, GPU }

/** 可调的资源占用参数；每一项都直接对应一种开销 */
@Serializable
data class KaraokeTuning(
    /** 推理线程数，决定同时占用几个核心 */
    val threads: Int = 2,
    /** 相邻窗口的重叠比例，越高接缝越平滑，计算量也越大 */
    val overlapPercent: Int = 12,
    /** 最多提前处理多少秒，越长越抗卡顿，占用内存也越多 */
    val lookaheadSeconds: Int = 15,
    /** 推理线程的工作时间占比上限，100 表示不限制 */
    val cpuBudgetPercent: Int = 100
) {
    fun normalized(): KaraokeTuning = copy(
        threads = threads.coerceIn(KARAOKE_THREADS_MIN, KARAOKE_THREADS_MAX),
        overlapPercent = overlapPercent.coerceIn(KARAOKE_OVERLAP_PERCENT_MIN, KARAOKE_OVERLAP_PERCENT_MAX),
        lookaheadSeconds = lookaheadSeconds.coerceIn(KARAOKE_LOOKAHEAD_SECONDS_MIN, KARAOKE_LOOKAHEAD_SECONDS_MAX),
        cpuBudgetPercent = cpuBudgetPercent.coerceIn(KARAOKE_CPU_BUDGET_PERCENT_MIN, KARAOKE_CPU_BUDGET_PERCENT_MAX)
    )
}

/**
 * 会长期保存的卡拉 OK 偏好
 * 开关本身不在这里：它只在本次运行期间有效，避免下次打开应用时人声莫名消失
 */
@Serializable
data class KaraokeSettings(
    val vocalLevel: Float = KARAOKE_LEVEL_MIN,
    val accompanimentLevel: Float = KARAOKE_LEVEL_UNITY,
    val performanceMode: KaraokePerformanceMode = KaraokePerformanceMode.AUTO,
    val customTuning: KaraokeTuning = KaraokeTuning(),
    val compute: KaraokeCompute = KaraokeCompute.AUTO,
    /** 空字符串表示跟随机型推荐 */
    val preferredModelId: String = "",
    /** 把算好的人声存在缓存目录，重播同一首歌时不再计算 */
    val reuseResults: Boolean = true,
    /** 已经知道长按按钮可以打开面板，不再提示 */
    val panelHintSeen: Boolean = false
) {
    fun normalized(): KaraokeSettings = copy(
        vocalLevel = vocalLevel.normalizedLevel(KARAOKE_LEVEL_MIN),
        accompanimentLevel = accompanimentLevel.normalizedLevel(KARAOKE_LEVEL_UNITY),
        customTuning = customTuning.normalized(),
        preferredModelId = preferredModelId.trim().take(MAX_MODEL_ID_LENGTH)
    )

    /** 两路都是原始响度时输出与原曲完全相同，不需要分离 */
    val isOriginalMix: Boolean
        get() = vocalLevel == KARAOKE_LEVEL_UNITY && accompanimentLevel == KARAOKE_LEVEL_UNITY

    private fun Float.normalizedLevel(fallback: Float): Float =
        if (isNaN()) fallback else coerceIn(KARAOKE_LEVEL_MIN, KARAOKE_LEVEL_MAX)
}

/** 常用的混音预设 */
enum class KaraokeMixPreset(val vocalLevel: Float, val accompanimentLevel: Float) {
    /** 只留伴奏 */
    ACCOMPANIMENT(0f, 1f),
    /** 保留一点人声用来跟唱 */
    GUIDE_VOCAL(0.3f, 1f),
    /** 只留人声 */
    VOCALS_ONLY(1f, 0f);

    fun matches(settings: KaraokeSettings): Boolean =
        settings.vocalLevel == vocalLevel && settings.accompanimentLevel == accompanimentLevel

    fun applyTo(settings: KaraokeSettings): KaraokeSettings =
        settings.copy(vocalLevel = vocalLevel, accompanimentLevel = accompanimentLevel)
}

object KaraokeSettingsCodec {
    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        coerceInputValues = true
        encodeDefaults = true
    }

    fun encode(settings: KaraokeSettings): String =
        json.encodeToString(KaraokeSettings.serializer(), settings.normalized())

    /** 读不出来时回到默认值，损坏的存档不应该让功能不可用 */
    fun decode(raw: String?): KaraokeSettings {
        if (raw.isNullOrBlank()) return KaraokeSettings()
        return try {
            json.decodeFromString(KaraokeSettings.serializer(), raw).normalized()
        } catch (_: SerializationException) {
            KaraokeSettings()
        } catch (_: IllegalArgumentException) {
            KaraokeSettings()
        }
    }
}
