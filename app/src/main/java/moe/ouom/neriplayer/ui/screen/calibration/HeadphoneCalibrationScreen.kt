package moe.ouom.neriplayer.ui.screen.calibration

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import moe.ouom.neriplayer.core.player.spatial.calibration.CalibrationHint
import moe.ouom.neriplayer.core.player.spatial.calibration.CalibrationProgress
import moe.ouom.neriplayer.ui.haptic.HapticFeedbackEffect
import moe.ouom.neriplayer.ui.haptic.performHapticFeedback
import moe.ouom.neriplayer.ui.navigation.miniplayer.MiniPlayerRevealOnPageChange
import moe.ouom.neriplayer.ui.screen.recognition.UnderFullPlayer
import moe.ouom.neriplayer.ui.viewmodel.calibration.CalibrationPhase
import moe.ouom.neriplayer.ui.viewmodel.calibration.HeadphoneCalibrationViewModel

/** 耳机校准页：这里只管权限和页面的来去，画面在 [HeadphoneCalibrationContent] */
@Composable
internal fun HeadphoneCalibrationScreen(onBack: () -> Unit) {
    val viewModel: HeadphoneCalibrationViewModel = viewModel { HeadphoneCalibrationViewModel() }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val headphones by viewModel.headphones.collectAsStateWithLifecycle()
    val microphone by viewModel.microphone.collectAsStateWithLifecycle()
    val saved by viewModel.saved.collectAsStateWithLifecycle()
    var listing by rememberSaveable { mutableStateOf(false) }
    val start = rememberCalibrationStarter(viewModel)
    val activity = LocalActivity.current
    LifecycleStartEffect(viewModel) {
        // 转屏幕不算离开；真的到了后台就录不到音了
        onStopOrDispose { if (activity?.isChangingConfigurations != true) viewModel.cancel() }
    }
    UnderFullPlayer(onCovered = viewModel::cancel, onUncovered = {})
    MiniPlayerRevealOnPageChange { state.phase }
    KeepScreenOn(state.phase == CalibrationPhase.MEASURING || state.tuning != null)
    EndHaptic(state.phase, failed = state.problem != null)
    FoundHaptic(viewModel.progress)
    HeadphoneCalibrationContent(
        state = state,
        headphones = headphones,
        progress = viewModel.progress,
        position = viewModel.position,
        near = viewModel.near,
        microphone = microphone,
        anySaved = saved.isNotEmpty(),
        actions = remember(viewModel, start, onBack) {
            HeadphoneCalibrationActions(
                onBack = onBack,
                onStart = start,
                onCancel = viewModel::cancel,
                onSkip = {
                    viewModel.skip()
                    onBack()
                },
                onAgain = viewModel::again,
                onCompare = viewModel::compare,
                onSaved = { listing = true },
                tuning = TuningActions(onStart = viewModel::tune, onHear = viewModel::hear, onAnswer = viewModel::answer, onSkip = viewModel::stopTuning)
            )
        }
    )
    val savedActions = rememberSavedCalibrationActions()
    if (listing) SavedCalibrationsSheet(saved, savedActions) { listing = false }
}

@Composable
internal fun KeepScreenOn(on: Boolean) {
    val view = LocalView.current
    DisposableEffect(view, on) {
        view.keepScreenOn = on
        onDispose { view.keepScreenOn = false }
    }
}

/** 手机放在桌上，量完时震一下 */
@Composable
private fun EndHaptic(phase: CalibrationPhase, failed: Boolean) {
    val context = LocalContext.current
    var before by remember { mutableStateOf(phase) }
    LaunchedEffect(phase) {
        val ended = before == CalibrationPhase.MEASURING && (phase == CalibrationPhase.DONE || failed)
        if (ended) context.performHapticFeedback(HapticFeedbackEffect.Confirm)
        before = phase
    }
}

/** 找麦克风时眼睛不一定看着屏幕，手上也知道该停下来了 */
@Composable
private fun FoundHaptic(progress: StateFlow<CalibrationProgress>) {
    val context = LocalContext.current
    LaunchedEffect(progress) {
        progress.map { it.hint }.distinctUntilChanged().drop(1).collect { hint ->
            when (hint) {
                CalibrationHint.HOLD -> context.performHapticFeedback(HapticFeedbackEffect.Click)
                CalibrationHint.FOUND -> context.performHapticFeedback(HapticFeedbackEffect.Confirm)
                else -> Unit
            }
        }
    }
}

@Composable
private fun rememberCalibrationStarter(viewModel: HeadphoneCalibrationViewModel): () -> Unit {
    val context = LocalContext.current
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) viewModel.start() else viewModel.refuse()
    }
    return remember(viewModel, permission) {
        {
            val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            if (granted) viewModel.start() else permission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
}
