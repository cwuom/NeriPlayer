package moe.ouom.neriplayer.ui.screen.tab.settings.update

import android.content.Intent
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.core.update.AppUpdateManager
import moe.ouom.neriplayer.data.model.settings.update.AppUpdateChannel
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.ui.screen.tab.settings.component.AutoSettingSpecSwitchItem
import moe.ouom.neriplayer.ui.screen.tab.settings.component.rememberAutoSettingSpecRepository
import moe.ouom.neriplayer.ui.screen.tab.settings.page.miuixSettingsSectionCardItem
import moe.ouom.neriplayer.util.platform.tryStartActivity

internal class AppUpdatePageHighlight(
    val targetId: String?,
    val pulse: Int,
    val onFinished: (() -> Unit)?
)

internal fun LazyListScope.settingsAppUpdatePageItems(highlight: AppUpdatePageHighlight) {
    miuixSettingsSectionCardItem("AppUpdate:status") {
        AppUpdateStatusSection()
    }
    miuixSettingsSectionCardItem("AppUpdate:settings") {
        AppUpdateSettingsSection(highlight)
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

    AppUpdateStatusCard(
        state = state,
        channel = AppUpdateChannel.fromStorage(channelValue),
        deltaEnabled = deltaEnabled,
        actions = AppUpdateStatusActions(
            onCheck = manager::check,
            onUpdate = manager::downloadAndInstall,
            onCancel = manager::cancelDownload,
            onRetry = manager::retryInstall,
            onOpenReleasePage = { url -> context.tryStartActivity(Intent(Intent.ACTION_VIEW, url.toUri())) }
        )
    )
}

@Composable
private fun AppUpdateSettingsSection(highlight: AppUpdatePageHighlight) {
    val context = LocalContext.current
    val manager = remember(context) { AppUpdateManager.get(context) }
    val repository = rememberAutoSettingSpecRepository()
    val scope = rememberCoroutineScope()
    val schema = AutoSettingsSchema.appUpdate
    val channelValue by remember(repository) { repository.flow(schema.updateChannel) }.collectAsState(null)
    val channel = AppUpdateChannel.fromStorage(channelValue)

    // 自动检查只决定启动时是否联网提醒，手动检查、通道与增量设置始终可用
    AutoSettingSpecSwitchItem(
        setting = schema.updateCheckEnabled,
        repository = repository,
        highlightTargetId = highlight.targetId,
        highlightPulse = highlight.pulse,
        onHighlightFinished = highlight.onFinished
    )
    AppUpdateChannelSetting(
        channel = channel,
        onChannelChange = { requested ->
            scope.launch {
                repository.set(schema.updateChannel, requested.storageValue)
                manager.discardResult()
            }
        },
        highlightTargetId = highlight.targetId,
        highlightPulse = highlight.pulse,
        onHighlightFinished = highlight.onFinished
    )
    AutoSettingSpecSwitchItem(
        setting = schema.deltaUpdateEnabled,
        repository = repository,
        highlightTargetId = highlight.targetId,
        highlightPulse = highlight.pulse,
        onHighlightFinished = highlight.onFinished
    )
    if (channel.isPreview) {
        Text(
            text = stringResource(R.string.app_update_preview_manual_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
        )
    }
}
