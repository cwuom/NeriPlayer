package moe.ouom.neriplayer.ui.tv.mod

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.NewReleases
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Update
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.mod.store.ModHalt
import moe.ouom.neriplayer.ui.playback.visual.mod.OriginalAppText
import moe.ouom.neriplayer.ui.tv.component.TvOptionRow
import moe.ouom.neriplayer.ui.tv.component.TvStepped
import moe.ouom.neriplayer.ui.tv.component.TvSteps
import moe.ouom.neriplayer.ui.tv.settings.TvConfirm
import moe.ouom.neriplayer.ui.tv.shell.LocalTv
import moe.ouom.neriplayer.ui.viewmodel.mod.ModsViewModel

/** 一个模组的开关、设置、权限、账号和卸载。面板开着时它被卸载了，面板跟着关掉 */
@Composable
internal fun TvModDetail(vm: ModsViewModel, modId: String) = OriginalAppText {
    val panels = LocalTv.current.panels
    val mods by vm.mods.collectAsStateWithLifecycle()
    val mod = mods.firstOrNull { it.id == modId }
    LaunchedEffect(mod == null) { if (mod == null) panels.close() }
    if (mod == null) return@OriginalAppText
    LaunchedEffect(modId) { vm.loadSettings(modId) }
    val steps = remember { TvSteps() }
    TvStepped(steps) {
        if (mod.manifest.description.isNotBlank()) TvModNote(mod.manifest.description)
        TvModHalt(mod)
        TvOptionRow(
            stringResource(AppR.string.tv_mod_use), icon = Icons.Rounded.PowerSettingsNew, switched = mod.switchedOn,
            onClick = { vm.setEnabled(mod.id, !mod.switchedOn) }
        )
        TvModAccount(mod, steps)
        TvModSettings(mod, vm, steps)
        TvModManage(mod, vm, steps)
    }
}

@Composable
private fun TvModHalt(mod: InstalledMod) {
    val halt = mod.halt ?: return
    val text = if (halt == ModHalt.Crashed) CoreCommonR.string.mod_crashed_message else CoreCommonR.string.mod_halted_message
    TvModNote(stringResource(text, mod.haltMessage), warning = true)
}

@Composable
private fun TvModManage(mod: InstalledMod, vm: ModsViewModel, steps: TvSteps) {
    val asked = mod.manifest.requestedPermissions
    if (asked.isNotEmpty()) TvOptionRow(
        stringResource(CoreCommonR.string.mod_permissions_title), icon = Icons.Rounded.Shield, value = "${asked.count(mod::isGranted)}/${asked.size}",
        modifier = steps.mark("permissions"), onClick = { steps.open("permissions") { TvModGrants(vm, mod.id) } }
    )
    TvModUpdates(mod, vm, steps)
    if (mod.bundled) return
    val remove = stringResource(if (mod.group == null) CoreCommonR.string.mod_uninstall else CoreCommonR.string.mod_script_remove)
    TvOptionRow(remove, icon = Icons.Rounded.Delete, modifier = steps.mark("remove"), onClick = {
        steps.open("remove") {
            TvConfirm(stringResource(CoreCommonR.string.mod_uninstall_message), remove, onCancel = steps::back, icon = Icons.Rounded.Delete) {
                steps.back()
                vm.uninstall(mod.id)
            }
        }
    })
}

/** 作者写的下载地址只填进输入框，要不要装还是用户说了算 */
@Composable
private fun TvModUpdates(mod: InstalledMod, vm: ModsViewModel, steps: TvSteps) {
    val busy by vm.busy.collectAsStateWithLifecycle()
    mod.updateNotice?.let { notice ->
        val url = notice.url
        TvOptionRow(
            stringResource(CoreCommonR.string.mod_update_available), summary = notice.log, icon = Icons.Rounded.NewReleases,
            modifier = steps.mark("notice"), onClick = { if (url != null) steps.open("notice") { TvModInstall(vm, url) } }
        )
    }
    if (mod.manifest.updateUrl.isNotEmpty()) TvOptionRow(
        stringResource(CoreCommonR.string.mod_check_update), icon = Icons.Rounded.Update, enabled = !busy, onClick = { vm.checkUpdate(mod) }
    )
}

@Composable
private fun TvModGrants(vm: ModsViewModel, modId: String) {
    val mods by vm.mods.collectAsStateWithLifecycle()
    val mod = mods.firstOrNull { it.id == modId } ?: return
    TvStepColumn {
        TvModPermissions(mod.manifest, mod.manifest.networkHosts + mod.serverHosts, mod::isGranted) { permission, on -> vm.setGranted(modId, permission, on) }
    }
}
