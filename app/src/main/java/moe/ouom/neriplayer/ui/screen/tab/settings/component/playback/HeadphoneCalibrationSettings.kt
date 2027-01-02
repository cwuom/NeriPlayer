package moe.ouom.neriplayer.ui.screen.tab.settings.component.playback

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.player.spatial.calibration.HeadphoneCalibration
import moe.ouom.neriplayer.core.player.spatial.calibration.HeadphoneImport
import moe.ouom.neriplayer.core.player.spatial.calibration.HeadphoneStatus
import moe.ouom.neriplayer.data.model.playback.spatial.HeadphoneProfile
import moe.ouom.neriplayer.data.model.playback.spatial.HeadphoneProfileCodec
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledAlertDialog
import moe.ouom.neriplayer.ui.feedback.AppFeedback
import moe.ouom.neriplayer.ui.feedback.launchOrShowUnavailable
import moe.ouom.neriplayer.ui.haptic.HapticTextButton
import moe.ouom.neriplayer.ui.screen.calibration.LocalOpenHeadphoneCalibration
import moe.ouom.neriplayer.ui.screen.calibration.headphoneTitle
import moe.ouom.neriplayer.ui.screen.calibration.profileTitle
import moe.ouom.neriplayer.ui.screen.tab.settings.page.MiuixSettingsSectionIntro
import moe.ouom.neriplayer.ui.screen.tab.settings.page.settingsHighlightTarget
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope

@Stable
internal class HeadphoneCalibrationSettingsActions(val calibrate: () -> Unit, val export: () -> Unit, val import: () -> Unit, val remove: () -> Unit)

/** 系统渲染时的音色校准：现在接着的耳机校准过没有，结果可以搬走也可以搬来 */
@Composable
internal fun HeadphoneCalibrationSettings() {
    if (!remember { HeadphoneCalibration.supported() }) return
    val headphones by HeadphoneCalibration.headphones.collectAsStateWithLifecycle(null)
    val open = LocalOpenHeadphoneCalibration.current ?: return
    val profile = headphones?.profile
    val import = rememberProfileImport()
    val export = rememberProfileExport(profile, headphoneTitle(headphones))
    HeadphoneCalibrationSection(
        headphones,
        remember(open, import, export, profile) {
            HeadphoneCalibrationSettingsActions(open, export, import) { profile?.let { HeadphoneCalibration.remove(it.headphones) } }
        }
    )
}

@Composable
internal fun HeadphoneCalibrationSection(headphones: HeadphoneStatus?, actions: HeadphoneCalibrationSettingsActions) {
    var removing by rememberSaveable { mutableStateOf(false) }
    val calibrated = headphones?.profile != null
    MiuixSettingsSectionIntro(
        title = stringResource(CoreCommonR.string.headphone_calibration),
        description = when {
            headphones == null -> stringResource(CoreCommonR.string.headphone_calibration_desc)
            calibrated -> stringResource(CoreCommonR.string.headphone_calibrated, headphoneTitle(headphones))
            else -> headphones.borrowed?.let { stringResource(CoreCommonR.string.headphone_borrowed, headphoneTitle(headphones), profileTitle(it)) }
                ?: stringResource(CoreCommonR.string.headphone_not_calibrated, headphoneTitle(headphones))
        },
        modifier = Modifier.settingsHighlightTarget("manual:headphone_calibration")
    )
    FlowRow(Modifier.padding(horizontal = 8.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        HapticTextButton(onClick = actions.calibrate) {
            Text(stringResource(if (calibrated) CoreCommonR.string.calibration_again else CoreCommonR.string.calibration_now))
        }
        HapticTextButton(onClick = actions.import) { Text(stringResource(CoreCommonR.string.settings_backup_action_import)) }
        if (calibrated) {
            HapticTextButton(onClick = actions.export) { Text(stringResource(CoreCommonR.string.settings_backup_action_export)) }
            HapticTextButton(onClick = { removing = true }) { Text(stringResource(CoreCommonR.string.action_delete)) }
        }
    }
    if (removing && calibrated) RemoveDialog(headphoneTitle(headphones), onClose = { removing = false }, onRemove = actions.remove)
}

@Composable
private fun RemoveDialog(name: String, onClose: () -> Unit, onRemove: () -> Unit) = DensityScaledAlertDialog(
    onDismissRequest = onClose,
    title = { Text(stringResource(CoreCommonR.string.headphone_calibration_remove)) },
    text = { Text(name) },
    confirmButton = {
        HapticTextButton(onClick = {
            onClose()
            onRemove()
        }) { Text(stringResource(CoreCommonR.string.action_delete)) }
    },
    dismissButton = { HapticTextButton(onClick = onClose) { Text(stringResource(CoreCommonR.string.action_cancel)) } }
)

/** 文件管理器给出的类型不一，不按类型过滤，内容由解析器核对 */
@Composable
private fun rememberProfileImport(): () -> Unit {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberStorageSafeScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val result = textIn(context, uri)?.let { HeadphoneCalibration.import(it) }
            AppFeedback.showToast(context, resources.getString((result ?: HeadphoneImport.UNREADABLE).message))
        }
    }
    return remember(picker, context) { { picker.launchOrShowUnavailable(context, arrayOf("*/*")) } }
}

internal val HeadphoneImport.message: Int
    get() = when (this) {
        HeadphoneImport.DONE -> CoreCommonR.string.calibration_imported
        HeadphoneImport.UNREADABLE -> CoreCommonR.string.calibration_import_unreadable
        HeadphoneImport.OTHER_PHONE -> CoreCommonR.string.calibration_import_other_phone
        HeadphoneImport.NOT_SAVED -> CoreCommonR.string.calibration_not_saved
    }

@Composable
private fun rememberProfileExport(profile: HeadphoneProfile?, name: String): () -> Unit {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberStorageSafeScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null && profile != null) scope.launch {
            val saved = write(context, uri, HeadphoneCalibration.encode(profile))
            AppFeedback.showToast(context, resources.getString(if (saved) CoreCommonR.string.calibration_exported else CoreCommonR.string.calibration_not_saved))
        }
    }
    return remember(picker, context, name) { { picker.launchOrShowUnavailable(context, profileFileName(name)) } }
}

/** 文件名里不能有的字换掉 */
internal fun profileFileName(headphones: String): String = "NeriPlayer-" + headphones.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").take(60) + ".json"

/** 选错了大文件也只读开头这一点 */
private suspend fun textIn(context: Context, uri: Uri): String? = withContext(Dispatchers.IO) {
    try {
        context.contentResolver.openInputStream(uri)?.use { stream ->
            val bytes = ByteArray(HeadphoneProfileCodec.MOST_BYTES + 1)
            var size = 0
            while (size < bytes.size) {
                val count = stream.read(bytes, size, bytes.size - size)
                if (count < 0) break
                size += count
            }
            if (size > HeadphoneProfileCodec.MOST_BYTES) null else String(bytes, 0, size, Charsets.UTF_8)
        }
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    }
}

private suspend fun write(context: Context, uri: Uri, text: String): Boolean = withContext(Dispatchers.IO) {
    try {
        context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray()) } != null
    } catch (_: IOException) {
        false
    } catch (_: SecurityException) {
        false
    }
}
