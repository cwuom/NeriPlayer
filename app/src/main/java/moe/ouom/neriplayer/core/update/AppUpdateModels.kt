package moe.ouom.neriplayer.core.update

import java.io.File
import moe.ouom.neriplayer.data.model.settings.update.AppUpdateChannel

/** 当前运行的构建身份，来自 BuildConfig */
internal data class LocalBuild(
    val buildUuid: String,
    val buildTimestamp: Long,
    val versionName: String
)

/** 已安装 APK 的信息：sha256 决定能否用增量包，ABI 决定下载哪个安装包 */
internal data class InstalledApk(
    val file: File?,
    val sha256: String?,
    val abiPreference: List<String>
)

internal data class AppUpdateDownload(
    val name: String,
    val url: String,
    val size: Long,
    val sha256: String,
    /** 接口提供的同一文件的地址，github.com 打不开时使用 */
    val apiUrl: String? = null
)

internal data class AppUpdateCandidate(
    val channel: AppUpdateChannel,
    val version: String,
    val buildUuid: String,
    val buildTimestamp: Long,
    val commit: String,
    val title: String?,
    val notes: String,
    val pageUrl: String?,
    val apk: AppUpdateDownload,
    val delta: AppUpdateDownload?,
    /** 更新说明经代理取得，可能被改过：只显示文字，不给链接 */
    val notesRelayed: Boolean = false
)

/** 已通过 CI 但还没同步到 ci-build 的 master 构建；产物需要登录 GitHub 才能下载 */
internal data class AppUpdateExternalBuild(
    val version: String,
    val commit: String,
    val title: String?,
    val pageUrl: String,
    val startedAt: Long
)

internal sealed interface AppUpdateCheckResult {
    data class Available(val candidate: AppUpdateCandidate) : AppUpdateCheckResult

    data class AvailableExternally(val build: AppUpdateExternalBuild) : AppUpdateCheckResult

    /** [currentIsNewer] 为 true 时说明本机构建比该通道最新版本还新，比如从 Nightly 切回正式版 */
    data class UpToDate(val latestVersion: String, val currentIsNewer: Boolean) : AppUpdateCheckResult

    data class NoCompatibleBuild(val latestVersion: String) : AppUpdateCheckResult
}

internal enum class AppUpdateError {
    /** 连着网但到不了 GitHub */
    Network,
    /** 开了代理，GitHub 和代理都不通 */
    ProxyUnreachable,
    Offline,
    /** 系统时间不对，安全连接无法建立 */
    Clock,
    RateLimited,
    NoRelease,
    InvalidMetadata,
    Verification,
    Storage,
    Install,
    InstallAborted,
    Unknown
}

/** 换条线路就可能解决的失败：到不了 GitHub，或者同一网络出口的请求太多 */
internal val AppUpdateError.isSolvedByProxy: Boolean
    get() = this == AppUpdateError.Network || this == AppUpdateError.RateLimited

internal class AppUpdateException(
    val error: AppUpdateError,
    message: String? = null,
    cause: Throwable? = null
) : Exception(message ?: error.name, cause)
