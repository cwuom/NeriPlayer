package moe.ouom.neriplayer.ui.screen.recognition

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.center
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toOffset
import androidx.compose.ui.util.lerp
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.StateFlow
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.platform.recognition.session.SongRecognitionState
import moe.ouom.neriplayer.platform.recognition.session.Soundprint
import moe.ouom.neriplayer.ui.feedback.NeriSnackbarHost
import moe.ouom.neriplayer.ui.haptic.HapticFeedbackEffect
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.haptic.performHapticFeedback
import moe.ouom.neriplayer.ui.navigation.LocalMiniPlayerHeight
import moe.ouom.neriplayer.ui.navigation.NavigationHostPageContentWindowInsets
import moe.ouom.neriplayer.ui.theme.CoverTintedTheme
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.util.rememberSongDisplayCoverUrl
import moe.ouom.neriplayer.ui.viewmodel.recognition.RecognitionInput

internal class SongRecognitionActions(
    val onBack: () -> Unit,
    val onStart: () -> Unit,
    val onStop: () -> Unit,
    val onChooseInput: (RecognitionInput) -> Unit
)

private val LargestStage = 320.dp

/** 宽到这个程度，或者矮到这个程度，文字就放到圈的旁边 */
private val SideBySideWidth = 720.dp
private val SideBySideHeight = 480.dp

/** 再窄的话，右边一栏放不下播放和两边的圆钮，又矮又窄的小窗还是竖着排 */
private val SideBySideLeastWidth = 600.dp

@Composable
internal fun SongRecognitionContent(
    state: SongRecognitionState,
    input: RecognitionInput,
    soundprint: StateFlow<Soundprint>,
    snackbar: SnackbarHostState,
    songActions: RecognizedSongActions,
    actions: SongRecognitionActions
) {
    val best = state.songs.firstOrNull()?.song
    val motion = rememberRingMotion(state.phase, soundprint, found = best != null)
    FoundHaptic(found = best != null)
    // 认出来之后整页换成那首歌的颜色
    CoverTintedTheme(rememberSongDisplayCoverUrl(best)) {
        RecognitionPage(state, input, motion, snackbar, songActions, actions)
    }
}

/** 手机多半没拿在眼前，认出来时震一下 */
@Composable
private fun FoundHaptic(found: Boolean) {
    val context = LocalContext.current
    var before by remember { mutableStateOf(found) }
    LaunchedEffect(found) {
        if (found && !before) context.performHapticFeedback(HapticFeedbackEffect.Confirm)
        before = found
    }
}

@Composable
private fun RecognitionPage(
    state: SongRecognitionState,
    input: RecognitionInput,
    motion: RingMotion,
    snackbar: SnackbarHostState,
    songActions: RecognizedSongActions,
    actions: SongRecognitionActions
) {
    val miniPlayerHeight = LocalMiniPlayerHeight.current
    val light = remember { StageLight() }
    Box(modifier = Modifier.fillMaxSize().onGloballyPositioned { light.page = it }) {
        RecognitionBackdrop(light, motion)
        Scaffold(
            contentWindowInsets = NavigationHostPageContentWindowInsets,
            containerColor = Color.Transparent,
            snackbarHost = { NeriSnackbarHost(hostState = snackbar, bottomPadding = miniPlayerHeight) },
            topBar = { RecognitionTopBar(actions.onBack) }
        ) { padding ->
            BoxWithConstraints(modifier = Modifier.fillMaxSize().padding(padding).padding(bottom = miniPlayerHeight)) {
                val sideBySide = maxWidth >= SideBySideWidth || maxHeight < SideBySideHeight && maxWidth >= SideBySideLeastWidth
                val stage = remember(maxWidth, maxHeight, sideBySide) { StageSize(stageSide(maxWidth, maxHeight, sideBySide)) }
                val opening = animateOpening(state.songs.isNotEmpty())
                val open = remember(opening) { { opening.value } }
                val stageView: @Composable (Modifier) -> Unit = { modifier ->
                    RecognitionStage(
                        state = state,
                        input = input,
                        motion = motion,
                        size = stage,
                        open = open,
                        onClick = { stageClick(state, songActions, actions) },
                        modifier = modifier.onGloballyPositioned(light::follow)
                    )
                }
                val words: @Composable () -> Unit = { RecognitionWords(state, input, songActions) }
                val controls: @Composable () -> Unit = { RecognitionControls(state, input, actions) }
                if (sideBySide) SideBySide(stageView, words, controls) else Stacked(maxHeight, stage, open, stageView, words, controls)
            }
        }
    }
}

private fun stageClick(state: SongRecognitionState, songActions: RecognizedSongActions, actions: SongRecognitionActions) {
    val best = state.songs.firstOrNull()?.song
    when {
        best != null -> songActions.forSong(best).onClick()
        state.running -> actions.onStop()
        else -> actions.onStart()
    }
}

private fun stageSide(width: Dp, height: Dp, sideBySide: Boolean): Dp = if (sideBySide) {
    minOf(LargestStage, width * 0.42f, height * 0.92f)
} else {
    minOf(LargestStage, width * 0.88f, height * 0.5f)
}

/** 竖着排：没认出来时圈在页面中间偏上，认出来之后升到顶部，给下面的结果让位 */
@Composable
private fun Stacked(
    height: Dp,
    size: StageSize,
    open: () -> Float,
    stage: @Composable (Modifier) -> Unit,
    words: @Composable () -> Unit,
    controls: @Composable () -> Unit
) {
    // 圈下面的文字和底部的选项大约要这么高
    val restingTop = ((height - size.listening - 270.dp) * 0.62f).coerceAtLeast(0.dp)
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).heightIn(min = height),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(Modifier.fillMaxWidth().layout { measurable, constraints ->
            val top = lerp(restingTop.toPx(), 0f, open().coerceIn(0f, 1f)).roundToInt()
            val placeable = measurable.measure(constraints.copy(minHeight = top, maxHeight = top))
            layout(placeable.width, top) { placeable.place(0, 0) }
        })
        stage(Modifier)
        words()
        Spacer(Modifier.weight(1f))
        controls()
    }
}

@Composable
private fun SideBySide(stage: @Composable (Modifier) -> Unit, words: @Composable () -> Unit, controls: @Composable () -> Unit) {
    Row(
        modifier = Modifier.fillMaxSize().padding(horizontal = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(24.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(modifier = Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) { stage(Modifier) }
        Column(
            modifier = Modifier.weight(1.1f).verticalScroll(rememberScrollState()).padding(vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            words()
            controls()
        }
    }
}

/** 圈下面的一块：没有歌时说现在到哪一步，有歌时是结果 */
@Composable
private fun RecognitionWords(state: SongRecognitionState, input: RecognitionInput, songActions: RecognizedSongActions) {
    AnimatedContent(
        targetState = state,
        contentKey = { it.songs.isNotEmpty() },
        transitionSpec = { (fadeIn(tween(220, delayMillis = 90)) togetherWith fadeOut(tween(110))).using(SizeTransform(clip = false)) },
        contentAlignment = Alignment.TopCenter,
        label = "song-recognition-words",
        modifier = Modifier.widthIn(max = 640.dp).fillMaxWidth()
    ) { shown ->
        if (shown.songs.isEmpty()) RecognitionCaption(shown, input) else RecognizedSongs(shown.songs, songActions, Modifier.padding(top = 8.dp))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RecognitionTopBar(onBack: () -> Unit) {
    TopAppBar(
        title = { Text(stringResource(R.string.song_recognition_title)) },
        navigationIcon = {
            HapticIconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(CoreCommonR.string.cd_back))
            }
        },
        windowInsets = WindowInsets.statusBars,
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = Color.Transparent,
            scrolledContainerColor = Color.Transparent
        )
    )
}

/** 舞台在页面的哪里，背后的柔光跟着它走 */
private class StageLight {
    var page: LayoutCoordinates? = null
    var center by mutableStateOf(Offset.Unspecified)
        private set

    fun follow(stage: LayoutCoordinates) {
        page?.takeIf(LayoutCoordinates::isAttached)?.let { center = it.localPositionOf(stage, stage.size.center.toOffset()) }
    }
}

/** 从舞台中间散开的一层很淡的主题色，听的时候随声音稍稍亮一点 */
@Composable
private fun RecognitionBackdrop(light: StageLight, motion: RingMotion) {
    val color = MaterialTheme.colorScheme.primary
    val strength = if (NeriDesign.isClean) 0.15f else 0.2f
    Canvas(Modifier.fillMaxSize()) {
        if (light.center == Offset.Unspecified) return@Canvas
        val glow = strength * (1 + 0.55f * motion.glow)
        drawRect(
            Brush.radialGradient(
                0f to color.copy(alpha = glow),
                0.45f to color.copy(alpha = glow * 0.45f),
                1f to Color.Transparent,
                center = light.center,
                radius = maxOf(size.width, size.height * 0.6f)
            )
        )
    }
}
