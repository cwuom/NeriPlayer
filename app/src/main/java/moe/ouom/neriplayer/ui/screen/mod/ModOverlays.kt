package moe.ouom.neriplayer.ui.screen.mod

import android.content.ClipboardManager
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.mod.ModInstallPreview
import moe.ouom.neriplayer.mod.manifest.ModKind
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.manifest.ModPermissionRisk
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.ui.component.overlay.DialogMessage
import moe.ouom.neriplayer.ui.playback.visual.mod.OriginalAppText
import moe.ouom.neriplayer.ui.screen.mod.account.ModLoginDialog
import moe.ouom.neriplayer.ui.screen.mod.create.ModCreateHost
import moe.ouom.neriplayer.ui.screen.mod.editor.ModEditorHost
import moe.ouom.neriplayer.ui.screen.mod.editor.modLogText
import moe.ouom.neriplayer.ui.screen.mod.reference.ModReferenceHost
import moe.ouom.neriplayer.ui.screen.mod.trace.ModTraceHost
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsButton
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsDialog
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsDialogContent
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextField
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsPage
import moe.ouom.neriplayer.ui.util.copyPlainTextSafely

@Composable
internal fun ModOverlays(state: ModsPageState, activePage: SettingsPage?) {
    if (activePage != SettingsPage.Mods && activePage != SettingsPage.ModDetail) return
    val preview by state.viewModel.preview.collectAsStateWithLifecycle()
    val close = { state.dialog = null }
    OriginalAppText {
        preview?.let { ModInstallSheet(it, state.viewModel::dismissPreview) { grants -> state.viewModel.install(it, grants) } }
        state.script?.let { LxScriptSheet(it, state) { state.scriptId = null } }
        val mod = state.dialogMod
        when (state.dialog) {
            ModDialog.Url -> ModUrlDialog(state, close)
            ModDialog.Uninstall -> if (mod != null) ModUninstallDialog(mod, close) { state.viewModel.uninstall(mod.id) }
            ModDialog.Logs -> if (mod != null) ModLogsDialog(mod, close)
            ModDialog.Trace -> if (mod != null) ModTraceHost(mod, state.editor, close)
            ModDialog.Login -> if (mod != null) ModLoginDialog(mod, onDismiss = close)
            ModDialog.Files -> if (mod != null) ModPackageFiles(mod, close)
            ModDialog.Export -> if (mod != null) ModPackageExport(mod, close)
            null -> Unit
        }
        if (state.readingReference) ModReferenceHost(state.editor, state.editor::create) { state.readingReference = false }
        ModCreateHost(state.create, state.editor)
        ModEditorHost(state.editor)
    }
}

private val askedWhenUsed = setOf(ModPermission.Vibrate, ModPermission.Sound, ModPermission.Volume, ModPermission.DownloadsRead)

/**
 * 安装页默认勾选哪些权限
 *
 * 高风险的不替用户勾，震动、提示音、音量和下载记录等真的用到时再问。更新时沿用原来的选择，新增的一律不勾。洛雪脚本只有联网和音源两项，
 * 缺一项就完全不能用，所以默认勾上，同时写明它能访问任意网址
 */
internal fun defaultModGrants(preview: ModInstallPreview): Set<ModPermission> {
    val requested = preview.manifest.requestedPermissions
    val installed = preview.installed
    return when {
        installed != null -> requested.filterTo(HashSet(), installed::isGranted) - preview.newPermissions
        preview.manifest.kind == ModKind.Lx -> requested
        else -> requested.filterTo(HashSet()) { it !in askedWhenUsed && modPermissionRisk(preview.manifest, it) != ModPermissionRisk.High }
    }
}

@Composable
private fun ModUrlDialog(state: ModsPageState, onDismiss: () -> Unit) = MiuixSettingsDialog(
    onDismissRequest = onDismiss,
    title = { Text(stringResource(CoreCommonR.string.mod_install_url)) },
    text = {
        MiuixSettingsDialogContent {
            Text(stringResource(CoreCommonR.string.mod_url_hint))
            MiuixSettingsTextField(
                value = state.urlDraft, onValueChange = { state.urlDraft = it }, singleLine = true,
                modifier = Modifier.fillMaxWidth(), placeholder = { Text("https://") }
            )
        }
    },
    confirmButton = {
        MiuixSettingsButton(
            onClick = {
                state.viewModel.openUrl(state.urlDraft)
                onDismiss()
            },
            enabled = state.urlDraft.isNotBlank()
        ) { Text(stringResource(CoreCommonR.string.mod_url_load)) }
    },
    dismissButton = { MiuixSettingsTextButton(onClick = onDismiss) { Text(stringResource(CoreCommonR.string.action_cancel)) } }
)

@Composable
private fun ModUninstallDialog(mod: InstalledMod, onDismiss: () -> Unit, onUninstall: () -> Unit) = MiuixSettingsDialog(
    onDismissRequest = onDismiss,
    title = { Text(stringResource(CoreCommonR.string.mod_uninstall_title, mod.manifest.name)) },
    text = { DialogMessage(stringResource(CoreCommonR.string.mod_uninstall_message)) },
    confirmButton = {
        MiuixSettingsButton(onClick = {
            onUninstall()
            onDismiss()
        }) { Text(stringResource(CoreCommonR.string.mod_uninstall)) }
    },
    dismissButton = { MiuixSettingsTextButton(onClick = onDismiss) { Text(stringResource(CoreCommonR.string.action_cancel)) } }
)

@Composable
private fun ModLogsDialog(mod: InstalledMod, onDismiss: () -> Unit) {
    val logs = AppContainer.mods.manager.logs
    val revision by logs.revision.collectAsStateWithLifecycle()
    val lines = remember(revision, mod.id) { logs.of(mod.id).asReversed() }
    val context = LocalContext.current
    MiuixSettingsDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(CoreCommonR.string.mod_logs)) },
        text = {
            if (lines.isEmpty()) Text(stringResource(CoreCommonR.string.mod_logs_empty))
            else LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
                items(lines, key = { it.sequence }) { line ->
                    Text(
                        modLogText(line), Modifier.padding(vertical = 2.dp),
                        color = if (line.level == 'e') MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                        fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        },
        confirmButton = { MiuixSettingsButton(onClick = onDismiss) { Text(stringResource(CoreCommonR.string.action_close)) } },
        dismissButton = {
            MiuixSettingsTextButton(enabled = lines.isNotEmpty(), onClick = {
                context.getSystemService(ClipboardManager::class.java)
                    ?.copyPlainTextSafely("mod_logs", lines.joinToString("\n", transform = ::modLogText))
            }) { Text(stringResource(CoreCommonR.string.mod_logs_copy)) }
        }
    )
}
