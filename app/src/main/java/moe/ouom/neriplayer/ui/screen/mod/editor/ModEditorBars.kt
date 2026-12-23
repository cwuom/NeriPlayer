package moe.ouom.neriplayer.ui.screen.mod.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Redo
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.UnfoldMore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.mod.authoring.script.ScriptSuggestion
import moe.ouom.neriplayer.mod.authoring.project.ScriptTarget
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenu
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenuItem
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.screen.mod.editor.files.ModFileDialog
import moe.ouom.neriplayer.ui.screen.mod.editor.files.tabTitle
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsButton
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton
import moe.ouom.neriplayer.ui.viewmodel.mod.ModEditorSession
import moe.ouom.neriplayer.ui.viewmodel.mod.ModFileEntry

@Composable
internal fun ModEditorBar(session: ModEditorSession, page: ModEditorPageState) = Row(
    Modifier.fillMaxWidth().padding(start = 4.dp, end = 12.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically
) {
    val dirty by page.viewModel.dirty.collectAsStateWithLifecycle()
    val saving by page.viewModel.saving.collectAsStateWithLifecycle()
    ModEditorIcon(Icons.Outlined.Close, CoreCommonR.string.action_close, page::back)
    if (page.viewModel.files.isPackage) ModFileTitle(session, page, dirty, Modifier.weight(1f))
    else Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
        Text(modTitle(session), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        editorStatus(session, dirty)?.let {
            Text(stringResource(it), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, maxLines = 1)
        }
    }
    ModEditorIcon(Icons.AutoMirrored.Outlined.Undo, CoreCommonR.string.mod_editor_undo) { page.view?.undo() }
    ModEditorIcon(Icons.AutoMirrored.Outlined.Redo, CoreCommonR.string.mod_editor_redo) { page.view?.redo() }
    ModEditorMenu(session, page, dirty)
    MiuixSettingsButton(page::save, Modifier.padding(start = 4.dp), enabled = !saving && (dirty || session.modId == null)) {
        Text(stringResource(if (session.modId == null) CoreCommonR.string.mod_action_install else CoreCommonR.string.mod_editor_save))
    }
}

@Composable
private fun modTitle(session: ModEditorSession): String = session.name.ifEmpty { stringResource(CoreCommonR.string.mod_editor_new) }

/** 几个文件的模组在标题里写正在看哪个文件，点开就能换 */
@Composable
private fun ModFileTitle(session: ModEditorSession, page: ModEditorPageState, dirty: Boolean, modifier: Modifier) {
    val status = editorStatus(session, dirty)?.let { stringResource(it) }
    val colors = MaterialTheme.colorScheme
    val files = page.viewModel.files
    // 手机上只放得下名字，重名时才带上文件夹
    val title = if (page.files.fits) session.path else tabTitle(session.path, files.entries.map(ModFileEntry::path))
    Row(
        modifier.clip(RoundedCornerShape(14.dp)).clickable(onClickLabel = stringResource(CoreCommonR.string.mod_files), role = Role.Button, onClick = page.files::show)
            .padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f, fill = false)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
            Text(
                listOfNotNull(modTitle(session), status).joinToString(" · "), style = MaterialTheme.typography.labelSmall, maxLines = 1,
                overflow = TextOverflow.Ellipsis, color = if (status == null) colors.onSurfaceVariant else colors.primary
            )
        }
        Icon(Icons.Outlined.UnfoldMore, contentDescription = null, Modifier.padding(start = 4.dp).size(18.dp), tint = colors.onSurfaceVariant)
    }
}

/** 没装过的模组就算没改也还没有生效，要说清楚 */
internal fun editorStatus(session: ModEditorSession, dirty: Boolean): Int? = when {
    session.modId == null -> CoreCommonR.string.mod_editor_not_installed
    dirty -> CoreCommonR.string.mod_editor_unsaved
    else -> null
}

@Composable
private fun ModEditorIcon(icon: ImageVector, description: Int, onClick: () -> Unit) =
    HapticIconButton(onClick = onClick) { Icon(icon, stringResource(description)) }

@Composable
private fun ModEditorMenu(session: ModEditorSession, page: ModEditorPageState, dirty: Boolean) = Box {
    var open by remember { mutableStateOf(false) }
    val exporter = rememberModExporter(page)
    ModEditorIcon(Icons.Outlined.MoreVert, CoreCommonR.string.mod_editor_more) { open = true }
    DropdownMenu(open, { open = false }) {
        val item = @Composable { title: Int, action: () -> Unit ->
            DropdownMenuItem({ Text(stringResource(title)) }, {
                open = false
                action()
            })
        }
        item(CoreCommonR.string.mod_editor_assistant) { page.dialog = ModEditorDialog.Assistant }
        item(CoreCommonR.string.mod_editor_find) { page.find.show(replacing = false) }
        item(CoreCommonR.string.mod_editor_comment, page::toggleComment)
        item(CoreCommonR.string.mod_editor_duplicate, page::duplicateLines)
        item(CoreCommonR.string.mod_editor_move_up) { page.moveLines(up = true) }
        item(CoreCommonR.string.mod_editor_move_down) { page.moveLines(up = false) }
        item(CoreCommonR.string.mod_editor_text_larger) { page.resizeText(1f) }
        item(CoreCommonR.string.mod_editor_text_smaller) { page.resizeText(-1f) }
        if (page.files.canAdd) item(CoreCommonR.string.mod_file_add, page.files::add)
        item(CoreCommonR.string.mod_editor_export) { if (page.viewModel.files.isPackage) page.files.dialog = ModFileDialog.Export else exporter() }
        if (dirty && session.modId != null) item(CoreCommonR.string.mod_editor_revert) { page.dialog = ModEditorDialog.Revert }
    }
}

// ---------- 底部 ----------

/** 高度固定不变：补全出现和消失时代码不会跟着跳 */
@Composable
internal fun ModEditorFooter(page: ModEditorPageState, layout: ModEditorLayout, typing: Boolean, showTabs: Boolean) = Column(
    Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer)
) {
    val suggestions = if (page.popup) emptyList() else page.viewModel.code.suggestions
    // 只剩一行的地方时，补全和符号轮流用
    val single = layout.cramped && typing
    if (suggestions.isNotEmpty()) ModSuggestionStrip(suggestions, page::accept)
    else if (single) ModSymbolBar(page, showUndo = true)
    else ModStatusRow(page)
    if (typing && !single) ModSymbolBar(page, showUndo = false)
    if (showTabs) ModPanelTabs(page, Modifier.fillMaxWidth().padding(bottom = 6.dp))
}

@Composable
private fun ModSuggestionStrip(suggestions: List<ScriptSuggestion>, onAccept: (ScriptSuggestion) -> Unit) {
    val list = rememberLazyListState()
    LaunchedEffect(suggestions) { list.scrollToItem(0) }
    LazyRow(Modifier.fillMaxWidth().height(EDITOR_ROW_HEIGHT), list, verticalAlignment = Alignment.CenterVertically) {
        items(suggestions) { suggestion ->
            Row(
                Modifier.fillMaxHeight().clickable { onAccept(suggestion) }.padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SuggestionMark(suggestion.kind)
                Column(Modifier.widthIn(max = 190.dp)) {
                    Text(
                        suggestion.label + if (suggestion.detail.startsWith("(")) suggestion.detail else "", maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace
                    )
                    if (suggestion.about.isNotEmpty()) Text(
                        suggestion.about, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

/** 平时显示光标位置。当前行有问题时先说问题，能改的直接改；正在写接口的参数时显示参数，其余时候显示最值得先看的一条 */
@Composable
private fun ModStatusRow(page: ModEditorPageState) = Row(
    Modifier.fillMaxWidth().height(EDITOR_ROW_HEIGHT).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(10.dp)
) {
    val colors = MaterialTheme.colorScheme
    val line = page.place.first
    val file = page.viewModel.files.open
    val problem = remember(page.viewModel.code.problems, line, file) { mostRelevant(page.viewModel.code.problems, line, file) }
    val isHere = problem?.line == line && problem.file == file
    val hint = page.hint?.takeIf { page.focused && !isHere }
    ModStepBack(page)
    if (hint != null) ModHintSummary(hint, page.viewModel.chinese)
    else if (problem != null) ProblemSummary(problem, page)
    else Text(
        stringResource(CoreCommonR.string.mod_editor_clean), Modifier.weight(1f), maxLines = 1,
        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant
    )
    page.target?.takeIf { !isHere }?.let { ModJumpButton(it, page::followTarget) }
    Text(
        "${page.place.first}:${page.place.second}", style = MaterialTheme.typography.labelMedium, fontFamily = FontFamily.Monospace,
        color = colors.onSurfaceVariant
    )
}

/** 光标处的名字或者路径来自另一个文件 */
@Composable
private fun ModJumpButton(target: ScriptTarget, onClick: () -> Unit) {
    val spoken = stringResource(CoreCommonR.string.mod_file_go, target.file)
    MiuixSettingsTextButton(onClick, Modifier.semantics { contentDescription = spoken }) {
        Text("${target.file.substringAfterLast('/')} ↗", maxLines = 1, fontFamily = FontFamily.Monospace)
    }
}

/** 从别的文件跳过来以后，一下就能回去 */
@Composable
private fun ModStepBack(page: ModEditorPageState) {
    val at = page.trail.lastOrNull() ?: return
    HapticIconButton(page::goBack, Modifier.size(32.dp)) {
        Icon(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(CoreCommonR.string.mod_file_back, "${at.file}:${at.line}"), Modifier.size(18.dp))
    }
}

// ---------- 面板标签 ----------

@Composable
internal fun ModPanelTabs(page: ModEditorPageState, modifier: Modifier) = Row(
    modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 10.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)
) {
    ModPanel.entries.forEach { panel -> ModPanelTab(stringResource(panel.title), page.panel == panel, panelCount(panel, page)) { page.toggle(panel) } }
}

private fun panelCount(panel: ModPanel, page: ModEditorPageState): Int = when (panel) {
    ModPanel.Problems -> page.viewModel.code.problems.size
    ModPanel.Guide -> page.viewModel.code.todos.size
    else -> 0
}

@Composable
private fun RowScope.ModPanelTab(title: String, selected: Boolean, count: Int, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val content = if (selected) colors.onSecondaryContainer else colors.onSurfaceVariant
    val place = remember { BringIntoViewRequester() }
    LaunchedEffect(selected) { if (selected) place.bringIntoView() }
    Row(
        Modifier.bringIntoViewRequester(place).height(34.dp).clip(CircleShape).background(if (selected) colors.secondaryContainer else Color.Transparent)
            .clickable(onClick = onClick).padding(horizontal = 11.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Text(title, style = MaterialTheme.typography.labelLarge, color = content, maxLines = 1)
        if (count > 0) Text(count.toString(), style = MaterialTheme.typography.labelMedium, color = colors.primary)
    }
}
