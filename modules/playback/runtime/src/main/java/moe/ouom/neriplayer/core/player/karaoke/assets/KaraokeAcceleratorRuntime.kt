package moe.ouom.neriplayer.core.player.karaoke.assets

import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.karaoke.device.KaraokeDeviceProfile
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeAccelerator
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeModelTier
import java.io.File
import java.io.IOException

private const val TAG = "NERI-Karaoke"

/** 连续这么多次没能撑到算完第一段，就不再自动尝试；只有一次时也可能是应用恰好被系统关闭 */
private const val MAX_UNFINISHED_ATTEMPTS = 2

private const val BYTES_PER_MB = 1024f * 1024f

/**
 * 一种加速处理器的运行库，与 [KaraokeRuntimeCatalog] 一样写死每个文件的 SHA-256
 *
 * 两种处理器用同一份权重，差别只在运行库：NPU 的要按架构编译，GPU 的靠手机自带的驱动，只有一份
 */
internal class KaraokeAcceleratorRuntime(
    val accelerator: KaraokeAccelerator,
    /** 版本，也是安装目录的名字；换了内容就要换 */
    val id: String,
    /** 同一版本里针对哪种芯片 */
    val variant: String,
    /** 处理器这边的库排第一个，载入时只载入它，其余由它自己从同一目录取用 */
    val libraries: List<KaraokeRuntimeLibrary>,
    /** 应用自带地址的压缩包；为 null 时使用发布清单里的 */
    val archive: KaraokeRemoteFile? = null,
    /** 自动档会不会用它；还没在真机上核对过的，只在用户自己选了它时才用 */
    val automatic: Boolean = accelerator == KaraokeAccelerator.NPU,
    /** 第一次用时要在手机上现场编译网络的，编译需要多少空间和内存 */
    val setup: KaraokeAcceleratorSetup? = null,
    /** 第一代只会算极致档，入口类名也不同，所以两代能在同一个进程里先后载入 */
    val firstGeneration: Boolean = false,
    /** 以前发布的那一版，已经装着的在新版装好之前接着用 */
    val previous: KaraokeAcceleratorRuntime? = null
) {
    /** 新的排在前面 */
    val versions: List<KaraokeAcceleratorRuntime> get() = listOfNotNull(this, previous)

    /** 各代算出的结果一样，用第一代的名字认，保存过的结果换了新版还能用 */
    val family: String get() = versions.last().id

    fun computes(tier: KaraokeModelTier): Boolean = !firstGeneration || tier == KaraokeModelTier.ULTRA
}

/** 编译要多占的空间和内存，随权重大小变化；编译结果放在运行库的目录里，每份权重、每个系统版本各一个文件夹 */
internal data class KaraokeAcceleratorSetup(val storageRatio: Float, val memoryRatio: Float, val baseMemoryMb: Int) {
    fun storageBytes(weightBytes: Long): Long = (weightBytes * storageRatio).toLong()

    fun memoryMb(weightBytes: Long): Int = baseMemoryMb + (weightBytes * memoryRatio / BYTES_PER_MB).toInt()
}

/** 这台设备能用的加速处理器，每种最多一个 */
internal fun acceleratorRuntimesFor(profile: KaraokeDeviceProfile): List<KaraokeAcceleratorRuntime> =
    listOfNotNull(
        KaraokeNpuCatalog.runtimeFor(profile) ?: KaraokeDimensityCatalog.runtimeFor(profile),
        KaraokeGpuCatalog.runtimeFor(profile)
    )

/** 把加速处理器的运行库载入当前进程，每一版只载入一次 */
internal object KaraokeAcceleratorLoader {
    private val loaded = mutableMapOf<String, File>()
    private val failed = mutableSetOf<String>()

    @Synchronized
    fun ensureLoaded(directory: File, runtime: KaraokeAcceleratorRuntime): Boolean {
        val id = runtime.id
        loaded[id]?.let { return it == directory }
        if (id in failed) return false
        if (!runtimeDirectoryIsTrusted(directory, runtime.libraries)) {
            NPLogger.e(TAG, "$id runtime files missing or changed: $directory")
            return false
        }
        return try {
            System.load(File(directory, runtime.libraries.first().fileName).absolutePath)
            loaded[id] = directory
            true
        } catch (error: LinkageError) {
            failed += id
            NPLogger.e(TAG, "$id runtime load failed", error)
            false
        }
    }
}

/**
 * 厂商驱动出错时可能直接让整个应用退出，没有机会改用 CPU
 * 所以开始用加速处理器之前先记一笔，算完第一段再擦掉；下次启动时这笔还在，就说明上次没能撑过去
 */
internal class KaraokeAcceleratorGuard(private val file: File) {
    val blocked: Boolean get() = attempts() >= MAX_UNFINISHED_ATTEMPTS

    /** 记下新的一次尝试；没能记上时返回 false */
    fun begin(): Boolean = write(attempts() + 1)

    /**
     * 先记一笔再打开加速处理器，返回句柄，0 表示打不开
     * 记不上就不打开，否则驱动让应用退出后没有痕迹，下次启动还会再试
     */
    fun open(start: () -> Long): Long {
        if (!begin()) return 0L
        val handle = start()
        // 好好地返回了错误，应用没有受影响，不用留着这笔记录
        if (handle == 0L) passed()
        return handle
    }

    fun passed() {
        file.delete()
    }

    private fun attempts(): Int = try {
        file.takeIf(File::isFile)?.readText()?.trim()?.toIntOrNull() ?: 0
    } catch (_: IOException) {
        0
    }

    private fun write(count: Int): Boolean = try {
        file.parentFile?.mkdirs()
        file.writeText(count.toString())
        true
    } catch (error: IOException) {
        NPLogger.w(TAG, "accelerator attempt not recorded", error)
        false
    }
}
