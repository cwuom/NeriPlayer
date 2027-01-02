package moe.ouom.neriplayer.ui.screen.mod

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.NewReleases
import androidx.compose.material.icons.outlined.ReceiptLong
import androidx.compose.material.icons.outlined.SettingsBackupRestore
import androidx.compose.material.icons.outlined.Timeline
import androidx.compose.material.icons.outlined.Update
import androidx.compose.material.icons.outlined.WebAsset
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.mod.BundledMods
import moe.ouom.neriplayer.mod.manifest.ModKind
import moe.ouom.neriplayer.mod.manifest.ModPageTarget
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.page.ModBars
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.mod.store.ModHalt
import moe.ouom.neriplayer.ui.component.control.CircularProgressIndicator
import moe.ouom.neriplayer.ui.feedback.startActivityOrShowUnavailable
import moe.ouom.neriplayer.ui.screen.mod.account.ModAccountRow
import moe.ouom.neriplayer.ui.screen.mod.account.ModSyncRows
import moe.ouom.neriplayer.ui.screen.mod.account.modSyncs
import moe.ouom.neriplayer.ui.screen.mod.place.modWhereaboutsCard
import moe.ouom.neriplayer.ui.screen.mod.server.ModServerCard
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsInlineMessage
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsSwitch
import moe.ouom.neriplayer.ui.screen.tab.settings.page.MiuixSettingsSectionIntro

internal fun LazyListScope.modDetailPageItems(state: ModsPageState) {
    val mod = state.selectedMod
    if (mod == null) {
        modCard("gone") { MiuixSettingsSectionIntro(stringResource(CoreCommonR.string.mod_not_installed)) }
        return
    }
    modCard("identity") { ModIdentity(mod, state) }
    if (mod.id == BundledMods.LX_HOST) lxHostCards(mod, state)
    if (mod.manifest.settings.isNotEmpty()) modCard("settings") {
        MiuixSettingsSectionIntro(stringResource(CoreCommonR.string.mod_settings_title))
        ModSettingRows(
            mod.manifest.settings, state.settings, running = mod.running, onPress = { AppContainer.mods.pressSetting(mod.id, it) }
        ) { key, value -> state.viewModel.setSetting(mod.id, key, value) }
    }
    val pages = ModBars.listedPages(mod)
    if (pages.isNotEmpty()) modCard("pages") {
        MiuixSettingsSectionIntro(stringResource(CoreCommonR.string.mod_pages_title))
        pages.forEach { page ->
            ModRow(
                page.title, description = page.description, leading = { ModIconTile(rememberModIcon(page.icon) ?: Icons.Outlined.WebAsset) },
                onClick = { AppContainer.mods.openPage(mod.id, ModPageTarget(page.id)) }
            ) { ModChevron() }
        }
    }
    modWhereaboutsCard(mod)
    if (mod.contributions.source?.login != null) modCard("account") {
        ModAccountRow(mod, { ModIconTile(Icons.Outlined.AccountCircle) }, onLogin = { state.dialog = ModDialog.Login })
    }
    if (modSyncs(mod).isNotEmpty()) modCard("sync") { ModSyncRows(mod) }
    mod.contributions.server?.let { server -> modCard("server") { ModServerCard(mod, server) } }
    if (mod.contributions.audio.isNotEmpty() && mod.switchedOn) modCard("sound") { ModSoundRow(mod.id) }
    modCard("permissions") {
        ModPermissions(mod, state)
        ModMutedRows(mod) { state.viewModel.askAgain(mod.id, it) }
    }
    modCard("actions") { ModActions(mod, state) }
}

@Composable
private fun ModIdentity(mod: InstalledMod, state: ModsPageState) = Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        ModAvatar(mod.manifest, 60.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(mod.manifest.name, style = MaterialTheme.typography.titleLarge)
            Text(
                modByline(mod.manifest), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        MiuixSettingsSwitch(checked = mod.switchedOn, onCheckedChange = { state.viewModel.setEnabled(mod.id, it) })
    }
    if (mod.manifest.description.isNotBlank()) Text(
        mod.manifest.description, Modifier.padding(top = 14.dp), style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    ModHaltNotice(mod)
}

@Composable
internal fun ModHaltNotice(mod: InstalledMod, modifier: Modifier = Modifier) {
    if (mod.halt != null) MiuixSettingsInlineMessage(
        stringResource(if (mod.halt == ModHalt.Crashed) CoreCommonR.string.mod_crashed_message else CoreCommonR.string.mod_halted_message, mod.haltMessage),
        isSuccess = false,
        modifier = modifier.padding(top = 12.dp)
    )
}

@Composable
private fun ModPermissions(mod: InstalledMod, state: ModsPageState) {
    val groups = remember(mod.manifest) { ModPermissionGroups(mod.manifest) }
    if (mod.manifest.requestedPermissions.isEmpty()) {
        MiuixSettingsSectionIntro(
            stringResource(CoreCommonR.string.mod_permissions_title), stringResource(CoreCommonR.string.mod_permissions_none)
        )
        return
    }
    val hosts = mod.manifest.networkHosts + mod.serverHosts
    val change = { permission: ModPermission, granted: Boolean -> state.viewModel.setGranted(mod.id, permission, granted) }
    ModPermissionGroup(
        stringResource(CoreCommonR.string.mod_permissions_risky), groups.risky, hosts, mod::isGranted, change, warning = true
    )
    ModPermissionGroup(
        stringResource(CoreCommonR.string.mod_permissions_ordinary), groups.ordinary, hosts, mod::isGranted, change
    )
}

@Composable
internal fun ModActions(mod: InstalledMod, state: ModsPageState) {
    val context = LocalContext.current
    // 洛雪脚本自己发现新版本时会给出说明和下载地址；地址只填进输入框，要不要装由用户决定
    mod.updateNotice?.let { notice ->
        ModRow(
            stringResource(CoreCommonR.string.mod_update_available), description = notice.log,
            leading = { ModIconTile(Icons.Outlined.NewReleases) }, onClick = notice.url?.let { { state.askForUrl(it) } }
        ) { if (notice.url != null) ModChevron() }
    }
    if (mod.manifest.updateUrl.isNotEmpty()) ModRow(
        stringResource(CoreCommonR.string.mod_check_update), leading = { ModIconTile(Icons.Outlined.Update) },
        onClick = { if (!state.busy) state.viewModel.checkUpdate(mod) }
    ) { if (state.busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) }
    if (mod.manifest.homepage.isNotEmpty()) ModRow(
        stringResource(CoreCommonR.string.mod_homepage), description = mod.manifest.homepage,
        leading = { ModIconTile(Icons.Outlined.Home) },
        onClick = { context.startActivityOrShowUnavailable(Intent(Intent.ACTION_VIEW, mod.manifest.homepage.toUri())) }
    ) { ModChevron() }
    ModSourceRows(mod, state)
    ModRow(
        stringResource(CoreCommonR.string.mod_trace), description = stringResource(CoreCommonR.string.mod_trace_desc),
        leading = { ModIconTile(Icons.Outlined.Timeline) }, onClick = { state.dialog = ModDialog.Trace }
    ) { ModChevron() }
    ModRow(
        stringResource(CoreCommonR.string.mod_logs), description = stringResource(CoreCommonR.string.mod_logs_desc),
        leading = { ModIconTile(Icons.Outlined.ReceiptLong) }, onClick = { state.dialog = ModDialog.Logs }
    ) { ModChevron() }
    if (!mod.bundled) ModRow(
        stringResource(if (mod.group == null) CoreCommonR.string.mod_uninstall else CoreCommonR.string.mod_script_remove), warning = true,
        leading = { ModIconTile(Icons.Outlined.DeleteOutline, warning = true) }, onClick = { state.dialog = ModDialog.Uninstall }
    )
}

@Composable
private fun ModSourceRows(mod: InstalledMod, state: ModsPageState) {
    ModRow(
        stringResource(CoreCommonR.string.mod_source_code),
        description = stringResource(
            if (mod.bundled) CoreCommonR.string.mod_source_code_desc_bundled else CoreCommonR.string.mod_source_code_desc
        ),
        leading = { ModIconTile(Icons.Outlined.Code) }, onClick = { state.editor.open(mod) }
    ) { ModChevron() }
    if (mod.files.isNotEmpty()) ModPackageRows(mod) { state.dialog = it }
    if (mod.manifest.kind == ModKind.Neri && mod.id != BundledMods.LX_HOST) ModAssistedRow(mod.assisted) { state.viewModel.setAssisted(mod.id, it) }
    if (mod.bundled && mod.edited) ModRow(
        stringResource(CoreCommonR.string.mod_restore), description = stringResource(CoreCommonR.string.mod_restore_desc),
        leading = { ModIconTile(Icons.Outlined.SettingsBackupRestore) }, onClick = { state.viewModel.restore(mod) }
    )
}

/** 用户打开了“允许 AI 开发模组”以后才有这一项 */
@Composable
private fun ModAssistedRow(assisted: Boolean, onChange: (Boolean) -> Unit) {
    val setting = AutoSettingsSchema.network.listeningMcpMods
    val allowed by remember { AppContainer.settingsRepo.settingFlow(setting) }.collectAsStateWithLifecycle(initialValue = false)
    if (allowed) ModSwitchRow(
        stringResource(CoreCommonR.string.mod_assisted), stringResource(CoreCommonR.string.mod_assisted_desc), assisted, onChange = onChange
    )
}

@Composable
internal fun ModSwitchRow(title: String, description: String, checked: Boolean, inset: Dp = 16.dp, onChange: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().toggleable(checked, role = Role.Switch, onValueChange = onChange)
        .heightIn(min = 60.dp).padding(horizontal = inset, vertical = 10.dp),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)
) {
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
        if (description.isNotBlank()) Text(
            description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
    MiuixSettingsSwitch(checked = checked, onCheckedChange = null)
}
