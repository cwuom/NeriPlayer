package moe.ouom.neriplayer.ui.screen.mod

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.mod.manifest.ModManifest
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.manifest.ModPermissionRisk
import moe.ouom.neriplayer.mod.manifest.NetworkRule
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsSwitch
import moe.ouom.neriplayer.ui.screen.tab.settings.page.MiuixSettingsSectionIntro

/** 一个模组申请的权限，分成“需要留意”和“一般权限”两组，让用户先看重要的 */
internal class ModPermissionGroups(manifest: ModManifest) {
    val risky: List<ModPermission>
    val ordinary: List<ModPermission>

    init {
        val (high, others) = manifest.requestedPermissions.partition {
            modPermissionRisk(manifest, it) == ModPermissionRisk.High
        }
        risky = high
        ordinary = others
    }
}

@Composable
internal fun ModPermissionGroup(
    title: String,
    permissions: List<ModPermission>,
    hosts: List<String>,
    granted: (ModPermission) -> Boolean,
    onChange: (ModPermission, Boolean) -> Unit,
    warning: Boolean = false,
    isNew: (ModPermission) -> Boolean = { false }
) {
    if (permissions.isEmpty()) return
    MiuixSettingsSectionIntro(title)
    permissions.forEach { permission ->
        val checked = granted(permission)
        ModRow(
            title = stringResource(modPermissionText(permission).title),
            description = stringResource(modPermissionText(permission, hosts).description),
            modifier = Modifier.toggleable(checked, role = Role.Switch) { onChange(permission, it) },
            leading = { ModIconTile(modPermissionIcon(permission), warning = warning) },
            below = { ModPermissionTags(permission, hosts, isNew(permission)) },
            trailing = { MiuixSettingsSwitch(checked = checked, onCheckedChange = null) }
        )
    }
}

/** 联网权限下面列出具体主机，用户据此判断请求会发到哪里 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ModPermissionTags(permission: ModPermission, hosts: List<String>, isNew: Boolean) {
    val shown = if (permission == ModPermission.Network) hosts else emptyList()
    if (shown.isEmpty() && !isNew) return
    FlowRow(
        Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        if (isNew) ModTag(stringResource(CoreCommonR.string.mod_permission_new), warning = true)
        if (NetworkRule.ANY in shown) ModTag(stringResource(CoreCommonR.string.mod_hosts_any), warning = true)
        else shown.forEach { ModTag(it) }
    }
}
