package moe.ouom.neriplayer.ui.screen.mod

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.mod.ModInstallPreview
import moe.ouom.neriplayer.mod.manifest.ModKind
import moe.ouom.neriplayer.mod.manifest.ModManifest
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledModalBottomSheet
import moe.ouom.neriplayer.ui.component.sheet.bottomSheetScrollGuard
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsButton
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsOutlinedButton

/** 安装和更新共用的确认面板。按钮固定在底部，权限再多也不用滚到最后才能决定 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ModInstallSheet(
    preview: ModInstallPreview, onDismiss: () -> Unit, fromAssistant: Boolean = false, onInstall: (Set<ModPermission>) -> Unit
) {
    var grants by remember(preview) { mutableStateOf(defaultModGrants(preview)) }
    var looking by remember(preview) { mutableStateOf(false) }
    val sizes = preview.code.sizes
    val summary = packageSummary(sizes.size, sizes.values.sum())
    DensityScaledModalBottomSheet(onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().bottomSheetScrollGuard()) {
            Column(
                Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                ModSheetHeader(preview.manifest)
                if (fromAssistant) ModSheetNote(stringResource(CoreCommonR.string.mod_proposal_note), warning = true)
                ModSheetNotes(preview)
                if (sizes.size > 1) ModPackageRow(summary) { looking = true }
                ModSheetPermissions(preview, grants) { permission, granted ->
                    grants = if (granted) grants + permission else grants - permission
                }
            }
            ModSheetActions(preview.isUpdate, onDismiss) { onInstall(grants) }
        }
    }
    // 盖在确认面板上面，看完回来刚才的选择都还在
    if (looking) ModPackageBrowser(preview.code, summary) { looking = false }
}

@Composable
internal fun ModSheetHeader(manifest: ModManifest) = Column(
    Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(14.dp)
) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        ModAvatar(manifest, 56.dp)
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(manifest.name, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                modByline(manifest), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        }
    }
    if (manifest.description.isNotBlank()) Text(manifest.description, style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun ModSheetNotes(preview: ModInstallPreview) {
    ModSheetNote(stringResource(CoreCommonR.string.mod_confirm_notice))
    if (preview.manifest.kind == ModKind.Lx) ModSheetNote(stringResource(CoreCommonR.string.mod_confirm_lx))
    if (preview.isUpdate && preview.newHosts.isNotEmpty()) ModSheetNote(
        stringResource(CoreCommonR.string.mod_new_hosts, preview.newHosts.joinToString("、")), warning = true
    )
}

@Composable
private fun ModSheetNote(text: String, warning: Boolean = false) {
    val color = if (warning) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
    Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(Icons.Outlined.Shield, contentDescription = null, Modifier.size(16.dp), tint = color)
        Text(text, style = MaterialTheme.typography.bodySmall, color = color)
    }
}

@Composable
private fun ModSheetPermissions(
    preview: ModInstallPreview, grants: Set<ModPermission>, onChange: (ModPermission, Boolean) -> Unit
) {
    val manifest = preview.manifest
    val groups = remember(manifest) { ModPermissionGroups(manifest) }
    if (manifest.requestedPermissions.isEmpty()) {
        ModSheetNote(stringResource(CoreCommonR.string.mod_permissions_none))
        return
    }
    val isNew = { permission: ModPermission -> preview.isUpdate && permission in preview.newPermissions }
    ModPermissionGroup(
        stringResource(CoreCommonR.string.mod_permissions_risky), groups.risky, manifest.networkHosts,
        granted = { it in grants }, onChange = onChange, warning = true, isNew = isNew
    )
    ModPermissionGroup(
        stringResource(CoreCommonR.string.mod_permissions_ordinary), groups.ordinary, manifest.networkHosts,
        granted = { it in grants }, onChange = onChange, isNew = isNew
    )
}

@Composable
private fun ModSheetActions(isUpdate: Boolean, onDismiss: () -> Unit, onConfirm: () -> Unit) = Row(
    Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)
) {
    val height = Modifier.heightIn(min = 50.dp)
    MiuixSettingsOutlinedButton(onDismiss, height.weight(1f)) { Text(stringResource(CoreCommonR.string.action_cancel)) }
    MiuixSettingsButton(onConfirm, height.weight(1.6f)) {
        Text(stringResource(if (isUpdate) CoreCommonR.string.mod_action_update else CoreCommonR.string.mod_action_install))
    }
}
