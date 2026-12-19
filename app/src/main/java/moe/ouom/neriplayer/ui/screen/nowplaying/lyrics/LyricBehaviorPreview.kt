package moe.ouom.neriplayer.ui.screen.nowplaying.lyrics

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.lyrics.offset.saturatingAddLyricOffsetMs
import moe.ouom.neriplayer.lyrics.parser.findCurrentLineIndex
import moe.ouom.neriplayer.lyrics.parser.hasRealLineTimes
import moe.ouom.neriplayer.lyrics.parser.matchTranslationsToLineIndices
import moe.ouom.neriplayer.ui.component.common.SwappingText
import moe.ouom.neriplayer.ui.component.lyrics.SyncedLyricsActiveLine
import moe.ouom.neriplayer.ui.component.lyrics.resolveLyricTranslationText
import moe.ouom.neriplayer.ui.screen.lyrics.LyricsSecondaryLineMode
import moe.ouom.neriplayer.ui.screen.nowplaying.LocalNowPlayingPlaybackSource
import moe.ouom.neriplayer.ui.theme.NeriMotion

private val PreviewHeight = 92.dp
private val PreviewFontSize = 20.sp
private const val UNSUNG_ALPHA = 0.32f

/** 播放页正在显示的歌词和它用的偏移，给盖在上面的面板看 */
@Immutable
internal data class ShownLyrics(
    val state: LoadedLyricsState,
    val offsetMs: Long,
    val wordAlignment: NowPlayingWordAlignment
)

internal val LocalShownLyrics = compositionLocalOf<ShownLyrics?> { null }

/** 一行歌词和它的翻译、音译 */
@Immutable
internal data class PreviewLine(val entry: LyricEntry, val translation: String?, val phonetic: String?) {
    fun secondary(mode: LyricsSecondaryLineMode): String? = when (mode) {
        LyricsSecondaryLineMode.TRANSLATION -> translation
        LyricsSecondaryLineMode.PHONETIC -> phonetic
        LyricsSecondaryLineMode.NONE -> null
    }
}

/** 行时间不是真的就没有预览：跟着唱的位置是猜的，拿它调偏移会越调越错 */
internal fun previewLines(state: LoadedLyricsState): List<PreviewLine> {
    val lines = state.lyrics.withText()
    if (!lines.hasRealLineTimes()) return emptyList()
    val translations = matchTranslationsToLineIndices(lines, state.translatedLyrics.withText())
    val phonetics = matchTranslationsToLineIndices(lines, state.effectivePhoneticLyrics().withText())
    return lines.mapIndexed { index, line ->
        PreviewLine(line, resolveLyricTranslationText(line, translations[index], true), phonetics[index]?.text)
    }
}

private fun List<LyricEntry>.withText() = filter { it.text.isNotBlank() }

/**
 * 正在唱的这一句，开关和偏移的效果立刻能看到
 *
 * 高度固定，一句长一句短时下面的控件不会跟着上下跳
 */
@Composable
internal fun LyricBehaviorPreview(shown: ShownLyrics, extraOffsetMs: Long, mode: LyricsSecondaryLineMode) {
    val lines = remember(shown.state) { previewLines(shown.state) }
    AnimatedVisibility(
        visible = lines.isNotEmpty(),
        enter = fadeIn(tween(220)) + expandVertically(NeriMotion.smooth()),
        exit = fadeOut(tween(110)) + shrinkVertically(NeriMotion.smooth())
    ) {
        PreviewStage(lines, saturatingAddLyricOffsetMs(shown.offsetMs, extraOffsetMs), mode)
    }
}

@Composable
private fun PreviewStage(lines: List<PreviewLine>, offsetMs: Long, mode: LyricsSecondaryLineMode) {
    val playback = LocalNowPlayingPlaybackSource.current
    val position = playback.playbackPositionFlow.collectAsStateWithLifecycle()
    val current by rememberPreviewLineIndex(lines, position, offsetMs)
    Box(
        // 读屏用户在播放页已经能读到歌词，这里一直在变，读出来只会打断
        modifier = Modifier.fillMaxWidth().height(PreviewHeight).testTag("lyricBehaviorPreview").clearAndSetSemantics {},
        contentAlignment = Alignment.Center
    ) {
        AnimatedContent(
            targetState = current,
            contentKey = { lines.getOrNull(it)?.entry?.text },
            contentAlignment = Alignment.Center,
            transitionSpec = { changeLine(forward = targetState >= initialState) },
            label = "lyric-preview-line"
        ) { index ->
            lines.getOrNull(index)?.let { PreviewLineContent(it, position.value, offsetMs, mode) }
        }
    }
}

/** 位置一直在变，只有换句时才需要重新组合 */
@Composable
private fun rememberPreviewLineIndex(lines: List<PreviewLine>, position: State<Long>, offsetMs: Long): State<Int> =
    remember(Triple(lines, position, offsetMs)) { previewLineIndex(lines.map { it.entry }, position, offsetMs) }

private fun previewLineIndex(entries: List<LyricEntry>, position: State<Long>, offsetMs: Long): State<Int> =
    derivedStateOf { findCurrentLineIndex(entries, (position.value + offsetMs).coerceAtLeast(0L)) }

/** 往后唱时新的一句从下面上来，往回调时反过来 */
private fun AnimatedContentTransitionScope<Int>.changeLine(forward: Boolean): ContentTransform {
    val direction = if (forward) 1 else -1
    return (slideInVertically(NeriMotion.smooth()) { it * direction / 2 } + fadeIn(tween(240, delayMillis = 70)))
        .togetherWith(slideOutVertically(NeriMotion.smooth()) { -it * direction / 2 } + fadeOut(tween(110)))
        .using(SizeTransform(clip = false))
}

@Composable
private fun PreviewLineContent(line: PreviewLine, positionMs: Long, offsetMs: Long, mode: LyricsSecondaryLineMode) {
    val playback = LocalNowPlayingPlaybackSource.current
    val playing by playback.isPlayingFlow.collectAsStateWithLifecycle()
    val sound by playback.playbackSoundStateFlow.collectAsStateWithLifecycle()
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().shrinkToFit(), horizontalAlignment = Alignment.CenterHorizontally) {
        SyncedLyricsActiveLine(
            line = line.entry,
            currentTimeMs = positionMs,
            activeColor = colors.onSurface,
            inactiveColor = colors.onSurface.copy(alpha = UNSUNG_ALPHA),
            fontSize = PreviewFontSize,
            lyricOffsetMs = offsetMs,
            isPlaying = playing,
            playbackSpeed = sound.speed,
            interpolatePlaybackPosition = true,
            animateProgress = false
        )
        SwappingText(
            text = line.secondary(mode),
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
    }
}

/** 很长的一句放不下时整体缩小，不截断 */
private fun Modifier.shrinkToFit(): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity))
    val height = placeable.height.coerceAtMost(constraints.maxHeight)
    val scale = if (placeable.height == 0) 1f else height.toFloat() / placeable.height
    layout(placeable.width, height) {
        placeable.placeWithLayer(0, (height - placeable.height) / 2) {
            scaleX = scale
            scaleY = scale
        }
    }
}
