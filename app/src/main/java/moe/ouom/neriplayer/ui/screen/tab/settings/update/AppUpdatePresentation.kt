package moe.ouom.neriplayer.ui.screen.tab.settings.update

import android.content.Context
import android.text.format.Formatter
import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.InstallMobile
import androidx.compose.material.icons.rounded.NewReleases
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.ui.graphics.vector.ImageVector
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.core.update.AppUpdateError
import moe.ouom.neriplayer.core.update.AppUpdateState
import moe.ouom.neriplayer.core.update.download.AppUpdateProgress
import moe.ouom.neriplayer.data.model.settings.update.AppUpdateChannel

internal enum class AppUpdateTone { Neutral, Positive, Accent, Warning, Error }

internal data class AppUpdateStatusPresentation(
    val icon: ImageVector,
    @param:StringRes val titleRes: Int,
    @param:StringRes val detailRes: Int?,
    val tone: AppUpdateTone
)

/** 状态到文案与语气的映射集中在这里，页面和启动弹窗共用 */
internal fun appUpdateStatusPresentation(state: AppUpdateState): AppUpdateStatusPresentation {
    return when (state) {
        AppUpdateState.Idle -> AppUpdateStatusPresentation(
            Icons.Rounded.SystemUpdate, R.string.app_update_status_idle,
            R.string.app_update_status_idle_desc, AppUpdateTone.Neutral
        )
        AppUpdateState.Checking -> AppUpdateStatusPresentation(
            Icons.Rounded.Sync, R.string.app_update_status_checking, null, AppUpdateTone.Neutral
        )
        is AppUpdateState.UpToDate -> AppUpdateStatusPresentation(
            Icons.Rounded.CheckCircle,
            R.string.app_update_status_up_to_date,
            // 标题保持短句，“本机比通道更新”放在说明里，避免长标题挤满卡片
            R.string.app_update_status_newer_than_channel.takeIf { state.currentIsNewer },
            AppUpdateTone.Positive
        )
        is AppUpdateState.NoCompatibleBuild -> AppUpdateStatusPresentation(
            Icons.Rounded.ErrorOutline, R.string.app_update_status_incompatible, null, AppUpdateTone.Warning
        )
        is AppUpdateState.Available -> AppUpdateStatusPresentation(
            Icons.Rounded.NewReleases, R.string.app_update_status_available, null, AppUpdateTone.Accent
        )
        is AppUpdateState.AvailableExternally -> AppUpdateStatusPresentation(
            Icons.Rounded.NewReleases, R.string.app_update_status_available_ci,
            R.string.app_update_status_external_desc, AppUpdateTone.Accent
        )
        is AppUpdateState.Downloading -> AppUpdateStatusPresentation(
            Icons.Rounded.CloudDownload, state.progress.titleRes(), null, AppUpdateTone.Accent
        )
        is AppUpdateState.Installing -> AppUpdateStatusPresentation(
            Icons.Rounded.InstallMobile, R.string.app_update_status_installing, null, AppUpdateTone.Accent
        )
        // 没有候选版本说明是检查本身失败，而不是下载或安装失败
        is AppUpdateState.Failed -> AppUpdateStatusPresentation(
            Icons.Rounded.ErrorOutline,
            if (state.candidate == null) R.string.app_update_status_check_failed else R.string.app_update_status_failed,
            state.error.messageRes(),
            AppUpdateTone.Error
        )
    }
}

private fun AppUpdateProgress.titleRes(): Int = when {
    stage == AppUpdateProgress.Stage.Patch -> R.string.app_update_status_patching
    usingDelta -> R.string.app_update_status_downloading_delta
    else -> R.string.app_update_status_downloading
}

@StringRes
internal fun AppUpdateError.messageRes(): Int = when (this) {
    AppUpdateError.Network -> R.string.app_update_error_network
    AppUpdateError.ProxyUnreachable -> R.string.app_update_error_proxy_unreachable
    AppUpdateError.Offline -> R.string.app_update_error_offline
    AppUpdateError.Clock -> R.string.app_update_error_clock
    AppUpdateError.RateLimited -> R.string.app_update_error_rate_limited
    AppUpdateError.NoRelease -> R.string.app_update_error_no_release
    AppUpdateError.InvalidMetadata -> R.string.app_update_error_invalid
    AppUpdateError.Verification -> R.string.app_update_error_verification
    AppUpdateError.Storage -> R.string.app_update_error_storage
    AppUpdateError.Install -> R.string.app_update_error_install
    AppUpdateError.InstallAborted -> R.string.app_update_error_install_aborted
    AppUpdateError.Unknown -> R.string.app_update_error_unknown
}

@StringRes
internal fun AppUpdateChannel.labelRes(): Int = when (this) {
    AppUpdateChannel.Release -> R.string.app_update_channel_release
    AppUpdateChannel.Nightly -> R.string.app_update_channel_nightly
    AppUpdateChannel.Ci -> R.string.app_update_channel_ci
}

@StringRes
internal fun AppUpdateChannel.descriptionRes(): Int = when (this) {
    AppUpdateChannel.Release -> R.string.app_update_channel_release_desc
    AppUpdateChannel.Nightly -> R.string.app_update_channel_nightly_desc
    AppUpdateChannel.Ci -> R.string.app_update_channel_ci_desc
}

internal fun formatUpdateSize(context: Context, bytes: Long): String = Formatter.formatShortFileSize(context, bytes)
