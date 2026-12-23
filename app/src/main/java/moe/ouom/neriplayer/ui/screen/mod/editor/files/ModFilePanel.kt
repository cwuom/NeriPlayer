package moe.ouom.neriplayer.ui.screen.mod.editor.files

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.mod.pack.PackPaths
import moe.ouom.neriplayer.ui.component.common.NeriSearchField
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledModalBottomSheet
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenu
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenuItem
import moe.ouom.neriplayer.ui.component.overlay.SheetHeader
import moe.ouom.neriplayer.ui.component.overlay.rememberSheetContentMaxHeight
import moe.ouom.neriplayer.ui.component.sheet.bottomSheetScrollGuard
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.screen.mod.editor.ModEditorPageState
import moe.ouom.neriplayer.ui.screen.mod.editor.ModEditorSnackbar
import moe.ouom.neriplayer.ui.util.copyMessageRes
import moe.ouom.neriplayer.ui.util.copyPlainTextSafely
import moe.ouom.neriplayer.ui.viewmodel.feedbackText
import moe.ouom.neriplayer.ui.viewmodel.mod.ModFileEntry

/** 手机上从下面拉上来的文件列表 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ModFileSheet(page: ModEditorPageState) {
    if (!page.files.sheet) return
    DensityScaledModalBottomSheet(
        page.files::hide, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(Modifier.heightIn(max = rememberSheetContentMaxHeight()).bottomSheetScrollGuard()) {
            SheetHeader(stringResource(CoreCommonR.string.mod_files), subtitle = filesSummary(page)) { ModFileAddMenu(page) }
            ModFileSearch(page)
            Box(Modifier.weight(1f, fill = false)) {
                ModFileList(page, isNarrow = false)
                ModEditorSnackbar(page, Modifier.align(Alignment.BottomCenter))
            }
        }
    }
}

/** 平板上停在代码左边的一列 */
@Composable
internal fun ModFileColumn(page: ModEditorPageState, modifier: Modifier) = Surface(modifier, color = MaterialTheme.colorScheme.surfaceContainerLow) {
    Column {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 6.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(CoreCommonR.string.mod_files), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold
            )
            ModFileAddMenu(page)
        }
        ModFileSearch(page)
        ModFileList(page, isNarrow = true, Modifier.weight(1f))
    }
}

@Composable
private fun filesSummary(page: ModEditorPageState): String {
    val entries = page.viewModel.files.entries
    return stringResource(CoreCommonR.string.mod_files_count, entries.size) + " · " + fileSize(entries.sumOf(ModFileEntry::size))
}

@Composable
private fun ModFileSearch(page: ModEditorPageState) {
    if (page.viewModel.files.entries.size < SEARCH_FROM) return
    NeriSearchField(
        page.files.query, { page.files.query = it }, stringResource(CoreCommonR.string.mod_files_search), Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
    )
}

/** 打开时先滚到正在看的那个文件 */
@Composable
private fun ModFileList(page: ModEditorPageState, isNarrow: Boolean, modifier: Modifier = Modifier) {
    val desk = page.viewModel.files
    val state = page.files
    val rows = remember(desk.entries, state.query, state.collapsed) { fileRows(desk.entries, state.query, state.collapsed) }
    val problems = remember(page.viewModel.code.problems) { problemCounts(page.viewModel.code.problems) }
    val list = rememberLazyListState()
    LaunchedEffect(Unit) { list.showRow(rows.indexOfFirst { it.key == desk.open }) }
    LazyColumn(modifier, list, contentPadding = PaddingValues(top = 4.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        items(rows, ModFileRow::key, { it is ModFileRow.File }) { row ->
            when (row) {
                is ModFileRow.Folder -> ModFolderLine(row, fileRowMotion()) { state.toggle(row.path) }
                is ModFileRow.File -> {
                    val path = row.entry.path
                    ModEditorFile(row.entry, ModFileLook(path == desk.open, path in desk.changed, problems[path], isNarrow), page, fileRowMotion())
                }
            }
        }
    }
    if (rows.isEmpty()) Text(
        stringResource(CoreCommonR.string.mod_files_none), Modifier.padding(horizontal = 24.dp, vertical = 16.dp), style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

private suspend fun LazyListState.showRow(index: Int) {
    if (index > ROWS_IN_SIGHT) scrollToItem(index - ROWS_IN_SIGHT / 2)
}

@Composable
private fun ModEditorFile(entry: ModFileEntry, look: ModFileLook, page: ModEditorPageState, modifier: Modifier) {
    var menu by remember { mutableStateOf(false) }
    ModFileLine(entry, look, { page.files.open(entry.path) }, modifier, onLongClick = { menu = true }) {
        Box {
            HapticIconButton({ menu = true }, Modifier.size(40.dp)) {
                Icon(
                    Icons.Outlined.MoreVert, stringResource(CoreCommonR.string.mod_file_more, entry.name), Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            DropdownMenu(menu, { menu = false }) { ModFileActions(entry.path, page) { menu = false } }
        }
    }
}

/** 一个文件能做的事。入口不能改名也不能删 */
internal fun fileActions(path: String, page: ModEditorPageState, copy: () -> Unit): List<Pair<Int, () -> Unit>> = buildList {
    val files = page.files
    if (files.canImport(path)) add(CoreCommonR.string.mod_file_import to { files.insertImport(path) })
    if (files.canInsert(path)) add(CoreCommonR.string.mod_file_insert to { files.insertPath(path) })
    add(CoreCommonR.string.mod_file_copy_path to copy)
    if (path != PackPaths.ENTRY) {
        add(CoreCommonR.string.mod_file_rename to { files.dialog = ModFileDialog.Rename(path) })
        add(CoreCommonR.string.mod_file_duplicate to { files.duplicate(path) })
        add(CoreCommonR.string.mod_file_delete to { files.delete(path) })
    }
}

@Composable
private fun ModFileActions(path: String, page: ModEditorPageState, onDone: () -> Unit) {
    val context = LocalContext.current
    val copy = {
        val copied = context.getSystemService(ClipboardManager::class.java)?.copyPlainTextSafely("mod_path", path)
        if (copied != null) page.tell(feedbackText(copied.copyMessageRes()))
    }
    fileActions(path, page, copy).forEach { (title, action) ->
        DropdownMenuItem({
            Text(stringResource(title), color = if (title == CoreCommonR.string.mod_file_delete) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
        }, {
            onDone()
            action()
        })
    }
}

/** 新文件从哪里来：写一个、粘贴一个，或者从手机里选几个 */
@Composable
internal fun ModFileAddMenu(page: ModEditorPageState) = Box {
    var open by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val import = rememberFilePicker(page)
    HapticIconButton({ open = true }) { Icon(Icons.Outlined.Add, stringResource(CoreCommonR.string.mod_file_add)) }
    DropdownMenu(open, { open = false }) {
        val item = @Composable { title: Int, action: () -> Unit ->
            DropdownMenuItem({ Text(stringResource(title)) }, {
                open = false
                action()
            })
        }
        item(CoreCommonR.string.mod_file_new) { page.files.dialog = ModFileDialog.New() }
        item(CoreCommonR.string.mod_file_paste) { page.files.paste(clipboardText(context)) }
        item(CoreCommonR.string.mod_file_pick, import)
    }
}

internal fun clipboardText(context: Context): String? =
    context.getSystemService(ClipboardManager::class.java)?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()

/** 少于这么多个文件时一眼就能看完，不用找 */
private const val SEARCH_FROM = 12
private const val ROWS_IN_SIGHT = 8
