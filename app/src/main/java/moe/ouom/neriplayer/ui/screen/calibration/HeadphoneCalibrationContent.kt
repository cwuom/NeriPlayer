package moe.ouom.neriplayer.ui.screen.calibration

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.History
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.ceil
import kotlinx.coroutines.flow.StateFlow
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.player.spatial.calibration.CalibrationHint
import moe.ouom.neriplayer.core.player.spatial.calibration.CalibrationProblem
import moe.ouom.neriplayer.core.player.spatial.calibration.CalibrationProgress
import moe.ouom.neriplayer.core.player.spatial.calibration.CalibrationRound
import moe.ouom.neriplayer.core.player.spatial.calibration.HeadphoneStatus
import moe.ouom.neriplayer.core.player.spatial.calibration.MicrophonePlace
import moe.ouom.neriplayer.core.player.spatial.calibration.TuningAnswer
import moe.ouom.neriplayer.core.player.spatial.calibration.TuningSound
import moe.ouom.neriplayer.data.model.playback.effects.AudioOutputRoute
import moe.ouom.neriplayer.data.model.playback.spatial.HeadphoneProfile
import moe.ouom.neriplayer.ui.component.common.NeriChoiceChip
import moe.ouom.neriplayer.ui.navigation.LocalMiniPlayerHeight
import moe.ouom.neriplayer.ui.haptic.HapticButton
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.haptic.HapticTextButton
import moe.ouom.neriplayer.ui.navigation.NavigationHostPageContentWindowInsets
import moe.ouom.neriplayer.ui.viewmodel.calibration.CalibrationPhase
import moe.ouom.neriplayer.ui.viewmodel.calibration.HeadphoneCalibrationState
import moe.ouom.neriplayer.ui.viewmodel.calibration.TuningEnd
import moe.ouom.neriplayer.ui.viewmodel.calibration.TuningState

internal class HeadphoneCalibrationActions(
    val onBack: () -> Unit,
    val onStart: () -> Unit,
    val onCancel: () -> Unit,
    val onSkip: () -> Unit,
    val onAgain: () -> Unit,
    val onCompare: (Boolean) -> Unit,
    val onSaved: () -> Unit,
    val tuning: TuningActions
)

internal class TuningActions(val onStart: () -> Unit, val onHear: (TuningSound) -> Unit, val onAnswer: (TuningAnswer) -> Unit, val onSkip: () -> Unit)

private val LargestStage = 380.dp
private val SideBySideWidth = 720.dp
private val SideBySideHeight = 480.dp
private val SideBySideLeastWidth = 600.dp

/** 结果页的字和按钮最多，一共要这么高 */
private val WordsAndButtons = 380.dp

/** 先让字和按钮放得下，图用剩下的；实在太矮时才要上下滑 */
internal fun stageHeight(height: Dp, fontScale: Float): Dp =
    (height - WordsAndButtons * fontScale).coerceIn(height * 0.36f, height * 0.6f)

/** 高是宽的多少倍 */
private const val STAGE_SHAPE = 1.28f

@Composable
internal fun HeadphoneCalibrationContent(
    state: HeadphoneCalibrationState,
    headphones: HeadphoneStatus?,
    progress: StateFlow<CalibrationProgress>,
    position: StateFlow<Float>,
    near: StateFlow<Float>,
    microphone: MicrophonePlace,
    anySaved: Boolean,
    actions: HeadphoneCalibrationActions
) {
    val heard = progress.collectAsState()
    val curves by remember(state.phase) { derivedStateOf { if (state.phase == CalibrationPhase.MEASURING) heard.value.curves.size else 0 } }
    val act by remember(state.phase) { derivedStateOf { actOf(state.phase, heard.value) } }
    val drawing by remember(state.phase) { derivedStateOf { isDrawing(state.phase, heard.value) } }
    val motion = rememberCalibrationMotion(state, act, drawing, position, near, curves)
    val stage: @Composable (Modifier) -> Unit = { size ->
        AnimatedContent(
            state.tuning?.playing, contentKey = { it != null }, transitionSpec = { fadeIn(tween(320)) togetherWith fadeOut(tween(320)) }, label = "calibration-stage"
        ) { playing ->
            val shape = size.aspectRatio(1 / STAGE_SHAPE)
            if (playing != null) TuningStage(playing, shape) else CalibrationStage(motion, heard, state.effect, microphone, shape)
        }
    }
    val words: @Composable () -> Unit = { CalibrationWords(state, headphones, heard, position) }
    val controls: @Composable () -> Unit = { CalibrationControls(state, headphones, actions) }
    Scaffold(
        contentWindowInsets = NavigationHostPageContentWindowInsets,
        containerColor = Color.Transparent,
        topBar = { CalibrationTopBar(actions.onBack, actions.onSaved.takeIf { anySaved && state.phase != CalibrationPhase.MEASURING && state.tuning == null }) }
    ) { padding ->
        BoxWithConstraints(Modifier.fillMaxSize().padding(padding).padding(bottom = LocalMiniPlayerHeight.current)) {
            val sideBySide = maxWidth >= SideBySideWidth || maxHeight < SideBySideHeight && maxWidth >= SideBySideLeastWidth
            if (sideBySide) {
                SideBySide(minOf(LargestStage, maxWidth * 0.42f, maxHeight * 0.94f / STAGE_SHAPE), stage, words, controls)
            } else {
                Stacked(maxHeight, minOf(LargestStage, maxWidth - 48.dp, stageHeight(maxHeight, LocalDensity.current.fontScale) / STAGE_SHAPE), stage, words, controls)
            }
        }
    }
}

@Composable
private fun Stacked(height: Dp, side: Dp, stage: @Composable (Modifier) -> Unit, words: @Composable () -> Unit, controls: @Composable () -> Unit) = Column(
    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).heightIn(min = height).padding(horizontal = 24.dp, vertical = 12.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.SpaceBetween
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(20.dp)) {
        stage(Modifier.size(width = side, height = side * STAGE_SHAPE))
        words()
    }
    Box(Modifier.padding(top = 24.dp)) { controls() }
}

@Composable
private fun SideBySide(side: Dp, stage: @Composable (Modifier) -> Unit, words: @Composable () -> Unit, controls: @Composable () -> Unit) = Row(
    Modifier.fillMaxSize().padding(horizontal = 24.dp),
    horizontalArrangement = Arrangement.spacedBy(24.dp),
    verticalAlignment = Alignment.CenterVertically
) {
    Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) { stage(Modifier.size(width = side, height = side * STAGE_SHAPE)) }
    Column(
        Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        words()
        controls()
    }
}

/** 换一步时文字一起换；每一步的剩余时间自己变，不牵动别的 */
@Composable
private fun CalibrationWords(state: HeadphoneCalibrationState, headphones: HeadphoneStatus?, progress: State<CalibrationProgress>, position: StateFlow<Float>) = AnimatedContent(
    targetState = state to (headphones == null),
    // 同一步里只有数字在变时不用淡出淡入
    contentKey = { (now, absent) -> listOf(now.phase, now.problem, absent, now.tuning != null, now.tuned) },
    transitionSpec = { (fadeIn(tween(240, delayMillis = 90)) togetherWith fadeOut(tween(110))).using(SizeTransform(clip = false)) },
    contentAlignment = Alignment.TopCenter,
    label = "calibration-words",
    modifier = Modifier.widthIn(max = 480.dp).fillMaxWidth()
) { (now, absent) ->
    val problem = now.problem
    when {
        now.tuning != null -> TuningWords(now.tuning)
        now.phase == CalibrationPhase.DONE -> DoneWords(headphoneTitle(headphones), now)
        now.phase == CalibrationPhase.MEASURING -> MeasuringWords(progress, position)
        absent -> Words(stringResource(CoreCommonR.string.calibration_connect), stringResource(CoreCommonR.string.calibration_connect_text))
        problem != null -> Words(stringResource(problem.title), stringResource(problem.advice), wrong = true)
        else -> Words(stringResource(CoreCommonR.string.calibration_take_off), stringResource(CoreCommonR.string.calibration_loop), stringResource(CoreCommonR.string.calibration_effects_off))
    }
}

@Composable
private fun DoneWords(title: String, state: HeadphoneCalibrationState) {
    val done = stringResource(CoreCommonR.string.calibration_done, title)
    val tryIt = stringResource(
        when (state.tuned) {
            TuningEnd.TUNED -> CoreCommonR.string.calibration_tune_done
            TuningEnd.SAME -> CoreCommonR.string.calibration_tune_kept
            TuningEnd.STOPPED -> CoreCommonR.string.calibration_tune_stopped
            null -> CoreCommonR.string.calibration_done_text
        }
    )
    // 校准前后各偏了多少分贝
    val apart = state.effect?.apart
    if (apart == null) return Words(done, tryIt)
    Words(done, stringResource(CoreCommonR.string.calibration_apart, apart.first, apart.second), tryIt)
}

@Composable
private fun TuningWords(now: TuningState) = Words(
    stringResource(CoreCommonR.string.calibration_tune_title), stringResource(CoreCommonR.string.calibration_tune_text),
    stringResource(CoreCommonR.string.calibration_tune_round, now.number, now.all)
)

/** 不校准也行的那个按钮。已经先用着别的耳机的结果时，说清楚用的是哪一副；说过不再提示的就没有可说的了 */
@Composable
private fun skipTitle(headphones: HeadphoneStatus): String? {
    val borrowed = headphones.borrowed
    return when {
        headphones.profile != null -> null
        borrowed != null -> stringResource(CoreCommonR.string.calibration_keep_borrowed, profileTitle(borrowed))
        headphones.skipped -> null
        else -> stringResource(CoreCommonR.string.calibration_never)
    }
}

/** 有线耳机认不出型号，存的是接口的代号 */
@Composable
internal fun profileTitle(profile: HeadphoneProfile): String =
    if (AudioOutputRoute.fromStorageValue(profile.headphones) == null) profile.headphones else stringResource(CoreCommonR.string.device_wired_headset)

/** 有线耳机认不出型号 */
@Composable
internal fun headphoneTitle(headphones: HeadphoneStatus?): String = headphones?.title ?: stringResource(CoreCommonR.string.device_wired_headset)

@Composable
private fun MeasuringWords(progress: State<CalibrationProgress>, position: StateFlow<Float>) {
    val now: State<Float> = position.collectAsState()
    val left by remember { derivedStateOf { secondsLeft(now.value, progress.value.all) } }
    if (progress.value.round == CalibrationRound.TRY) {
        val hint = progress.value.hint
        return Words(stringResource(hint.title), stringResource(hint.advice), wrong = hint in HintsToFollow)
    }
    Words(stringResource(progress.value.round.title), stringResource(CoreCommonR.string.calibration_keep_still, left))
}

/** 要用户动手的，照做以后会自动继续 */
private val HintsToFollow = setOf(CalibrationHint.NOT_HEARD, CalibrationHint.WRONG_SIDE, CalibrationHint.ONE_CHANNEL)

private val CalibrationHint.title: Int
    get() = when (this) {
        CalibrationHint.LOOP -> CoreCommonR.string.calibration_find
        CalibrationHint.BACK -> CoreCommonR.string.calibration_back
        CalibrationHint.HOLD -> CoreCommonR.string.calibration_hold
        CalibrationHint.CLOSER -> CoreCommonR.string.calibration_closer
        CalibrationHint.FOUND -> CoreCommonR.string.calibration_found
        CalibrationHint.TRYING -> CoreCommonR.string.calibration_trying
        CalibrationHint.NOT_HEARD -> CoreCommonR.string.calibration_not_heard
        CalibrationHint.WRONG_SIDE -> CoreCommonR.string.calibration_wrong_side
        CalibrationHint.ONE_CHANNEL -> CoreCommonR.string.calibration_one_channel
    }

private val CalibrationHint.advice: Int
    get() = when (this) {
        CalibrationHint.LOOP -> CoreCommonR.string.calibration_loop
        CalibrationHint.BACK -> CoreCommonR.string.calibration_back_text
        CalibrationHint.HOLD, CalibrationHint.FOUND -> CoreCommonR.string.calibration_hold_text
        CalibrationHint.CLOSER -> CoreCommonR.string.calibration_closer_text
        CalibrationHint.TRYING -> CoreCommonR.string.calibration_listening_text
        CalibrationHint.NOT_HEARD -> CoreCommonR.string.calibration_place
        CalibrationHint.WRONG_SIDE -> CoreCommonR.string.calibration_wrong_side_text
        CalibrationHint.ONE_CHANNEL -> CoreCommonR.string.calibration_one_channel_text
    }

private val CalibrationRound.title: Int
    get() = when (this) {
        CalibrationRound.TRY, CalibrationRound.FIRST -> CoreCommonR.string.calibration_measuring
        CalibrationRound.LOUDER -> CoreCommonR.string.calibration_louder
        CalibrationRound.AGAIN -> CoreCommonR.string.calibration_repeating
        CalibrationRound.CHECK -> CoreCommonR.string.calibration_checking
    }

/** 每段 1.25 秒，一共 [all] 段，最后再留一点时间算 */
internal fun secondsLeft(position: Float, all: Int = CalibrationProgress().all): Int = ceil((all - position) * STEP_SECONDS + 1).toInt()

@Composable
private fun Words(title: String, text: String, hint: String? = null, wrong: Boolean = false) = Column(
    Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)
) {
    Text(
        title, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, if (wrong) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
        textAlign = TextAlign.Center, style = MaterialTheme.typography.headlineSmall
    )
    Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge)
    if (hint != null) Text(hint, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall)
}

private val CalibrationProblem.title: Int
    get() = when (this) {
        CalibrationProblem.TOO_QUIET -> CoreCommonR.string.calibration_too_quiet
        CalibrationProblem.TOO_NOISY -> CoreCommonR.string.calibration_too_noisy
        CalibrationProblem.WRONG_SIDE -> CoreCommonR.string.calibration_wrong_side
        CalibrationProblem.ONE_CHANNEL -> CoreCommonR.string.calibration_one_channel
        CalibrationProblem.STOPPED -> CoreCommonR.string.calibration_stopped
        CalibrationProblem.MOVED -> CoreCommonR.string.calibration_moved
        CalibrationProblem.NOT_SPATIAL -> CoreCommonR.string.calibration_not_spatial
        CalibrationProblem.NO_BETTER -> CoreCommonR.string.calibration_no_better
        CalibrationProblem.NO_MICROPHONE -> CoreCommonR.string.calibration_no_microphone
        CalibrationProblem.INTERRUPTED -> CoreCommonR.string.calibration_interrupted
        CalibrationProblem.NOT_SAVED -> CoreCommonR.string.calibration_not_saved
        CalibrationProblem.NOT_FOUND -> CoreCommonR.string.calibration_not_found
    }

private val CalibrationProblem.advice: Int
    get() = when (this) {
        CalibrationProblem.TOO_QUIET, CalibrationProblem.MOVED, CalibrationProblem.NO_BETTER -> CoreCommonR.string.calibration_place
        CalibrationProblem.TOO_NOISY -> CoreCommonR.string.calibration_too_noisy_text
        CalibrationProblem.WRONG_SIDE -> CoreCommonR.string.calibration_wrong_side_text
        CalibrationProblem.ONE_CHANNEL -> CoreCommonR.string.calibration_one_channel_text
        CalibrationProblem.STOPPED -> CoreCommonR.string.calibration_stopped_text
        CalibrationProblem.NOT_SPATIAL -> CoreCommonR.string.calibration_not_spatial_text
        CalibrationProblem.NO_MICROPHONE -> CoreCommonR.string.calibration_no_microphone_text
        CalibrationProblem.INTERRUPTED -> CoreCommonR.string.calibration_interrupted_text
        CalibrationProblem.NOT_SAVED -> CoreCommonR.string.calibration_not_saved_text
        CalibrationProblem.NOT_FOUND -> CoreCommonR.string.calibration_loop
    }

@Composable
private fun CalibrationControls(state: HeadphoneCalibrationState, headphones: HeadphoneStatus?, actions: HeadphoneCalibrationActions) = AnimatedContent(
    targetState = state,
    contentKey = { it.phase to (it.tuning != null) },
    transitionSpec = { (fadeIn(tween(240, delayMillis = 90)) togetherWith fadeOut(tween(110))).using(SizeTransform(clip = false)) },
    contentAlignment = Alignment.BottomCenter,
    label = "calibration-controls",
    modifier = Modifier.widthIn(max = 480.dp).fillMaxWidth()
) { now ->
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        when {
            now.tuning != null -> TuningControls(now.tuning, actions.tuning)
            now.phase == CalibrationPhase.READY -> ReadyControls(now, headphones, actions)
            now.phase == CalibrationPhase.MEASURING -> HapticTextButton(onClick = actions.onCancel) { Text(stringResource(CoreCommonR.string.action_cancel)) }
            else -> DoneControls(now.comparing, actions)
        }
    }
}

@Composable
private fun ReadyControls(state: HeadphoneCalibrationState, headphones: HeadphoneStatus?, actions: HeadphoneCalibrationActions) {
    MainButton(if (state.problem == null) CoreCommonR.string.calibration_start else CoreCommonR.string.spatial_model_retry, headphones != null, actions.onStart)
    val skip = headphones?.let { skipTitle(it) } ?: return
    HapticTextButton(onClick = actions.onSkip) { Text(skip) }
}

@Composable
private fun DoneControls(comparing: Boolean, actions: HeadphoneCalibrationActions) {
    Row(Modifier.padding(bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        NeriChoiceChip(selected = comparing, onClick = { actions.onCompare(true) }, label = stringResource(CoreCommonR.string.calibration_before))
        NeriChoiceChip(selected = !comparing, onClick = { actions.onCompare(false) }, label = stringResource(CoreCommonR.string.calibration_after))
    }
    MainButton(CoreCommonR.string.action_done, enabled = true, actions.onBack)
    SmallButtons {
        HapticTextButton(onClick = actions.tuning.onStart) { Text(stringResource(CoreCommonR.string.calibration_tune)) }
        HapticTextButton(onClick = actions.onAgain) { Text(stringResource(CoreCommonR.string.calibration_again)) }
    }
}

/** 先来回听，两种都听过了才选 */
@Composable
private fun TuningControls(now: TuningState, actions: TuningActions) {
    Row(Modifier.padding(bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (sound in TuningSound.entries) NeriChoiceChip(selected = sound == now.playing, onClick = { actions.onHear(sound) }, label = soundName(sound))
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        PickButton(TuningSound.FIRST, now.ready) { actions.onAnswer(TuningAnswer.FIRST) }
        PickButton(TuningSound.SECOND, now.ready) { actions.onAnswer(TuningAnswer.SECOND) }
    }
    SmallButtons {
        HapticTextButton(onClick = { actions.onAnswer(TuningAnswer.SAME) }, enabled = now.ready) { Text(stringResource(CoreCommonR.string.calibration_tune_same)) }
        HapticTextButton(onClick = actions.onSkip) { Text(stringResource(CoreCommonR.string.calibration_tune_skip)) }
    }
}

@Composable
private fun RowScope.PickButton(sound: TuningSound, enabled: Boolean, onClick: () -> Unit) =
    HapticButton(onClick = onClick, enabled = enabled, modifier = Modifier.weight(1f).heightIn(min = 52.dp)) {
        Text(stringResource(CoreCommonR.string.calibration_tune_pick, soundName(sound)))
    }

/** 字长的语言放不下一行时换行 */
@Composable
private fun SmallButtons(buttons: @Composable () -> Unit) = FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) { buttons() }

@Composable
private fun MainButton(title: Int, enabled: Boolean, onClick: () -> Unit) =
    HapticButton(onClick = onClick, enabled = enabled, modifier = Modifier.widthIn(min = 220.dp).heightIn(min = 52.dp)) { Text(stringResource(title)) }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CalibrationTopBar(onBack: () -> Unit, onSaved: (() -> Unit)?) = TopAppBar(
    title = { Text(stringResource(CoreCommonR.string.headphone_calibration)) },
    navigationIcon = {
        HapticIconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(CoreCommonR.string.cd_back)) }
    },
    actions = {
        if (onSaved != null) HapticIconButton(onClick = onSaved) { Icon(Icons.Outlined.History, contentDescription = stringResource(CoreCommonR.string.calibration_saved)) }
    },
    windowInsets = WindowInsets.statusBars,
    colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent, scrolledContainerColor = Color.Transparent)
)
