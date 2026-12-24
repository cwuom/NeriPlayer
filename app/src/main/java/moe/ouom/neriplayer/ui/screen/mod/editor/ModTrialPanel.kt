package moe.ouom.neriplayer.ui.screen.mod.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.mod.ModPageLink
import moe.ouom.neriplayer.mod.authoring.ModTrial
import moe.ouom.neriplayer.mod.engine.ScriptPosition
import moe.ouom.neriplayer.mod.manifest.ModPageTarget
import moe.ouom.neriplayer.mod.manifest.ModUiContributions
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.ui.component.control.CircularProgressIndicator
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsButton
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextField
import moe.ouom.neriplayer.ui.viewmodel.mod.ModEditorSession
import moe.ouom.neriplayer.ui.viewmodel.mod.ModTrialOutcome

/** 列出模组登记的每一项，点一下就按真实情况运行一次，结果和用时显示在下面 */
@Composable
internal fun ModTrialPanel(session: ModEditorSession, page: ModEditorPageState) {
    val mods by AppContainer.mods.manager.mods.collectAsStateWithLifecycle()
    val dirty by page.viewModel.dirty.collectAsStateWithLifecycle()
    val mod = mods.firstOrNull { it.id == session.modId }
    if (mod == null) return Column {
        ModPanelNote(stringResource(CoreCommonR.string.mod_run_save_first))
        MiuixSettingsButton(page::save, Modifier.padding(horizontal = 20.dp)) { Text(stringResource(CoreCommonR.string.mod_action_install)) }
    }
    val trials = remember(mod.contributions, mod.manifest.settings) { AppContainer.mods.trials.of(mod) }
    var text by rememberSaveable { mutableStateOf("") }
    LazyColumn {
        if (dirty) item { ModStaleRow(page::save) }
        if (trials.any(ModTrial::takesText)) item {
            MiuixSettingsTextField(
                text, { text = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), singleLine = true,
                placeholder = { Text(stringResource(CoreCommonR.string.mod_run_text)) }
            )
        }
        items(trials, key = ModTrial::key) { trial -> ModTrialRow(trial, mod, page) { page.viewModel.trial.run(mod.id, trial, text) } }
        item { ModLooksNote(mod, trials.isEmpty()) }
    }
}

/** 试的是上一次保存的代码，改了还没保存时要说明白 */
@Composable
private fun ModStaleRow(onSave: () -> Unit) = Row(
    Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically
) {
    Text(
        stringResource(CoreCommonR.string.mod_run_stale), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.tertiary
    )
    MiuixSettingsTextButton(onSave) { Text(stringResource(CoreCommonR.string.mod_editor_save)) }
}

@Composable
private fun ModTrialRow(trial: ModTrial, mod: InstalledMod, page: ModEditorPageState, onRun: () -> Unit) = Column {
    val desk = page.viewModel.trial
    Row(
        Modifier.fillMaxWidth().clickable(enabled = desk.running == null && mod.running, onClick = onRun).heightIn(min = 48.dp)
            .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(trial.label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace)
        if (trial.kind == ModTrial.Kind.Page) MiuixSettingsTextButton({
            page.preview = ModPageLink(mod.id, ModPageTarget(trial.key.removePrefix("page.")))
        }, enabled = mod.running) { Text(stringResource(CoreCommonR.string.mod_page_preview)) }
        if (desk.running == trial.key) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        else Text(stringResource(CoreCommonR.string.mod_run_try), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
    }
    desk.outcome?.takeIf { it.key == trial.key }?.let { ModTrialOutcomeCard(it) { at -> page.showAt(at, isProblem = true) } }
}

@Composable
private fun ModTrialOutcomeCard(outcome: ModTrialOutcome, onShow: (ScriptPosition) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val at = outcome.at
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).background(colors.onSurface.copy(alpha = 0.06f), RoundedCornerShape(12.dp))
            .then(if (at == null) Modifier else Modifier.clickable { onShow(at) }).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            stringResource(if (outcome.failed) CoreCommonR.string.mod_run_failed else CoreCommonR.string.mod_run_done, outcome.millis.toInt()) +
                at?.let { "  ${placeText(it)}" }.orEmpty(),
            style = MaterialTheme.typography.labelMedium, color = if (outcome.failed) colors.error else colors.primary
        )
        SelectionContainer(Modifier.horizontalScroll(rememberScrollState())) {
            Text(outcome.text, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
        }
    }
}

/** 背景、动效、图标和文字没有可以单独运行的部分，保存以后直接看得到 */
@Composable
private fun ModLooksNote(mod: InstalledMod, nothingElse: Boolean) {
    val looks = mod.contributions.ui != ModUiContributions()
    when {
        !mod.running -> ModPanelNote(stringResource(CoreCommonR.string.mod_run_off))
        looks -> ModPanelNote(stringResource(CoreCommonR.string.mod_run_looks))
        nothingElse -> ModPanelNote(stringResource(CoreCommonR.string.mod_run_nothing))
    }
}
