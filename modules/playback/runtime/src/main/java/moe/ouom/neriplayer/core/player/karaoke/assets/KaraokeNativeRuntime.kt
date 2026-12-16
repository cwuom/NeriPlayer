package moe.ouom.neriplayer.core.player.karaoke.assets

import com.facebook.soloader.nativeloader.NativeLoader
import com.facebook.soloader.nativeloader.NativeLoaderDelegate
import moe.ouom.neriplayer.common.logging.NPLogger
import java.io.File
import java.io.IOException
import java.security.MessageDigest

internal class KaraokeRuntimeLibrary(val fileName: String, val sha256: String)

/**
 * 应用认可的推理运行库
 *
 * 运行库是联网下载后再载入的原生代码，所以每个文件的 SHA-256 都写死在应用里：
 * 无论文件来自发布页、镜像还是手动导入，哈希不符就不会被载入
 * 这些文件取自 Maven Central 的 org.pytorch:executorch-android:1.5.1 和 com.facebook.fbjni:fbjni:0.7.0
 */
internal object KaraokeRuntimeCatalog {
    const val RUNTIME_ID = "executorch-1.5.1"

    /** 按依赖顺序排列：后面的库依赖前面的库 */
    private val libraries: Map<String, List<KaraokeRuntimeLibrary>> = mapOf(
        "arm64-v8a" to listOf(
            KaraokeRuntimeLibrary("libc++_shared.so", "3e852764502d06e0cf1080d532ae7c608b7649d946a3a9d7e84e3d4b7d683214"),
            KaraokeRuntimeLibrary("libfbjni.so", "a9e35ba55d3f956920281f519385f8a72475ee24819799cb08375fdd4cce2b22"),
            KaraokeRuntimeLibrary("libexecutorch.so", "fdc7a5f29c8d9e62789dfa6a988585e43149d1682c7d04d230f77c7d7ee46f6a")
        ),
        "x86_64" to listOf(
            KaraokeRuntimeLibrary("libc++_shared.so", "0a2c7afa35b183fdd5a3cb20e2080ad54cbea06c2a4f0bc8f122cb7d1e9e0b9f"),
            KaraokeRuntimeLibrary("libfbjni.so", "a51410366a0394e05bc04052cfb237c70dcf7d4d53a56e1d00a041436cb0b653"),
            KaraokeRuntimeLibrary("libexecutorch.so", "017c46b98ac9e52acc6ced3f0a4e52146e22e81cc5fb15b1f81320ffee460b6c")
        )
    )

    fun librariesFor(abi: String): List<KaraokeRuntimeLibrary>? = libraries[abi]

    /** 从设备支持的 ABI 里挑出有运行库的第一个；应用进程是 32 位时没有可用的 */
    fun selectAbi(supportedAbis: List<String>, is64BitProcess: Boolean): String? {
        if (!is64BitProcess) return null
        return supportedAbis.firstOrNull { it in libraries }
    }
}

internal fun sha256Of(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(1 shl 16)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            digest.update(buffer, 0, read)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

/** 目录里的运行库文件是否齐全且与内置哈希一致 */
internal fun runtimeDirectoryIsTrusted(directory: File, libraries: List<KaraokeRuntimeLibrary>): Boolean =
    libraries.all { library ->
        val file = File(directory, library.fileName)
        try {
            file.isFile && sha256Of(file) == library.sha256
        } catch (_: IOException) {
            false
        }
    }

/** 把下载到应用私有目录的运行库载入当前进程；一个进程只载入一次 */
internal object KaraokeNativeRuntime {
    private const val TAG = "NERI-Karaoke"

    private var loadedDirectory: File? = null
    private var failed = false

    @Synchronized
    fun ensureLoaded(directory: File, abi: String): Boolean {
        loadedDirectory?.let { return it == directory }
        if (failed) return false
        val libraries = KaraokeRuntimeCatalog.librariesFor(abi)
        if (libraries == null || !runtimeDirectoryIsTrusted(directory, libraries)) {
            NPLogger.e(TAG, "runtime files missing or changed: $directory")
            return false
        }
        return try {
            libraries.forEach { System.load(File(directory, it.fileName).absolutePath) }
            installLoaderDelegate(directory)
            loadedDirectory = directory
            true
        } catch (error: LinkageError) {
            // 部分库可能已经进了进程，换目录重试没有意义
            failed = true
            NPLogger.e(TAG, "runtime load failed", error)
            false
        }
    }

    // ExecuTorch 的 Java 类初始化时会按库名再请求一次加载，这里把库名指回已校验的文件
    private fun installLoaderDelegate(directory: File) {
        if (NativeLoader.isInitialized()) throw UnsatisfiedLinkError("native loader already owned by another component")
        NativeLoader.init(object : NativeLoaderDelegate {
            override fun loadLibrary(shortName: String, flags: Int): Boolean {
                System.load(pathOf(shortName))
                return true
            }

            override fun getLibraryPath(libName: String): String = pathOf(libName.removePrefix("lib").removeSuffix(".so"))

            override fun getSoSourcesVersion(): Int = 0

            private fun pathOf(shortName: String): String = File(directory, "lib$shortName.so").absolutePath
        })
    }
}
