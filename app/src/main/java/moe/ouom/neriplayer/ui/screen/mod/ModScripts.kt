package moe.ouom.neriplayer.ui.screen.mod

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.mod.manifest.ModKind
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.mod.store.LxMode
import moe.ouom.neriplayer.ui.component.control.CircularProgressIndicator
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledModalBottomSheet
import moe.ouom.neriplayer.ui.component.sheet.bottomSheetScrollGuard
import moe.ouom.neriplayer.ui.screen.tab.settings.page.MiuixSettingsSectionIntro

/** “洛雪音源”这个模组的页面里多出来的两张卡片：导入的脚本，以及它们什么时候参与播放 */
internal fun LazyListScope.lxHostCards(host: InstalledMod, state: ModsPageState) {
    val scripts = state.mods.filter { it.manifest.kind == ModKind.Lx }
    modCard("scripts") {
        MiuixSettingsSectionIntro(
            stringResource(CoreCommonR.string.mod_scripts_title),
            if (scripts.isEmpty()) stringResource(CoreCommonR.string.mod_scripts_empty) else null
        )
        scripts.forEach { script ->
            ModListRow(script, onEnabledChange = { state.viewModel.setEnabled(script.id, it) }) { state.scriptId = script.id }
        }
        LxImportRows(state)
    }
    modCard("mode") {
        ModSwitchRow(
            stringResource(CoreCommonR.string.mod_lx_always), stringResource(CoreCommonR.string.mod_lx_always_desc),
            host.lxMode == LxMode.Always
        ) { state.viewModel.setLxMode(host.id, if (it) LxMode.Always else LxMode.Fallback) }
    }
}

@Composable
private fun LxImportRows(state: ModsPageState) {
    ModRow(
        stringResource(CoreCommonR.string.mod_scripts_file), leading = { ModIconTile(Icons.Outlined.FolderOpen) },
        onClick = rememberModFilePicker(state)
    ) { if (state.busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) else ModChevron() }
    ModRow(
        stringResource(CoreCommonR.string.mod_scripts_url), leading = { ModIconTile(Icons.Outlined.Link) },
        onClick = { if (!state.busy) state.askForUrl() }
    ) { ModChevron() }
}

/** 单个洛雪脚本的操作。它没有自己的权限和设置，不值得占一整页 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LxScriptSheet(script: InstalledMod, state: ModsPageState, onDismiss: () -> Unit) =
    DensityScaledModalBottomSheet(onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.fillMaxWidth().bottomSheetScrollGuard().verticalScroll(rememberScrollState())
                .navigationBarsPadding().padding(start = 8.dp, end = 8.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            ModSheetHeader(script.manifest)
            ModHaltNotice(script, Modifier.padding(horizontal = 16.dp))
            ModActions(script, state)
        }
    }
