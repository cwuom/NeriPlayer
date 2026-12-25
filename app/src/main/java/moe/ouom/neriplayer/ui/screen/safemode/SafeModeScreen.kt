package moe.ouom.neriplayer.ui.screen.safemode

import android.content.ClipboardManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.io.File
import java.io.IOException
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.startup.safemode.SafeModeManager
import moe.ouom.neriplayer.data.local.database.DatabaseVersionState
import moe.ouom.neriplayer.ui.component.control.Button
import moe.ouom.neriplayer.ui.component.control.CircularProgressIndicator
import moe.ouom.neriplayer.ui.component.control.OutlinedButton
import moe.ouom.neriplayer.ui.component.control.TextButton
import moe.ouom.neriplayer.ui.component.focus.focusRing
import moe.ouom.neriplayer.ui.component.focus.keyScrollPastEnds
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledAlertDialog as AlertDialog
import moe.ouom.neriplayer.ui.component.overlay.DialogActionTextButton
import moe.ouom.neriplayer.ui.component.overlay.DialogMessage
import moe.ouom.neriplayer.ui.feedback.NeriOverlaySnackbarHost
import moe.ouom.neriplayer.ui.feedback.showNeriSnackbar
import moe.ouom.neriplayer.ui.i18n.describeFailure
import moe.ouom.neriplayer.ui.screen.mod.ask.modNameLine
import moe.ouom.neriplayer.ui.util.ClipboardCopyResult
import moe.ouom.neriplayer.ui.util.copyPlainTextSafely
import moe.ouom.neriplayer.util.crash.CrashReportStore
import moe.ouom.neriplayer.util.platform.tryLaunch

@Composable
fun SafeModeScreen(
    onRestoreNormal: () -> Unit
) {
    val context = LocalContext.current
    val composeResources = LocalResources.current
    val scope = rememberCoroutineScope()
    var report by remember { mutableStateOf<CrashReportStore.PendingCrashReport?>(null) }
    var loading by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var showResetLoginDialog by remember { mutableStateOf(false) }
    var showResetSettingsDialog by remember { mutableStateOf(false) }
    var exportReport by remember { mutableStateOf<CrashReportStore.PendingCrashReport?>(null) }
    val snackbarHostState = remember { SnackbarHostState() }
    val databaseProblem = remember(context) { SafeModeManager.databaseProblem(context) }

    fun showMessage(
        message: String,
        duration: SnackbarDuration = SnackbarDuration.Short
    ) {
        scope.launch {
            snackbarHostState.showNeriSnackbar(
                message = message,
                duration = duration
            )
        }
    }

    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/plain")
    ) { uri: Uri? ->
        val currentReport = exportReport ?: return@rememberLauncherForActivityResult
        if (uri == null) {
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            runCatching {
                SafeModeManager.exportCrashReport(
                    context = context,
                    report = currentReport,
                    destination = uri
                )
            }.onSuccess {
                showMessage(composeResources.getString(AppR.string.log_exported))
            }.onFailure { error ->
                NPLogger.w("SafeModeScreen", "Crash report export failed", error)
                showMessage(
                    composeResources.getString(AppR.string.log_export_failed, composeResources.describeFailure(error)),
                    duration = SnackbarDuration.Long
                )
            }
        }
    }

    LaunchedEffect(Unit) {
        report = SafeModeManager.readPendingCrashReport(context)
        loading = false
    }

    if (showResetLoginDialog) {
        AlertDialog(
            onDismissRequest = { if (!busy) showResetLoginDialog = false },
            title = { Text(stringResource(AppR.string.safe_mode_reset_login_confirm_title)) },
            text = { DialogMessage(stringResource(AppR.string.safe_mode_reset_login_confirm_message)) },
            confirmButton = {
                DialogActionTextButton(
                    enabled = !busy,
                    onClick = {
                        scope.launch {
                            busy = true
                            runCatching {
                                SafeModeManager.clearAllCookiesAndLoginOptions(context)
                            }.onSuccess {
                                showResetLoginDialog = false
                                showMessage(
                                    composeResources.getString(AppR.string.safe_mode_reset_login_done)
                                )
                            }.onFailure { error ->
                                NPLogger.e("SafeModeScreen", "Clear platform logins failed", error)
                                showMessage(
                                    composeResources.getString(AppR.string.safe_mode_reset_login_failed, composeResources.describeFailure(error)),
                                    duration = SnackbarDuration.Long
                                )
                            }
                            busy = false
                        }
                    }
                ) {
                    Text(stringResource(CoreCommonR.string.action_confirm))
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !busy,
                    onClick = { showResetLoginDialog = false }
                ) {
                    Text(stringResource(CoreCommonR.string.action_cancel))
                }
            }
        )
    }

    if (showResetSettingsDialog) {
        AlertDialog(
            onDismissRequest = { if (!busy) showResetSettingsDialog = false },
            title = { Text(stringResource(AppR.string.safe_mode_reset_settings_confirm_title)) },
            text = { DialogMessage(stringResource(AppR.string.safe_mode_reset_settings_confirm_message)) },
            confirmButton = {
                DialogActionTextButton(
                    enabled = !busy,
                    onClick = {
                        scope.launch {
                            busy = true
                            runCatching {
                                SafeModeManager.resetAppSettings(context)
                            }.onSuccess {
                                showResetSettingsDialog = false
                                showMessage(
                                    composeResources.getString(AppR.string.safe_mode_reset_settings_done)
                                )
                            }.onFailure { error ->
                                NPLogger.e("SafeModeScreen", "Reset app settings failed", error)
                                showMessage(
                                    composeResources.getString(AppR.string.safe_mode_reset_settings_failed, composeResources.describeFailure(error)),
                                    duration = SnackbarDuration.Long
                                )
                            }
                            busy = false
                        }
                    }
                ) {
                    Text(stringResource(CoreCommonR.string.action_confirm))
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !busy,
                    onClick = { showResetSettingsDialog = false }
                ) {
                    Text(stringResource(CoreCommonR.string.action_cancel))
                }
            }
        )
    }

    val page = rememberScrollState()
    Box(modifier = Modifier.fillMaxSize().focusRing()) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.surface,
            contentColor = MaterialTheme.colorScheme.onSurface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .keyScrollPastEnds(page)
                    .verticalScroll(page)
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                SafeModeHeader(databaseProblem)

                if (loading) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(180.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator()
                    }
                } else {
                    CrashLogPreviewCard(
                        report = report,
                        onCopy = {
                            val currentReport = report ?: return@CrashLogPreviewCard
                            scope.launch {
                                val fullContent = SafeModeManager.readFullCrashReport(currentReport.file)
                                    ?: currentReport.previewContent
                                val copyResult = copyLogToClipboard(
                                    clipboardManager = context.getSystemService(ClipboardManager::class.java),
                                    content = fullContent
                                )
                                val messageRes = when (copyResult) {
                                    is ClipboardCopyResult.Copied -> if (copyResult.wasTruncated) {
                                        CoreCommonR.string.toast_copy_truncated
                                    } else {
                                        AppR.string.log_copied
                                    }
                                    ClipboardCopyResult.TransactionTooLarge -> CoreCommonR.string.toast_copy_failed
                                    null -> AppR.string.log_cannot_read
                                }
                                showMessage(composeResources.getString(messageRes))
                            }
                        },
                        onExport = {
                            val currentReport = report ?: return@CrashLogPreviewCard
                            exportReport = currentReport
                            if (!exportLauncher.tryLaunch(currentReport.file.name)) {
                                exportReport = null
                                showMessage(composeResources.getString(CoreCommonR.string.error_no_app_for_action))
                            }
                        }
                    )
                }

                // 多半是来看是不是模组弄的，放在前面不用翻
                SafeModeModsCard(report?.file, busy = busy, onBusyChange = { busy = it }, onShowMessage = ::showMessage)

                SafeModeExportCard(
                    busy = busy,
                    playlistsReadable = databaseProblem == null,
                    onShowMessage = ::showMessage
                )

                RecoveryActionCard(
                    busy = busy,
                    onResetLogin = { showResetLoginDialog = true },
                    onResetSettings = { showResetSettingsDialog = true },
                    onRestoreNormal = onRestoreNormal
                )
            }
        }
        NeriOverlaySnackbarHost(hostState = snackbarHostState)
    }
}

@Composable
private fun SafeModeHeader(databaseProblem: DatabaseVersionState?) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = stringResource(AppR.string.safe_mode_title),
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.SemiBold
        )
        Text(
            text = stringResource(safeModeReason(databaseProblem)),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = stringResource(AppR.string.safe_mode_component_lock),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error
        )
    }
}

@StringRes
internal fun safeModeReason(databaseProblem: DatabaseVersionState?): Int = when (databaseProblem) {
    is DatabaseVersionState.NewerThanApp -> AppR.string.safe_mode_database_newer
    is DatabaseVersionState.Unreadable -> AppR.string.safe_mode_database_unreadable
    else -> AppR.string.safe_mode_subtitle
}

@Composable
internal fun CrashLogPreviewCard(
    report: CrashReportStore.PendingCrashReport?,
    onCopy: () -> Unit,
    onExport: () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
        )
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = stringResource(AppR.string.safe_mode_log_preview),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            if (report == null) {
                Text(
                    text = stringResource(AppR.string.safe_mode_log_empty),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                return@Column
            }

            Text(
                text = stringResource(AppR.string.safe_mode_log_file, report.file.name),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (report.previewTruncated) {
                Text(
                    text = stringResource(AppR.string.startup_crash_report_truncated),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            HorizontalDivider()
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(320.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                Text(
                    text = report.previewContent.ifBlank {
                        stringResource(AppR.string.log_cannot_read)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace
                )
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                OutlinedButton(
                    onClick = onCopy,
                    modifier = Modifier.weight(1f)
                ) {
                    Text(stringResource(AppR.string.safe_mode_copy_log))
                }
                Button(
                    onClick = onExport,
                    modifier = Modifier.weight(1f)
                ) {
                    Text(stringResource(AppR.string.safe_mode_export_log))
                }
            }
        }
    }
}

/** 崩溃那一刻正好在起作用的模组。说不准是不是它们，所以由用户决定 */
@Composable
private fun SafeModeSuspects(names: List<String>, enabled: Boolean, onDisable: () -> Unit) {
    Text(
        text = stringResource(CoreCommonR.string.mod_crash_suspects, names.joinToString(" · ", transform = ::modNameLine)),
        style = MaterialTheme.typography.bodyMedium
    )
    Button(onClick = onDisable, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(CoreCommonR.string.mod_crash_disable_suspects))
    }
}

/** 停用可以随时撤回，不需要再弹一次确认 */
@Composable
private fun SafeModeModsCard(report: File?, busy: Boolean, onBusyChange: (Boolean) -> Unit, onShowMessage: (String, SnackbarDuration) -> Unit) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    var suspects by remember { mutableStateOf(emptyList<String>()) }
    LaunchedEffect(report) { suspects = SafeModeManager.suspectedMods(context, report) }
    // 只有写得进磁盘才算停用了，写不进时说明原因
    fun turnOff(action: suspend () -> String) {
        onBusyChange(true)
        scope.launch {
            val message = try {
                action().also { suspects = emptyList() }
            } catch (error: IOException) {
                NPLogger.e("SafeModeScreen", "Disable mods failed", error)
                resources.getString(CoreCommonR.string.mod_load_failed, error.message.orEmpty())
            } finally {
                onBusyChange(false)
            }
            onShowMessage(message, SnackbarDuration.Short)
        }
    }
    Card {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                text = stringResource(CoreCommonR.string.mod_disable_all),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = stringResource(CoreCommonR.string.mod_disable_all_desc),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (suspects.isNotEmpty()) SafeModeSuspects(suspects, enabled = !busy) {
                turnOff { resources.getString(CoreCommonR.string.mod_disable_all_done, SafeModeManager.disableSuspectedMods(context)) }
            }
            OutlinedButton(
                onClick = { turnOff { resources.getString(CoreCommonR.string.mod_disable_all_done, SafeModeManager.disableAllMods(context)) } },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(stringResource(CoreCommonR.string.mod_disable_all))
            }
        }
    }
}

@Composable
internal fun RecoveryActionCard(
    busy: Boolean,
    onResetLogin: () -> Unit,
    onResetSettings: () -> Unit,
    onRestoreNormal: () -> Unit
) {
    Card {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = stringResource(AppR.string.safe_mode_reset_login),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = stringResource(AppR.string.safe_mode_reset_login_desc),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedButton(
                onClick = onResetLogin,
                enabled = !busy,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(stringResource(AppR.string.safe_mode_reset_login))
            }
            HorizontalDivider()
            Text(
                text = stringResource(AppR.string.safe_mode_reset_settings),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = stringResource(AppR.string.safe_mode_reset_settings_desc),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedButton(
                onClick = onResetSettings,
                enabled = !busy,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(stringResource(AppR.string.safe_mode_reset_settings))
            }
            HorizontalDivider()
            Text(
                text = stringResource(AppR.string.safe_mode_restore_normal_desc),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Button(
                onClick = onRestoreNormal,
                enabled = !busy,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(stringResource(AppR.string.safe_mode_restore_normal))
            }
        }
    }
}

internal fun copyLogToClipboard(
    clipboardManager: ClipboardManager?,
    content: String
): ClipboardCopyResult? {
    if (content.isBlank()) {
        return null
    }
    return clipboardManager?.copyPlainTextSafely("safe_mode_crash_log", content)
}
