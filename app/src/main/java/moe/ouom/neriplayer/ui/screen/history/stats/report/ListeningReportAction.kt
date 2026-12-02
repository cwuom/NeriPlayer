package moe.ouom.neriplayer.ui.screen.history.stats.report

import android.content.ActivityNotFoundException
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Assignment
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import java.io.IOException
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.common.R as CommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.model.stats.PlaybackStatsPeriod
import moe.ouom.neriplayer.data.stats.report.ListeningReport
import moe.ouom.neriplayer.data.stats.report.ListeningReportPeriod
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledAlertDialog
import moe.ouom.neriplayer.ui.component.overlay.ScrollableDialogColumn
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.haptic.HapticTextButton

internal class ListeningReportViewModel : ViewModel() {
    var selected by mutableStateOf<ListeningReportPeriod?>(null)
        private set
    var report by mutableStateOf<ListeningReport?>(null)
        private set
    var loadFailed by mutableStateOf(false)
        private set
    var exportMessage by mutableIntStateOf(0)
        private set
    var exporting by mutableStateOf(false)
        private set
    private var load: Job? = null
    private var exportText: String? = null

    fun close() {
        load?.cancel()
        selected = null
        report = null
        loadFailed = false
        exportMessage = 0
    }

    fun open(period: ListeningReportPeriod) {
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

    fun prepareExport(document: ListeningReportDocument) {
        exportMessage = 0
        exportText = document.markdown()
        exporting = true
    }

    fun exportUnavailable() {
        exportText = null
        exporting = false
        exportMessage = R.string.report_save_failed
    }

    fun save(context: Context, uri: Uri?) {
        val text = exportText
        exportText = null
        if (uri == null || text == null) {
            exporting = false
            return
        }
        val source = selected
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val stream = context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException()
                    stream.bufferedWriter(Charsets.UTF_8).use { it.write(text) }
                }
                if (source == selected) exportMessage = R.string.report_saved
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (source == selected) exportMessage = R.string.report_save_failed
            } finally {
                exporting = false
            }
        }
    }
}

@Composable
internal fun ListeningReportAction(period: PlaybackStatsPeriod, anchor: LocalDate?) {
    val vm = viewModel<ListeningReportViewModel>()
    val context = LocalContext.current
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) {
        vm.save(context.applicationContext, it)
    }
    val range = when (period) {
        PlaybackStatsPeriod.MONTH -> anchor?.let { ListeningReportPeriod(it.year, it.monthValue) }
        PlaybackStatsPeriod.YEAR -> anchor?.let { ListeningReportPeriod(it.year) }
        else -> null
    }
    LaunchedEffect(range) { if (vm.selected != range) vm.close() }
    if (range == null) return
    HapticIconButton(onClick = { vm.open(range) }) {
        Icon(Icons.AutoMirrored.Outlined.Assignment, stringResource(R.string.report_generate))
    }
    if (vm.selected != range) return
    val resources = LocalResources.current
    val document = remember(vm.report, LocalConfiguration.current) { vm.report?.document(resources) }
    DensityScaledAlertDialog(
        onDismissRequest = vm::close,
        title = { Text(stringResource(if (range.month == null) R.string.report_year else R.string.report_month)) },
        text = {
            ScrollableDialogColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                when {
                    vm.loadFailed -> Text(stringResource(R.string.stats_load_failed))
                    document == null -> CircularProgressIndicator()
                    else -> {
                        document.paragraphs.forEach { Text(it) }
                        document.sections.forEach { section ->
                            Text(section.title, style = MaterialTheme.typography.titleSmall)
                            section.lines.forEachIndexed { index, line -> Text("${index + 1}. $line") }
                        }
                    }
                }
                if (vm.exportMessage != 0) Text(stringResource(vm.exportMessage))
            }
        },
        confirmButton = {
            if (vm.loadFailed) HapticTextButton(onClick = { vm.open(range) }) { Text(stringResource(CommonR.string.action_retry)) }
            else if (document != null) HapticTextButton(enabled = !vm.exporting, onClick = {
                vm.prepareExport(document)
                try {
                    pick.launch(document.filename)
                } catch (_: ActivityNotFoundException) {
                    vm.exportUnavailable()
                }
            }) { Text(stringResource(R.string.report_export)) }
        },
        dismissButton = { HapticTextButton(onClick = vm::close) { Text(stringResource(CommonR.string.action_close)) } }
    )
}
