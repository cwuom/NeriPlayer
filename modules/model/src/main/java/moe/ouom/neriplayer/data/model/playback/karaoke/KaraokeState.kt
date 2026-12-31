package moe.ouom.neriplayer.data.model.playback.karaoke

import kotlin.math.roundToInt

/** 模型档位，数值越大效果越好、计算量越大 */
enum class KaraokeModelTier(val storageValue: String) {
    STANDARD("standard"),
    ULTRA("ultra");

    companion object {
        fun fromStorage(value: String?): KaraokeModelTier? = entries.firstOrNull { it.storageValue == value }
    }
}

/** 发布清单里的一个模型 */
data class KaraokeModelInfo(
    val id: String,
    val tier: KaraokeModelTier,
    /** 装了时是这个档位实际占用的空间，没装时是将要下载的大小 */
    val sizeBytes: Long,
    /** 这个档位装着任意一版，包括还没换掉的旧版 */
    val installed: Boolean,
    /** 一秒音频的计算量，单位十亿次乘加，用来估算不同机型上的速度 */
    val gigaMacsPerSecond: Float,
    /** 运行时额外占用的内存，0 表示未知 */
    val memoryMb: Int = 0,
    /** 按这台设备的总内存看，是否放得下 */
    val fitsMemory: Boolean = true,
    /** 还没装时，按这台设备和选中的处理器会下载哪一版；null 是 CPU 版 */
    val downloadsFor: KaraokeAccelerator? = null
)

/** 没有使用选中的模型、暂时换成较轻模型的原因 */
enum class KaraokeFallback {
    BATTERY_SAVER,
    /** 设备发热，降温后换回 */
    WARM,
    /** 这台设备跟不上选中的模型 */
    TOO_SLOW,
    LOW_MEMORY
}

enum class KaraokeDownloadStage { RUNTIME, MODEL }

sealed interface KaraokeInstallState {
    /** 还没有取得发布清单，不知道有哪些模型 */
    data object Unknown : KaraokeInstallState
    data object NotInstalled : KaraokeInstallState
    data class Downloading(
        val stage: KaraokeDownloadStage,
        val downloadedBytes: Long,
        val totalBytes: Long
    ) : KaraokeInstallState {
        val fraction: Float
            get() = if (totalBytes <= 0L) 0f else (downloadedBytes.toDouble() / totalBytes).toFloat().coerceIn(0f, 1f)
    }
    /** 正在读取和校验用户选中的文件 */
    data object Importing : KaraokeInstallState
    data object Installed : KaraokeInstallState
    data class Failed(val reason: KaraokeInstallFailure) : KaraokeInstallState

    /** 正在下载或导入，期间不能换选或删除模型 */
    val busy: Boolean get() = this is Downloading || this == Importing
}

enum class KaraokeInstallFailure {
    /** 连不上发布地址 */
    NETWORK,
    /** 发布地址上还没有文件 */
    NOT_PUBLISHED,
    /** 下载到的文件与清单不一致 */
    CORRUPTED,
    /** 清单需要更新的应用版本才能使用 */
    APP_TOO_OLD,
    /** 存储空间不足或写入失败 */
    STORAGE,
    /** 选中的文件不是可用的模型或运行库 */
    UNRECOGNIZED_FILE,
    /** 选中的文件是对的，但还缺几个才能用 */
    INCOMPLETE_FILES
}

enum class KaraokeEngineStatus {
    /** 没有开启 */
    OFF,
    /** 已开启，正在载入模型或处理第一段音频 */
    PREPARING,
    /** 正在按设定的混音输出 */
    ACTIVE,
    /** 处理速度暂时跟不上，先输出原声 */
    CATCHING_UP,
    /** 当前无法工作，原因见 [KaraokeRuntimeStats.blocker] */
    BLOCKED
}

enum class KaraokeBlocker {
    NOT_INSTALLED,
    UNSUPPORTED_DEVICE,
    /** 当前音频的采样率或声道数不受支持 */
    UNSUPPORTED_FORMAT,
    /** 模型或运行库载入失败 */
    LOAD_FAILED,
    /** 可用内存放不下模型，也没有更轻的模型可换 */
    LOW_MEMORY,
    /** 设备过热，系统要求降低负载 */
    THERMAL
}

data class KaraokeRuntimeStats(
    val status: KaraokeEngineStatus = KaraokeEngineStatus.OFF,
    val blocker: KaraokeBlocker? = null,
    /** 处理速度相对实时的倍数，0 表示还没有测到 */
    val speedFactor: Float = 0f,
    /** 已经处理好、还没播放的音频时长 */
    val bufferedSeconds: Float = 0f,
    val activeModelId: String = "",
    val threads: Int = 0,
    /** 最近一段直接用了以前保存的结果，没有重新计算 */
    val reused: Boolean = false,
    /** 最近一段是用哪个加速处理器算的，null 是 CPU */
    val accelerator: KaraokeAccelerator? = null,
    /** 载入的模型大约占用的内存，0 表示未知或没有载入 */
    val memoryMb: Int = 0
) {
    /** 连续播放时，做分离的处理器有多少时间在工作；0 表示还没有测到 */
    val busyPercent: Int
        get() = if (speedFactor <= 0f) 0 else (100f / speedFactor).roundToInt().coerceIn(1, 100)
}

/** 用不了加速处理器、已经改用 CPU 的原因 */
enum class KaraokeAcceleratorIssue {
    /** 启动或计算失败 */
    FAILED,
    LOW_MEMORY
}

/** 现在的设置对应的那个加速处理器 */
data class KaraokeAcceleratorState(
    val accelerator: KaraokeAccelerator = KaraokeAccelerator.NPU,
    /** 还在试验，自动档不用它，只在选了它时才用 */
    val trial: Boolean = false,
    /** 选中的模型能用它算 */
    val offered: Boolean = false,
    val install: KaraokeInstallState = KaraokeInstallState.NotInstalled,
    /** 装好它需要的文件还要下载的字节数 */
    val pendingBytes: Long = 0L,
    /** 现在的决定是用它计算 */
    val active: Boolean = false,
    val issue: KaraokeAcceleratorIssue? = null
)

/** 按机型给出的建议 */
data class KaraokeDeviceAdvice(
    val supported: Boolean,
    val recommendedTier: KaraokeModelTier,
    val efficient: KaraokeTuning,
    val balanced: KaraokeTuning,
    val quality: KaraokeTuning,
    /** 性能核心数，决定线程数的可选上限 */
    val maxThreads: Int,
    val totalMemoryMb: Int,
    val chipset: String
) {
    fun tuningFor(mode: KaraokePerformanceMode, custom: KaraokeTuning): KaraokeTuning = when (mode) {
        KaraokePerformanceMode.EFFICIENT -> efficient
        KaraokePerformanceMode.AUTO, KaraokePerformanceMode.BALANCED -> balanced
        KaraokePerformanceMode.QUALITY -> quality
        KaraokePerformanceMode.CUSTOM -> custom.normalized().copy(threads = custom.threads.coerceIn(1, maxThreads))
    }
}

/** 界面需要的全部状态 */
data class KaraokeUiState(
    val enabled: Boolean = false,
    val settings: KaraokeSettings = KaraokeSettings(),
    /** 当前选中模型的安装进度；换选另一个模型时，已装好的模型仍可继续使用 */
    val install: KaraokeInstallState = KaraokeInstallState.Unknown,
    val models: List<KaraokeModelInfo> = emptyList(),
    val selectedModelId: String = "",
    /** 正在使用的模型，空字符串表示还没有可用的模型 */
    val activeModelId: String = "",
    /** 正在使用的不是选中的模型时，说明原因 */
    val fallback: KaraokeFallback? = null,
    /** 装好选中的模型还需要下载的字节数，0 表示未知或不需要 */
    val pendingDownloadBytes: Long = 0L,
    val runtime: KaraokeRuntimeStats = KaraokeRuntimeStats(),
    val advice: KaraokeDeviceAdvice? = null,
    /** 这台设备能选的计算方式；只能用 CPU 时为空，不显示切换 */
    val computeChoices: List<KaraokeCompute> = emptyList(),
    val accelerated: KaraokeAcceleratorState = KaraokeAcceleratorState(),
    val appliedTuning: KaraokeTuning = KaraokeTuning()
) {
    val ready: Boolean get() = activeModelId.isNotEmpty()

    /** 现在的决定是用哪个加速处理器，null 是 CPU */
    val activeAccelerator: KaraokeAccelerator? get() = accelerated.accelerator.takeIf { accelerated.active }
}
