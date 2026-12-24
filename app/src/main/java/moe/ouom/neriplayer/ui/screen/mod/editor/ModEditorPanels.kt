package moe.ouom.neriplayer.ui.screen.mod.editor

import android.content.ClipboardManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.text.DateFormat
import java.util.Date
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.mod.authoring.script.OutlineItem
import moe.ouom.neriplayer.mod.authoring.script.OutlineKind
import moe.ouom.neriplayer.mod.engine.ScriptPosition
import moe.ouom.neriplayer.mod.runtime.ModLogLine
import moe.ouom.neriplayer.ui.screen.mod.trace.ModTraceHost
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton
import moe.ouom.neriplayer.ui.util.copyPlainTextSafely
import moe.ouom.neriplayer.ui.viewmodel.mod.ModEditorSession

@Composable
internal fun ModPanelContent(panel: ModPanel, session: ModEditorSession, page: ModEditorPageState) = when (panel) {
    ModPanel.Guide -> ModGuidePanel(session, page)
    ModPanel.Problems -> ModProblemsPanel(page)
    ModPanel.Run -> ModTrialPanel(session, page)
    ModPanel.Logs -> ModLogsPanel(session.modId, page)
    ModPanel.Reference -> ModReferencePanel(page)
    ModPanel.Icons -> ModIconPanel(page)
    ModPanel.Outline -> ModOutlinePanel(page)
}

@Composable
internal fun ModPanelNote(text: String) = Text(
    text, Modifier.fillMaxWidth().padding(20.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
)

// ---------- 日志 ----------

@Composable
private fun ModLogsPanel(modId: String?, page: ModEditorPageState) {
    if (modId == null) return ModPanelNote(stringResource(CoreCommonR.string.mod_run_save_first))
    val logs = AppContainer.mods.manager.logs
    val revision by logs.revision.collectAsStateWithLifecycle()
    val lines = remember(revision, modId) { logs.of(modId).asReversed() }
    val context = LocalContext.current
    Column {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.End) {
            ModTraceButton(modId, page)
            if (lines.isNotEmpty()) MiuixSettingsTextButton({
                context.getSystemService(ClipboardManager::class.java)?.copyPlainTextSafely("mod_logs", lines.joinToString("\n", transform = ::modLogText))
            }) { Text(stringResource(CoreCommonR.string.mod_logs_copy)) }
            if (lines.isNotEmpty()) MiuixSettingsTextButton({ logs.clear(modId) }) { Text(stringResource(CoreCommonR.string.mod_logs_clear)) }
        }
        if (lines.isEmpty()) ModPanelNote(stringResource(CoreCommonR.string.mod_logs_hint)) else LazyColumn { items(lines, key = ModLogLine::sequence) { ModLogRow(it, page) } }
    }
}

/** 日志是脚本自己写的，执行轨迹是应用记的：真正发了哪些请求、各用了多久 */
@Composable
private fun ModTraceButton(modId: String, page: ModEditorPageState) {
    var open by rememberSaveable { mutableStateOf(false) }
    MiuixSettingsTextButton({ open = true }) { Text(stringResource(CoreCommonR.string.mod_trace)) }
    if (!open) return
    val mods by AppContainer.mods.manager.mods.collectAsStateWithLifecycle()
    mods.firstOrNull { it.id == modId }?.let { ModTraceHost(it, page.viewModel) { open = false } }
}

@Composable
private fun ModLogRow(line: ModLogLine, page: ModEditorPageState) {
    val position = remember(line) { ScriptPosition.find(line.message) }
    val jump = if (position == null) Modifier else Modifier.clickable { page.showAt(position, isProblem = true) }
    Row(Modifier.fillMaxWidth().then(jump).padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            modLogText(line), Modifier.weight(1f), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall,
            color = when (line.level) {
                'e' -> MaterialTheme.colorScheme.error
                'w' -> MaterialTheme.colorScheme.tertiary
                else -> MaterialTheme.colorScheme.onSurface
            }
        )
        position?.let { ModPlace(it) }
    }
}

internal fun modLogText(line: ModLogLine): String =
    "${DateFormat.getTimeInstance().format(Date(line.timeMillis))} ${line.level.uppercaseChar()} ${line.message}"

// ---------- 大纲 ----------

@Composable
private fun ModOutlinePanel(page: ModEditorPageState) {
    val outline = page.viewModel.code.outline
    if (outline.isEmpty()) return ModPanelNote(stringResource(CoreCommonR.string.mod_outline_none))
    LazyColumn { items(outline) { item -> ModOutlineRow(item) { page.showLine(item.line) } } }
}

@Composable
private fun ModOutlineRow(item: OutlineItem, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 40.dp).padding(start = (16 + item.depth * 20).dp, end = 16.dp),
    verticalAlignment = Alignment.CenterVertically
) {
    val heading = item.kind == OutlineKind.Section
    Text(
        item.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
        style = if (heading) MaterialTheme.typography.titleSmall else MaterialTheme.typography.bodyMedium,
        fontFamily = if (heading || item.kind == OutlineKind.Todo) null else FontFamily.Monospace,
        fontWeight = if (heading) FontWeight.SemiBold else null,
        color = if (item.kind == OutlineKind.Todo) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
    )
    ModLineNumber(item.line)
}
