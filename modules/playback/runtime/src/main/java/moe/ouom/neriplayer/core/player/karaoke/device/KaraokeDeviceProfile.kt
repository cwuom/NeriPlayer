package moe.ouom.neriplayer.core.player.karaoke.device

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Process
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeRuntimeCatalog
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeDeviceAdvice
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeModelTier
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeTuning
import java.io.File
import java.io.IOException

private const val BYTES_PER_MB = 1024L * 1024L
private const val MIN_MEMORY_MB = 2_800
// 尚未读取清单时，沿用 nvs-p-v1 声明的运行内存
private const val REFERENCE_ULTRA_MB = 290
private const val ULTRA_KHZ = 3_200_000
private const val FLAGSHIP_KHZ = 3_000_000
private const val UPPER_MID_KHZ = 2_600_000
private const val BIG_CORE_RATIO = 0.8
private const val MAX_RECOMMENDED_THREADS = 4

/** 模型占用超过总内存的这个比例时，其他应用容易被系统清理 */
private const val MODEL_MEMORY_SHARE = 20
/** 载入时的瞬时占用比稳定后更高，再给播放和界面留一些余量 */
private const val LOAD_HEADROOM = 1.3
private const val RESERVED_MEMORY_MB = 150

/** 决定推荐配置所需的硬件信息 */
internal data class KaraokeDeviceProfile(
    /** 每个核心的最高频率，单位 kHz；读不到时为空 */
    val coreMaxKhz: List<Int>,
    val processors: Int,
    val totalMemoryMb: Int,
    val chipset: String,
    /** 有运行库可用的 ABI；null 表示这台设备跑不了 */
    val abi: String?,
    /** CPU 带矩阵运算单元（Arm SME），运行库会自动用上 */
    val matrixUnit: Boolean = false
)

internal fun readKaraokeDeviceProfile(context: Context): KaraokeDeviceProfile {
    val processors = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
    val memory = memoryInfo(context)
    val chipset = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Build.SOC_MODEL else Build.HARDWARE
    return KaraokeDeviceProfile(
        coreMaxKhz = (0 until processors).mapNotNull(::readCoreMaxKhz),
        processors = processors,
        totalMemoryMb = ((memory?.totalMem ?: 0L) / BYTES_PER_MB).toInt(),
        chipset = chipset.orEmpty(),
        abi = KaraokeRuntimeCatalog.selectAbi(Build.SUPPORTED_ABIS.toList(), Process.is64Bit()),
        matrixUnit = hasMatrixUnit(cpuInfo)
    )
}

/** 工作线程可能在核心间迁移，不能用单个核心的扩展代表整机 */
internal fun hasMatrixUnit(cpuInfo: String): Boolean = allCoresSupport(cpuInfo) { "sme" in it }

internal fun allCoresSupport(cpuInfo: String, supports: (List<String>) -> Boolean): Boolean {
    var found = false
    for (line in cpuInfo.lineSequence()) {
        if (line.substringBefore(':').trim() != "Features") continue
        if (!supports(line.substringAfter(':').split(' ', '\t'))) return false
        found = true
    }
    return found
}

internal val cpuInfo: String by lazy(::readCpuInfo)

private fun readCpuInfo(): String = try {
    File("/proc/cpuinfo").readText()
} catch (_: IOException) {
    ""
} catch (_: SecurityException) {
    ""
}

private fun memoryInfo(context: Context): ActivityManager.MemoryInfo? = deviceSignal("memory") {
    val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
    manager?.let { ActivityManager.MemoryInfo().also(it::getMemoryInfo) }
}

/** 系统开始清理后台应用之前，还能再用多少内存 */
internal fun readFreeMemoryMb(context: Context): Int {
    val memory = memoryInfo(context) ?: return 0
    if (memory.lowMemory || memory.availMem <= memory.threshold) return 0
    return ((memory.availMem - memory.threshold) / BYTES_PER_MB).toInt()
}

/** 现在载入这个模型会不会让系统内存吃紧；模型没写明占用时不限制 */
internal fun hasRoomForModel(modelMb: Int, freeMb: Int): Boolean =
    modelMb <= 0 || freeMb >= peakMemoryMb(modelMb)

private fun peakMemoryMb(modelMb: Int): Double = modelMb * LOAD_HEADROOM + RESERVED_MEMORY_MB

/** 默认推荐按载入峰值留余量，真正载入时还会单独检查当时的可用内存 */
internal fun KaraokeDeviceProfile.recommendedTier(ultraMemoryMb: Int = 0): KaraokeModelTier {
    val workingSet = ultraMemoryMb.takeIf { it > 0 } ?: REFERENCE_ULTRA_MB
    val fastEnough = matrixUnit && (coreMaxKhz.maxOrNull() ?: 0) >= ULTRA_KHZ
    val fits = peakMemoryMb(workingSet) <= totalMemoryMb.toDouble() / MODEL_MEMORY_SHARE
    return if (fastEnough && fits) KaraokeModelTier.ULTRA else KaraokeModelTier.STANDARD
}

/** 按总内存看，这台设备适不适合长期使用这个模型 */
internal fun modelFitsDevice(modelMb: Int, totalMemoryMb: Int): Boolean =
    modelMb <= 0 || modelMb <= totalMemoryMb / MODEL_MEMORY_SHARE

private fun readCoreMaxKhz(core: Int): Int? = try {
    File("/sys/devices/system/cpu/cpu$core/cpufreq/cpuinfo_max_freq").readText().trim().toIntOrNull()
} catch (_: IOException) {
    null
} catch (_: SecurityException) {
    null
}

/**
 * 按机型给出三档配置
 *
 * 每个窗口的计算量是固定的，所以重叠比例直接决定耗电，线程数决定同时占几个核心，
 * 占用上限把计算摊开来降低发热。实测重叠 6% 和 12% 的人声 SDR 只差 0.02 dB，25% 以上不再提高，
 * 所以日常档位都用最低重叠，高质量档也只到 25%
 * 有矩阵运算单元的旗舰芯片只用一个线程：同样的音频比两个线程少耗约 16% 的电，速度仍有余量
 * 没有的话，极致模型在同一个核心上的耗时是原来的 1.6 到 2.2 倍，一个线程跟不上，默认也不推荐它
 * 省电和均衡的重叠比例相同，切换时窗口位置不变，存下的结果可以接着用
 */
internal fun adviseKaraoke(profile: KaraokeDeviceProfile): KaraokeDeviceAdvice {
    val top = profile.coreMaxKhz.maxOrNull() ?: 0
    val bigCores = if (top > 0) {
        profile.coreMaxKhz.count { it >= top * BIG_CORE_RATIO }
    } else {
        // 读不到频率时按一半是性能核心估计
        profile.processors / 2
    }.coerceAtLeast(1)
    val maxThreads = minOf(bigCores, MAX_RECOMMENDED_THREADS, profile.processors.coerceAtLeast(1))
    val many = maxThreads
    val two = minOf(2, maxThreads)
    val (efficient, balanced, quality) = when {
        profile.matrixUnit && top >= FLAGSHIP_KHZ -> Triple(
            KaraokeTuning(threads = 1, overlapPercent = 6, lookaheadSeconds = 12, cpuBudgetPercent = 50),
            KaraokeTuning(threads = 1, overlapPercent = 6, lookaheadSeconds = 15, cpuBudgetPercent = 70),
            KaraokeTuning(threads = two, overlapPercent = 25, lookaheadSeconds = 15, cpuBudgetPercent = 100)
        )
        top >= UPPER_MID_KHZ -> Triple(
            KaraokeTuning(threads = two, overlapPercent = 6, lookaheadSeconds = 20, cpuBudgetPercent = 70),
            KaraokeTuning(threads = two, overlapPercent = 6, lookaheadSeconds = 15, cpuBudgetPercent = 100),
            KaraokeTuning(threads = many, overlapPercent = 25, lookaheadSeconds = 15, cpuBudgetPercent = 100)
        )
        else -> Triple(
            KaraokeTuning(threads = two, overlapPercent = 6, lookaheadSeconds = 20, cpuBudgetPercent = 100),
            // 频率未知时从少量线程开始，只有实测跟不上才逐步增加
            KaraokeTuning(threads = if (top > 0) many else two, overlapPercent = 6, lookaheadSeconds = 20, cpuBudgetPercent = 100),
            KaraokeTuning(threads = many, overlapPercent = 25, lookaheadSeconds = 20, cpuBudgetPercent = 100)
        )
    }
    return KaraokeDeviceAdvice(
        supported = profile.abi != null && profile.totalMemoryMb >= MIN_MEMORY_MB,
        recommendedTier = profile.recommendedTier(),
        efficient = efficient,
        balanced = balanced,
        quality = quality,
        maxThreads = maxThreads,
        totalMemoryMb = profile.totalMemoryMb,
        chipset = profile.chipset
    )
}
