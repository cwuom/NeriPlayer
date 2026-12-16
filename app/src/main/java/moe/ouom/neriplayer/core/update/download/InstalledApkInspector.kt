package moe.ouom.neriplayer.core.update.download

import android.content.Context
import android.os.Build
import java.io.File
import java.io.IOException
import java.util.zip.ZipFile
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.update.InstalledApk
import moe.ouom.neriplayer.core.update.delta.ApkDeltaPatcher

internal class InstalledApkInspector(
    private val context: Context,
    private val supportedAbis: List<String> = Build.SUPPORTED_ABIS.toList()
) {
    private var cachedKey: String? = null
    private var cachedSha256: String? = null

    @Synchronized
    fun inspect(): InstalledApk {
        val info = context.applicationInfo
        val file = info.sourceDir?.let(::File)?.takeIf(File::isFile)
        // 拆分安装时 base.apk 不是发布产物，增量补丁无从匹配
        val standalone = file?.takeIf { info.splitSourceDirs.isNullOrEmpty() }
        return InstalledApk(
            file = standalone,
            sha256 = standalone?.let(::sha256),
            abiPreference = abiPreference(file?.let(::nativeAbis).orEmpty(), supportedAbis)
        )
    }

    private fun sha256(file: File): String? {
        val key = "${file.path}:${file.length()}:${file.lastModified()}"
        if (key == cachedKey) return cachedSha256
        // 只缓存成功的摘要；临时读取失败时下次检查再试，增量包仍有机会匹配
        val sha256 = try {
            ApkDeltaPatcher.sha256(file)
        } catch (error: IOException) {
            NPLogger.fallback(TAG, "读取已安装包摘要失败，本次不使用增量更新", error)
            return null
        }
        cachedKey = key
        cachedSha256 = sha256
        return sha256
    }

    companion object {
        private const val TAG = "AppUpdate"
        private val NATIVE_LIBRARY = Regex("lib/([^/]+)/[^/]+\\.so")

        /**
         * 已安装包的 ABI 排在前面，设备支持的其余 ABI 作为后备：
         * 例如 arm64 设备装着 32 位包时，只提供 arm64 包的 CI 通道仍能给出完整包
         */
        fun abiPreference(apkAbis: Set<String>, supportedAbis: List<String>): List<String> {
            val (installed, others) = supportedAbis.partition { it in apkAbis }
            return installed + others
        }

        fun nativeAbis(file: File): Set<String> = try {
            ZipFile(file).use { zip ->
                zip.entries().asSequence()
                    .mapNotNull { NATIVE_LIBRARY.matchEntire(it.name)?.groupValues?.get(1) }
                    .toSet()
            }
        } catch (error: IOException) {
            NPLogger.fallback(TAG, "读取已安装包 ABI 失败，按设备支持的 ABI 选择", error)
            emptySet()
        }
    }
}
