package moe.ouom.neriplayer.ui.screen.tab.settings.network

import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.common.R
import moe.ouom.neriplayer.core.mcp.ListeningMcpService
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.data.settings.SettingsRepository
import moe.ouom.neriplayer.ui.component.mcp.ListeningMcpControls
import moe.ouom.neriplayer.ui.component.overlay.ScrollableDialogColumn
import moe.ouom.neriplayer.ui.screen.tab.settings.component.AutoSettingSpecListItem
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.*

@Composable
internal fun ListeningMcpSettings(
    repository: SettingsRepository,
    highlightTargetId: String?,
    highlightPulse: Int,
    onHighlightFinished: () -> Unit
) {
    val setting = AutoSettingsSchema.network.listeningMcpPort
    val stored by remember(repository) { repository.settingFlow(setting) }.collectAsStateWithLifecycle(initialValue = null)
    val status by ListeningMcpService.status.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var show by rememberSaveable { mutableStateOf(false) }
    val address = status.address
    val error = status.error
    AutoSettingSpecListItem(
        setting = setting,
        enabled = stored != null,
        supportingContent = { Text(address ?: stringResource(error ?: if (status.starting) R.string.mcp_starting else R.string.mcp_desc)) },
        trailingContent = {
            MiuixSettingsSwitch(checked = address != null, enabled = !status.starting && stored != null,
                onCheckedChange = { on ->
                    if (on) stored?.let { ListeningMcpService.start(context, it) } else ListeningMcpService.stop(context)
                })
        },
        highlightTargetId = highlightTargetId, highlightPulse = highlightPulse, onHighlightFinished = onHighlightFinished,
        onClick = { show = true }
    )
    if (show) {
        MiuixSettingsDialog(onDismissRequest = { show = false }, title = { Text(stringResource(R.string.mcp_title)) },
            text = { ScrollableDialogColumn { ListeningMcpControls(repository) } },
            confirmButton = { MiuixSettingsTextButton(onClick = { show = false }, text = { Text(stringResource(R.string.action_close)) }) }
        )
    }
}
