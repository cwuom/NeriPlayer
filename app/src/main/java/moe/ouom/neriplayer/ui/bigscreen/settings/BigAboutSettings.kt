package moe.ouom.neriplayer.ui.bigscreen.settings

import android.content.Intent
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.BuildConfig
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.update.AppUpdateManager
import moe.ouom.neriplayer.core.update.AppUpdateState
import moe.ouom.neriplayer.core.update.candidate
import moe.ouom.neriplayer.core.update.offeredVersion
import moe.ouom.neriplayer.data.model.settings.update.AppUpdateChannel
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.ui.bigscreen.component.BigLine
import moe.ouom.neriplayer.ui.bigscreen.component.BigOptionRow
import moe.ouom.neriplayer.ui.bigscreen.component.BigText
import moe.ouom.neriplayer.ui.bigscreen.shell.BigEnvironment
import moe.ouom.neriplayer.ui.bigscreen.shell.LocalBigScreen
import moe.ouom.neriplayer.ui.screen.tab.settings.component.rememberAutoSettingSpecRepository
import moe.ouom.neriplayer.ui.screen.tab.settings.update.appUpdateStatusPresentation
import moe.ouom.neriplayer.ui.screen.tab.settings.update.channelChangeNeedsWarning
import moe.ouom.neriplayer.ui.screen.tab.settings.update.descriptionRes
import moe.ouom.neriplayer.ui.screen.tab.settings.update.labelRes
import moe.ouom.neriplayer.util.platform.tryStartActivity

@Composable
internal fun BigAboutRows() {
    BigUpdateRow()
    BigSpecSwitch(AutoSettingsSchema.appUpdate.updateCheckEnabled)
    BigUpdateChannelRow()
    BigSpecSwitch(AutoSettingsSchema.appUpdate.deltaUpdateEnabled)
    BigGitHubProxyRows()
    BigSpecSwitch(AutoSettingsSchema.general.alwaysRecordLogsEnabled) { AppContainer.settingsRepo.setAlwaysRecordLogsEnabled(it) }
    BigLine("NeriPlayer ${BuildConfig.VERSION_NAME}", BigText.label, Modifier.padding(start = 18.dp, top = 14.dp), alpha = 0.6f)
}

/** 换到预览通道要先说清楚风险，换回正式版不用 */
@Composable
private fun BigUpdateChannelRow() {
    val screen = LocalBigScreen.current
    val setting = AutoSettingsSchema.appUpdate.updateChannel
    val repository = rememberAutoSettingSpecRepository()
    val stored by remember(repository) { repository.flow(setting) }.collectAsStateWithLifecycle(initialValue = setting.defaultValue)
    val current = AppUpdateChannel.fromStorage(stored)
    fun save(channel: AppUpdateChannel) = screen.scope.launch {
        repository.set(setting, channel.storageValue)
        // 原来那个通道查到的新版本不能再装
        AppUpdateManager.get(screen.context.applicationContext).discardResult()
    }
    BigChoiceRow(
        title = stringResource(setting.titleRes),
        options = AppUpdateChannel.entries.map { BigChoice(it, stringResource(it.labelRes()), stringResource(it.descriptionRes())) },
        current = current,
        focusKey = setting.key,
        onSelect = { requested ->
            if (!channelChangeNeedsWarning(current, requested)) save(requested) else {
                val resources = screen.context.resources
                val title = resources.getString(AppR.string.app_update_channel_warning_title, resources.getString(requested.labelRes()))
                screen.panels.show(title) {
                    BigConfirm(
                        stringResource(AppR.string.app_update_channel_warning_message),
                        stringResource(AppR.string.app_update_channel_warning_confirm), screen.panels, Icons.Rounded.Check
                    ) { save(requested) }
                }
            }
        }
    )
}

/** 检查、下载和安装都在这一行上，按一下做下一步 */
@Composable
private fun BigUpdateRow() {
    val screen = LocalBigScreen.current
    val manager = remember(screen.context) { AppUpdateManager.get(screen.context.applicationContext) }
    val state by manager.state.collectAsStateWithLifecycle()
    val status = appUpdateStatusPresentation(state)
    // 失败时把原因也说出来：没联网、时间不对、空间不足各有各的办法
    val reason = status.detailRes?.takeIf { state is AppUpdateState.Failed }?.let { stringResource(it) }
    BigOptionRow(
        title = stringResource(state.actionLabel),
        summary = listOfNotNull(stringResource(status.titleRes), state.offeredVersion, reason).joinToString(" · "),
        focusKey = "update",
        onClick = {
            when (val now = state) {
                // 正在等系统的安装页，和手机上一样按了没用
                AppUpdateState.Checking, is AppUpdateState.Installing -> Unit
                is AppUpdateState.Available -> manager.downloadAndInstall()
                is AppUpdateState.AvailableExternally -> screen.openPage(now.build.pageUrl)
                is AppUpdateState.Downloading -> manager.cancelDownload()
                // 安装包还在就直接再装一次，有的系统要换一个入口才装得上，这些由它来判断
                is AppUpdateState.Failed -> manager.retryFailed()
                else -> manager.check()
            }
        }
    )
}

/** 不少电视没有浏览器，打不开时把网址显示出来，可以换手机去下载 */
private fun BigEnvironment.openPage(url: String) {
    if (!context.tryStartActivity(Intent(Intent.ACTION_VIEW, url.toUri()))) tell(url)
}

internal val AppUpdateState.actionLabel: Int
    get() = when (this) {
        is AppUpdateState.Available -> AppR.string.app_update_action_update
        is AppUpdateState.AvailableExternally -> AppR.string.app_update_action_download_github
        is AppUpdateState.Downloading -> AppR.string.app_update_action_cancel
        is AppUpdateState.Failed -> if (candidate != null) AppR.string.app_update_action_retry else AppR.string.app_update_action_check
        else -> AppR.string.app_update_action_check
    }
