package moe.ouom.neriplayer.ui.screen.debug

/*
 * NeriPlayer - A unified Android player for streaming music and videos from multiple online platforms.
 * Copyright (C) 2025-2025 NeriPlayer developers
 * https://github.com/cwuom/NeriPlayer
 *
 * This software is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 3 of the License, or
 * (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this software.
 * If not, see <https://www.gnu.org/licenses/>.
 *
 * File: moe.ouom.neriplayer.ui.screen.debug/CrashLogListScreen
 * Created: 2025/1/11
 */

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import moe.ouom.neriplayer.ui.component.control.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.logFailure
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledAlertDialog as AlertDialog
import moe.ouom.neriplayer.ui.component.overlay.DialogMessage
import moe.ouom.neriplayer.ui.feedback.launchOrShowUnavailable
import moe.ouom.neriplayer.ui.feedback.showNeriSnackbar
import moe.ouom.neriplayer.ui.i18n.describeFailure
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope
import moe.ouom.neriplayer.util.crash.CrashReportStore
import moe.ouom.neriplayer.util.crash.SystemRecordFiles
import moe.ouom.neriplayer.R as AppR

@Composable
fun CrashLogListScreen(
    onBack: () -> Unit,
    onLogFileClick: (String) -> Unit
) {
    val context = LocalContext.current
    val records = remember(context) { SystemRecordFiles.directory(context) }
    val snackbarHostState = remember { SnackbarHostState() }
    val exportRecord = rememberRecordExport(snackbarHostState)
    val listFiles = {
        (listTextLogFiles(crashLogDirectory(context)) + SystemRecordFiles.list(records)).sortedByDescending(File::lastModified)
    }
    TextLogFileListScreen(
        titleRes = AppR.string.crash_log_title,
        clearConfirmRes = AppR.string.crash_log_clear_confirm,
        clearedCountRes = AppR.plurals.crash_log_cleared,
        emptyTitleRes = AppR.string.crash_log_no_file,
        emptyHintRes = AppR.string.crash_log_hint,
        resolveDirectory = { crashLogDirectory(context) },
        onBack = onBack,
        // 系统留下的文件不是文字，打不开，只能导出
        onLogFileClick = { path -> File(path).let { if (it.parentFile == records) exportRecord(it) else onLogFileClick(path) } },
        fileIcon = Icons.Rounded.BugReport,
        fileHue = Color(0xFFFF453A),
        snackbarHostState = snackbarHostState,
        listFiles = listFiles,
        clearFiles = { deleteTextLogFiles(crashLogDirectory(context)) + SystemRecordFiles.clear(records) },
        // 内存快照里可能有登录信息，没删掉的要继续列出来
        remainingFiles = listFiles
    )
}

/** 返回的函数会让用户选保存位置；内存快照先提醒里面可能有登录信息 */
@Composable
private fun rememberRecordExport(snackbarHostState: SnackbarHostState): (File) -> Unit {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberStorageSafeScope()
    var chosenPath by rememberSaveable { mutableStateOf<String?>(null) }
    var snapshot by remember { mutableStateOf<File?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val source = chosenPath?.let(::File)
        if (uri != null && source != null) {
            scope.launch {
                val failure = exportRecord(context, source, uri)
                val message = failure?.let { resources.getString(AppR.string.log_export_failed, resources.describeFailure(it)) }
                snackbarHostState.showNeriSnackbar(message ?: resources.getString(AppR.string.log_exported))
            }
        }
    }
    val export: (File) -> Unit = { file ->
        chosenPath = file.path
        launcher.launchOrShowUnavailable(context, file.name)
    }
    snapshot?.let { file ->
        MemorySnapshotDialog(onExport = { snapshot = null; export(file) }, onDismiss = { snapshot = null })
    }
    return { file -> if (SystemRecordFiles.isMemorySnapshot(file)) snapshot = file else export(file) }
}

@Composable
private fun MemorySnapshotDialog(onExport: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(AppR.string.memory_snapshot_export_title)) },
        text = { DialogMessage(stringResource(AppR.string.memory_snapshot_export_message)) },
        confirmButton = { TextButton(onClick = onExport) { Text(stringResource(AppR.string.log_export)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(CoreCommonR.string.action_cancel)) } }
    )
}

private suspend fun exportRecord(context: Context, source: File, destination: Uri): Throwable? = withContext(Dispatchers.IO) {
    runCatching { CrashReportStore.exportCrashReport(context, source, destination) }
        .logFailure("CrashLogList") { "Export failed: ${source.name}" }
        .exceptionOrNull()
}

internal fun crashLogDirectory(context: Context): File =
    File(context.getExternalFilesDir(null) ?: context.filesDir, "crashes")
