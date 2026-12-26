package moe.ouom.neriplayer.ui.bigscreen.mod

import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.mod.BundledMods
import moe.ouom.neriplayer.mod.manifest.ModKind
import moe.ouom.neriplayer.mod.manifest.ModManifest
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.mod.store.LxMode
import moe.ouom.neriplayer.mod.store.ModHalt
import moe.ouom.neriplayer.ui.bigscreen.component.BigOptionRow
import moe.ouom.neriplayer.ui.bigscreen.component.BigSectionTitle
import moe.ouom.neriplayer.ui.bigscreen.component.BigText
import moe.ouom.neriplayer.ui.bigscreen.component.LocalBigSpace
import moe.ouom.neriplayer.ui.bigscreen.shell.LocalBigScreen
import moe.ouom.neriplayer.ui.component.focus.readingStop
import moe.ouom.neriplayer.ui.playback.visual.mod.OriginalAppText
import moe.ouom.neriplayer.ui.playback.visual.mod.manifestIconVector
import moe.ouom.neriplayer.ui.screen.mod.modByline
import moe.ouom.neriplayer.ui.viewmodel.mod.ModsViewModel

/** 洛雪脚本单独排在一起，它们归“洛雪音源”管 */
internal class BigModGroups(mods: List<InstalledMod>, car: Boolean) {
    val scripts = mods.filter { it.manifest.kind == ModKind.Lx }
    val host = mods.firstOrNull { it.id == BundledMods.LX_HOST }
    val installed = mods.filter { !it.bundled && it.manifest.kind != ModKind.Lx }

    /** 车机的界面不画动效，开着车也不该看，列出来只会让人以为坏了 */
    val bundled = mods.filter { it.bundled && it != host && !(car && ModPermission.Effect in it.manifest.requestedPermissions) }
}

/** 装模组、开关模组。权限说明只能是应用自己写的，模组改不到这里的字 */
@Composable
internal fun BigModRows() = OriginalAppText {
    val screen = LocalBigScreen.current
    val vm: ModsViewModel = viewModel { ModsViewModel() }
    val mods by vm.mods.collectAsStateWithLifecycle()
    val resources = LocalResources.current
    LaunchedEffect(vm, resources) { vm.messages.collect { screen.tell(it.resolve(resources)) } }
    BigModConfirmHost(vm)
    val install = stringResource(AppR.string.tv_mod_install)
    BigOptionRow(
        title = install, summary = stringResource(AppR.string.tv_mod_install_desc), icon = Icons.Rounded.Add, focusKey = "mod_install",
        onClick = { screen.panels.show(install) { BigModInstall(vm) } }
    )
    val car = LocalBigSpace.current.touch
    val groups = remember(mods, car) { BigModGroups(mods, car) }
    BigModGroup(CoreCommonR.string.mod_section_installed, groups.installed, vm)
    BigModScripts(groups, vm)
    BigModGroup(CoreCommonR.string.mod_section_bundled, groups.bundled, vm)
}

@Composable
private fun BigModGroup(title: Int, mods: List<InstalledMod>, vm: ModsViewModel) {
    if (mods.isEmpty()) return
    BigModHeading(stringResource(title))
    mods.forEach { BigModRow(it, vm) }
}

@Composable
private fun BigModScripts(groups: BigModGroups, vm: ModsViewModel) {
    val host = groups.host ?: return
    BigModHeading(stringResource(CoreCommonR.string.mod_scripts_title))
    // 总开关和总权限关着时，下面的脚本打开了也不会运行。还没有脚本时下面那句话已经说清楚了
    if (groups.scripts.isNotEmpty() || !host.running) BigModRow(host, vm)
    if (groups.scripts.isEmpty()) return BigModNote(stringResource(CoreCommonR.string.mod_scripts_empty))
    groups.scripts.forEach { BigModRow(it, vm) }
    val always = host.lxMode == LxMode.Always
    BigOptionRow(
        title = stringResource(CoreCommonR.string.mod_lx_always), summary = stringResource(CoreCommonR.string.mod_lx_always_desc),
        switched = always, focusKey = "mod_lx_always",
        onClick = { vm.setLxMode(host.id, if (always) LxMode.Fallback else LxMode.Always) }
    )
}

@Composable
private fun BigModRow(mod: InstalledMod, vm: ModsViewModel) {
    val screen = LocalBigScreen.current
    val byline = modByline(mod.manifest)
    BigOptionRow(
        title = mod.manifest.name,
        summary = bigModStatus(mod) ?: if (mod.bundled) mod.manifest.description else byline,
        value = stringResource(if (mod.running) AppR.string.tv_on else AppR.string.tv_off),
        icon = bigModIcon(mod.manifest),
        focusKey = "mod/${mod.id}",
        onClick = { screen.panels.show(mod.manifest.name, byline) { BigModDetail(vm, mod.id) } }
    )
}

@Composable
private fun bigModStatus(mod: InstalledMod): String? = when (mod.halt) {
    null -> null
    ModHalt.Crashed -> stringResource(CoreCommonR.string.mod_status_crashed)
    ModHalt.Faulty -> stringResource(CoreCommonR.string.mod_status_halted)
}

@Composable
private fun bigModIcon(manifest: ModManifest): ImageVector = remember(manifest.icon) { manifestIconVector(manifest.icon) ?: Icons.Rounded.Extension }

@Composable
internal fun BigModHeading(text: String) = BigSectionTitle(text, Modifier.padding(start = 18.dp, top = 18.dp, bottom = 4.dp))

/** 只给人看的说明，焦点不在上面停；长到一屏看不全的才停一下 */
@Composable
internal fun BigModNote(text: String, warning: Boolean = false, maxLines: Int = Int.MAX_VALUE) = Text(
    text, style = BigText.label, maxLines = maxLines,
    color = if (warning) MaterialTheme.colorScheme.error else LocalContentColor.current.copy(alpha = 0.72f),
    modifier = Modifier.padding(horizontal = 18.dp, vertical = 4.dp).readingStop(if (maxLines == Int.MAX_VALUE) text.length else 0)
)
