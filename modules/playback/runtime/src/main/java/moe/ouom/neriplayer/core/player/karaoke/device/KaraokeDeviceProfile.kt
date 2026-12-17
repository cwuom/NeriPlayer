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
private const val HIGH_TIER_MEMORY_MB = 10_500
private const val HIGH_TIER_KHZ = 3_200_000
private const val FLAGSHIP_KHZ = 3_000_000
private const val UPPER_MID_KHZ = 2_600_000
private const val BIG_CORE_RATIO = 0.8
private const val MAX_RECOMMENDED_THREADS = 4

/** 决定推荐配置所需的硬件信息 */
internal data class KaraokeDeviceProfile(
    /** 每个核心的最高频率，单位 kHz；读不到时为空 */
    val coreMaxKhz: List<Int>,
    val processors: Int,
    val totalMemoryMb: Int,
    val chipset: String,
    /** 有运行库可用的 ABI；null 表示这台设备跑不了 */
    val abi: String?
)

internal fun readKaraokeDeviceProfile(context: Context): KaraokeDeviceProfile {
    val processors = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
    val memory = ActivityManager.MemoryInfo()
    (context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)?.getMemoryInfo(memory)
    val chipset = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Build.SOC_MODEL else Build.HARDWARE
    return KaraokeDeviceProfile(
        coreMaxKhz = (0 until processors).mapNotNull(::readCoreMaxKhz),
        processors = processors,
        totalMemoryMb = (memory.totalMem / BYTES_PER_MB).toInt(),
        chipset = chipset.orEmpty(),
        abi = KaraokeRuntimeCatalog.selectAbi(Build.SUPPORTED_ABIS.toList(), Process.is64Bit())
    )
}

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
 * 占用上限把计算摊开来降低发热。实测重叠 50% 比 12% 多算七成多，人声 SDR 只高 0.02 dB，
 * 所以日常档位都用低重叠，只有高质量档才把余量花在这里
 */
internal fun adviseKaraoke(profile: KaraokeDeviceProfile): KaraokeDeviceAdvice {
    val top = profile.coreMaxKhz.maxOrNull() ?: 0
    val bigCores = if (top > 0) {
        profile.coreMaxKhz.count { it >= top * BIG_CORE_RATIO }
    } else {
        // 读不到频率时按一半是性能核心估计
        profile.processors / 2
    }.coerceAtLeast(1)
    val maxThreads = bigCores.coerceAtMost(MAX_RECOMMENDED_THREADS)
    val many = maxThreads
    val two = minOf(2, maxThreads)
    val (efficient, balanced, quality) = when {
        top >= FLAGSHIP_KHZ -> Triple(
            KaraokeTuning(threads = 1, overlapPercent = 6, lookaheadSeconds = 20, cpuBudgetPercent = 50),
            KaraokeTuning(threads = two, overlapPercent = 12, lookaheadSeconds = 15, cpuBudgetPercent = 70),
            KaraokeTuning(threads = many, overlapPercent = 50, lookaheadSeconds = 15, cpuBudgetPercent = 100)
        )
        top >= UPPER_MID_KHZ -> Triple(
            KaraokeTuning(threads = two, overlapPercent = 6, lookaheadSeconds = 20, cpuBudgetPercent = 70),
            KaraokeTuning(threads = two, overlapPercent = 12, lookaheadSeconds = 15, cpuBudgetPercent = 100),
            KaraokeTuning(threads = many, overlapPercent = 50, lookaheadSeconds = 15, cpuBudgetPercent = 100)
        )
        else -> Triple(
            KaraokeTuning(threads = two, overlapPercent = 6, lookaheadSeconds = 20, cpuBudgetPercent = 100),
            KaraokeTuning(threads = many, overlapPercent = 12, lookaheadSeconds = 20, cpuBudgetPercent = 100),
            KaraokeTuning(threads = many, overlapPercent = 25, lookaheadSeconds = 20, cpuBudgetPercent = 100)
        )
    }
    val highTier = top >= HIGH_TIER_KHZ && profile.totalMemoryMb >= HIGH_TIER_MEMORY_MB
    return KaraokeDeviceAdvice(
        supported = profile.abi != null && profile.totalMemoryMb >= MIN_MEMORY_MB,
        recommendedTier = if (highTier) KaraokeModelTier.HIGH else KaraokeModelTier.STANDARD,
        efficient = efficient,
        balanced = balanced,
        quality = quality,
        maxThreads = maxThreads,
        totalMemoryMb = profile.totalMemoryMb,
        chipset = profile.chipset
    )
}
