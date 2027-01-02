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
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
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

private val CustomFontPickerMimeTypes = arrayOf("*/*")

internal class CustomFontPickerPort(
    val onCustomFontChange: suspend (path: String?, displayName: String?) -> Unit,
    val onShowMessage: (String) -> Unit
)

/** 同一时间只做一件事：导入或恢复还没结束时，后来的请求不处理；界面看 [importing] 停用按钮 */
@Stable
internal class CustomFontImportOwner(
    private val importFont: suspend (Uri) -> AppFontImportResult,
    private val clearFont: suspend () -> Unit,
    private val onMessage: (String) -> Unit,
    private val formatMessage: (AppFontImportResult) -> String,
    private val formatResetMessage: () -> String
) {
    private val turn = Mutex()

    var importing by mutableStateOf(false)
        private set

    suspend fun acceptPickerResult(uri: Uri?) {
        if (uri == null) return
        runExclusive {
            val result = try {
                importing = true
                importFont(uri)
            } finally {
                importing = false
            }
            onMessage(formatMessage(result))
        }
    }

    suspend fun resetFont() = runExclusive {
        clearFont()
        onMessage(formatResetMessage())
    }

    private suspend inline fun runExclusive(block: () -> Unit) {
        if (!turn.tryLock()) return
        try {
            block()
        } finally {
            turn.unlock()
        }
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
                AppFontStorage.importAndPersist(
                    context = appContext,
                    sourceUri = sourceUri,
                    onPersist = { path, displayName -> latestPort.value.onCustomFontChange(path, displayName) },
                    onRollback = { AppFontLoader.invalidateCache() },
                    onValidated = { file, inspection, typeface ->
                        AppFontLoader.primeCache(file.absolutePath, file, inspection, typeface)
                    }
                )
            },
            clearFont = {
                AppFontStorage.resetAndClear(
                    context = appContext,
                    onClearPersisted = { latestPort.value.onCustomFontChange(null, null) },
                    onAfterClear = AppFontLoader::invalidateCache
                )
            },
            onMessage = { message -> latestPort.value.onShowMessage(message) },
            formatMessage = { result -> customFontImportFeedbackMessage(latestResources.value, result) },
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
    return SettingsCustomFontControls(
        importing = owner.importing,
        onPick = pickerAction.launch,
        onClear = onClear
    )
}

@Composable
internal fun SettingsCustomFontSection(
    fontPath: String?,
    fontName: String?,
    controls: SettingsCustomFontControls
) {
    val hasCustomFont = !fontPath.isNullOrBlank()
    SettingChoiceRow(
        key = AutoSettingsKeys.CUSTOM_FONT_PATH,
        value = when {
            controls.importing -> stringResource(CoreCommonR.string.settings_custom_font_importing)
            hasCustomFont -> fontName?.takeIf { it.isNotBlank() } ?: fontPath.substringAfterLast('/')
            else -> stringResource(CoreCommonR.string.settings_custom_font_default)
        },
        icon = rememberVectorPainter(Icons.Outlined.TextFields),
        enabled = !controls.importing,
        onClick = controls.onPick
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
            MiuixSettingsTextButton(onClick = controls.onClear, enabled = !controls.importing) {
                Text(stringResource(CoreCommonR.string.settings_custom_font_reset))
            }
        }
    }
}
