package moe.ouom.neriplayer.ui.screen.history.stats.report

import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Assignment
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.common.R as CommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.stats.report.ListeningReport
import moe.ouom.neriplayer.data.stats.report.ListeningReportWindow
import moe.ouom.neriplayer.ui.component.mcp.ListeningMcpControls
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledAlertDialog
import moe.ouom.neriplayer.ui.component.overlay.ScrollableDialogColumn
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.haptic.HapticTextButton

private const val PendingExportFile = "pendingReportFile"

internal class ListeningReportViewModel(private val savedState: SavedStateHandle) : ViewModel() {
    var selected by mutableStateOf<ListeningReportWindow?>(null)
        private set
    var report by mutableStateOf<ListeningReport?>(null)
        private set
    var loadFailed by mutableStateOf(false)
        private set
    var exportMessage by mutableIntStateOf(0)
        private set
    var exporting by mutableStateOf(savedState.contains(PendingExportFile))
        private set
    private var load: Job? = null

    fun close() {
        load?.cancel()
        selected = null
        report = null
        loadFailed = false
        exportMessage = 0
    }

    fun open(period: ListeningReportWindow) {
        close()
        selected = period
        load = viewModelScope.launch {
            try {
                report = AppContainer.playbackStatsRepo.readListeningReport(period)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                loadFailed = true
            }
        }
    }

    suspend fun launchExport(context: Context, document: ListeningReportDocument, launchPicker: (String) -> Unit) {
        if (exporting) return
        exportMessage = 0
        exporting = true
        val snapshot = File(context.cacheDir, "listening-report-${UUID.randomUUID()}.md")
        var launched = false
        try {
            withContext(Dispatchers.IO) { snapshot.writeText(document.markdown()) }
            savedState[PendingExportFile] = snapshot.name
            launchPicker(document.filename)
            launched = true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            showExportMessage(context, R.string.report_save_failed)
        } finally {
            if (!launched) {
                savedState.remove<String>(PendingExportFile)
                withContext(NonCancellable + Dispatchers.IO) { snapshot.delete() }
                exporting = false
            }
        }
    }

    fun save(context: Context, uri: Uri?): Job {
        val snapshot = savedState.remove<String>(PendingExportFile)?.let { File(context.cacheDir, it) }
        val source = selected
        return viewModelScope.launch {
            try {
                if (uri == null) return@launch
                withContext(Dispatchers.IO) {
                    checkNotNull(snapshot).inputStream().use { input ->
                        val output = context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException()
                        output.use { input.copyTo(it) }
                    }
                }
                if (source == selected) showExportMessage(context, R.string.report_saved)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (source == selected) showExportMessage(context, R.string.report_save_failed)
            } finally {
                withContext(NonCancellable + Dispatchers.IO) { snapshot?.delete() }
                exporting = false
            }
        }
    }

    private fun showExportMessage(context: Context, message: Int) {
        if (selected != null) exportMessage = message
        else Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }
}

@Composable
internal fun ListeningReportAction(range: ListeningReportWindow) {
    val vm = viewModel<ListeningReportViewModel>()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) {
        vm.save(context.applicationContext, it)
    }
    LaunchedEffect(range) { if (vm.selected != range) vm.close() }
    HapticIconButton(onClick = { vm.open(range) }) {
        Icon(Icons.AutoMirrored.Outlined.Assignment, stringResource(R.string.report_generate))
    }
    if (vm.selected != range) return
    val resources = LocalResources.current
    val document = remember(vm.report, LocalConfiguration.current) { vm.report?.document(resources) }
    DensityScaledAlertDialog(
        onDismissRequest = vm::close,
        title = { Text(stringResource(range.titleRes)) },
        text = {
            ScrollableDialogColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                ListeningMcpReportShare()
                when {
                    vm.loadFailed -> Text(stringResource(R.string.stats_load_failed))
                    document == null -> CircularProgressIndicator()
                    else -> {
                        document.paragraphs.forEach { Text(it) }
                        document.sections.forEach { section ->
                            Text(section.title, style = MaterialTheme.typography.titleSmall)
                            section.lines.forEachIndexed { index, line ->
                                Text(if (section.ranked) "${index + 1}. $line" else line)
                            }
                        }
                    }
                }
                if (vm.exportMessage != 0) Text(stringResource(vm.exportMessage))
            }
        },
        confirmButton = {
            if (vm.loadFailed) HapticTextButton(onClick = { vm.open(range) }) { Text(stringResource(CommonR.string.action_retry)) }
            else if (document != null) HapticTextButton(enabled = !vm.exporting, onClick = {
                scope.launch { vm.launchExport(context.applicationContext, document) { pick.launch(it) } }
            }) { Text(stringResource(R.string.report_export)) }
        },
        dismissButton = { HapticTextButton(onClick = vm::close) { Text(stringResource(CommonR.string.action_close)) } }
    )
}

@Composable
private fun ListeningMcpReportShare() {
    var expanded by rememberSaveable { mutableStateOf(false) }
    HapticTextButton(onClick = { expanded = !expanded }) {
        Icon(Icons.Outlined.Share, contentDescription = null)
        Spacer(Modifier.width(8.dp))
        Text(stringResource(CommonR.string.mcp_share))
    }
    if (expanded) ListeningMcpControls(AppContainer.settingsRepo)
}
