package moe.ouom.neriplayer.core.player.karaoke.assets

import com.facebook.soloader.nativeloader.NativeLoader
import com.facebook.soloader.nativeloader.NativeLoaderDelegate
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.karaoke.device.allCoresSupport
import moe.ouom.neriplayer.core.player.karaoke.device.cpuInfo
import java.io.File
import java.io.IOException
import java.security.MessageDigest

internal class KaraokeRuntimeLibrary(val fileName: String, val sha256: String)

/** 同一版运行库的一种构建；[archive] 为 null 时使用发布清单里给这个 ABI 的包 */
internal class KaraokeRuntimeBuild(
    val directoryName: String,
    val libraries: List<KaraokeRuntimeLibrary>,
    val archive: KaraokeRemoteFile? = null
)

/**
 * 应用认可的推理运行库
 *
 * 运行库是联网下载后再载入的原生代码，所以每个文件的 SHA-256 都写死在应用里：
 * 无论文件来自发布页、镜像还是手动导入，哈希不符就不会被载入
 * 默认使用 Maven Central 的 ExecuTorch 1.5.1 和 fbjni 0.7.0，兼容包和 SME 加速包只替换同版本的 libexecutorch.so
 */
internal class KaraokeRuntimeCatalog(private val builds: Map<String, List<KaraokeRuntimeBuild>>) {
    constructor(features: String) : this(mapOf(ARM64 to arm64BuildsFor(features), X86_64 to listOf(x86)))

    /** 这台设备能用的构建，最合适的排在最前；后面的如果已经装好，也可以接着用 */
    fun buildsFor(abi: String): List<KaraokeRuntimeBuild> = builds[abi].orEmpty()

    /** 与 [builds] 对应的压缩包，第一个是应该下载的 */
    fun archivesFor(
        abi: String,
        packages: Map<String, KaraokeRemoteFile>,
        builds: List<KaraokeRuntimeBuild> = buildsFor(abi)
    ): List<KaraokeRemoteFile> = builds.mapNotNull { it.archive ?: packages[abi] }

    fun librariesFor(abi: String): List<KaraokeRuntimeLibrary>? = buildsFor(abi).firstOrNull()?.libraries

    companion object {
        private const val ARM64 = "arm64-v8a"
        private const val X86_64 = "x86_64"
        const val RUNTIME_ID = "executorch-1.5.1"
        val device by lazy { KaraokeRuntimeCatalog(cpuInfo) }

        // 两个功能和旧版应用共用发布清单，兼容包和加速包单独发布，不能覆盖原包
        val baselineArchive = KaraokeRemoteFile(
            "nvs-runtime-executorch-1.5.1-arm64-v8a-baseline.zip",
            2_835_056L,
            "ba6a55e98bac9223fd86d709a08ffd4095ae6c509cf0a3ecc3f28e812b298916"
        )
        val smeArchive = KaraokeRemoteFile(
            "nvs-runtime-executorch-1.5.1-arm64-v8a-sme.zip",
            2_331_003L,
            "3d74cfc40040f8ad5758bebfeba6ae8082fe5bff4a6068193297cd17450c56d4"
        )

        private val original = KaraokeRuntimeBuild(
            ARM64, arm64("fdc7a5f29c8d9e62789dfa6a988585e43149d1682c7d04d230f77c7d7ee46f6a")
        )
        private val baseline = KaraokeRuntimeBuild(
            "$ARM64-baseline", arm64("71f5ead5c8c8e726b4f3a397cfb6f8c6f836d3c83e37963f79077313e39895fc"), baselineArchive
        )
        private val sme = KaraokeRuntimeBuild(
            "$ARM64-sme", arm64("0114f65921eef8fd8ddb47fe32a3b3d6abf9ed81804a89988bd5b63fea09b9db"), smeArchive
        )
        private val x86 = KaraokeRuntimeBuild(
            X86_64,
            listOf(
                KaraokeRuntimeLibrary("libc++_shared.so", "0a2c7afa35b183fdd5a3cb20e2080ad54cbea06c2a4f0bc8f122cb7d1e9e0b9f"),
                KaraokeRuntimeLibrary("libfbjni.so", "a51410366a0394e05bc04052cfb237c70dcf7d4d53a56e1d00a041436cb0b653"),
                KaraokeRuntimeLibrary("libexecutorch.so", "017c46b98ac9e52acc6ced3f0a4e52146e22e81cc5fb15b1f81320ffee460b6c")
            )
        )

        private fun arm64BuildsFor(features: String): List<KaraokeRuntimeBuild> {
            // 原版 JNI 直接执行 LSE，部分虚拟机还会报告无法使用的 SME2
            val runsOriginal = allCoresSupport(features) { "atomics" in it && ("sme2" !in it || "sme" in it) }
            if (!runsOriginal) return listOf(baseline)
            // 加速包只在有 SME、没有 SME2 的芯片上核对过结果，其余设备继续用原版
            val runsSme = allCoresSupport(features) { "sme" in it && "sme2" !in it }
            return if (runsSme) listOf(sme, original) else listOf(original)
        }

        /** 按依赖顺序排列：后面的库依赖前面的库 */
        private fun arm64(executorch: String) = listOf(
            KaraokeRuntimeLibrary("libc++_shared.so", "3e852764502d06e0cf1080d532ae7c608b7649d946a3a9d7e84e3d4b7d683214"),
            KaraokeRuntimeLibrary("libfbjni.so", "a9e35ba55d3f956920281f519385f8a72475ee24819799cb08375fdd4cce2b22"),
            KaraokeRuntimeLibrary("libexecutorch.so", executorch)
        )

        fun selectAbi(supportedAbis: List<String>, is64BitProcess: Boolean): String? {
            if (!is64BitProcess) return null
            return supportedAbis.firstOrNull { it in device.builds }
        }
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
    return digest.digest().toHex()
}

internal fun sha256Of(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).toHex()

private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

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

    private var loaded = false
    private var failed = false

    /**
     * [directory] 里的文件被改过时，换用同一处另一种仍然可信的构建
     * 载入后又装了另一种构建时，这个进程接着用已经载入的那份，下次启动才换
     */
    @Synchronized
    fun ensureLoaded(directory: File, abi: String): Boolean {
        if (loaded) return true
        if (failed) return false
        val builds = KaraokeRuntimeCatalog.device.buildsFor(abi)
        val parent = directory.parentFile ?: return false
        val build = firstTrustedBuild(parent, builds)
        if (build == null) {
            NPLogger.e(TAG, "runtime files missing or changed: $directory")
            return false
        }
        return load(parent, build, builds)
    }

    private fun load(parent: File, build: KaraokeRuntimeBuild, builds: List<KaraokeRuntimeBuild>): Boolean =
        try {
            loadLibraries(parent, build, builds)
            installLoaderDelegate(File(parent, build.directoryName))
            loaded = true
            // 更合适的构建已经能用，被它换下的不必再占地方
            builds.takeLastWhile { it !== build }.forEach { File(parent, it.directoryName).deleteRecursively() }
            true
        } catch (error: LinkageError) {
            // 部分库可能已经进了进程，这次换一种重试没有意义，下次启动才换
            failed = true
            NPLogger.e(TAG, "runtime load failed", error)
            false
        }

    private fun loadLibraries(parent: File, build: KaraokeRuntimeBuild, builds: List<KaraokeRuntimeBuild>) =
        try {
            build.libraries.forEach { System.load(File(parent, "${build.directoryName}/${it.fileName}").absolutePath) }
        } catch (error: LinkageError) {
            abandonBuild(parent, build, builds)
            throw error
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
