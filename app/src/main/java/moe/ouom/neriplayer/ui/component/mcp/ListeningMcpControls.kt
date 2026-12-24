package moe.ouom.neriplayer.ui.component.mcp

import android.content.ClipData
import android.content.ClipboardManager
import android.content.res.Resources
import android.os.PersistableBundle
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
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
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.io.IOException
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.R
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.mcp.ListeningMcpService
import moe.ouom.neriplayer.core.mcp.McpAccessToken
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.data.settings.SettingsRepository
import moe.ouom.neriplayer.ksp.annotations.AutoSettingSpec
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenu
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenuItem
import moe.ouom.neriplayer.ui.component.overlay.ScrollableDialogColumn
import moe.ouom.neriplayer.ui.feedback.AppFeedback
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.haptic.HapticTextButton
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsDialog
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsSwitch
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextField
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope

@Composable
internal fun ListeningMcpDialog(repository: SettingsRepository, onDismiss: () -> Unit) {
    val setting = AutoSettingsSchema.network.listeningMcpPort
    val stored by remember(repository) { repository.settingFlow(setting) }.collectAsStateWithLifecycle(initialValue = null)
    val mods by remember(repository) { repository.settingFlow(AutoSettingsSchema.network.listeningMcpMods) }
        .collectAsStateWithLifecycle(initialValue = false)
    val usbOnly by remember(repository) { repository.settingFlow(AutoSettingsSchema.network.listeningMcpUsbOnly) }
        .collectAsStateWithLifecycle(initialValue = false)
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
                    key(address) { ListeningMcpConnection(address, mods) }
                }
                McpDialogSwitch(R.string.mcp_mods, R.string.mcp_mods_desc, mods, rememberMcpSwitch(repository, AutoSettingsSchema.network.listeningMcpMods))
                if (address == null) McpDialogSwitch(
                    R.string.mcp_usb, R.string.mcp_usb_desc, usbOnly,
                    rememberMcpSwitch(repository, AutoSettingsSchema.network.listeningMcpUsbOnly),
                    // 启动时读的是这一刻的值，这时再改就和实际开放的范围对不上了
                    enabled = !status.starting
                )
                if (mods && address != null) McpRecentActions()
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

/** 正在处理时不再接受新的点击，[message] 是上一次的结果 */
private class McpTokenActions(val busy: Boolean, val message: Int, val run: (reset: Boolean, onToken: (String) -> Unit) -> Unit)

@Composable
private fun rememberTokenActions(): McpTokenActions {
    val context = LocalContext.current
    val scope = rememberStorageSafeScope()
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableIntStateOf(0) }
    return McpTokenActions(busy, message) { reset, onToken ->
        if (busy) return@McpTokenActions
        busy = true
        scope.launch {
            message = try {
                onToken(withContext(Dispatchers.IO) { McpAccessToken.get(context.applicationContext, reset) })
                if (reset) R.string.mcp_reset_done else R.string.toast_copied
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                R.string.mcp_token_failed
            } finally {
                busy = false
            }
        }
    }
}

@Composable
private fun ListeningMcpConnection(address: String, mods: Boolean) {
    val context = LocalContext.current
    val token = rememberTokenActions()
    var menuOpen by remember { mutableStateOf(false) }
    val copy = { clip: ClipData -> context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip) }

    Text(address, modifier = Modifier.fillMaxWidth())
    // 只听本机地址时，电脑要先转发端口才连得上
    if (LOOPBACK in address) Text(
        usbForwardCommand(address), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        HapticTextButton(
            onClick = { token.run(false) { copy(listeningMcpPromptClip(context.resources, address, it, mods)) } }, enabled = !token.busy,
            modifier = Modifier.weight(1f), contentPadding = PaddingValues(vertical = 8.dp)
        ) {
            Text(stringResource(R.string.mcp_copy_prompt), modifier = Modifier.fillMaxWidth())
        }
        Box {
            HapticIconButton(onClick = { menuOpen = true }, enabled = !token.busy) {
                Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.common_more_options))
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(text = { Text(stringResource(R.string.mcp_copy_config)) }, onClick = {
                    menuOpen = false
                    token.run(false) { copy(sensitiveClip(context.resources, mcpClientConfig(address, it))) }
                })
                DropdownMenuItem(text = { Text(stringResource(R.string.mcp_reset)) }, onClick = {
                    menuOpen = false
                    token.run(true) {}
                })
            }
        }
    }
    if (token.message != 0) Text(stringResource(token.message))
}

/** AI 做过什么要让人看得见 */
@Composable
private fun McpRecentActions() {
    val actions by AppContainer.mods.workshop.actions.collectAsStateWithLifecycle()
    if (actions.isEmpty()) return
    Text(stringResource(R.string.mcp_recent), style = MaterialTheme.typography.labelMedium)
    actions.take(SHOWN_ACTIONS).forEach { action ->
        val time = remember(action.id) { DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(action.time)) }
        val done = stringResource(ACTION_TEXTS[action.tool] ?: R.string.mcp_action_other)
        Text(
            listOf(time, done, action.mod).filter(String::isNotEmpty).joinToString("  "), maxLines = 1, overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodySmall,
            color = if (action.failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun McpDialogSwitch(title: Int, description: Int, checked: Boolean, onChange: (Boolean) -> Unit, enabled: Boolean = true) = Row(
    Modifier.fillMaxWidth().toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange).padding(vertical = 6.dp),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)
) {
    Column(Modifier.weight(1f)) {
        Text(stringResource(title), style = MaterialTheme.typography.bodyLarge)
        Text(stringResource(description), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    MiuixSettingsSwitch(checked = checked, onCheckedChange = null, enabled = enabled)
}

@Composable
internal fun rememberMcpSwitch(repository: SettingsRepository, setting: AutoSettingSpec<Boolean>): (Boolean) -> Unit {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val resources = LocalResources.current
    return { value ->
        scope.launch {
            try {
                repository.setSetting(setting, value)
            } catch (error: IOException) {
                AppFeedback.showToast(context, resources.getString(R.string.toast_save_failed, error.localizedMessage.orEmpty()))
            }
        }
    }
}

internal fun usbForwardCommand(address: String): String {
    val port = address.substringAfterLast(':').substringBefore('/')
    return "adb forward tcp:$port tcp:$port"
}

/** 大多数支持 MCP 的客户端都认这一种写法 */
internal fun mcpClientConfig(address: String, token: String): String = """
    {
      "mcpServers": {
        "neriplayer": {
          "type": "http",
          "url": "$address",
          "headers": { "Authorization": "Bearer $token" }
        }
      }
    }
""".trimIndent()

internal fun listeningMcpPromptClip(resources: Resources, address: String, token: String, mods: Boolean = false): ClipData {
    val prompt = resources.getString(R.string.mcp_prompt, address, token)
    return sensitiveClip(resources, if (mods) prompt + "\n" + resources.getString(R.string.mcp_prompt_mods) else prompt)
}

private fun sensitiveClip(resources: Resources, text: String): ClipData =
    ClipData.newPlainText(resources.getString(R.string.mcp_share), text).apply {
        description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
    }

private const val LOOPBACK = "127.0.0.1"
private const val SHOWN_ACTIONS = 5
internal val ACTION_TEXTS = mapOf(
    "mod_guide" to R.string.mcp_action_guide,
    "mod_list" to R.string.mcp_action_list,
    "mod_read" to R.string.mcp_action_read,
    "mod_check" to R.string.mcp_action_check,
    "mod_write" to R.string.mcp_action_write,
    "mod_edit" to R.string.mcp_action_edit,
    "mod_run" to R.string.mcp_action_run,
    "mod_logs" to R.string.mcp_action_logs,
    "mod_trace" to R.string.mcp_action_trace,
    "mod_api" to R.string.mcp_action_api,
    "mod_icon" to R.string.mcp_action_icon,
    "mod_texts" to R.string.mcp_action_texts,
    "mod_undo" to R.string.mcp_action_undo,
    "mod_preview" to R.string.mcp_action_preview,
    "mod_settings" to R.string.mcp_action_settings,
    "mod_storage" to R.string.mcp_action_storage,
    "mod_files" to R.string.mod_mcp_files,
    "mod_rename_file" to R.string.mod_mcp_rename_file,
    "mod_delete_file" to R.string.mod_mcp_delete_file
)
