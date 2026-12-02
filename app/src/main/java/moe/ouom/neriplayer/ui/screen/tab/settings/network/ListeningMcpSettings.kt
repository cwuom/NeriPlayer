package moe.ouom.neriplayer.ui.screen.tab.settings.network

import android.content.ClipData
import android.content.ClipboardManager
import android.os.PersistableBundle
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.R
import moe.ouom.neriplayer.core.mcp.ListeningMcpService
import moe.ouom.neriplayer.core.mcp.McpAccessToken
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.data.settings.SettingsRepository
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
    val scope = rememberCoroutineScope()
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
    if (!show || stored == null) return
    var port by rememberSaveable(stored) { mutableStateOf(stored.toString()) }
    val validPort = port.toIntOrNull()?.takeIf { it in 1..65535 }
    var message by remember { mutableIntStateOf(0) }
    fun token(reset: Boolean) {
        scope.launch {
            try {
                val value = withContext(Dispatchers.IO) { McpAccessToken.get(context.applicationContext, reset) }
                if (reset) message = R.string.mcp_reset_done else {
                    val clip = ClipData.newPlainText("Authorization", value)
                    clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
                    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
                    message = R.string.toast_copied
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                message = R.string.mcp_token_failed
            }
        }
    }

    MiuixSettingsDialog(onDismissRequest = { show = false }, title = { Text(stringResource(R.string.mcp_title)) },
        text = {
            ScrollableDialogColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.mcp_desc), style = MaterialTheme.typography.bodySmall)
                if (address == null) {
                    MiuixSettingsTextField(value = port, onValueChange = { port = it }, singleLine = true,
                        label = { Text(stringResource(R.string.mcp_port)) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                } else {
                    Text(address)
                    MiuixSettingsTextButton(onClick = {
                        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("MCP", address))
                        message = R.string.toast_copied
                    }, text = { Text(stringResource(R.string.mcp_copy_url)) })
                    MiuixSettingsTextButton(onClick = { token(false) }, text = { Text(stringResource(R.string.mcp_copy_token)) })
                    MiuixSettingsTextButton(onClick = { token(true) }, text = { Text(stringResource(R.string.mcp_reset)) })
                }
                if (error != null) Text(stringResource(error), color = MaterialTheme.colorScheme.error)
                if (message != 0) Text(stringResource(message))
            }
        },
        confirmButton = {
            MiuixSettingsTextButton(enabled = !status.starting && (address != null || validPort != null), onClick = {
                message = 0
                if (address != null) ListeningMcpService.stop(context) else validPort?.let { value ->
                    scope.launch {
                        repository.setSetting(setting, value)
                        ListeningMcpService.start(context, value)
                    }
                }
            }, text = { Text(stringResource(if (address == null) R.string.mcp_start else R.string.mcp_stop)) })
        },
        dismissButton = { MiuixSettingsTextButton(onClick = { show = false }, text = { Text(stringResource(R.string.action_close)) }) }
    )
}
