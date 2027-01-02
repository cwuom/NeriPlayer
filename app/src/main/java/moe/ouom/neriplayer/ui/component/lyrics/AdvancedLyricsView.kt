package moe.ouom.neriplayer.ui.component.lyrics

import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.lyrics.parser.forEachTimedWord
import moe.ouom.neriplayer.lyrics.parser.hasWordTimedEntries
import moe.ouom.neriplayer.lyrics.parser.isNeteaseYrc
import moe.ouom.neriplayer.lyrics.parser.isTtmlLyrics
import moe.ouom.neriplayer.lyrics.parser.matchTranslationsToLineIndices
import moe.ouom.neriplayer.lyrics.parser.parseNeteaseLrc
import moe.ouom.neriplayer.lyrics.parser.parseNeteaseLyricsAuto
import moe.ouom.neriplayer.lyrics.parser.prepareBilingualLyricsForDisplay
import moe.ouom.neriplayer.lyrics.parser.withoutLyricCredits

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.material3.LocalTextStyle
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextMotion
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mocharealm.accompanist.lyrics.core.model.ISyncedLine
import com.mocharealm.accompanist.lyrics.core.model.SyncedLyrics
import com.mocharealm.accompanist.lyrics.core.model.karaoke.KaraokeAlignment
import com.mocharealm.accompanist.lyrics.core.model.karaoke.KaraokeLine
import com.mocharealm.accompanist.lyrics.core.model.karaoke.KaraokeSyllable
import com.mocharealm.accompanist.lyrics.core.model.synced.SyncedLine
import com.mocharealm.accompanist.lyrics.core.parser.AutoParser
import com.mocharealm.accompanist.lyrics.ui.composable.lyrics.KaraokeLyricsView
import com.mocharealm.accompanist.lyrics.ui.composable.lyrics.movesWithEveryFrame
import moe.ouom.neriplayer.data.settings.lyrics.scaledLyricFontSize
import moe.ouom.neriplayer.ui.theme.LocalAppCustomFont
import kotlin.math.abs
import kotlin.math.max

private const val TranslationAlignmentToleranceMs = 450L
private const val FocusedLyricVisualCompensationRatio = 0.42f
private val FocusedLyricMaskSafePadding = 24.dp
// 歌词组件在普通逐行文本的上下各留 12dp
private val AdvancedLyricLinePadding = 12.dp

/** 不是正在唱的行有多亮，逐词歌词里还没唱到的字再打几折 */
@Immutable
class LyricBrightness(val inactiveLine: Float, val unsungWord: Float, val inactiveUnsungWord: Float = unsungWord) {
    companion object {
        val Default = LyricBrightness(inactiveLine = 0.28f, unsungWord = 0.2f)
    }
}

@Composable
fun AdvancedLyricsView(
    lyrics: List<LyricEntry>,
    currentTimeMs: Long,
    modifier: Modifier = Modifier,
    textColor: Color,
    lyricFontScale: Float,
    translationFontScale: Float = lyricFontScale,
    baseFontSizeSp: Float = 18f,
    lyricOffsetMs: Long = 0L,
    rawLyrics: String? = null,
    rawTranslatedLyrics: String? = null,
    translatedLyrics: List<LyricEntry>? = null,
    showLyricTranslation: Boolean = true,
    showPhoneticAsTranslation: Boolean = false,
    lyricBlurEnabled: Boolean = true,
    lyricBlurAmount: Float = 2.5f,
    isPlaying: Boolean = false,
    animateViewportScroll: Boolean = false,
    userScrollEnabled: Boolean = true,
    playbackSpeed: Float = 1f,
    lowPowerRendering: Boolean = false,
    useAdditiveBlend: Boolean = !lowPowerRendering,
    offset: Dp = 48.dp,
    keepAliveZone: Dp = 108.dp,
    playedLyricViewportFraction: Float = 0.30f,
    topFadeLength: Dp = 112.dp,
    bottomFadeLength: Dp = 196.dp,
    bottomContentInset: Dp = 0.dp,
    brightness: LyricBrightness = LyricBrightness.Default,
    onLyricLongClick: ((LyricEntry) -> Unit)? = null,
    onSeekTo: (Long) -> Unit = {}
) {
    val effectiveTranslatedLyrics = translatedLyrics.orEmpty()
    val syncedLyrics = rememberAdvancedSyncedLyrics(
        AdvancedLyricsPreparationInput(
            rawLyrics = rawLyrics,
            rawTranslatedLyrics = rawTranslatedLyrics,
            lyrics = lyrics,
            translatedLyrics = effectiveTranslatedLyrics,
            showPhoneticAsTranslation = showPhoneticAsTranslation
        )
    )
    if (syncedLyrics.lines.isEmpty()) {
        return
    }

    val safeCurrentPosition = (currentTimeMs + lyricOffsetMs)
        .coerceAtLeast(0L)
        .coerceAtMost(Int.MAX_VALUE.toLong())
    val initialIndex = remember {
        initialAdvancedLyricIndex(syncedLyrics.lines, safeCurrentPosition.toInt(), animateViewportScroll)
    }
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = initialIndex)
    // 进度一秒更新好几次，只放进状态让列表自己读。下面那层的参数不变，排版和各行歌词就不用跟着重组
    val listPosition = rememberUpdatedState(safeCurrentPosition.toInt())
    val movesWithEveryFrame = remember(syncedLyrics) { syncedLyrics.movesWithEveryFrame() }
    // 没有逐字歌词也没有呼吸点时，没有内容需要逐帧时间，不必让屏幕一直唤醒
    val renderPositionProvider = if (movesWithEveryFrame) {
        rememberInterpolatedPlaybackPositionProvider(
            currentTimeMs = safeCurrentPosition,
            isPlaying = isPlaying,
            playbackSpeed = playbackSpeed,
            frameIntervalNanos = if (lowPowerRendering) {
                InterpolatedPlaybackLowPowerFrameIntervalNanos
            } else {
                InterpolatedPlaybackDefaultFrameIntervalNanos
            }
        )
    } else {
        null
    }

    AdvancedLyricsList(
        syncedLyrics = syncedLyrics,
        lyrics = lyrics,
        listState = listState,
        currentPosition = { listPosition.value },
        renderCurrentPosition = renderPositionProvider,
        modifier = modifier,
        textColor = textColor,
        lyricFontScale = lyricFontScale,
        translationFontScale = translationFontScale,
        baseFontSizeSp = baseFontSizeSp,
        showLyricTranslation = showLyricTranslation,
        lyricBlurEnabled = lyricBlurEnabled,
        lyricBlurAmount = lyricBlurAmount,
        animateViewportScroll = animateViewportScroll,
        userScrollEnabled = userScrollEnabled,
        lowPowerRendering = lowPowerRendering,
        useAdditiveBlend = useAdditiveBlend,
        offset = offset,
        keepAliveZone = keepAliveZone,
        playedLyricViewportFraction = playedLyricViewportFraction,
        topFadeLength = topFadeLength,
        bottomFadeLength = bottomFadeLength,
        bottomContentInset = bottomContentInset,
        brightness = brightness,
        onLyricLongClick = onLyricLongClick,
        onSeekTo = onSeekTo
    )
}

@Composable
private fun AdvancedLyricsList(
    syncedLyrics: SyncedLyrics,
    lyrics: List<LyricEntry>,
    listState: LazyListState,
    currentPosition: () -> Int,
    renderCurrentPosition: (() -> Int)?,
    modifier: Modifier,
    textColor: Color,
    lyricFontScale: Float,
    translationFontScale: Float,
    baseFontSizeSp: Float,
    showLyricTranslation: Boolean,
    lyricBlurEnabled: Boolean,
    lyricBlurAmount: Float,
    animateViewportScroll: Boolean,
    userScrollEnabled: Boolean,
    lowPowerRendering: Boolean,
    useAdditiveBlend: Boolean,
    offset: Dp,
    keepAliveZone: Dp,
    playedLyricViewportFraction: Float,
    topFadeLength: Dp,
    bottomFadeLength: Dp,
    bottomContentInset: Dp,
    brightness: LyricBrightness,
    onLyricLongClick: ((LyricEntry) -> Unit)?,
    onSeekTo: (Long) -> Unit
) {
    val lineSpacingScale = LocalLyricLineSpacingScale.current
    // 没有自定义字体时保持为空，歌词继续用系统默认字体，而不是主题里写明的无衬线体
    val lyricFontFamily = LocalAppCustomFont.current.fontFamily
    val normalFontSize = scaledLyricFontSize(baseFontSizeSp, lyricFontScale).sp
    val accompanimentFontSize = scaledLyricFontSize(baseFontSizeSp * 0.62f, lyricFontScale).sp
    val normalTextStyle = remember(normalFontSize, lyricFontFamily) {
        TextStyle(
            fontSize = normalFontSize,
            fontWeight = FontWeight.Bold,
            fontFamily = lyricFontFamily,
            textMotion = TextMotion.Animated,
            lineHeight = (normalFontSize.value * 1.18f).sp
        )
    }
    val accompanimentTextStyle = remember(accompanimentFontSize, lyricFontFamily) {
        TextStyle(
            fontSize = accompanimentFontSize,
            fontWeight = FontWeight.SemiBold,
            fontFamily = lyricFontFamily,
            textMotion = TextMotion.Animated,
            lineHeight = (accompanimentFontSize.value * 1.12f).sp
        )
    }
    val baseTranslationTextStyle = LocalTextStyle.current
    val translationTextStyle = remember(
        baseTranslationTextStyle,
        baseFontSizeSp,
        translationFontScale,
        lineSpacingScale
    ) {
        val translationFontSize = scaledLyricFontSize(baseFontSizeSp * 0.70f, translationFontScale).sp
        baseTranslationTextStyle.copy(
            fontSize = translationFontSize,
            lineHeight = (translationFontSize.value * spacedLyricLineHeight(1.12f, lineSpacingScale)).sp,
            // Material 的样式会把行高也加在单行上，这里只让折行之间的空白变化
            lineHeightStyle = LineHeightStyle.Default
        )
    }
    val blurDelta = (lyricBlurAmount * 0.45f).coerceIn(0f, 4f)

    BoxWithConstraints(modifier = modifier) {
        val density = LocalDensity.current
        val lineHeight = with(density) { normalTextStyle.lineHeight.toDp() }
        val preferredOffset = resolvePlayedLyricViewportOffset(
            viewportHeight = maxHeight,
            keepAliveZone = keepAliveZone,
            minimumOffset = offset,
            playedLyricViewportFraction = playedLyricViewportFraction,
            focusedLineVisualCompensation = lineHeight * FocusedLyricVisualCompensationRatio,
            topFadeLength = topFadeLength
        )
        // 预排区允许向上移动行内留白，但传给列表的总边距不能为负
        val effectiveOffset = fitFocusedLyricOffset(
            preferredOffset, maxHeight, lineHeight, AdvancedLyricLinePadding * lineSpacingScale
        ).coerceAtLeast(-keepAliveZone)

        CompositionLocalProvider(LocalTextStyle provides translationTextStyle) {
            KaraokeLyricsView(
                listState = listState,
                lyrics = syncedLyrics,
                currentPosition = currentPosition,
                renderCurrentPosition = renderCurrentPosition,
                onLineClicked = { line -> onSeekTo(line.start.toLong()) },
                onLinePressed = { line ->
                    val entry = resolvePressedLyricEntry(line, lyrics)
                    if (onLyricLongClick != null) {
                        onLyricLongClick(entry)
                    } else {
                        onSeekTo(line.start.toLong())
                    }
                },
                modifier = Modifier
                    .fillMaxSize()
                    .then(
                        if (useAdditiveBlend) {
                            Modifier.graphicsLayer {
                                blendMode = BlendMode.Plus
                                compositingStrategy = CompositingStrategy.Offscreen
                            }
                        } else {
                            Modifier
                        }
                    ),
                normalLineTextStyle = normalTextStyle,
                accompanimentLineTextStyle = accompanimentTextStyle,
                textColor = textColor,
                showTranslation = showLyricTranslation,
                showPhonetic = false,
                lineSpacingScale = lineSpacingScale,
                useBlurEffect = lyricBlurEnabled,
                animateViewportScroll = animateViewportScroll,
                userScrollEnabled = userScrollEnabled,
                offset = effectiveOffset,
                keepAliveZone = keepAliveZone,
                bottomContentInset = bottomContentInset,
                blurDelta = if (lowPowerRendering) blurDelta * 0.55f else blurDelta,
                topFadeLength = topFadeLength,
                bottomFadeLength = bottomFadeLength,
                focusedLineScale = 1.015f,
                unfocusedLineScale = 0.965f,
                activeLineAlpha = 1f,
                inactiveLineAlpha = brightness.inactiveLine,
                unsungWordAlpha = brightness.unsungWord,
                inactiveUnsungWordAlpha = brightness.inactiveUnsungWord,
                blendMode = resolveAdvancedLyricsBlendMode(useAdditiveBlend)
            )
        }
    }
}

// 首次直接对齐时从当前主唱行开始排版，后续滚动、拖动预览仍由 KaraokeLyricsView 处理
internal fun initialAdvancedLyricIndex(
    lines: List<ISyncedLine>,
    positionMs: Int,
    animateViewportScroll: Boolean
): Int {
    if (animateViewportScroll || lines.isEmpty()) return 0
    val active = lines.indexOfFirst { line ->
        positionMs >= line.start && (positionMs < line.end ||
            (line as? KaraokeLine.MainKaraokeLine)?.accompanimentLines?.any { positionMs < it.end } == true)
    }
    if (active >= 0) return active
    val next = lines.indexOfFirst { positionMs < it.start }
    return if (next >= 0) next else lines.lastIndex
}

internal fun resolveAdvancedLyricsBlendMode(useAdditiveBlend: Boolean): BlendMode {
    return if (useAdditiveBlend) BlendMode.Plus else BlendMode.SrcOver
}

private fun resolvePressedLyricEntry(
    line: ISyncedLine,
    lyrics: List<LyricEntry>
): LyricEntry {
    val startTimeMs = line.start.toLong()
    lyrics.firstOrNull { it.startTimeMs == startTimeMs }?.let { return it }
    lyrics.minByOrNull { abs(it.startTimeMs - startTimeMs) }
        ?.takeIf { abs(it.startTimeMs - startTimeMs) <= TranslationAlignmentToleranceMs }
        ?.let { return it }

    return LyricEntry(
        text = line.plainText(),
        startTimeMs = line.start.toLong(),
        endTimeMs = line.end.toLong()
    )
}

private fun ISyncedLine.plainText(): String {
    return when (this) {
        is KaraokeLine -> syllables.joinToString(separator = "") { it.content }
        is SyncedLine -> content
        else -> ""
    }
}

internal fun resolvePlayedLyricViewportOffset(
    viewportHeight: Dp,
    keepAliveZone: Dp,
    minimumOffset: Dp,
    playedLyricViewportFraction: Float,
    focusedLineVisualCompensation: Dp,
    topFadeLength: Dp
): Dp {
    val effectivePlayedLyricViewportFraction = playedLyricViewportFraction.coerceIn(0.18f, 0.46f)
    val desiredPlayedLyricSpace = viewportHeight * effectivePlayedLyricViewportFraction
    val minimumVisiblePlayedLyricSpace = topFadeLength +
        FocusedLyricMaskSafePadding +
        keepAliveZone
    val resolvedPlayedLyricSpace = if (desiredPlayedLyricSpace > minimumVisiblePlayedLyricSpace) {
        desiredPlayedLyricSpace
    } else {
        minimumVisiblePlayedLyricSpace
    }
    return (
        resolvedPlayedLyricSpace + focusedLineVisualCompensation - keepAliveZone
        ).coerceAtLeast(minimumOffset)
}

internal fun buildAdvancedSyncedLyrics(
    rawLyrics: String?,
    rawTranslatedLyrics: String?,
    lyrics: List<LyricEntry>,
    translatedLyrics: List<LyricEntry>,
    showPhoneticAsTranslation: Boolean = false
): SyncedLyrics {
    val baseLyrics = resolveAdvancedBaseSyncedLyrics(
        rawLyrics = rawLyrics,
        lyrics = lyrics
    )
    val translatedBase = when {
        rawTranslatedLyrics != null -> baseLyrics.withoutEmbeddedTranslations().attachTranslations(
            parseNeteaseLyricsAuto(rawTranslatedLyrics), replaceExisting = true
        )
        showPhoneticAsTranslation -> {
            val phoneticBase = baseLyrics.withoutEmbeddedTranslations()
            if (translatedLyrics.isNotEmpty()) {
                phoneticBase.attachTranslations(translatedLyrics, replaceExisting = true)
            } else {
                phoneticBase.withPhoneticsAsTranslations()
            }
        }
        else -> baseLyrics.attachTranslations(translatedLyrics)
    }
    return if (rawLyrics != null && (isTtmlLyrics(rawLyrics) || isNeteaseYrc(rawLyrics))) {
        translatedBase
    } else {
        translatedBase.withBilingualDisplayLines()
    }
}

fun buildPhoneticLyricEntries(
    rawLyrics: String?,
    lyrics: List<LyricEntry>
): List<LyricEntry> {
    // 普通行和 YRC 音节没有内嵌音译，只有 TTML 和带语言标签的 KRC 需要再读原文
    if (rawLyrics == null || (!isTtmlLyrics(rawLyrics) && !rawLyrics.contains("[language:"))) {
        return emptyList()
    }
    return resolveAdvancedBaseSyncedLyrics(
        rawLyrics = rawLyrics,
        lyrics = lyrics
    ).lines.mapNotNull { line ->
        val phonetic = line.phoneticText()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        LyricEntry(
            text = phonetic,
            startTimeMs = line.start.toLong(),
            endTimeMs = line.end.toLong()
        )
    }
}

private fun resolveAdvancedBaseSyncedLyrics(
    rawLyrics: String?,
    lyrics: List<LyricEntry>
): SyncedLyrics {
    val shouldPreferParsedLyrics = lyrics.hasWordTimedEntries() &&
        (rawLyrics.isNullOrBlank() || !isNeteaseYrc(rawLyrics))
    return when {
        shouldPreferParsedLyrics -> lyrics.toSyncedLyrics()
        else -> parseRawLyrics(rawLyrics).takeIf { it.lines.isNotEmpty() }
            ?: lyrics.toSyncedLyrics()
    }
}

private fun parseRawLyrics(rawLyrics: String?): SyncedLyrics {
    if (rawLyrics.isNullOrBlank()) {
        return SyncedLyrics(emptyList())
    }
    return runCatching {
        if (isTtmlLyrics(rawLyrics) || isNeteaseYrc(rawLyrics)) {
            val parsed = AutoParser().parse(rawLyrics)
            parsed.copy(lines = parsed.lines.withoutLyricCredits { it.plainText() })
        } else {
            parseNeteaseLrc(rawLyrics).toSyncedLyrics()
        }
    }
        .getOrDefault(SyncedLyrics(emptyList()))
}

private fun List<LyricEntry>.toSyncedLyrics(): SyncedLyrics {
    if (isEmpty()) {
        return SyncedLyrics(emptyList())
    }
    return SyncedLyrics(lines = map { it.toSyncedLine() })
}

private fun SyncedLyrics.withBilingualDisplayLines(): SyncedLyrics {
    val displayed = mutableListOf<ISyncedLine>()
    var index = 0
    while (index < lines.size) {
        val line = lines[index]
        if (line !is SyncedLine) {
            displayed += line
            index++
            continue
        }
        val ordinaryLines = buildList {
            while (index < lines.size) {
                val ordinaryLine = lines[index] as? SyncedLine ?: break
                add(LyricEntry(
                    text = ordinaryLine.content,
                    startTimeMs = ordinaryLine.start.toLong(),
                    endTimeMs = ordinaryLine.end.toLong(),
                    translation = ordinaryLine.translation
                ))
                index++
            }
        }
        // 先按原始行数完成翻译配对，再合并显示，避免同时间戳的多条译文丢失
        displayed += prepareBilingualLyricsForDisplay(ordinaryLines).map { it.toSyncedLine() }
    }
    return copy(lines = displayed)
}

private fun LyricEntry.toSyncedLine(): ISyncedLine {
    val syllables = buildList {
        forEachTimedWord { word, start, end ->
            if (start == end) return@forEachTimedWord
            val startMs = word.startTimeMs.toIntSafely()
            add(
                KaraokeSyllable(
                    content = text.substring(start, end),
                    start = startMs,
                    end = max(word.endTimeMs.toIntSafely(), startMs)
                )
            )
        }
    }

    if (syllables.isEmpty()) {
        return SyncedLine(
            content = text,
            translation = translation,
            start = startTimeMs.toIntSafely(),
            end = endTimeMs.toIntSafely()
        )
    }

    return KaraokeLine.MainKaraokeLine(
        syllables = syllables,
        translation = translation,
        alignment = KaraokeAlignment.Unspecified,
        start = startTimeMs.toIntSafely(),
        end = max(endTimeMs.toIntSafely(), syllables.last().end)
    )
}

private fun SyncedLyrics.withoutEmbeddedTranslations(): SyncedLyrics =
    copy(lines = lines.map(ISyncedLine::withoutEmbeddedTranslation))

private fun ISyncedLine.withoutEmbeddedTranslation(): ISyncedLine = when (this) {
    is KaraokeLine.MainKaraokeLine -> copy(translation = null,
        accompanimentLines = accompanimentLines?.map { it.copy(translation = null) })
    is KaraokeLine.AccompanimentKaraokeLine -> copy(translation = null)
    is SyncedLine -> copy(translation = null)
    else -> this
}

private fun SyncedLyrics.attachTranslations(
    translations: List<LyricEntry>,
    replaceExisting: Boolean = false
): SyncedLyrics {
    if (lines.isEmpty() || translations.isEmpty()) {
        return this
    }

    val baseLyricEntries = lines.map { line ->
        LyricEntry(
            text = line.plainText(),
            startTimeMs = line.start.toLong(),
            endTimeMs = line.end.toLong()
        )
    }
    val translationMatchesByIndex = matchTranslationsToLineIndices(
        lines = baseLyricEntries,
        translations = translations,
        toleranceMs = TranslationAlignmentToleranceMs
    )

    val updatedLines = lines.mapIndexed { index, line ->
        val matchedTranslation = translationMatchesByIndex[index]?.text

        when {
            matchedTranslation.isNullOrBlank() -> line
            line is KaraokeLine.MainKaraokeLine && (replaceExisting || line.translation.isNullOrBlank()) ->
                line.copy(translation = matchedTranslation)
            line is SyncedLine && (replaceExisting || line.translation.isNullOrBlank()) ->
                line.copy(translation = matchedTranslation)
            else -> line
        }
    }

    return copy(lines = updatedLines)
}

private fun SyncedLyrics.withPhoneticsAsTranslations(): SyncedLyrics {
    if (lines.isEmpty()) {
        return this
    }

    return copy(
        lines = lines.map { line ->
            val phonetic = line.phoneticText()?.takeIf { it.isNotBlank() } ?: return@map line
            when (line) {
                is KaraokeLine.MainKaraokeLine -> line.copy(
                    translation = phonetic,
                    accompanimentLines = line.accompanimentLines?.map { accompaniment ->
                        val accompanimentPhonetic = accompaniment.phoneticText()
                        accompaniment.copy(
                            translation = accompanimentPhonetic.takeUnless { it.isNullOrBlank() }
                                ?: accompaniment.translation
                        )
                    }
                )
                is KaraokeLine.AccompanimentKaraokeLine -> line.copy(translation = phonetic)
                is SyncedLine -> line
                else -> line
            }
        }
    )
}

private fun ISyncedLine.phoneticText(): String? {
    return when (this) {
        is KaraokeLine -> linePhoneticText()
        else -> null
    }
}

private fun KaraokeLine.linePhoneticText(): String? {
    phonetic?.takeIf { it.isNotBlank() }?.let { return it }
    return syllables.joinToString(separator = " ") { it.phonetic.orEmpty() }
        .trim()
        .takeIf { it.isNotEmpty() }
}

private fun Long.toIntSafely(): Int {
    return coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()
}
