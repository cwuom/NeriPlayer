package moe.ouom.neriplayer.ui.screen.mod.editor.files

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.ui.component.common.NeriChoiceChip
import moe.ouom.neriplayer.ui.component.overlay.DialogMessage
import moe.ouom.neriplayer.ui.screen.mod.editor.ModEditorPageState
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsButton
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsDialog
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsDialogContent
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextField

@Composable
internal fun ModFileDialogs(page: ModEditorPageState) {
    val files = page.files
    val dismiss = { files.dialog = null }
    when (val dialog = files.dialog) {
        is ModFileDialog.New -> ModNewFileDialog(dialog, page, dismiss)
        is ModFileDialog.Rename -> ModRenameDialog(dialog.path, page, dismiss)
        is ModFileDialog.Preview -> page.viewModel.files.content[dialog.path]?.let { ModFilePreview(dialog.path, it, dismiss) }
        is ModFileDialog.Conflict -> ModConflictDialog(dialog, files, dismiss)
        is ModFileDialog.Answer -> ModAnswerSheet(dialog.files, page, dismiss)
        ModFileDialog.Convert -> ModConvertDialog(files::convert, dismiss)
        ModFileDialog.Export -> ModExportDialog(page.export(), { page.tell(it) }, dismiss)
        null -> Unit
    }
}

/** 先选做什么用的，名字和文件夹跟着填好，还可以再改 */
@Composable
private fun ModNewFileDialog(dialog: ModFileDialog.New, page: ModEditorPageState, onDismiss: () -> Unit) {
    val paths = remember { page.viewModel.files.content.paths }
    val language = LocalConfiguration.current.locales[0].language
    var kind by remember { mutableStateOf(dialog.text?.let(::kindOf) ?: ModFileKind.Code) }
    val path = remember { ModPathDraft(ModFilePaths.suggested(kind, paths, language)) }
    ModPathDialog(
        if (dialog.text == null) CoreCommonR.string.mod_file_new else CoreCommonR.string.mod_file_paste, CoreCommonR.string.mod_file_create, path, paths, null,
        { page.files.create(it, dialog.text) }, onDismiss
    ) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            ModFileKind.entries.forEach { choice ->
                NeriChoiceChip(kind == choice, {
                    kind = choice
                    path.fill(ModFilePaths.suggested(choice, paths, language))
                }, stringResource(choice.title))
            }
        }
    }
}

@Composable
private fun ModRenameDialog(from: String, page: ModEditorPageState, onDismiss: () -> Unit) {
    val paths = remember { page.viewModel.files.content.paths }
    ModPathDialog(
        CoreCommonR.string.mod_file_rename, CoreCommonR.string.mod_file_rename_confirm, remember { ModPathDraft(from) }, paths, from,
        { page.files.rename(from, it) }, onDismiss
    ) { Text(stringResource(CoreCommonR.string.mod_file_rename_desc), style = MaterialTheme.typography.bodyMedium) }
}

/** 正在写的路径。填好的时候选中名字那一段，直接打字就能换掉，文件夹和后缀都还在 */
private class ModPathDraft(path: String) {
    var value by mutableStateOf(selected(path))

    fun fill(path: String) {
        value = selected(path)
    }

    private fun selected(path: String): TextFieldValue = TextFieldValue(path, nameRange(path).let { TextRange(it.first, it.last + 1) })
}

/** 不带文件夹和后缀的那一段 */
internal fun nameRange(path: String): IntRange {
    val from = path.lastIndexOf('/') + 1
    val end = path.lastIndexOf('.').takeIf { it > from } ?: path.length
    return from until end
}

@Composable
private fun ModPathDialog(
    title: Int, confirm: Int, draft: ModPathDraft, paths: Set<String>, own: String?, onConfirm: (String) -> Unit, onDismiss: () -> Unit,
    above: @Composable () -> Unit
) {
    val path = ModFilePaths.completed(draft.value.text)
    val issue = remember(path) { ModFilePaths.issueOf(path, paths, own) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val submit = { if (issue == null) onConfirm(path) }
    MiuixSettingsDialog(
        onDismissRequest = onDismiss, title = { Text(stringResource(title)) },
        text = {
            MiuixSettingsDialogContent {
                above()
                MiuixSettingsTextField(
                    draft.value, { draft.value = it }, Modifier.fillMaxWidth().focusRequester(focus), singleLine = true,
                    label = { Text(stringResource(CoreCommonR.string.mod_file_path)) },
                    keyboardOptions = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, KeyboardType.Uri, ImeAction.Done),
                    keyboardActions = KeyboardActions { submit() }
                )
                ModPathNote(path, draft.value.text, issue)
            }
        },
        confirmButton = { MiuixSettingsButton(submit, enabled = issue == null) { Text(stringResource(confirm)) } },
        dismissButton = { MiuixSettingsTextButton(onDismiss) { Text(stringResource(CoreCommonR.string.action_cancel)) } }
    )
}

/** 有问题时说哪里不对，没有时写出真正的路径：后缀可能是替他补上的 */
@Composable
private fun ModPathNote(path: String, written: String, issue: ModPathIssue?) {
    val text = if (issue != null) stringResource(issue.text) else if (path == written.trim()) "" else path
    if (text.isNotEmpty()) Text(
        text, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodySmall,
        color = if (issue == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
        fontFamily = if (issue == null) FontFamily.Monospace else null
    )
}

/** 粘贴来的内容像什么 */
internal fun kindOf(text: String): ModFileKind {
    val start = text.trimStart()
    return when {
        start.startsWith("{") || start.startsWith("[") -> ModFileKind.Data
        "half4 main" in text -> ModFileKind.Shader
        start.startsWith("# ") -> ModFileKind.Notes
        else -> ModFileKind.Code
    }
}

@Composable
private fun ModConflictDialog(dialog: ModFileDialog.Conflict, files: ModFilesState, onDismiss: () -> Unit) = MiuixSettingsDialog(
    onDismissRequest = onDismiss,
    title = { Text(stringResource(CoreCommonR.string.mod_file_conflict)) },
    text = {
        MiuixSettingsDialogContent {
            Text(shortList(dialog.taken), style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace)
            Text(stringResource(CoreCommonR.string.mod_file_conflict_desc), style = MaterialTheme.typography.bodyMedium)
        }
    },
    confirmButton = { MiuixSettingsButton({ files.accept(dialog.files) }) { Text(stringResource(CoreCommonR.string.mod_file_replace)) } },
    dismissButton = {
        MiuixSettingsTextButton({ files.accept(dialog.files, replace = false) }) { Text(stringResource(CoreCommonR.string.mod_file_keep_both)) }
    },
    neutralButton = { MiuixSettingsTextButton(onDismiss) { Text(stringResource(CoreCommonR.string.action_cancel)) } }
)

/** 一行一个，太多时只写前几个 */
internal fun shortList(names: List<String>): String =
    names.take(SHOWN_NAMES).joinToString("\n") + if (names.size > SHOWN_NAMES) "\n… +${names.size - SHOWN_NAMES}" else ""

@Composable
private fun ModConvertDialog(onConvert: () -> Unit, onDismiss: () -> Unit) = MiuixSettingsDialog(
    onDismissRequest = onDismiss,
    title = { Text(stringResource(CoreCommonR.string.mod_pack_convert)) },
    text = { DialogMessage(stringResource(CoreCommonR.string.mod_pack_convert_desc)) },
    confirmButton = { MiuixSettingsButton(onConvert) { Text(stringResource(CoreCommonR.string.mod_pack_convert)) } },
    dismissButton = { MiuixSettingsTextButton(onDismiss) { Text(stringResource(CoreCommonR.string.action_cancel)) } }
)

private const val SHOWN_NAMES = 6
