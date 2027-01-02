package moe.ouom.neriplayer.ui.screen.calibration

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.player.spatial.calibration.HeadphoneCalibration
import moe.ouom.neriplayer.core.player.spatial.calibration.HeadphoneStatus
import moe.ouom.neriplayer.navigation.Destinations
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledAlertDialog
import moe.ouom.neriplayer.ui.haptic.HapticTextButton

/** 空间音频开着，而接着的耳机还没校准过：打开开关时、换了耳机时都会问一次 */
@Composable
internal fun HeadphoneCalibrationPrompt(currentRoute: () -> String?, open: () -> Unit) {
    if (!remember { HeadphoneCalibration.supported() }) return
    val waiting by HeadphoneCalibration.waiting.collectAsStateWithLifecycle(null)
    val settled = rememberSettled(waiting)
    if (settled == null || currentRoute() == Destinations.HeadphoneCalibration.route) return
    // 选了先不校准的，这次打开应用期间不再问
    var later by rememberSaveable { mutableStateOf(emptyList<String>()) }
    if (settled.name in later) return
    HeadphoneCalibrationPromptDialog(
        headphones = settled,
        onCalibrate = {
            later += settled.name
            open()
        },
        onNever = { HeadphoneCalibration.skip(settled.name) },
        onLater = { later += settled.name }
    )
}

/** 蓝牙刚连上时型号和能不能用会跳几下，等它稳定 */
@Composable
private fun rememberSettled(waiting: HeadphoneStatus?): HeadphoneStatus? {
    var settled by remember { mutableStateOf<HeadphoneStatus?>(null) }
    LaunchedEffect(waiting?.name) {
        settled = null
        if (waiting != null) {
            delay(SETTLE_MS)
            settled = waiting
        }
    }
    return settled
}

private const val SETTLE_MS = 1_200L

@Composable
internal fun HeadphoneCalibrationPromptDialog(headphones: HeadphoneStatus, onCalibrate: () -> Unit, onNever: () -> Unit, onLater: () -> Unit) =
    DensityScaledAlertDialog(
        onDismissRequest = onLater,
        title = { Text(stringResource(CoreCommonR.string.calibration_prompt_title, headphoneTitle(headphones))) },
        text = { Text(stringResource(if (headphones.borrowed == null) CoreCommonR.string.calibration_prompt_text else CoreCommonR.string.calibration_prompt_borrowed)) },
        confirmButton = { HapticTextButton(onClick = onCalibrate) { Text(stringResource(CoreCommonR.string.calibration_now)) } },
        dismissButton = { HapticTextButton(onClick = onLater) { Text(stringResource(CoreCommonR.string.calibration_skip)) } },
        neutralButton = { HapticTextButton(onClick = onNever) { Text(stringResource(CoreCommonR.string.calibration_never)) } }
    )
