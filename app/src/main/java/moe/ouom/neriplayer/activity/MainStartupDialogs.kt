package moe.ouom.neriplayer.activity

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.ui.haptic.HapticTextButton
import moe.ouom.neriplayer.util.crash.CrashReportStore
import kotlin.time.Duration.Companion.milliseconds
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledAlertDialog as AlertDialog
import moe.ouom.neriplayer.R as AppR

@Composable
internal fun GitHubSyncWarningDialog(
    onConfirm: () -> Unit,
    onDismissReminder: () -> Unit
) {
    var countdown by remember { mutableIntStateOf(3) }
    LaunchedEffect(Unit) {
        while (countdown > 0) {
            delay(1000.milliseconds)
            countdown--
        }
    }

    AlertDialog(
        onDismissRequest = onConfirm,
        title = { Text(stringResource(CoreCommonR.string.github_sync_warning_title)) },
        text = { Text(stringResource(CoreCommonR.string.github_sync_warning_message)) },
        confirmButton = {
            HapticTextButton(onClick = onConfirm) {
                Text(stringResource(CoreCommonR.string.action_confirm))
            }
        },
        dismissButton = {
            HapticTextButton(
                onClick = onDismissReminder,
                enabled = countdown == 0
            ) {
                Text(
                    if (countdown > 0) {
                        stringResource(CoreCommonR.string.github_sync_no_remind_countdown, countdown)
                    } else {
                        stringResource(CoreCommonR.string.github_sync_no_remind)
                    }
                )
            }
        }
    )
}

@Composable
internal fun StartupCrashReportDialog(
    report: CrashReportStore.PendingCrashReport,
    onCopy: () -> Unit,
    onExport: () -> Unit,
    onClose: () -> Unit
) {
    AlertDialog(
        onDismissRequest = { },
        title = {
            Text(
                text = when (report.origin) {
                    CrashReportStore.CrashOrigin.Jvm ->
                        stringResource(AppR.string.startup_crash_report_title_jvm)

                    CrashReportStore.CrashOrigin.Native ->
                        stringResource(AppR.string.startup_crash_report_title_native)

                    CrashReportStore.CrashOrigin.Anr ->
                        stringResource(AppR.string.startup_crash_report_title_anr)

                    CrashReportStore.CrashOrigin.Unknown ->
                        stringResource(AppR.string.startup_crash_report_title)
                }
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(320.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = stringResource(
                        AppR.string.startup_crash_report_desc,
                        report.file.name
                    )
                )
                if (report.previewTruncated) {
                    Text(
                        text = stringResource(AppR.string.startup_crash_report_truncated),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                Text(
                    text = report.previewContent.ifBlank {
                        stringResource(AppR.string.log_cannot_read)
                    },
                    style = MaterialTheme.typography.bodySmall
                )
            }
        },
        dismissButton = {
            HapticTextButton(onClick = onCopy) {
                Text(stringResource(AppR.string.debug_copy_all))
            }
        },
        neutralButton = {
            HapticTextButton(onClick = onExport) {
                Text(stringResource(AppR.string.log_export))
            }
        },
        confirmButton = {
            HapticTextButton(onClick = onClose) {
                Text(stringResource(CoreCommonR.string.action_close))
            }
        }
    )
}
