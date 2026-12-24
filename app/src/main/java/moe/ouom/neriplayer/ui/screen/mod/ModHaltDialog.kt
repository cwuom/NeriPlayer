package moe.ouom.neriplayer.ui.screen.mod

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.mod.store.ModHalt
import moe.ouom.neriplayer.ui.playback.visual.mod.OriginalAppText
import moe.ouom.neriplayer.ui.screen.mod.ask.modNameLine
import moe.ouom.neriplayer.ui.screen.mod.snack.ModSnackbarCurtain
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsButton
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsDialog
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsDialogContent

/** 应用替用户停用了模组以后说一声。没点掉就关了应用的话，下次打开还会再说 */
@Composable
internal fun ModHaltHost(manager: ModManager) {
    val halted by manager.haltNews.collectAsStateWithLifecycle()
    // 画出来的是哪些就只算看过哪些。点下去的时候再读，可能已经多了一个
    val shown = halted
    if (shown.isNotEmpty()) ModHaltDialog(shown) { manager.haltsSeen(shown) }
}

/** 这些话是应用说的，模组改不了，它的提示条也不会盖在上面 */
@Composable
internal fun ModHaltDialog(mods: List<InstalledMod>, onClose: () -> Unit) = OriginalAppText {
    ModSnackbarCurtain()
    val single = mods.singleOrNull()
    MiuixSettingsDialog(
        onDismissRequest = onClose,
        title = {
            Text(
                if (single == null) stringResource(CoreCommonR.string.mod_halt_title_many)
                else stringResource(CoreCommonR.string.mod_halt_title, modNameLine(single.manifest.name))
            )
        },
        text = {
            MiuixSettingsDialogContent {
                if (single != null) Text(haltReason(single)) else mods.forEach { ModHaltLine(it) }
                Text(
                    stringResource(CoreCommonR.string.mod_halt_kept), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = { MiuixSettingsButton(onClick = onClose) { Text(stringResource(CoreCommonR.string.mod_halt_close)) } }
    )
}

@Composable
private fun ModHaltLine(mod: InstalledMod) = Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
    Text(modNameLine(mod.manifest.name), style = MaterialTheme.typography.titleSmall)
    Text(haltReason(mod), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun haltReason(mod: InstalledMod): String =
    stringResource(if (mod.halt == ModHalt.Crashed) CoreCommonR.string.mod_halt_crashed else CoreCommonR.string.mod_halt_faulty)
