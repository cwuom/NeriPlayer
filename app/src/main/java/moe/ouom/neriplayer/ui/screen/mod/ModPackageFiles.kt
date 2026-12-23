package moe.ouom.neriplayer.ui.screen.mod

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.io.IOException
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.mod.pack.ModCode
import moe.ouom.neriplayer.mod.pack.WorkingFile
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledModalBottomSheet
import moe.ouom.neriplayer.ui.component.overlay.SheetHeader
import moe.ouom.neriplayer.ui.component.overlay.rememberSheetContentMaxHeight
import moe.ouom.neriplayer.ui.component.sheet.bottomSheetScrollGuard
import moe.ouom.neriplayer.ui.feedback.AppFeedback
import moe.ouom.neriplayer.ui.screen.mod.editor.files.ModExport
import moe.ouom.neriplayer.ui.screen.mod.editor.files.ModExportDialog
import moe.ouom.neriplayer.ui.screen.mod.editor.files.ModFileLine
import moe.ouom.neriplayer.ui.screen.mod.editor.files.ModFileLook
import moe.ouom.neriplayer.ui.screen.mod.editor.files.ModFilePreview
import moe.ouom.neriplayer.ui.screen.mod.editor.files.ModFileRow
import moe.ouom.neriplayer.ui.screen.mod.editor.files.ModFolderLine
import moe.ouom.neriplayer.ui.screen.mod.editor.files.fileRowMotion
import moe.ouom.neriplayer.ui.screen.mod.editor.files.fileRows
import moe.ouom.neriplayer.ui.screen.mod.editor.files.fileSize
import moe.ouom.neriplayer.ui.viewmodel.mod.FILE_ORDER
import moe.ouom.neriplayer.ui.viewmodel.mod.ModFileEntry

/** 由几个文件组成的模组，详情页里多出来的两行 */
@Composable
internal fun ModPackageRows(mod: InstalledMod, onOpen: (ModDialog) -> Unit) {
    ModPackageRow(packageSummary(mod.files.size, mod.sizeBytes)) { onOpen(ModDialog.Files) }
    ModRow(
        stringResource(CoreCommonR.string.mod_pack_export), description = stringResource(CoreCommonR.string.mod_pack_export_desc),
        leading = { ModIconTile(Icons.Outlined.Share) }, onClick = { onOpen(ModDialog.Export) }
    )
}

/** 里面有几个文件、一共多大，点开就能看。安装前的确认面板里也是这一行 */
@Composable
internal fun ModPackageRow(summary: String, onClick: () -> Unit) = ModRow(
    stringResource(CoreCommonR.string.mod_files), description = summary, leading = { ModIconTile(Icons.Outlined.FolderOpen) }, onClick = onClick
) { ModChevron() }

@Composable
internal fun packageSummary(files: Int, bytes: Long): String = stringResource(CoreCommonR.string.mod_files_count, files) + " · " + fileSize(bytes)

@Composable
internal fun ModPackageExport(mod: InstalledMod, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val export = remember(mod.id) { ModExport(mod.manifest.name) { AppContainer.mods.manager.code(mod.id) } }
    ModExportDialog(export, { AppFeedback.show(context, it.resolve(resources)) }, onDismiss)
}

/** 装着的这一份里有什么。只看不改，要改就去编辑页 */
@Composable
internal fun ModPackageFiles(mod: InstalledMod, onDismiss: () -> Unit) {
    val code by produceState<ModCode?>(null, mod.id, mod.sha256) {
        value = try {
            AppContainer.mods.manager.code(mod.id)
        } catch (error: IOException) {
            NPLogger.w("Mods", "the files of ${mod.id} cannot be read", error)
            onDismiss()
            null
        }
    }
    ModPackageBrowser(code, packageSummary(mod.files.size, mod.sizeBytes), onDismiss)
}

/** [code] 可以是装着的，也可以是还没装的。这里只认它，不去别处读 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ModPackageBrowser(code: ModCode?, summary: String, onDismiss: () -> Unit) {
    var collapsed by remember { mutableStateOf(emptySet<String>()) }
    var shown by remember { mutableStateOf<String?>(null) }
    val entries = remember(code) { code?.sizes.orEmpty().map { (path, size) -> ModFileEntry(path, size) }.sortedWith(FILE_ORDER) }
    val rows = remember(entries, collapsed) { fileRows(entries, "", collapsed) }
    DensityScaledModalBottomSheet(
        onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(Modifier.heightIn(max = rememberSheetContentMaxHeight()).bottomSheetScrollGuard()) {
            SheetHeader(stringResource(CoreCommonR.string.mod_files), subtitle = summary)
            LazyColumn(Modifier.weight(1f, fill = false), contentPadding = PaddingValues(bottom = 16.dp)) {
                items(rows, ModFileRow::key) { row ->
                    when (row) {
                        is ModFileRow.Folder -> ModFolderLine(row, fileRowMotion()) {
                            collapsed = if (row.path in collapsed) collapsed - row.path else collapsed + row.path
                        }
                        is ModFileRow.File -> ModFileLine(row.entry, ModFileLook(), { shown = row.entry.path }, fileRowMotion().padding(end = 8.dp))
                    }
                }
            }
        }
    }
    shown?.let { path -> ModStoredPreview(path, code) { shown = null } }
}

@Composable
private fun ModStoredPreview(path: String, code: ModCode?, onDismiss: () -> Unit) {
    val file = remember(path, code) { code?.read(path)?.let(::WorkingFile) }
    if (file == null) LaunchedEffect(path) { onDismiss() } else ModFilePreview(path, file, onDismiss)
}
