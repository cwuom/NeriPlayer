package moe.ouom.neriplayer.ui.screen.tab.settings.component.floating

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.toColorInt
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.player.lyrics.floating.resolveFloatingLyricsLineSpacingAdjustmentPx
import moe.ouom.neriplayer.core.player.lyrics.resolveFloatingLyricsEffectAlpha
import moe.ouom.neriplayer.data.model.settings.lyrics.FLOATING_LYRICS_ALIGNMENT_LEFT
import moe.ouom.neriplayer.data.model.settings.lyrics.FLOATING_LYRICS_ALIGNMENT_RIGHT
import moe.ouom.neriplayer.data.model.settings.lyrics.FloatingLyricsPreferences
import moe.ouom.neriplayer.data.model.settings.lyrics.FLOATING_LYRICS_RENDER_STYLE_OUTLINE
import moe.ouom.neriplayer.data.model.settings.lyrics.FLOATING_LYRICS_TRANSLATION_STYLE_SCALE
import moe.ouom.neriplayer.data.model.settings.lyrics.FLOATING_LYRICS_LONG_LINE_WRAP
import moe.ouom.neriplayer.data.model.settings.lyrics.FLOATING_LYRICS_PREVIEW_ALPHA_SCALE
import moe.ouom.neriplayer.data.model.settings.lyrics.resolveFloatingLyricsWidthDp
import moe.ouom.neriplayer.data.model.settings.lyrics.MIN_FLOATING_LYRICS_MAX_WIDTH_DP
import moe.ouom.neriplayer.data.model.settings.lyrics.normalizeFloatingLyricsColorHex
import moe.ouom.neriplayer.data.model.settings.lyrics.resolveFloatingLyricsPositionX
import moe.ouom.neriplayer.data.model.settings.lyrics.resolveFloatingLyricsPositionY
import kotlin.math.roundToInt
import moe.ouom.neriplayer.ui.animation.LocalPageOnScreen

private val FloatingLyricsPreviewShape = RoundedCornerShape(18.dp)
private val FloatingLyricsStageShape = RoundedCornerShape(14.dp)
private val FloatingLyricsWidthShape = RoundedCornerShape(12.dp)
private val SingleSentenceStageHeight = 104.dp
private val MultiSentenceStageHeight = 168.dp
private val StageInset = 8.dp
private val OverlayFramePadding = 8.dp

@Composable
internal fun FloatingLyricsPreview(
    preferences: FloatingLyricsPreferences,
    modifier: Modifier = Modifier,
    isLandscape: Boolean = false
) {
    val effectColor = Color(
        ("#${normalizeFloatingLyricsColorHex(preferences.outlineColorHex)}").toColorInt()
    )
    val wrapLines = preferences.longLineMode == FLOATING_LYRICS_LONG_LINE_WRAP
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(FloatingLyricsPreviewShape)
            .background(
                Brush.linearGradient(
                    listOf(
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f),
                        MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.78f)
                    )
                )
            )
            .padding(12.dp)
    ) {
        Text(
            text = stringResource(CoreCommonR.string.settings_floating_lyrics_preview_title),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(8.dp))
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .animateContentSize(tween(durationMillis = 320, easing = FastOutSlowInEasing))
                .clip(FloatingLyricsStageShape)
                .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.30f))
        ) {
            // 边框内的正文宽度对应悬浮窗宽度，舞台留白和边框内边距都在它之外
            val contentMaxWidth = (maxWidth - StageInset * 2 - OverlayFramePadding * 2).coerceAtLeast(0.dp)
            val minWidth = if (contentMaxWidth < MIN_FLOATING_LYRICS_MAX_WIDTH_DP.dp) {
                contentMaxWidth
            } else {
                MIN_FLOATING_LYRICS_MAX_WIDTH_DP.dp
            }
            val preferredWidth = resolveFloatingLyricsWidthDp(preferences, isLandscape).dp
            val targetWidth = when {
                preferredWidth < minWidth -> minWidth
                preferredWidth > contentMaxWidth -> contentMaxWidth
                else -> preferredWidth
            }
            val animatedWidth by animateDpAsState(
                targetValue = targetWidth,
                animationSpec = tween(durationMillis = 420, easing = FastOutSlowInEasing),
                label = "floating_lyrics_preview_width"
            )
            val positionX by animateFloatAsState(
                targetValue = resolveFloatingLyricsPositionX(preferences, isLandscape),
                animationSpec = tween(durationMillis = 420, easing = FastOutSlowInEasing),
                label = "floating_lyrics_preview_x"
            )
            val positionY by animateFloatAsState(
                targetValue = resolveFloatingLyricsPositionY(preferences, isLandscape),
                animationSpec = tween(durationMillis = 420, easing = FastOutSlowInEasing),
                label = "floating_lyrics_preview_y"
            )
            FloatingLyricsPreviewStage(
                minimumHeight = if (preferences.sentenceCount > 1 || wrapLines) {
                    MultiSentenceStageHeight
                } else {
                    SingleSentenceStageHeight
                },
                positionX = positionX,
                positionY = positionY
            ) {
                FloatingLyricsLines(
                    preferences = preferences,
                    modifier = Modifier
                        .width(animatedWidth + OverlayFramePadding * 2)
                        .border(
                            width = 1.dp,
                            color = effectColor.copy(alpha = 0.32f),
                            shape = FloatingLyricsWidthShape
                        )
                        .padding(horizontal = OverlayFramePadding, vertical = 6.dp)
                )
            }
        }
    }
}

/** 悬浮窗里的歌词行，预览框和全屏实景调整共用 */
@Composable
internal fun FloatingLyricsLines(
    preferences: FloatingLyricsPreferences,
    modifier: Modifier = Modifier
) {
    val textColor = Color(
        ("#${normalizeFloatingLyricsColorHex(preferences.textColorHex)}").toColorInt()
    )
    val effectColor = Color(
        ("#${normalizeFloatingLyricsColorHex(preferences.outlineColorHex)}").toColorInt()
    )
    val wrapLines = preferences.longLineMode == FLOATING_LYRICS_LONG_LINE_WRAP
    val translationFontSizeSp = (
        preferences.fontSizeSp * FLOATING_LYRICS_TRANSLATION_STYLE_SCALE
    ).coerceAtLeast(7f)
    val usesOutline = preferences.renderStyle == FLOATING_LYRICS_RENDER_STYLE_OUTLINE
    val alignment = preferences.toPreviewAlignment()
    val upcomingAlpha = preferences.lyricAlpha * FLOATING_LYRICS_PREVIEW_ALPHA_SCALE
    val lineSpacingScale = preferences.lineSpacingScale
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        // 行序、字重和滚动规则与悬浮窗一致：当前句加粗可滚动，后续句同字号淡化且不滚动
        FloatingPreviewText(
            text = stringResource(CoreCommonR.string.settings_floating_lyrics_preview_line),
            textColor = textColor.copy(alpha = preferences.lyricAlpha),
            effectColor = effectColor.copy(
                alpha = resolveFloatingLyricsEffectAlpha(preferences.lyricAlpha)
            ),
            fontSizeSp = preferences.fontSizeSp,
            effectWidthDp = preferences.outlineWidthDp,
            usesOutline = usesOutline,
            alignment = alignment,
            wrapLines = wrapLines,
            lineSpacingScale = lineSpacingScale,
            spacingBefore = false,
            bold = true,
            scrolls = true
        )
        if (preferences.showTranslation) {
            FloatingPreviewText(
                text = stringResource(CoreCommonR.string.settings_floating_lyrics_preview_translation),
                textColor = textColor.copy(alpha = preferences.translationAlpha),
                effectColor = effectColor.copy(
                    alpha = resolveFloatingLyricsEffectAlpha(preferences.translationAlpha)
                ),
                fontSizeSp = translationFontSizeSp,
                effectWidthDp = preferences.translationOutlineWidthDp,
                usesOutline = usesOutline,
                alignment = alignment,
                wrapLines = wrapLines,
                lineSpacingScale = lineSpacingScale,
                spacingBefore = true,
                bold = false,
                scrolls = true
            )
        }
        for (index in 1 until preferences.sentenceCount) {
            FloatingPreviewText(
                text = stringResource(
                    if (index == 1) {
                        CoreCommonR.string.settings_floating_lyrics_preview_next
                    } else {
                        CoreCommonR.string.settings_floating_lyrics_preview_second_next
                    }
                ),
                textColor = textColor.copy(alpha = upcomingAlpha),
                effectColor = effectColor.copy(alpha = resolveFloatingLyricsEffectAlpha(upcomingAlpha)),
                fontSizeSp = preferences.fontSizeSp,
                effectWidthDp = preferences.outlineWidthDp,
                usesOutline = usesOutline,
                alignment = alignment,
                wrapLines = wrapLines,
                lineSpacingScale = lineSpacingScale,
                spacingBefore = true,
                bold = false,
                scrolls = false
            )
        }
    }
}

@Composable
private fun FloatingLyricsPreviewStage(
    minimumHeight: Dp,
    positionX: Float,
    positionY: Float,
    content: @Composable () -> Unit
) {
    Layout(content = content, modifier = Modifier.fillMaxWidth().padding(StageInset)) { measurables, constraints ->
        // 先完整测量歌词块再定位，纵向滚动交给外层设置列表
        val block = measurables.single().measure(
            constraints.copy(minWidth = 0, minHeight = 0, maxHeight = Constraints.Infinity)
        )
        val width = constraints.constrainWidth(block.width)
        val height = constraints.constrainHeight(maxOf(minimumHeight.roundToPx(), block.height))
        layout(width, height) {
            block.place(
                ((width - block.width).coerceAtLeast(0) * positionX).roundToInt(),
                ((height - block.height).coerceAtLeast(0) * positionY).roundToInt()
            )
        }
    }
}

@Composable
private fun FloatingPreviewText(
    text: String,
    textColor: Color,
    effectColor: Color,
    fontSizeSp: Float,
    effectWidthDp: Float,
    usesOutline: Boolean,
    alignment: PreviewAlignment,
    wrapLines: Boolean,
    lineSpacingScale: Float,
    spacingBefore: Boolean,
    bold: Boolean,
    scrolls: Boolean
) {
    val density = LocalDensity.current
    val effectWidthPx = with(density) { effectWidthDp.dp.toPx() }
    val fontSizePx = with(density) { fontSizeSp.sp.toPx() }
    val spacingAdjustmentPx = remember(fontSizePx, bold, lineSpacingScale) {
        val metrics = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            textSize = fontSizePx
            typeface = Typeface.create(Typeface.DEFAULT, if (bold) Typeface.BOLD else Typeface.NORMAL)
        }.fontMetrics
        resolveFloatingLyricsLineSpacingAdjustmentPx(metrics.descent - metrics.ascent, fontSizePx, lineSpacingScale)
    }
    val maxLines = if (wrapLines) 3 else 1
    var lineCount by remember(text, wrapLines) { mutableIntStateOf(1) }
    val defaultLineHeight = (fontSizeSp + 4f).sp
    // Match the overlay's leading adjustment only between wrapped lines, not around a single line.
    val lineHeight = if (wrapLines && lineCount > 1 && spacingAdjustmentPx != 0f) {
        with(density) { (defaultLineHeight.toPx() + spacingAdjustmentPx).toSp() }
    } else {
        defaultLineHeight
    }
    val baseStyle = MaterialTheme.typography.bodyLarge.copy(
        fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal,
        platformStyle = PlatformTextStyle(includeFontPadding = false),
        lineHeightStyle = LineHeightStyle.Default
    )
    val layers: @Composable (Modifier) -> Unit = { textModifier ->
        if (usesOutline) {
            Text(
                text = text,
                modifier = textModifier,
                color = effectColor,
                fontSize = fontSizeSp.sp,
                lineHeight = lineHeight,
                textAlign = alignment.textAlign,
                maxLines = maxLines,
                softWrap = wrapLines,
                overflow = if (wrapLines) TextOverflow.Ellipsis else TextOverflow.Visible,
                style = baseStyle.copy(drawStyle = Stroke(width = effectWidthPx))
            )
        }
        Text(
            text = text,
            modifier = textModifier,
            color = textColor,
            fontSize = fontSizeSp.sp,
            lineHeight = lineHeight,
            textAlign = alignment.textAlign,
            maxLines = maxLines,
            softWrap = wrapLines,
            overflow = if (wrapLines) TextOverflow.Ellipsis else TextOverflow.Visible,
            onTextLayout = { lineCount = it.lineCount },
            style = if (usesOutline) {
                baseStyle
            } else {
                baseStyle.copy(
                    shadow = Shadow(
                        color = effectColor,
                        offset = Offset(0f, effectWidthPx * 0.5f),
                        blurRadius = effectWidthPx
                    )
                )
            }
        )
    }
    // Each subsequent row uses its own font metrics, as in the native overlay top margin.
    val topMarginPx = if (spacingBefore) spacingAdjustmentPx.roundToInt() else 0
    val rowModifier = Modifier.layout { measurable, constraints ->
        val child = measurable.measure(constraints)
        val height = constraints.constrainHeight(child.height + topMarginPx)
        layout(child.width, height) { child.placeRelative(0, topMarginPx) }
    }
    if (wrapLines) {
        Box(modifier = rowModifier.fillMaxWidth()) { layers(Modifier.fillMaxWidth()) }
    } else {
        SingleLinePreview(alignmentFactor = alignment.factor, scrolls = scrolls, modifier = rowModifier) { layers(Modifier) }
    }
}

/** 单行：放得下按对齐方式摆放；放不下时当前句横向滚动，后续句从起点裁切 */
@Composable
private fun SingleLinePreview(
    alignmentFactor: Float,
    scrolls: Boolean,
    modifier: Modifier,
    content: @Composable () -> Unit
) {
    val marquee = scrolls && LocalPageOnScreen.current
    Layout(
        content = {
            Box(if (marquee) Modifier.basicMarquee(iterations = Int.MAX_VALUE) else Modifier) { content() }
        },
        modifier = modifier.fillMaxWidth().clipToBounds()
    ) { measurables, constraints ->
        val line = measurables.single().measure(
            constraints.copy(
                minWidth = 0,
                maxWidth = if (scrolls) constraints.maxWidth else Constraints.Infinity
            )
        )
        val width = constraints.maxWidth
        layout(width, line.height) {
            line.place(resolvePreviewLineOffsetX(line.width, width, alignmentFactor), 0)
        }
    }
}

internal fun resolvePreviewLineOffsetX(lineWidth: Int, containerWidth: Int, alignmentFactor: Float): Int {
    if (lineWidth >= containerWidth) return 0
    return ((containerWidth - lineWidth) * alignmentFactor.coerceIn(0f, 1f)).roundToInt()
}

private enum class PreviewAlignment(val factor: Float, val textAlign: TextAlign) {
    Left(0f, TextAlign.Left),
    Center(0.5f, TextAlign.Center),
    Right(1f, TextAlign.Right)
}

private fun FloatingLyricsPreferences.toPreviewAlignment(): PreviewAlignment {
    return when (alignment) {
        FLOATING_LYRICS_ALIGNMENT_LEFT -> PreviewAlignment.Left
        FLOATING_LYRICS_ALIGNMENT_RIGHT -> PreviewAlignment.Right
        else -> PreviewAlignment.Center
    }
}
