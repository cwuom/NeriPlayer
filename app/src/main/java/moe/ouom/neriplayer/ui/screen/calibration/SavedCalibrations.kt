package moe.ouom.neriplayer.ui.screen.calibration

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.player.spatial.calibration.CalibrationEffect
import moe.ouom.neriplayer.core.player.spatial.calibration.HeadphoneCalibration
import moe.ouom.neriplayer.data.model.playback.spatial.HeadphoneProfile
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledAlertDialog
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledModalBottomSheet
import moe.ouom.neriplayer.ui.component.sheet.bottomSheetScrollGuard
import moe.ouom.neriplayer.ui.feedback.AppFeedback
import moe.ouom.neriplayer.ui.feedback.launchOrShowUnavailable
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.haptic.HapticTextButton
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope
import moe.ouom.neriplayer.util.format.formatDate

/** [export] 还要一个给人看的名字，用来起文件名 */
@Stable
internal class SavedCalibrationActions(val export: (HeadphoneProfile, title: String) -> Unit, val remove: (HeadphoneProfile) -> Unit)

/** 校准过的耳机一副一行，点开看曲线、导出或者删除。耳机不用连着 */
@Composable
internal fun SavedCalibrations(saved: List<HeadphoneProfile>, actions: SavedCalibrationActions) {
    var opened by rememberSaveable { mutableStateOf<String?>(null) }
    if (saved.isEmpty()) return
    Text(
        stringResource(CoreCommonR.string.calibration_saved), Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp),
        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.titleSmall
    )
    for (profile in saved) key(profile.headphones) { SavedRow(profile) { opened = profile.headphones } }
    val shown = saved.firstOrNull { it.headphones == opened } ?: return
    SavedDialog(shown, actions) { opened = null }
}

@Composable
private fun SavedRow(profile: HeadphoneProfile, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).heightIn(min = 60.dp).padding(horizontal = 16.dp, vertical = 8.dp),
    horizontalArrangement = Arrangement.spacedBy(16.dp),
    verticalAlignment = Alignment.CenterVertically
) {
    Icon(Icons.Outlined.Headphones, contentDescription = null, Modifier.size(24.dp), MaterialTheme.colorScheme.onSurfaceVariant)
    Column(Modifier.weight(1f)) {
        Text(profileTitle(profile), color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.bodyLarge)
        Text(summary(profile, remember(profile) { profile.effect() }), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
    }
    Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, Modifier.size(20.dp), MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f))
}

private fun HeadphoneProfile.effect() = CalibrationEffect(ears, checked.ifEmpty { null })

/** 哪天量的，校准前后各偏多少；没复测过的只有日期 */
@Composable
private fun summary(profile: HeadphoneProfile, effect: CalibrationEffect): String {
    val day = formatDate(profile.measuredAt)
    val (before, after) = effect.apart ?: return day
    return day + " · " + stringResource(CoreCommonR.string.calibration_apart, before, after)
}

@Composable
private fun SavedDialog(profile: HeadphoneProfile, actions: SavedCalibrationActions, onClose: () -> Unit) {
    var removing by rememberSaveable { mutableStateOf(false) }
    val title = profileTitle(profile)
    if (removing) {
        RemoveDialog(title, onKeep = { removing = false }) {
            onClose()
            actions.remove(profile)
        }
        return
    }
    val effect = remember(profile) { profile.effect() }
    DensityScaledAlertDialog(
        onDismissRequest = onClose,
        title = { SavedTitle(title) { removing = true } },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                CalibrationChart(effect, Modifier.fillMaxWidth().aspectRatio(1.5f))
                Text(summary(profile, effect))
            }
        },
        confirmButton = { HapticTextButton(onClick = onClose) { Text(stringResource(CoreCommonR.string.action_close)) } },
        dismissButton = { HapticTextButton(onClick = { actions.export(profile, title) }) { Text(stringResource(CoreCommonR.string.settings_backup_action_export)) } }
    )
}

/** 删除放在标题旁边，右下角留给关闭，顺手一点不会点错 */
@Composable
private fun SavedTitle(title: String, onRemove: () -> Unit) = Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
    Text(title, Modifier.weight(1f))
    // 图标的右边和下面的图对齐
    HapticIconButton(onClick = onRemove, modifier = Modifier.offset(x = 12.dp)) {
        Icon(Icons.Outlined.DeleteOutline, stringResource(CoreCommonR.string.action_delete), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun RemoveDialog(name: String, onKeep: () -> Unit, onRemove: () -> Unit) = DensityScaledAlertDialog(
    onDismissRequest = onKeep,
    title = { Text(stringResource(CoreCommonR.string.headphone_calibration_remove)) },
    text = { Text(name) },
    confirmButton = { HapticTextButton(onClick = onRemove) { Text(stringResource(CoreCommonR.string.action_delete)) } },
    dismissButton = { HapticTextButton(onClick = onKeep) { Text(stringResource(CoreCommonR.string.action_cancel)) } }
)

/** 校准页上从右上角打开的那一份 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SavedCalibrationsSheet(saved: List<HeadphoneProfile>, actions: SavedCalibrationActions, onClose: () -> Unit) {
    // 最后一副也删掉以后就没有可看的了
    LaunchedEffect(saved.isEmpty()) { if (saved.isEmpty()) onClose() }
    DensityScaledModalBottomSheet(onDismissRequest = onClose) {
        Column(Modifier.bottomSheetScrollGuard().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 16.dp)) { SavedCalibrations(saved, actions) }
    }
}

@Composable
internal fun rememberSavedCalibrationActions(): SavedCalibrationActions {
    val export = rememberProfileExport()
    return remember(export) { SavedCalibrationActions(export) { HeadphoneCalibration.remove(it.headphones) } }
}

@Composable
private fun rememberProfileExport(): (HeadphoneProfile, String) -> Unit {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberStorageSafeScope()
    // 选位置时应用可能被系统收走，只记名字，回来再取
    var exporting by rememberSaveable { mutableStateOf("") }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) scope.launch {
            val profile = HeadphoneCalibration.saved.first().firstOrNull { it.headphones == exporting }
            val saved = profile != null && write(context, uri, HeadphoneCalibration.encode(profile))
            AppFeedback.showToast(context, resources.getString(if (saved) CoreCommonR.string.calibration_exported else CoreCommonR.string.calibration_not_saved))
        }
    }
    return remember(picker, context) {
        { profile, title ->
            exporting = profile.headphones
            picker.launchOrShowUnavailable(context, profileFileName(title))
        }
    }
}

/** 文件名里不能有的字换掉 */
internal fun profileFileName(headphones: String): String = "NeriPlayer-" + headphones.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").take(60) + ".json"

private suspend fun write(context: Context, uri: Uri, text: String): Boolean = withContext(Dispatchers.IO) {
    try {
        context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray()) } != null
    } catch (_: IOException) {
        false
    } catch (_: SecurityException) {
        false
    }
}
