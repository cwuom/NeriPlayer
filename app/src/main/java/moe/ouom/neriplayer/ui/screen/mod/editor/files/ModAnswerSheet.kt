package moe.ouom.neriplayer.ui.screen.mod.editor.files

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.mod.pack.PackPaths
import moe.ouom.neriplayer.mod.pack.WorkingCopy
import moe.ouom.neriplayer.ui.component.control.Checkbox
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledModalBottomSheet
import moe.ouom.neriplayer.ui.component.overlay.DialogButtonHeight
import moe.ouom.neriplayer.ui.component.overlay.FilledDialogActionButton
import moe.ouom.neriplayer.ui.component.overlay.SheetActionBar
import moe.ouom.neriplayer.ui.component.overlay.SheetHeader
import moe.ouom.neriplayer.ui.component.overlay.SheetSecondaryButton
import moe.ouom.neriplayer.ui.component.overlay.rememberSheetContentMaxHeight
import moe.ouom.neriplayer.ui.component.sheet.bottomSheetScrollGuard
import moe.ouom.neriplayer.ui.screen.mod.ModTag
import moe.ouom.neriplayer.ui.screen.mod.editor.ModEditorPageState
import moe.ouom.neriplayer.ui.theme.NeriMotion

/** AI 想怎么改一个文件 */
internal class ModAnswerFile(val path: String, val isNew: Boolean, val diff: ModLineDiff)

/** 和现在一样的不用列出来。入口排最前 */
internal fun answerFiles(files: Map<String, String>, now: WorkingCopy): List<ModAnswerFile> =
    files.filter { (path, text) -> now.text(path)?.trimEnd() != text.trimEnd() }
        .map { (path, text) -> ModAnswerFile(path, path !in now.paths, ModLineDiff(now.text(path).orEmpty(), text)) }
        .sortedWith(compareBy({ it.path != PackPaths.ENTRY }, { it.path }))

/** 写进去之前先看清楚改了哪几个文件、改了什么，不想要的可以不勾 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ModAnswerSheet(files: Map<String, String>, page: ModEditorPageState, onDismiss: () -> Unit) {
    val now = remember { page.viewModel.files.content }
    val changes by produceState<List<ModAnswerFile>?>(null, files) { value = withContext(Dispatchers.Default) { answerFiles(files, now) } }
    var left by remember { mutableStateOf(emptySet<String>()) }
    DensityScaledModalBottomSheet(
        onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(Modifier.heightIn(max = rememberSheetContentMaxHeight()).bottomSheetScrollGuard()) {
            val shown = changes.orEmpty()
            SheetHeader(stringResource(CoreCommonR.string.mod_answer_title), subtitle = stringResource(CoreCommonR.string.mod_answer_desc))
            LazyColumn(Modifier.weight(1f, fill = false)) {
                items(shown, ModAnswerFile::path) { ModAnswerRow(it, it.path !in left) { left = if (it.path in left) left - it.path else left + it.path } }
            }
            if (changes?.isEmpty() == true) Text(
                stringResource(CoreCommonR.string.mod_answer_same), Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                style = MaterialTheme.typography.bodyMedium
            )
            ModAnswerButtons(files.filterKeys { path -> path !in left && shown.any { it.path == path } }, page.files::accept, onDismiss)
        }
    }
}

@Composable
private fun ModAnswerButtons(wanted: Map<String, String>, onAccept: (Map<String, String>) -> Unit, onDismiss: () -> Unit) = SheetActionBar {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        val tall = Modifier.heightIn(min = DialogButtonHeight).weight(1f)
        SheetSecondaryButton(onDismiss, tall) { Text(stringResource(CoreCommonR.string.action_cancel)) }
        FilledDialogActionButton({ onAccept(wanted) }, tall, enabled = wanted.isNotEmpty()) { Text(stringResource(CoreCommonR.string.mod_answer_apply)) }
    }
}

@Composable
private fun ModAnswerRow(file: ModAnswerFile, wanted: Boolean, onToggle: () -> Unit) = Column {
    var open by rememberSaveable { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().clickable { open = !open }.heightIn(min = 52.dp).padding(start = 8.dp, end = 20.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Checkbox(wanted, { onToggle() }, Modifier.semantics { contentDescription = file.path })
        Text(
            file.path, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace, maxLines = 1,
            overflow = TextOverflow.MiddleEllipsis
        )
        if (file.isNew) ModTag(stringResource(CoreCommonR.string.mod_answer_new))
        Text("+${file.diff.added}", style = MaterialTheme.typography.labelMedium, color = colors.primary)
        if (file.diff.removed > 0) Text("−${file.diff.removed}", style = MaterialTheme.typography.labelMedium, color = colors.error)
    }
    AnimatedVisibility(open, enter = fadeIn() + expandVertically(NeriMotion.smooth()), exit = fadeOut() + shrinkVertically(NeriMotion.smooth())) {
        ModDiffView(file.diff)
    }
}

/** 只画前面几百行，再多也没人在手机上逐行看 */
@Composable
private fun ModDiffView(diff: ModLineDiff) = Column(
    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).clip(RoundedCornerShape(12.dp))
        .background(MaterialTheme.colorScheme.surfaceContainerHighest).horizontalScroll(rememberScrollState()).padding(vertical = 8.dp)
) {
    diff.shown.take(DIFF_LINES).forEach { ModDiffRow(it) }
    if (diff.shown.size > DIFF_LINES) ModDiffRow(ModDiffLine(ModDiffKind.Gap, ""))
}

@Composable
private fun ModDiffRow(line: ModDiffLine) {
    val colors = MaterialTheme.colorScheme
    val (mark, tint) = when (line.kind) {
        ModDiffKind.Added -> "+" to colors.primary
        ModDiffKind.Removed -> "−" to colors.error
        ModDiffKind.Same -> " " to colors.onSurfaceVariant
        ModDiffKind.Gap -> "⋯" to colors.onSurfaceVariant
    }
    val isChange = line.kind == ModDiffKind.Added || line.kind == ModDiffKind.Removed
    Row(Modifier.width(DIFF_WIDTH).background(if (isChange) tint.copy(alpha = 0.1f) else Color.Transparent).padding(horizontal = 10.dp)) {
        Text(mark, Modifier.width(16.dp), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, color = tint)
        Text(
            line.text, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis,
            color = if (isChange) colors.onSurface else colors.onSurfaceVariant
        )
    }
}

private const val DIFF_LINES = 200
private val DIFF_WIDTH = 900.dp
