package moe.ouom.neriplayer.ui.bigscreen.mod

import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.NewReleases
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Update
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.mod.store.ModHalt
import moe.ouom.neriplayer.ui.bigscreen.component.BigOptionRow
import moe.ouom.neriplayer.ui.bigscreen.component.BigStepped
import moe.ouom.neriplayer.ui.bigscreen.component.BigSteps
import moe.ouom.neriplayer.ui.bigscreen.settings.BigConfirm
import moe.ouom.neriplayer.ui.bigscreen.shell.LocalBigScreen
import moe.ouom.neriplayer.ui.playback.visual.mod.OriginalAppText
import moe.ouom.neriplayer.ui.viewmodel.mod.ModsViewModel

/** 一个模组的开关、设置、权限、账号和卸载。面板开着时它被卸载了，面板跟着关掉 */
@Composable
internal fun BigModDetail(vm: ModsViewModel, modId: String) = OriginalAppText {
    val panels = LocalBigScreen.current.panels
    val mods by vm.mods.collectAsStateWithLifecycle()
    val mod = mods.firstOrNull { it.id == modId }
    LaunchedEffect(mod == null) { if (mod == null) panels.close() }
    if (mod == null) return@OriginalAppText
    LaunchedEffect(modId) { vm.loadSettings(modId) }
    val steps = remember { BigSteps() }
    BigStepped(steps) {
        if (mod.manifest.description.isNotBlank()) BigModNote(mod.manifest.description)
        BigModHalt(mod)
        BigOptionRow(
            stringResource(AppR.string.tv_mod_use), icon = Icons.Rounded.PowerSettingsNew, switched = mod.switchedOn,
            onClick = { vm.setEnabled(mod.id, !mod.switchedOn) }
        )
        BigModAccount(mod, steps)
        BigModSettings(mod, vm, steps)
        BigModManage(mod, vm, steps)
    }
}

@Composable
private fun BigModHalt(mod: InstalledMod) {
    val halt = mod.halt ?: return
    val text = if (halt == ModHalt.Crashed) CoreCommonR.string.mod_crashed_message else CoreCommonR.string.mod_halted_message
    BigModNote(stringResource(text, mod.haltMessage), warning = true)
}

@Composable
private fun BigModManage(mod: InstalledMod, vm: ModsViewModel, steps: BigSteps) {
    val asked = mod.manifest.requestedPermissions
    if (asked.isNotEmpty()) BigOptionRow(
        stringResource(CoreCommonR.string.mod_permissions_title), icon = Icons.Rounded.Shield, value = "${asked.count(mod::isGranted)}/${asked.size}",
        modifier = steps.mark("permissions"), onClick = { steps.open("permissions") { BigModGrants(vm, mod.id) } }
    )
    BigModUpdates(mod, vm, steps)
    if (mod.bundled) return
    val remove = stringResource(if (mod.group == null) CoreCommonR.string.mod_uninstall else CoreCommonR.string.mod_script_remove)
    BigOptionRow(remove, icon = Icons.Rounded.Delete, modifier = steps.mark("remove"), onClick = {
        steps.open("remove") {
            BigConfirm(stringResource(CoreCommonR.string.mod_uninstall_message), remove, onCancel = steps::back, icon = Icons.Rounded.Delete) {
                steps.back()
                vm.uninstall(mod.id)
            }
        }
    })
}

/** 作者写的下载地址只填进输入框，要不要装还是用户说了算 */
@Composable
private fun BigModUpdates(mod: InstalledMod, vm: ModsViewModel, steps: BigSteps) {
    val busy by vm.busy.collectAsStateWithLifecycle()
    // 等着的时候去看别的了，查到的更新不能再跳出来盖住那一页
    DisposableEffect(vm) { onDispose(vm::cancelLoading) }
    mod.updateNotice?.let { notice ->
        val url = notice.url
        BigOptionRow(
            stringResource(CoreCommonR.string.mod_update_available), summary = notice.log, icon = Icons.Rounded.NewReleases,
            modifier = steps.mark("notice"), onClick = { if (url != null) steps.open("notice") { BigModInstall(vm, url) } }
        )
    }
    if (mod.manifest.updateUrl.isNotEmpty()) BigOptionRow(
        stringResource(CoreCommonR.string.mod_check_update), icon = Icons.Rounded.Update, enabled = !busy, onClick = { vm.checkUpdate(mod) }
    )
}

@Composable
private fun BigModGrants(vm: ModsViewModel, modId: String) {
    val mods by vm.mods.collectAsStateWithLifecycle()
    val mod = mods.firstOrNull { it.id == modId } ?: return
    // 刚进来焦点就在第一项上，在上一页多按的那一下不能把权限给出去；收回不用等
    val guard = rememberBigConfirmGuard(modId)
    Box(guard.watch) {
        BigStepColumn {
            BigModPermissions(mod.manifest, mod.manifest.networkHosts + mod.serverHosts, mod::isGranted) { permission, on ->
                val fresh = guard.allows()
                if (fresh || !on) vm.setGranted(modId, permission, on)
            }
        }
    }
}
