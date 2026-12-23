package moe.ouom.neriplayer.ui.screen.mod.editor

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.mod.authoring.OutlineKind
import moe.ouom.neriplayer.mod.manifest.ModContributions
import moe.ouom.neriplayer.mod.manifest.ModUiContributions
import moe.ouom.neriplayer.ui.screen.tab.settings.page.MiuixSettingsSectionIntro
import moe.ouom.neriplayer.ui.viewmodel.mod.ModEditorSession

/**
 * 从打开模板到在应用里看到效果，一步一步列出来
 *
 * 要改的地方就是代码里写着 TODO 的那几行，改完删掉这个词，这里就少一条
 */
@Composable
internal fun ModGuidePanel(session: ModEditorSession, page: ModEditorPageState) {
    val dirty by page.viewModel.dirty.collectAsStateWithLifecycle()
    val mods by AppContainer.mods.manager.mods.collectAsStateWithLifecycle()
    val mod = mods.firstOrNull { it.id == session.modId }
    val todos = page.viewModel.code.outline.filter { it.kind == OutlineKind.Todo }
    val installed = mod != null
    LazyColumn {
        step(1, CoreCommonR.string.mod_guide_edit, CoreCommonR.string.mod_guide_edit_desc, done = todos.isEmpty(), onClick = null)
        items(todos) { todo ->
            Row(
                Modifier.fillMaxWidth().clickable { page.showLine(todo.line) }.heightIn(min = 40.dp).padding(start = 52.dp, end = 16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(todo.name, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                ModLineNumber(todo.line)
            }
        }
        step(2, CoreCommonR.string.mod_guide_install, CoreCommonR.string.mod_guide_install_desc, done = installed && !dirty, onClick = page::save)
        step(3, CoreCommonR.string.mod_guide_try, CoreCommonR.string.mod_guide_try_desc, page.viewModel.trial.succeeded) { page.panel = ModPanel.Run }
        step(4, CoreCommonR.string.mod_guide_look, whereToLook(mod?.contributions), done = false, onClick = null)
        item { ModGuideTips() }
    }
}

/** 装好以后去哪里看，按模组实际登记的内容回答 */
internal fun whereToLook(declared: ModContributions?): Int = when {
    declared == null -> CoreCommonR.string.mod_guide_look_desc
    declared.source != null -> CoreCommonR.string.mod_guide_look_source
    declared.menu.isNotEmpty() -> CoreCommonR.string.mod_guide_look_menu
    declared.ui != ModUiContributions() -> CoreCommonR.string.mod_guide_look_ui
    declared.hooks.isNotEmpty() || declared.events.isNotEmpty() -> CoreCommonR.string.mod_guide_look_hook
    else -> CoreCommonR.string.mod_guide_look_desc
}

private fun LazyListScope.step(number: Int, title: Int, description: Int, done: Boolean, onClick: (() -> Unit)?) = item(key = "step:$number") {
    Row(
        Modifier.fillMaxWidth().then(if (onClick == null) Modifier else Modifier.clickable(onClick = onClick)).padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        val colors = MaterialTheme.colorScheme
        Icon(
            if (done) Icons.Outlined.CheckCircle else Icons.Outlined.RadioButtonUnchecked, contentDescription = null, Modifier.size(22.dp),
            tint = if (done) colors.primary else colors.onSurfaceVariant
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(stringResource(title), style = MaterialTheme.typography.titleSmall)
            Text(stringResource(description), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
    }
}

@Composable
private fun ModGuideTips() = Column(Modifier.padding(bottom = 16.dp)) {
    MiuixSettingsSectionIntro(stringResource(CoreCommonR.string.mod_guide_tips))
    for (tip in listOf(CoreCommonR.string.mod_guide_tip_complete, CoreCommonR.string.mod_guide_tip_log, CoreCommonR.string.mod_guide_tip_assistant)) {
        Text(
            stringResource(tip), Modifier.padding(horizontal = 16.dp, vertical = 5.dp), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
