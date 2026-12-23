package moe.ouom.neriplayer.ui.component.mcp

import android.content.ClipData
import android.content.ClipboardManager
import android.content.res.Resources
import android.os.PersistableBundle
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.R
import moe.ouom.neriplayer.core.mcp.ListeningMcpService
import moe.ouom.neriplayer.core.mcp.McpAccessToken
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.data.settings.SettingsRepository
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenu
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenuItem
import moe.ouom.neriplayer.ui.component.overlay.ScrollableDialogColumn
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.haptic.HapticTextButton
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsDialog
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextField
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope

@Composable
internal fun ListeningMcpDialog(repository: SettingsRepository, onDismiss: () -> Unit) {
    val setting = AutoSettingsSchema.network.listeningMcpPort
    val stored by remember(repository) { repository.settingFlow(setting) }.collectAsStateWithLifecycle(initialValue = null)
    val status by ListeningMcpService.status.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberStorageSafeScope()
    val address = status.address
    var port by rememberSaveable(stored) { mutableStateOf(stored?.toString().orEmpty()) }
    val validPort = port.toIntOrNull()?.takeIf { it in 1..65535 }

    MiuixSettingsDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.mcp_share)) },
        text = {
            ScrollableDialogColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.mcp_desc), style = MaterialTheme.typography.bodySmall)
                if (address == null) {
                    val portLabel = stringResource(R.string.mcp_port)
                    Text(portLabel, style = MaterialTheme.typography.labelMedium)
                    MiuixSettingsTextField(value = port, onValueChange = { port = it }, singleLine = true,
                        modifier = Modifier.semantics { contentDescription = portLabel },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                } else {
                    key(address) { ListeningMcpConnection(address) }
                }
                status.error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            }
        },
        dismissButton = {
            MiuixSettingsTextButton(
                enabled = !status.starting && (address != null || (stored != null && validPort != null)),
                onClick = {
                    if (address != null) ListeningMcpService.stop(context) else validPort?.let { value ->
                        scope.launch {
                            // 端口没存上只影响下次的默认值，本次照常启动
                            try { repository.setSetting(setting, value) } catch (_: IOException) {}
                            ListeningMcpService.start(context, value)
                        }
                    }
                },
                text = { Text(stringResource(if (address == null) R.string.mcp_start else R.string.mcp_stop)) }
            )
        },
        confirmButton = {
            MiuixSettingsTextButton(onClick = onDismiss, text = { Text(stringResource(R.string.action_close)) })
        }
    )
}

@Composable
private fun ListeningMcpConnection(address: String) {
    val context = LocalContext.current
    val scope = rememberStorageSafeScope()
    var menuOpen by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableIntStateOf(0) }
    fun useToken(reset: Boolean) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                val token = withContext(Dispatchers.IO) { McpAccessToken.get(context.applicationContext, reset) }
                if (reset) {
                    message = R.string.mcp_reset_done
                } else {
                    context.getSystemService(ClipboardManager::class.java)
                        .setPrimaryClip(listeningMcpPromptClip(context.resources, address, token))
                    message = R.string.toast_copied
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                message = R.string.mcp_token_failed
            } finally {
                busy = false
            }
        }
    }

    Text(address, modifier = Modifier.fillMaxWidth())
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        HapticTextButton(onClick = { useToken(false) }, enabled = !busy, modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(vertical = 8.dp)) {
            Text(stringResource(R.string.mcp_copy_prompt), modifier = Modifier.fillMaxWidth())
        }
        Box {
            HapticIconButton(onClick = { menuOpen = true }, enabled = !busy) {
                Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.common_more_options))
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(text = { Text(stringResource(R.string.mcp_reset)) }, onClick = {
                    menuOpen = false
                    useToken(true)
                })
            }
        }
    }
    if (message != 0) Text(stringResource(message))
}

internal fun listeningMcpPromptClip(resources: Resources, address: String, token: String): ClipData {
    val prompt = resources.getString(R.string.mcp_prompt, address, token)
    return ClipData.newPlainText(resources.getString(R.string.mcp_share), prompt).apply {
        description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
    }
}
