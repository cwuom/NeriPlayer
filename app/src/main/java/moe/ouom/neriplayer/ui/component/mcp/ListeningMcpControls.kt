package moe.ouom.neriplayer.ui.component.mcp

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
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsDialog
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextField

@Composable
internal fun ListeningMcpDialog(repository: SettingsRepository, onDismiss: () -> Unit) {
    MiuixSettingsDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.mcp_share)) },
        text = { ListeningMcpControls(repository) },
        confirmButton = {
            MiuixSettingsTextButton(onClick = onDismiss, text = { Text(stringResource(R.string.action_close)) })
        }
    )
}

@Composable
private fun ListeningMcpControls(repository: SettingsRepository) {
    val setting = AutoSettingsSchema.network.listeningMcpPort
    val stored by remember(repository) { repository.settingFlow(setting) }.collectAsStateWithLifecycle(initialValue = null)
    val status by ListeningMcpService.status.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val address = status.address
    val error = status.error
    var port by rememberSaveable(stored) { mutableStateOf(stored?.toString().orEmpty()) }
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
        MiuixSettingsTextButton(enabled = stored != null && !status.starting && (address != null || validPort != null), onClick = {
            message = 0
            if (address != null) ListeningMcpService.stop(context) else validPort?.let { value ->
                scope.launch {
                    repository.setSetting(setting, value)
                    ListeningMcpService.start(context, value)
                }
            }
        }, text = { Text(stringResource(if (address == null) R.string.mcp_start else R.string.mcp_stop)) })
    }
}
