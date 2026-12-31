package moe.ouom.neriplayer.ui.screen.tab.settings.appearance

import android.content.Context
import android.content.res.Resources
import android.net.Uri
import androidx.activity.compose.ManagedActivityResultLauncher
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.settings.font.AppFontImportResult
import moe.ouom.neriplayer.data.settings.font.AppFontStorage
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsKeys
import moe.ouom.neriplayer.ui.feedback.launchOrShowUnavailable
import moe.ouom.neriplayer.ui.screen.tab.settings.cards.SettingsCustomFontControls
import moe.ouom.neriplayer.ui.screen.tab.settings.component.LazyAnimatedVisibility
import moe.ouom.neriplayer.ui.screen.tab.settings.component.SettingChoiceRow
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton
import moe.ouom.neriplayer.ui.theme.AppFontLoader
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope
import java.util.concurrent.atomic.AtomicBoolean

private val CustomFontPickerMimeTypes = arrayOf("*/*")

internal class CustomFontPickerPort(
    val previousPath: String?,
    val onCustomFontChange: suspend (path: String?, displayName: String?) -> Unit,
    val onShowMessage: (String) -> Unit
)

internal class CustomFontImportOwner(
    private val importFont: suspend (Uri) -> AppFontImportResult,
    private val onPersist: suspend (path: String, displayName: String) -> Unit,
    private val readPreviousPath: () -> String? = { null },
    private val onPruneOld: suspend (keepPath: String, previousPath: String?) -> Unit = { _, _ -> },
    private val onRollbackNew: suspend (newPath: String) -> Unit = {},
    private val onClearPersisted: suspend () -> Unit = {},
    private val onCleanupAfterReset: suspend (previousPath: String?) -> Unit = {},
    private val onMessage: (String) -> Unit,
    private val formatMessage: (AppFontImportResult) -> String,
    private val formatResetMessage: () -> String = { "" }
) {
    private val busy = AtomicBoolean(false)

    suspend fun acceptPickerResult(uri: Uri?) {
        if (uri == null || !busy.compareAndSet(false, true)) return
        try {
            val previousPath = readPreviousPath()
            val result = importFont(uri)
            if (result !is AppFontImportResult.Success) {
                onMessage(formatMessage(result))
                return
            }
            val persisted = persistImportedFont(result)
            if (persisted) {
                onPruneOld(result.filePath, previousPath)
                onMessage(formatMessage(result))
            } else {
                onRollbackNew(result.filePath)
                onMessage(formatMessage(AppFontImportResult.IoError))
            }
        } finally {
            busy.set(false)
        }
    }

    suspend fun resetFont() {
        if (!busy.compareAndSet(false, true)) return
        try {
            val previousPath = readPreviousPath()
            onClearPersisted()
            onCleanupAfterReset(previousPath)
            val message = formatResetMessage()
            if (message.isNotEmpty()) {
                onMessage(message)
            }
        } finally {
            busy.set(false)
        }
    }

    private suspend fun persistImportedFont(result: AppFontImportResult.Success): Boolean = try {
        onPersist(result.filePath, result.displayName)
        true
    } catch (error: CancellationException) {
        throw error
    } catch (_: Throwable) {
        false
    }
}

internal fun customFontImportFeedbackMessage(
    resources: Resources,
    result: AppFontImportResult
): String = when (result) {
    is AppFontImportResult.Success ->
        resources.getString(CoreCommonR.string.settings_custom_font_applied, result.displayName)
    AppFontImportResult.UnsupportedFormat ->
        resources.getString(CoreCommonR.string.settings_custom_font_error_format)
    AppFontImportResult.FileTooLarge ->
        resources.getString(CoreCommonR.string.settings_custom_font_error_too_large)
    AppFontImportResult.InvalidFont ->
        resources.getString(CoreCommonR.string.settings_custom_font_error_invalid)
    AppFontImportResult.IoError ->
        resources.getString(CoreCommonR.string.settings_custom_font_error_io)
}

private class CustomFontPickerAction(
    private val context: Context,
    private val launcher: ManagedActivityResultLauncher<Array<String>, Uri?>
) {
    val launch: () -> Unit = {
        launcher.launchOrShowUnavailable(context, CustomFontPickerMimeTypes)
    }
}

@Composable
internal fun rememberSettingsCustomFontControls(
    port: CustomFontPickerPort
): SettingsCustomFontControls {
    val context = LocalContext.current
    val appContext = remember(context) { context.applicationContext }
    val latestResources = rememberUpdatedState(LocalResources.current)
    val scope: CoroutineScope = rememberStorageSafeScope()
    val latestPort = rememberUpdatedState(port)
    val owner = remember(appContext) {
        CustomFontImportOwner(
            importFont = { sourceUri ->
                AppFontStorage.importFromUri(
                    context = appContext,
                    sourceUri = sourceUri,
                    onValidated = { file, inspection, typeface ->
                        AppFontLoader.primeCache(file.absolutePath, file, inspection, typeface)
                    }
                )
            },
            onPersist = { path, displayName ->
                latestPort.value.onCustomFontChange(path, displayName)
            },
            readPreviousPath = { latestPort.value.previousPath },
            onPruneOld = { keepPath, previousPath ->
                AppFontStorage.pruneManagedFontsExcept(
                    context = appContext,
                    keepPath = keepPath,
                    extraPreviousPath = previousPath
                )
            },
            onRollbackNew = { newPath ->
                AppFontStorage.deleteManagedFont(appContext, newPath)
                AppFontLoader.invalidateCache()
            },
            onClearPersisted = {
                latestPort.value.onCustomFontChange(null, null)
            },
            onCleanupAfterReset = { previousPath ->
                AppFontStorage.deleteManagedFont(appContext, previousPath)
                AppFontStorage.clearAllManagedFonts(appContext)
                AppFontLoader.invalidateCache()
            },
            onMessage = { message ->
                latestPort.value.onShowMessage(message)
            },
            formatMessage = { result ->
                customFontImportFeedbackMessage(latestResources.value, result)
            },
            formatResetMessage = {
                latestResources.value.getString(CoreCommonR.string.settings_custom_font_reset_done)
            }
        )
    }
    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
        onResult = { uri ->
            scope.launch { owner.acceptPickerResult(uri) }
        }
    )
    val pickerAction = remember(context, launcher) { CustomFontPickerAction(context, launcher) }
    val onClear = remember(scope, owner) {
        {
            scope.launch { owner.resetFont() }
            Unit
        }
    }
    return remember(pickerAction, onClear) {
        SettingsCustomFontControls(
            onPick = pickerAction.launch,
            onClear = onClear
        )
    }
}

@Composable
internal fun SettingsCustomFontSection(
    fontPath: String?,
    fontName: String?,
    onPick: () -> Unit,
    onClear: () -> Unit
) {
    val hasCustomFont = !fontPath.isNullOrBlank()
    SettingChoiceRow(
        key = AutoSettingsKeys.CUSTOM_FONT_PATH,
        value = if (hasCustomFont) {
            fontName?.takeIf { it.isNotBlank() }
                ?: fontPath.substringAfterLast('/')
        } else {
            stringResource(CoreCommonR.string.settings_custom_font_default)
        },
        icon = rememberVectorPainter(Icons.Outlined.TextFields),
        onClick = onPick
    )
    LazyAnimatedVisibility(visible = hasCustomFont) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp)
                    .background(
                        color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.55f),
                        shape = RoundedCornerShape(12.dp)
                    )
                    .padding(horizontal = 14.dp, vertical = 10.dp)
            ) {
                Text(
                    text = stringResource(CoreCommonR.string.settings_custom_font_preview_sample),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = stringResource(CoreCommonR.string.settings_custom_font_preview_sample),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            MiuixSettingsTextButton(onClick = onClear) {
                Text(stringResource(CoreCommonR.string.settings_custom_font_reset))
            }
        }
    }
}
