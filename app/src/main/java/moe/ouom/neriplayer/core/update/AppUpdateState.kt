package moe.ouom.neriplayer.core.update

import java.io.File
import moe.ouom.neriplayer.core.update.download.AppUpdateProgress

internal enum class AppUpdateConfirmation { Session, Apk }

internal sealed interface AppUpdateState {
    data object Idle : AppUpdateState

    data object Checking : AppUpdateState

    data class UpToDate(
        val latestVersion: String,
        val currentIsNewer: Boolean,
        val checkedAt: Long
    ) : AppUpdateState

    data class NoCompatibleBuild(val latestVersion: String) : AppUpdateState

    data class Available(val candidate: AppUpdateCandidate) : AppUpdateState

    data class AvailableExternally(val build: AppUpdateExternalBuild) : AppUpdateState

    data class Downloading(
        val candidate: AppUpdateCandidate,
        val progress: AppUpdateProgress
    ) : AppUpdateState

    data class Installing(
        val candidate: AppUpdateCandidate,
        val apk: File,
        val confirmation: AppUpdateConfirmation = AppUpdateConfirmation.Session
    ) : AppUpdateState

    data class Failed(
        val error: AppUpdateError,
        val candidate: AppUpdateCandidate? = null,
        val apk: File? = null,
        val detail: String? = null
    ) : AppUpdateState
}

internal val AppUpdateState.candidate: AppUpdateCandidate?
    get() = when (this) {
        is AppUpdateState.Available -> candidate
        is AppUpdateState.Downloading -> candidate
        is AppUpdateState.Installing -> candidate
        is AppUpdateState.Failed -> candidate
        else -> null
    }

/** 界面上展示的新版本号：应用内可装的候选版本或只能在 GitHub 下载的 CI 构建 */
internal val AppUpdateState.offeredVersion: String?
    get() = candidate?.version ?: (this as? AppUpdateState.AvailableExternally)?.build?.version

/** 失败是因为 GitHub 不通，值得向还没开启代理的用户提议 */
internal val AppUpdateState.isBlockedFromGitHub: Boolean
    get() = this is AppUpdateState.Failed && error.isSolvedByProxy

/** 重新检查后发现已经没有可装的新版本 */
internal val AppUpdateState.endsOffer: Boolean
    get() = this is AppUpdateState.UpToDate || this is AppUpdateState.NoCompatibleBuild || this is AppUpdateState.AvailableExternally

internal val AppUpdateState.isBusy: Boolean
    get() = this is AppUpdateState.Checking || this is AppUpdateState.Downloading || this is AppUpdateState.Installing
