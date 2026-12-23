package moe.ouom.neriplayer.ui.screen.mod

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.MenuBook
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.mod.manifest.ModKind
import moe.ouom.neriplayer.mod.manifest.ModManifest
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.ui.component.control.CircularProgressIndicator
import moe.ouom.neriplayer.ui.feedback.launchOrShowUnavailable
import moe.ouom.neriplayer.ui.feedback.startActivityOrShowUnavailable
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsSwitch
import moe.ouom.neriplayer.ui.screen.tab.settings.page.LocalSettingsPageNavigator
import moe.ouom.neriplayer.ui.screen.tab.settings.page.MiuixSettingsSectionIntro
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsPage

private const val DOCUMENTATION_URL = "https://github.com/cwuom/NeriPlayer/tree/master/docs/mod"

/** 洛雪脚本不在这里单独列出，它们归“洛雪音源”管，在那个模组的页面里导入和开关 */
internal fun LazyListScope.modListPageItems(state: ModsPageState) {
    val (bundled, installed) = state.mods.filter { it.manifest.kind != ModKind.Lx }.partition(InstalledMod::bundled)
    modCard("add") { ModAddActions(state) }
    if (installed.isNotEmpty()) modCard("installed") { ModGroupRows(CoreCommonR.string.mod_section_installed, installed, state) }
    if (bundled.isNotEmpty()) modCard("bundled") { ModGroupRows(CoreCommonR.string.mod_section_bundled, bundled, state) }
}

@Composable
private fun ModGroupRows(title: Int, mods: List<InstalledMod>, state: ModsPageState) {
    val navigate = LocalSettingsPageNavigator.current
    MiuixSettingsSectionIntro(stringResource(title))
    mods.forEach { mod ->
        ModListRow(mod, onEnabledChange = { state.viewModel.setEnabled(mod.id, it) }) {
            state.selectedId = mod.id
            navigate?.invoke(SettingsPage.ModDetail)
        }
    }
}

/** 选脚本文件。不同文件管理器给出的类型五花八门，这里不按类型过滤，内容由解析器核对 */
@Composable
internal fun rememberModFilePicker(state: ModsPageState): () -> Unit {
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(state.viewModel::openFile)
    }
    return { if (!state.busy) picker.launchOrShowUnavailable(context, arrayOf("*/*")) }
}

@Composable
private fun ModAddActions(state: ModsPageState) = Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 8.dp)) {
    val context = LocalContext.current
    ModAddAction(Icons.Outlined.FolderOpen, CoreCommonR.string.mod_install_file, state.busy, rememberModFilePicker(state))
    ModAddAction(Icons.Outlined.Link, CoreCommonR.string.mod_install_url) { if (!state.busy) state.askForUrl() }
    ModAddAction(Icons.Outlined.Add, CoreCommonR.string.mod_create, onClick = state.editor::create)
    ModAddAction(Icons.Outlined.MenuBook, CoreCommonR.string.mod_documentation) {
        context.startActivityOrShowUnavailable(Intent(Intent.ACTION_VIEW, DOCUMENTATION_URL.toUri()))
    }
}

@Composable
private fun RowScope.ModAddAction(icon: ImageVector, title: Int, busy: Boolean = false, onClick: () -> Unit) = Column(
    Modifier.weight(1f).clip(RoundedCornerShape(16.dp)).clickable(role = Role.Button, onClick = onClick)
        .padding(horizontal = 2.dp, vertical = 10.dp),
    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)
) {
    Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) {
        if (busy) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp) else ModIconTile(icon, 44.dp)
    }
    Text(stringResource(title), style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center)
}

@Composable
internal fun ModChevron() = Icon(
    Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null,
    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.64f)
)

/** 自带模组全是同一个作者，说明比署名有用；用户装的则要看得出是谁写的 */
@Composable
internal fun ModListRow(mod: InstalledMod, onEnabledChange: (Boolean) -> Unit, onOpen: () -> Unit) = ModRow(
    title = mod.manifest.name,
    description = if (mod.bundled) mod.manifest.description else modByline(mod.manifest),
    descriptionLines = 2,
    leading = { ModAvatar(mod.manifest, 44.dp) },
    below = {
        when {
            mod.halt != null -> ModTag(stringResource(CoreCommonR.string.mod_status_halted), warning = true)
            mod.edited -> ModTag(stringResource(CoreCommonR.string.mod_edited))
            !mod.bundled -> ModCapabilityIcons(mod)
        }
    },
    onClick = onOpen
) { MiuixSettingsSwitch(checked = mod.switchedOn, onCheckedChange = onEnabledChange) }

@Composable
private fun ModCapabilityIcons(mod: InstalledMod) {
    val capabilities = modCapabilities(mod)
    if (capabilities.isEmpty()) return
    Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        capabilities.forEach { capability ->
            Icon(
                modPermissionIcon(capability), stringResource(modPermissionText(capability).title), Modifier.size(15.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (mod.running) 0.9f else 0.4f)
            )
        }
    }
}

@Composable
internal fun modByline(manifest: ModManifest): String = listOfNotNull(
    manifest.author.ifBlank { null },
    manifest.version.ifBlank { null },
    if (manifest.kind == ModKind.Lx) stringResource(CoreCommonR.string.mod_kind_lx) else null
).joinToString(" · ").ifEmpty { manifest.id }
