package moe.ouom.neriplayer.ui.tv.mod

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
import moe.ouom.neriplayer.ui.playback.visual.mod.OriginalAppText
import moe.ouom.neriplayer.ui.playback.visual.mod.manifestIconVector
import moe.ouom.neriplayer.ui.screen.mod.modByline
import moe.ouom.neriplayer.ui.tv.component.LocalTvSpace
import moe.ouom.neriplayer.ui.tv.component.TvOptionRow
import moe.ouom.neriplayer.ui.tv.component.TvSectionTitle
import moe.ouom.neriplayer.ui.tv.component.TvText
import moe.ouom.neriplayer.ui.tv.shell.LocalTv
import moe.ouom.neriplayer.ui.viewmodel.mod.ModsViewModel

/** 洛雪脚本单独排在一起，它们归“洛雪音源”管 */
internal class TvModGroups(mods: List<InstalledMod>, car: Boolean) {
    val scripts = mods.filter { it.manifest.kind == ModKind.Lx }
    val host = mods.firstOrNull { it.id == BundledMods.LX_HOST }
    val installed = mods.filter { !it.bundled && it.manifest.kind != ModKind.Lx }

    /** 车机的界面不画动效，开着车也不该看，列出来只会让人以为坏了 */
    val bundled = mods.filter { it.bundled && it != host && !(car && ModPermission.Effect in it.manifest.requestedPermissions) }
}

/** 装模组、开关模组。权限说明只能是应用自己写的，模组改不到这里的字 */
@Composable
internal fun TvModRows() = OriginalAppText {
    val tv = LocalTv.current
    val vm: ModsViewModel = viewModel { ModsViewModel() }
    val mods by vm.mods.collectAsStateWithLifecycle()
    val resources = LocalResources.current
    LaunchedEffect(vm, resources) { vm.messages.collect { tv.tell(it.resolve(resources)) } }
    TvModConfirmHost(vm)
    val install = stringResource(AppR.string.tv_mod_install)
    TvOptionRow(
        title = install, summary = stringResource(AppR.string.tv_mod_install_desc), icon = Icons.Rounded.Add, focusKey = "mod_install",
        onClick = { tv.panels.show(install) { TvModInstall(vm) } }
    )
    val car = LocalTvSpace.current.touch
    val groups = remember(mods, car) { TvModGroups(mods, car) }
    TvModGroup(CoreCommonR.string.mod_section_installed, groups.installed, vm)
    TvModScripts(groups, vm)
    TvModGroup(CoreCommonR.string.mod_section_bundled, groups.bundled, vm)
}

@Composable
private fun TvModGroup(title: Int, mods: List<InstalledMod>, vm: ModsViewModel) {
    if (mods.isEmpty()) return
    TvModHeading(stringResource(title))
    mods.forEach { TvModRow(it, vm) }
}

@Composable
private fun TvModScripts(groups: TvModGroups, vm: ModsViewModel) {
    val host = groups.host ?: return
    TvModHeading(stringResource(CoreCommonR.string.mod_scripts_title))
    if (groups.scripts.isEmpty()) return TvModNote(stringResource(CoreCommonR.string.mod_scripts_empty))
    groups.scripts.forEach { TvModRow(it, vm) }
    val always = host.lxMode == LxMode.Always
    TvOptionRow(
        title = stringResource(CoreCommonR.string.mod_lx_always), summary = stringResource(CoreCommonR.string.mod_lx_always_desc),
        switched = always, focusKey = "mod_lx_always",
        onClick = { vm.setLxMode(host.id, if (always) LxMode.Fallback else LxMode.Always) }
    )
}

@Composable
private fun TvModRow(mod: InstalledMod, vm: ModsViewModel) {
    val tv = LocalTv.current
    val byline = modByline(mod.manifest)
    TvOptionRow(
        title = mod.manifest.name,
        summary = tvModStatus(mod) ?: if (mod.bundled) mod.manifest.description else byline,
        value = stringResource(if (mod.running) AppR.string.tv_on else AppR.string.tv_off),
        icon = tvModIcon(mod.manifest),
        focusKey = "mod/${mod.id}",
        onClick = { tv.panels.show(mod.manifest.name, byline) { TvModDetail(vm, mod.id) } }
    )
}

@Composable
private fun tvModStatus(mod: InstalledMod): String? = when (mod.halt) {
    null -> null
    ModHalt.Crashed -> stringResource(CoreCommonR.string.mod_status_crashed)
    ModHalt.Faulty -> stringResource(CoreCommonR.string.mod_status_halted)
}

@Composable
private fun tvModIcon(manifest: ModManifest): ImageVector = remember(manifest.icon) { manifestIconVector(manifest.icon) ?: Icons.Rounded.Extension }

@Composable
internal fun TvModHeading(text: String) = TvSectionTitle(text, Modifier.padding(start = 18.dp, top = 18.dp, bottom = 4.dp))

/** 只给人看的说明，焦点不在上面停 */
@Composable
internal fun TvModNote(text: String, warning: Boolean = false, maxLines: Int = Int.MAX_VALUE) = Text(
    text, style = TvText.label, maxLines = maxLines,
    color = if (warning) MaterialTheme.colorScheme.error else LocalContentColor.current.copy(alpha = 0.72f),
    modifier = Modifier.padding(horizontal = 18.dp, vertical = 4.dp)
)
