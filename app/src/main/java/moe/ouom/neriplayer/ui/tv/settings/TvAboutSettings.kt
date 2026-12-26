package moe.ouom.neriplayer.ui.tv.settings

import android.content.Intent
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Hub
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
import moe.ouom.neriplayer.core.update.isBlockedFromGitHub
import moe.ouom.neriplayer.core.update.offeredVersion
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.ui.screen.tab.settings.component.rememberAutoSettingSpecRepository
import moe.ouom.neriplayer.ui.screen.tab.settings.update.GitHubBlockedEffect
import moe.ouom.neriplayer.ui.screen.tab.settings.update.appUpdateStatusPresentation
import moe.ouom.neriplayer.ui.screen.tab.settings.update.gitHubProxyConsentTexts
import moe.ouom.neriplayer.ui.tv.component.TvLine
import moe.ouom.neriplayer.ui.tv.component.TvOptionRow
import moe.ouom.neriplayer.ui.tv.component.TvText
import moe.ouom.neriplayer.ui.tv.shell.LocalTv
import moe.ouom.neriplayer.ui.tv.shell.TvEnvironment
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope
import moe.ouom.neriplayer.util.platform.tryStartActivity

@Composable
internal fun TvAboutRows() {
    TvUpdateRow()
    TvSpecSwitch(AutoSettingsSchema.appUpdate.updateCheckEnabled)
    TvGitHubProxyRow()
    TvSpecSwitch(AutoSettingsSchema.general.alwaysRecordLogsEnabled) { AppContainer.settingsRepo.setAlwaysRecordLogsEnabled(it) }
    TvLine("NeriPlayer ${BuildConfig.VERSION_NAME}", TvText.label, Modifier.padding(start = 18.dp, top = 14.dp), alpha = 0.6f)
}

/** 检查、下载和安装都在这一行上，按一下做下一步 */
@Composable
private fun TvUpdateRow() {
    val tv = LocalTv.current
    val manager = remember(tv.context) { AppUpdateManager.get(tv.context.applicationContext) }
    val state by manager.state.collectAsStateWithLifecycle()
    val status = appUpdateStatusPresentation(state)
    // 失败时把原因也说出来：没联网、时间不对、空间不足各有各的办法
    val reason = status.detailRes?.takeIf { state is AppUpdateState.Failed }?.let { stringResource(it) }
    TvOptionRow(
        title = stringResource(state.actionLabel),
        summary = listOfNotNull(stringResource(status.titleRes), state.offeredVersion, reason).joinToString(" · "),
        focusKey = "update",
        onClick = {
            when (val now = state) {
                AppUpdateState.Checking -> Unit
                is AppUpdateState.Available -> manager.downloadAndInstall()
                is AppUpdateState.AvailableExternally -> tv.openPage(now.build.pageUrl)
                is AppUpdateState.Downloading -> manager.cancelDownload()
                is AppUpdateState.Installing -> manager.retryInstall()
                is AppUpdateState.Failed -> manager.retryFailed()
                else -> manager.check()
            }
        }
    )
}

/** 开启前先说明代理由第三方提供；检查或下载到不了 GitHub 时也用同一个面板提议 */
@Composable
private fun TvGitHubProxyRow() {
    val tv = LocalTv.current
    val manager = remember(tv.context) { AppUpdateManager.get(tv.context.applicationContext) }
    val repository = rememberAutoSettingSpecRepository()
    val scope = rememberStorageSafeScope()
    val setting = AutoSettingsSchema.appUpdate.gitHubProxyEnabled
    val enabled by remember(repository) { repository.flow(setting) }.collectAsStateWithLifecycle(initialValue = null)
    val address by remember(repository) { repository.flow(AutoSettingsSchema.appUpdate.gitHubProxyAddress) }
        .collectAsStateWithLifecycle(initialValue = "")
    val title = stringResource(setting.titleRes)
    val explanation = gitHubProxyConsentTexts(address).joinToString("\n\n")
    val confirm = stringResource(AppR.string.github_proxy_consent_confirm)
    // 只有提议时才接着重做失败的那一步；自己来开关的人不一定要马上下载
    val ask = { retries: Boolean ->
        tv.panels.show(title) {
            TvConfirm(explanation, confirm, tv.panels, Icons.Rounded.Hub) {
                scope.launch {
                    repository.set(setting, true)
                    if (retries && manager.state.value.isBlockedFromGitHub) manager.retryFailed()
                }
            }
        }
    }
    GitHubBlockedEffect(manager.state, enabled) {
        if (manager.claimProxyOffer()) {
            ask(true)
            scope.launch { manager.onProxyOfferShown() }
        }
    }
    TvOptionRow(
        title = title,
        summary = stringResource(setting.descriptionRes),
        switched = enabled == true,
        focusKey = setting.key,
        onClick = { if (enabled == true) scope.launch { repository.set(setting, false) } else ask(false) }
    )
}

/** 不少电视没有浏览器，打不开时把网址显示出来，可以换手机去下载 */
private fun TvEnvironment.openPage(url: String) {
    if (!context.tryStartActivity(Intent(Intent.ACTION_VIEW, url.toUri()))) tell(url)
}

internal val AppUpdateState.actionLabel: Int
    get() = when (this) {
        is AppUpdateState.Available -> AppR.string.app_update_action_update
        is AppUpdateState.AvailableExternally -> AppR.string.app_update_action_download_github
        is AppUpdateState.Downloading -> AppR.string.app_update_action_cancel
        is AppUpdateState.Installing -> AppR.string.app_update_action_retry
        is AppUpdateState.Failed -> if (candidate != null) AppR.string.app_update_action_retry else AppR.string.app_update_action_check
        else -> AppR.string.app_update_action_check
    }
