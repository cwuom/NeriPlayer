package moe.ouom.neriplayer.ui.screen.mod.trace

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.mod.trace.TraceEntry
import moe.ouom.neriplayer.ui.component.overlay.DialogMessage
import moe.ouom.neriplayer.ui.feedback.AppFeedback
import moe.ouom.neriplayer.ui.feedback.startActivityOrShowUnavailable
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.screen.mod.reference.rememberApiManual
import moe.ouom.neriplayer.ui.screen.server.MusicServerDialogSystemBars
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsButton
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsDialog
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton
import moe.ouom.neriplayer.ui.theme.NeriMotion
import moe.ouom.neriplayer.ui.util.copyPlainTextSafely
import moe.ouom.neriplayer.ui.viewmodel.mod.ModEditorViewModel
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope

/** 一个模组做过的每一件事，按时间排，只有用户看得到 */
@Composable
internal fun ModTraceHost(mod: InstalledMod, editor: ModEditorViewModel, onClose: () -> Unit) {
    val manager = AppContainer.mods.manager
    val entries by rememberModTrace(manager.traces, mod.id)
    val platforms by produceState(emptyMap<String, String>(), manager) { value = manager.platformNames() }
    val manual = rememberApiManual(editor)
    val resources = LocalResources.current
    val text = remember(resources, mod, manual, platforms) { ModTraceText(resources, mod, manual, platforms) }
    val scope = rememberStorageSafeScope()
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        MusicServerDialogSystemBars()
        ModTraceScreen(entries, text, remember { ModTraceState() }, onClear = { scope.launch { manager.traces.clear(mod.id) } }, onClose)
    }
}

/** [entries] 为空表示还没读完，这时只画标题栏 */
@Composable
internal fun ModTraceScreen(entries: List<TraceEntry>?, text: ModTraceText, state: ModTraceState, onClear: () -> Unit, onClose: () -> Unit) = Surface(
    Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background
) {
    val shown = remember(entries, text, state.filter, state.query) {
        entries.orEmpty().filter { state.filter.matches(it) && text.matches(it, state.query) }
    }
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        ModTraceBar({ text.share(shown) }, shown.isNotEmpty(), onClear, onClose)
        if (entries != null) ModTraceList(entries, shown, text, state)
    }
}

@Composable
private fun ModTraceBar(share: () -> String, filled: Boolean, onClear: () -> Unit, onClose: () -> Unit) = Row(
    Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically
) {
    val context = LocalContext.current
    val copied = stringResource(CoreCommonR.string.mod_copied)
    var clearing by remember { mutableStateOf(false) }
    HapticIconButton(onClose) { Icon(Icons.Outlined.Close, stringResource(CoreCommonR.string.action_close)) }
    Text(
        stringResource(CoreCommonR.string.mod_trace), Modifier.weight(1f).padding(start = 4.dp).semantics { heading() },
        style = MaterialTheme.typography.titleLarge
    )
    if (filled) {
        HapticIconButton({
            context.getSystemService(ClipboardManager::class.java)?.copyPlainTextSafely("mod_trace", share())
            AppFeedback.show(context, copied)
        }) { Icon(Icons.Outlined.ContentCopy, stringResource(CoreCommonR.string.mod_logs_copy)) }
        HapticIconButton({ context.shareText(share()) }) { Icon(Icons.Outlined.Share, stringResource(CoreCommonR.string.action_share)) }
        HapticIconButton({ clearing = true }) { Icon(Icons.Outlined.DeleteSweep, stringResource(CoreCommonR.string.action_clear)) }
    }
    if (clearing) ModTraceClearDialog({ clearing = false }, onClear)
}

private fun Context.shareText(text: String) = startActivityOrShowUnavailable(
    Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null)
)

@Composable
private fun ModTraceClearDialog(onDismiss: () -> Unit, onClear: () -> Unit) = MiuixSettingsDialog(
    onDismissRequest = onDismiss,
    title = { Text(stringResource(CoreCommonR.string.mod_trace_clear_title)) },
    text = { DialogMessage(stringResource(CoreCommonR.string.mod_trace_clear_message)) },
    confirmButton = {
        MiuixSettingsButton(onClick = {
            onClear()
            onDismiss()
        }) { Text(stringResource(CoreCommonR.string.action_clear)) }
    },
    dismissButton = { MiuixSettingsTextButton(onClick = onDismiss) { Text(stringResource(CoreCommonR.string.action_cancel)) } }
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ModTraceList(entries: List<TraceEntry>, shown: List<TraceEntry>, text: ModTraceText, state: ModTraceState) {
    val summary = remember(entries) { ModTraceSummary(entries) }
    val present = remember(entries) { ModTraceFilter.entries.filter { filter -> entries.any(filter.matches) } }
    val days = remember(shown, text) { shown.groupBy { text.day(it.until) } }
    LazyColumn(
        Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        wide("overview") { ModTraceOverview(summary, state) }
        if (entries.isEmpty()) {
            wide("empty") { ModTraceNote(stringResource(CoreCommonR.string.mod_trace_empty)) }
            return@LazyColumn
        }
        stickyHeader("filters") {
            Box(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background).padding(top = 12.dp, bottom = 4.dp), Alignment.Center) {
                Box(Modifier.widthIn(max = PAGE_WIDTH)) { ModTraceFilters(present, state) }
            }
        }
        if (shown.isEmpty()) wide("none") { ModTraceNote(stringResource(CoreCommonR.string.mod_trace_none)) }
        days.forEach { (day, rows) -> day(day, rows, text, state) }
    }
}

private fun LazyListScope.day(day: String, rows: List<TraceEntry>, text: ModTraceText, state: ModTraceState) {
    wide("day $day") {
        Text(
            day, Modifier.padding(start = 4.dp, top = 12.dp, bottom = 6.dp).semantics { heading() }, style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
    rows.forEachIndexed { index, entry ->
        wide(entry.id) {
            ModTraceRow(entry, text, ModTracePlace.of(index == 0, index == rows.lastIndex), state.openId == entry.id) {
                state.openId = if (state.openId == entry.id) null else entry.id
            }
        }
    }
}

/** 一行字太长不好读，宽屏上收窄居中 */
private fun LazyListScope.wide(key: Any, content: @Composable () -> Unit) = item(key, key::class) {
    Box(
        Modifier.animateItem(NeriMotion.smooth(), NeriMotion.smooth(), NeriMotion.smooth()).fillMaxWidth(), Alignment.Center
    ) { Box(Modifier.widthIn(max = PAGE_WIDTH).fillMaxWidth()) { content() } }
}

@Composable
private fun ModTraceNote(text: String) = Text(
    text, Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 24.dp), style = MaterialTheme.typography.bodyMedium,
    color = MaterialTheme.colorScheme.onSurfaceVariant
)

private val PAGE_WIDTH = 720.dp
