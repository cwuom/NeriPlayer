package moe.ouom.neriplayer.ui.screen.recognition

import android.os.Build
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.platform.recognition.session.RecognitionPhase
import moe.ouom.neriplayer.platform.recognition.session.RecognitionProblem
import moe.ouom.neriplayer.platform.recognition.session.SongRecognitionState
import moe.ouom.neriplayer.ui.component.common.NeriSegmentedTabs
import moe.ouom.neriplayer.ui.feedback.AppFeedback
import moe.ouom.neriplayer.ui.haptic.HapticFilledTonalButton
import moe.ouom.neriplayer.ui.haptic.HapticTextButton
import moe.ouom.neriplayer.ui.screen.playlist.importer.ImportPagePadding
import moe.ouom.neriplayer.ui.screen.tab.settings.storage.openStorageSystemSettings
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.theme.NeriMotion
import moe.ouom.neriplayer.ui.viewmodel.recognition.RecognitionInput
import moe.ouom.neriplayer.ui.viewmodel.recognition.message

/** 圈下面的两行字。[hint] 为空时只有一句说明，字要小一级，它通常比较长 */
private data class Caption(val title: String, val hint: String? = null, val opensSettings: Boolean = false)

@Composable
private fun captionOf(state: SongRecognitionState, input: RecognitionInput): Caption {
    val explanation = state.message(LocalResources.current)
    if (explanation != null) return Caption(explanation, opensSettings = state.problem == RecognitionProblem.PERMISSION_DENIED)
    return Caption(
        title = when (state.phase) {
            RecognitionPhase.IDLE -> stringResource(input.startRes())
            RecognitionPhase.WAITING -> stringResource(R.string.song_recognition_waiting)
            RecognitionPhase.LISTENING -> stringResource(R.string.song_recognition_listening)
            RecognitionPhase.MATCHING -> stringResource(R.string.song_recognition_matching)
        },
        hint = stringResource(input.hintRes())
    )
}

@Composable
internal fun RecognitionCaption(state: SongRecognitionState, input: RecognitionInput, modifier: Modifier = Modifier) {
    val caption = captionOf(state, input)
    Column(
        modifier = modifier.fillMaxWidth().padding(horizontal = ImportPagePadding + 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        AnimatedLine(caption.title) { title ->
            Text(
                text = title,
                // 听的时候眼睛多半不在屏幕上，进展要念出来
                modifier = Modifier.widthIn(max = 340.dp).semantics { liveRegion = LiveRegionMode.Polite },
                style = (if (caption.hint == null) MaterialTheme.typography.titleMedium else MaterialTheme.typography.headlineSmall).balanced(),
                fontWeight = if (caption.hint == null) FontWeight.Medium else FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center
            )
        }
        AnimatedLine(caption.hint, Modifier.padding(top = 8.dp)) { hint ->
            if (hint != null) {
                Text(
                    text = hint,
                    modifier = Modifier.widthIn(max = 340.dp),
                    style = MaterialTheme.typography.bodyMedium.balanced(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }
        }
        if (caption.opensSettings) AllowRecordingButton()
    }
}

/** 居中的几行尽量一样长，最后一行不会只剩一两个字 */
private fun TextStyle.balanced(): TextStyle =
    copy(lineBreak = LineBreak.Simple.copy(strategy = LineBreak.Strategy.Balanced, wordBreak = LineBreak.WordBreak.Phrase))

/** 换字时旧的往上走、新的从下面跟上来，两行各走各的 */
@Composable
private fun <T> AnimatedLine(value: T, modifier: Modifier = Modifier, line: @Composable (T) -> Unit) {
    AnimatedContent(
        targetState = value,
        modifier = modifier,
        transitionSpec = {
            (fadeIn(tween(240, delayMillis = 70)) + slideInVertically(NeriMotion.smooth()) { it / 2 })
                .togetherWith(fadeOut(tween(130)) + slideOutVertically(tween(180)) { -it / 3 })
                .using(SizeTransform(clip = false))
        },
        contentAlignment = Alignment.TopCenter,
        label = "song-recognition-line"
    ) { line(it) }
}

/** 拒绝过两次之后系统不再弹窗，只能去系统设置里打开 */
@Composable
private fun AllowRecordingButton() {
    val context = LocalContext.current
    val failure = stringResource(CoreCommonR.string.storage_open_system_settings_failed)
    HapticTextButton(
        onClick = { openStorageSystemSettings(context) { AppFeedback.show(context, failure) } }
    ) { Text(stringResource(CoreCommonR.string.storage_open_system_settings)) }
}

/** 页面最下面，拇指够得到的地方：再听一首，以及从哪里听 */
@Composable
internal fun RecognitionControls(state: SongRecognitionState, input: RecognitionInput, actions: SongRecognitionActions) {
    val found = state.songs.isNotEmpty()
    // 正在听的时候不能换，让它退到后面去；Material 的按钮停用时自己会变淡
    val choiceAlpha by animateFloatAsState(
        if (state.running && NeriDesign.isClean) 0.35f else 1f, tween(260), label = "song-recognition-choice"
    )
    Column(
        modifier = Modifier.widthIn(max = 480.dp).fillMaxWidth().padding(horizontal = ImportPagePadding).padding(top = 24.dp, bottom = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        AnimatedVisibility(
            visible = found,
            enter = fadeIn(tween(260, delayMillis = 320)) + expandVertically(NeriMotion.smooth()),
            exit = fadeOut(tween(110)) + shrinkVertically(NeriMotion.smooth())
        ) {
            HapticFilledTonalButton(onClick = actions.onStart, modifier = Modifier.padding(bottom = 16.dp)) {
                Icon(if (input == RecognitionInput.FILE) input.icon() else Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.song_recognition_again))
            }
        }
        InputChoice(input, !state.running, actions.onChooseInput, Modifier.graphicsLayer { alpha = choiceAlpha })
        AnimatedVisibility(visible = !found) {
            Text(
                text = stringResource(R.string.song_recognition_privacy),
                modifier = Modifier.padding(top = 14.dp).widthIn(max = 400.dp),
                style = MaterialTheme.typography.bodySmall.balanced(),
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
private fun InputChoice(input: RecognitionInput, enabled: Boolean, onChoose: (RecognitionInput) -> Unit, modifier: Modifier) {
    // 安卓 10 起系统才允许录其他应用的声音
    val inputs = remember {
        RecognitionInput.entries.filter {
            it != RecognitionInput.SYSTEM_AUDIO || Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
        }
    }
    NeriSegmentedTabs(
        labels = inputs.map { stringResource(it.labelRes()) },
        selectedIndex = inputs.indexOf(input),
        onSelected = { onChoose(inputs[it]) },
        modifier = modifier,
        enabled = enabled
    )
}

@StringRes
internal fun RecognitionInput.startRes(): Int = when (this) {
    RecognitionInput.MICROPHONE -> R.string.song_recognition_start_microphone
    RecognitionInput.SYSTEM_AUDIO -> R.string.song_recognition_start_system
    RecognitionInput.FILE -> R.string.song_recognition_start_file
}

@StringRes
private fun RecognitionInput.labelRes(): Int = when (this) {
    RecognitionInput.MICROPHONE -> R.string.song_recognition_input_microphone
    RecognitionInput.SYSTEM_AUDIO -> R.string.song_recognition_input_system
    RecognitionInput.FILE -> R.string.song_recognition_input_file
}

@StringRes
private fun RecognitionInput.hintRes(): Int = when (this) {
    RecognitionInput.MICROPHONE -> R.string.song_recognition_hint_microphone
    RecognitionInput.SYSTEM_AUDIO -> R.string.song_recognition_hint_system
    RecognitionInput.FILE -> R.string.song_recognition_hint_file
}
