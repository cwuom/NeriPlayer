package moe.ouom.neriplayer.core.update.download

import android.content.Context
import android.os.Build
import java.io.File
import java.io.IOException
import java.util.zip.ZipFile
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
        } catch (_: IOException) {
            return null
        }
        cachedKey = key
        cachedSha256 = sha256
        return sha256
    }

    companion object {
        private val NATIVE_LIBRARY = Regex("lib/([^/]+)/[^/]+\\.so")

        /** 已安装包带了哪些 ABI 就优先同款，否则按设备支持顺序 */
        fun abiPreference(apkAbis: Set<String>, supportedAbis: List<String>): List<String> =
            supportedAbis.filter { it in apkAbis }.ifEmpty { supportedAbis }

        fun nativeAbis(file: File): Set<String> = try {
            ZipFile(file).use { zip ->
                zip.entries().asSequence()
                    .mapNotNull { NATIVE_LIBRARY.matchEntire(it.name)?.groupValues?.get(1) }
                    .toSet()
            }
        } catch (_: IOException) {
            emptySet()
        }
    }
}
