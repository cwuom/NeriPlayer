package moe.ouom.neriplayer.ui.screen.tab.settings.update

import android.content.Intent
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.core.update.AppUpdateManager
import moe.ouom.neriplayer.core.update.isBlockedFromGitHub
import moe.ouom.neriplayer.data.model.settings.update.AppUpdateChannel
import moe.ouom.neriplayer.data.settings.AutoSettingSpecRepository
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.ui.screen.tab.settings.component.AutoSettingSpecSwitchItem
import moe.ouom.neriplayer.ui.screen.tab.settings.component.rememberAutoSettingSpecRepository
import moe.ouom.neriplayer.ui.screen.tab.settings.page.miuixSettingsSectionCardItem
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope
import moe.ouom.neriplayer.ui.util.saveSafely
import moe.ouom.neriplayer.util.platform.tryStartActivity

internal fun LazyListScope.settingsAppUpdatePageItems() {
    miuixSettingsSectionCardItem("AppUpdate:status") {
        AppUpdateStatusSection()
    }
    miuixSettingsSectionCardItem("AppUpdate:settings") {
        AppUpdateSettingsSection()
    }
}

@Composable
private fun AppUpdateStatusSection() {
    val context = LocalContext.current
    val manager = remember(context) { AppUpdateManager.get(context) }
    val repository = rememberAutoSettingSpecRepository()
    val schema = AutoSettingsSchema.appUpdate
    val state by manager.state.collectAsState()
    val channelValue by remember(repository) { repository.flow(schema.updateChannel) }.collectAsState(null)
    val deltaEnabled by remember(repository) { repository.flow(schema.deltaUpdateEnabled) }.collectAsState(true)
    val proxyEnabled by remember(repository) { repository.flow(schema.gitHubProxyEnabled) }.collectAsState(null)
    val proxyAddress by remember(repository) { repository.flow(schema.gitHubProxyAddress) }.collectAsState("")
    val scope = rememberStorageSafeScope()
    var offeringProxy by rememberSaveable { mutableStateOf(false) }

    GitHubBlockedEffect(manager.state, proxyEnabled) { if (manager.claimProxyOffer()) offeringProxy = true }
    if (offeringProxy) {
        LaunchedEffect(manager) { saveSafely { manager.onProxyOfferShown() } }
        GitHubProxyConsentDialog(
            address = proxyAddress,
            onEnable = {
                offeringProxy = false
                scope.launch {
                    repository.set(schema.gitHubProxyEnabled, true)
                    manager.retryFailed()
                }
            },
            onDismiss = { offeringProxy = false }
        )
    }
    AppUpdateStatusCard(
        state = state,
        channel = AppUpdateChannel.fromStorage(channelValue),
        deltaEnabled = deltaEnabled,
        offersProxy = proxyEnabled == false && state.isBlockedFromGitHub,
        actions = AppUpdateStatusActions(
            onCheck = manager::check,
            onUpdate = manager::downloadAndInstall,
            onCancel = manager::cancelDownload,
            onRetry = manager::retryInstall,
            onUseProxy = { offeringProxy = true },
            onOpenReleasePage = { url -> context.tryStartActivity(Intent(Intent.ACTION_VIEW, url.toUri())) }
        )
    )
}

@Composable
private fun AppUpdateSettingsSection() {
    val context = LocalContext.current
    val manager = remember(context) { AppUpdateManager.get(context) }
    val repository = rememberAutoSettingSpecRepository()
    val scope = rememberStorageSafeScope()
    val schema = AutoSettingsSchema.appUpdate
    val channelValue by remember(repository) { repository.flow(schema.updateChannel) }.collectAsState(null)
    val channel = AppUpdateChannel.fromStorage(channelValue)

    // 自动检查只决定启动时是否联网提醒，手动检查、通道与增量设置始终可用
    AutoSettingSpecSwitchItem(
        setting = schema.updateCheckEnabled,
        repository = repository
    )
    AppUpdateChannelSetting(
        channel = channel,
        onChannelChange = { requested ->
            scope.launch {
                repository.set(schema.updateChannel, requested.storageValue)
                manager.discardResult()
            }
        }
    )
    AutoSettingSpecSwitchItem(
        setting = schema.deltaUpdateEnabled,
        repository = repository
    )
    GitHubProxySection(repository)
    if (channel.isPreview) {
        Text(
            text = stringResource(R.string.app_update_preview_manual_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
        )
    }
}

/** 手动打开开关时同样先说明代理由第三方提供 */
@Composable
private fun GitHubProxySection(repository: AutoSettingSpecRepository) {
    val scope = rememberStorageSafeScope()
    val schema = AutoSettingsSchema.appUpdate
    val enabled by remember(repository) { repository.flow(schema.gitHubProxyEnabled) }.collectAsState(false)
    val address by remember(repository) { repository.flow(schema.gitHubProxyAddress) }.collectAsState("")
    var confirming by rememberSaveable { mutableStateOf(false) }

    GitHubProxySettings(
        enabled = enabled,
        address = address,
        onEnable = { confirming = true },
        onDisable = { scope.launch { repository.set(schema.gitHubProxyEnabled, false) } },
        onAddressChange = { scope.launch { repository.set(schema.gitHubProxyAddress, it) } }
    )
    if (confirming) {
        GitHubProxyConsentDialog(
            address = address,
            onEnable = {
                confirming = false
                scope.launch { repository.set(schema.gitHubProxyEnabled, true) }
            },
            onDismiss = { confirming = false }
        )
    }
}
