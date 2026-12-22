package moe.ouom.neriplayer.core.player.karaoke.assets

import android.os.Build
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.karaoke.device.KaraokeDeviceProfile
import java.io.File
import java.io.IOException

private const val TAG = "NERI-Karaoke"
private const val NPU_ABI = "arm64-v8a"

/** 连续这么多次没能撑到算完第一段，就不再自动尝试；只有一次时也可能是应用恰好被系统关闭 */
private const val MAX_UNFINISHED_ATTEMPTS = 2

/**
 * 应用认可的 NPU 运行库，与 [KaraokeRuntimeCatalog] 一样写死每个文件的 SHA-256
 * 运行库要按 NPU 架构编译，只列出在真机上核对过结果的芯片
 */
internal object KaraokeNpuCatalog {
    const val RUNTIME_ID = "nvs-npu-3"

    /**
     * 芯片对应的 NPU 代数，每一代下载自己的那个包
     * 骁龙 8 Gen 3 和 8 Elite Gen 5 在真机上跑过；8 Gen 2 和 8 Elite 还没有，出错时会改用处理器
     */
    private val architectures = mapOf("SM8550" to "v73", "SM8650" to "v75", "SM8750" to "v79", "SM8850" to "v81")
    private const val RUNTIME_2 = "db60f1d167a8ad8c7d58e0f86be760acaf2f6268728b46a05515322354c0f714"
    private const val RUNTIME_3 = "362f7b76d94877469c32165bd13e15b0fd628495ee3562ffb0ed246847e72fac"

    // 提速后的第 3 版只在 v81 的真机上核对过，其余几代的包里仍是第 2 版的文件
    private val libraries = mapOf(
        "v73" to htp("v73", RUNTIME_2, "ef6caef37064a0dad205d349cadb4859fc62ed6596f497ba24e71d171c0d951b"),
        "v75" to htp("v75", RUNTIME_2, "2f60b68cf9c8e9ebae3a04085752e460a79b2ca4c242ff99dca9cf14a7c59af9"),
        "v79" to htp("v79", RUNTIME_2, "795a9d1f9fe77735faa9d408c60fc134d4f86822916e89a29b46fe59bff65194"),
        "v81" to htp("v81", RUNTIME_3, "1260b680f1c2c38507ab59da5e22fc9058e531e4a8a63bdb231aefba1a23276c")
    )

    /** 从 Android 12 起，应用声明之后才能访问厂商的 NPU 接口，更早的系统不支持 */
    fun architectureFor(profile: KaraokeDeviceProfile, sdk: Int = Build.VERSION.SDK_INT): String? =
        architectures[profile.chipset].takeIf { profile.abi == NPU_ABI && sdk >= Build.VERSION_CODES.S }

    fun librariesFor(architecture: String): List<KaraokeRuntimeLibrary>? = libraries[architecture]

    private fun htp(architecture: String, runtimeSha256: String, htpSha256: String) = listOf(
        KaraokeRuntimeLibrary("libnvsnpu.so", runtimeSha256),
        KaraokeRuntimeLibrary("libggml-htp-$architecture.so", htpSha256)
    )
}

/** 把 NPU 运行库载入当前进程。只载入处理器这边的库，NPU 上的那个由它自己从同一目录取用 */
internal object KaraokeNpuRuntime {
    private var loadedDirectory: File? = null
    private var failed = false

    @Synchronized
    fun ensureLoaded(directory: File, architecture: String): Boolean {
        loadedDirectory?.let { return it == directory }
        if (failed) return false
        val libraries = KaraokeNpuCatalog.librariesFor(architecture)
        if (libraries == null || !runtimeDirectoryIsTrusted(directory, libraries)) {
            NPLogger.e(TAG, "npu runtime files missing or changed: $directory")
            return false
        }
        return try {
            System.load(File(directory, libraries.first().fileName).absolutePath)
            loadedDirectory = directory
            true
        } catch (error: LinkageError) {
            failed = true
            NPLogger.e(TAG, "npu runtime load failed", error)
            false
        }
    }
}

/**
 * 厂商驱动出错时可能直接让整个应用退出，没有机会改用 CPU
 * 所以开始用 NPU 之前先记一笔，算完第一段再擦掉；下次启动时这笔还在，就说明上次没能撑过去
 */
internal class KaraokeNpuGuard(private val file: File) {
    val blocked: Boolean get() = attempts() >= MAX_UNFINISHED_ATTEMPTS

    /** 记下新的一次尝试；没能记上时返回 false */
    fun begin(): Boolean = write(attempts() + 1)

    /**
     * 先记一笔再打开 NPU，返回句柄，0 表示打不开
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
        NPLogger.w(TAG, "npu attempt not recorded", error)
        false
    }
}
