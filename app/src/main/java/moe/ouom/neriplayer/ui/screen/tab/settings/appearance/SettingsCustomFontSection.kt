package moe.ouom.neriplayer.ui.screen.tab.settings.appearance

import android.content.Context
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.settings.font.AppFontImportResult
import moe.ouom.neriplayer.data.settings.font.AppFontStorage
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsKeys
import moe.ouom.neriplayer.ui.feedback.launchOrShowUnavailable
import moe.ouom.neriplayer.ui.screen.tab.settings.component.LazyAnimatedVisibility
import moe.ouom.neriplayer.ui.screen.tab.settings.component.SettingChoiceRow
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope
import java.util.concurrent.atomic.AtomicBoolean

private val CustomFontPickerMimeTypes = arrayOf("*/*")

internal class CustomFontPickerPort(
    val previousPath: String?,
    val onCustomFontChange: (path: String?, displayName: String?) -> Unit,
    val onShowMessage: (String) -> Unit
)

internal class CustomFontImportOwner(
    private val importFont: suspend (Uri) -> AppFontImportResult,
    private val onImported: (path: String, displayName: String) -> Unit,
    private val onMessage: (String) -> Unit,
    private val formatMessage: (AppFontImportResult) -> String
) {
    private val importing = AtomicBoolean(false)

    suspend fun acceptPickerResult(uri: Uri?) {
        if (uri == null || !importing.compareAndSet(false, true)) return
        try {
            val result = importFont(uri)
            if (result is AppFontImportResult.Success) {
                onImported(result.filePath, result.displayName)
            }
            onMessage(formatMessage(result))
        } finally {
            importing.set(false)
        }
    }
}

internal fun customFontImportFeedbackMessage(
    context: Context,
    result: AppFontImportResult
): String = when (result) {
    is AppFontImportResult.Success ->
        context.getString(CoreCommonR.string.settings_custom_font_applied, result.displayName)
    AppFontImportResult.UnsupportedFormat ->
        context.getString(CoreCommonR.string.settings_custom_font_error_format)
    AppFontImportResult.FileTooLarge ->
        context.getString(CoreCommonR.string.settings_custom_font_error_too_large)
    AppFontImportResult.InvalidFont ->
        context.getString(CoreCommonR.string.settings_custom_font_error_invalid)
    AppFontImportResult.IoError ->
        context.getString(CoreCommonR.string.settings_custom_font_error_io)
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
internal fun rememberSettingsCustomFontPicker(
    port: CustomFontPickerPort
): () -> Unit {
    val context = LocalContext.current
    val scope: CoroutineScope = rememberStorageSafeScope()
    val latestPort = rememberUpdatedState(port)
    val owner = remember(context) {
        CustomFontImportOwner(
            importFont = { sourceUri ->
                AppFontStorage.importFromUri(context, sourceUri, latestPort.value.previousPath)
            },
            onImported = { path, displayName ->
                latestPort.value.onCustomFontChange(path, displayName)
            },
            onMessage = { message ->
                latestPort.value.onShowMessage(message)
            },
            formatMessage = { result -> customFontImportFeedbackMessage(context, result) }
        )
    }
    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
        onResult = { uri ->
            scope.launch { owner.acceptPickerResult(uri) }
        }
    )
    return CustomFontPickerAction(context, launcher).launch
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
