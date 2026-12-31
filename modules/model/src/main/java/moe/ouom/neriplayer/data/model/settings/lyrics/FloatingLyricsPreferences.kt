package moe.ouom.neriplayer.data.model.settings.lyrics

import java.util.Locale

const val FLOATING_LYRICS_ALIGNMENT_LEFT = "left"
const val FLOATING_LYRICS_ALIGNMENT_CENTER = "center"
const val FLOATING_LYRICS_ALIGNMENT_RIGHT = "right"
const val FLOATING_LYRICS_ORIENTATION_PORTRAIT = "portrait"
const val FLOATING_LYRICS_ORIENTATION_LANDSCAPE = "landscape"
const val FLOATING_LYRICS_RENDER_STYLE_SHADOW = "shadow"
const val FLOATING_LYRICS_RENDER_STYLE_OUTLINE = "outline"
const val FLOATING_LYRICS_TRANSLATION_STYLE_SCALE = 0.72f
const val FLOATING_LYRICS_PREVIEW_ALPHA_SCALE = 0.55f
const val FLOATING_LYRICS_LONG_LINE_SCROLL = "scroll"
const val FLOATING_LYRICS_LONG_LINE_WRAP = "wrap"

const val MIN_FLOATING_LYRICS_FONT_SIZE_SP = 8f
const val MAX_FLOATING_LYRICS_FONT_SIZE_SP = 32f

const val MIN_FLOATING_LYRICS_OUTLINE_WIDTH_DP = 0f
const val MAX_FLOATING_LYRICS_OUTLINE_WIDTH_DP = 4.0f

const val MIN_FLOATING_LYRICS_ALPHA = 0f
const val MAX_FLOATING_LYRICS_ALPHA = 1f

const val MIN_FLOATING_LYRICS_MAX_WIDTH_DP = 80f
const val MAX_FLOATING_LYRICS_MAX_WIDTH_DP = 420f
const val MAX_FLOATING_LYRICS_LANDSCAPE_WIDTH_DP = 1200f

private const val DEFAULT_FLOATING_LYRICS_TEXT_COLOR = "FFFFFF"
private const val DEFAULT_FLOATING_LYRICS_OUTLINE_COLOR = "121212"
private const val DEFAULT_FLOATING_LYRICS_FONT_SIZE_SP = 22f
private const val DEFAULT_FLOATING_LYRICS_OUTLINE_WIDTH_DP = 1.6f
private const val DEFAULT_FLOATING_LYRICS_LYRIC_ALPHA = 1f
private const val DEFAULT_FLOATING_LYRICS_TRANSLATION_ALPHA = 0.72f
private const val DEFAULT_FLOATING_LYRICS_MAX_WIDTH_DP = 280f
private const val DEFAULT_FLOATING_LYRICS_POSITION_X = 0.10f
private const val DEFAULT_FLOATING_LYRICS_POSITION_Y = 0.70f
private const val LEGACY_MIN_FLOATING_LYRICS_TRANSLATION_OUTLINE_WIDTH_DP = 0.3f

private val HEX_COLOR_REGEX = Regex("^[0-9A-F]{6}$")

data class FloatingLyricsPreferences(
    val enabled: Boolean = false,
    val hideInApp: Boolean = false,
    val longPressDragEnabled: Boolean = true,
    val textColorHex: String = DEFAULT_FLOATING_LYRICS_TEXT_COLOR,
    val renderStyle: String = FLOATING_LYRICS_RENDER_STYLE_SHADOW,
    val outlineColorHex: String = DEFAULT_FLOATING_LYRICS_OUTLINE_COLOR,
    val fontSizeSp: Float = DEFAULT_FLOATING_LYRICS_FONT_SIZE_SP,
    val outlineWidthDp: Float = DEFAULT_FLOATING_LYRICS_OUTLINE_WIDTH_DP,
    val lyricAlpha: Float = DEFAULT_FLOATING_LYRICS_LYRIC_ALPHA,
    val translationOutlineWidthDp: Float = defaultFloatingLyricsTranslationOutlineWidthDp(),
    val translationAlpha: Float = DEFAULT_FLOATING_LYRICS_TRANSLATION_ALPHA,
    val maxWidthDp: Float = DEFAULT_FLOATING_LYRICS_MAX_WIDTH_DP,
    // legacy position fields are retained as the portrait configuration
    val positionX: Float = DEFAULT_FLOATING_LYRICS_POSITION_X,
    val positionY: Float = DEFAULT_FLOATING_LYRICS_POSITION_Y,
    val landscapePositionX: Float = positionX,
    val landscapePositionY: Float = positionY,
    val alignment: String = FLOATING_LYRICS_ALIGNMENT_CENTER,
    val showTranslation: Boolean = true,
    val revealAnimationEnabled: Boolean = true,
    val sentenceCount: Int = 1,
    val longLineMode: String = FLOATING_LYRICS_LONG_LINE_SCROLL,
    val landscapeMaxWidthDp: Float = maxWidthDp,
    // 只在关闭长按拖动时生效；Android 12 起可穿透悬浮窗会被系统限制在 80% 不透明度
    val clickThroughEnabled: Boolean = true,
    // 行距由全局歌词设置统一控制，悬浮歌词样式设置仅使用该值。
    val lineSpacingScale: Float = DEFAULT_LYRIC_LINE_SPACING_SCALE,
    val sideIsland: FloatingLyricsSideIsland = FloatingLyricsSideIsland(),
    val hideOnPause: Boolean = false
) {
    fun normalized(): FloatingLyricsPreferences {
        return copy(
            textColorHex = normalizeFloatingLyricsColorHex(textColorHex),
            outlineColorHex = normalizeFloatingLyricsColorHex(outlineColorHex),
            fontSizeSp = normalizeFloatingLyricsFontSizeSp(fontSizeSp),
            outlineWidthDp = normalizeFloatingLyricsOutlineWidthDp(outlineWidthDp),
            lyricAlpha = normalizeFloatingLyricsAlpha(
                lyricAlpha,
                DEFAULT_FLOATING_LYRICS_LYRIC_ALPHA
            ),
            translationOutlineWidthDp = normalizeFloatingLyricsOutlineWidthDp(translationOutlineWidthDp),
            translationAlpha = normalizeFloatingLyricsAlpha(translationAlpha),
            maxWidthDp = normalizeFloatingLyricsMaxWidthDp(maxWidthDp),
            landscapeMaxWidthDp = normalizeFloatingLyricsLandscapeWidthDp(landscapeMaxWidthDp),
            sentenceCount = normalizeFloatingLyricsSentenceCount(sentenceCount),
            longLineMode = normalizeFloatingLyricsLongLineMode(longLineMode),
            positionX = normalizeFloatingLyricsPosition(positionX),
            positionY = normalizeFloatingLyricsPosition(positionY),
            landscapePositionX = normalizeFloatingLyricsPosition(landscapePositionX),
            landscapePositionY = normalizeFloatingLyricsPosition(landscapePositionY),
            alignment = normalizeFloatingLyricsAlignment(alignment),
            renderStyle = normalizeFloatingLyricsRenderStyle(renderStyle),
            lineSpacingScale = normalizeLyricLineSpacingScale(lineSpacingScale),
            sideIsland = sideIsland.normalized()
        )
    }
}

fun normalizeFloatingLyricsFontSizeSp(value: Float): Float =
    value.coerceIn(MIN_FLOATING_LYRICS_FONT_SIZE_SP, MAX_FLOATING_LYRICS_FONT_SIZE_SP)

fun normalizeFloatingLyricsOutlineWidthDp(value: Float): Float =
    value.coerceIn(MIN_FLOATING_LYRICS_OUTLINE_WIDTH_DP, MAX_FLOATING_LYRICS_OUTLINE_WIDTH_DP)

fun normalizeFloatingLyricsAlpha(
    value: Float,
    fallback: Float = DEFAULT_FLOATING_LYRICS_TRANSLATION_ALPHA
): Float {
    return if (value.isNaN() || value.isInfinite()) {
        fallback
    } else {
        value.coerceIn(MIN_FLOATING_LYRICS_ALPHA, MAX_FLOATING_LYRICS_ALPHA)
    }
}

fun resolveFloatingLyricsTranslationOutlineWidthDp(
    value: Float?,
    outlineWidthDp: Float
): Float {
    return if (value == null || value.isNaN() || value.isInfinite()) {
        defaultFloatingLyricsTranslationOutlineWidthDp(outlineWidthDp)
    } else {
        normalizeFloatingLyricsOutlineWidthDp(value)
    }
}

fun resolveFloatingLyricsTranslationAlpha(value: Float?): Float {
    return if (value == null || value.isNaN() || value.isInfinite()) {
        DEFAULT_FLOATING_LYRICS_TRANSLATION_ALPHA
    } else {
        normalizeFloatingLyricsAlpha(value)
    }
}

fun resolveFloatingLyricsLyricAlpha(value: Float?): Float {
    return if (value == null || value.isNaN() || value.isInfinite()) {
        DEFAULT_FLOATING_LYRICS_LYRIC_ALPHA
    } else {
        normalizeFloatingLyricsAlpha(value, DEFAULT_FLOATING_LYRICS_LYRIC_ALPHA)
    }
}

fun normalizeFloatingLyricsMaxWidthDp(value: Float): Float =
    if (value.isFinite()) {
        value.coerceIn(MIN_FLOATING_LYRICS_MAX_WIDTH_DP, MAX_FLOATING_LYRICS_MAX_WIDTH_DP)
    } else {
        DEFAULT_FLOATING_LYRICS_MAX_WIDTH_DP
    }

fun normalizeFloatingLyricsPosition(value: Float): Float =
    value.coerceIn(0f, 1f)

fun resolveFloatingLyricsPositionX(
    preferences: FloatingLyricsPreferences,
    isLandscape: Boolean
): Float = if (isLandscape) preferences.landscapePositionX else preferences.positionX

fun resolveFloatingLyricsPositionY(
    preferences: FloatingLyricsPreferences,
    isLandscape: Boolean
): Float = if (isLandscape) preferences.landscapePositionY else preferences.positionY

fun normalizeFloatingLyricsSentenceCount(value: Int): Int = value.coerceIn(1, 3)

fun normalizeFloatingLyricsLongLineMode(value: String?): String =
    if (value?.trim()?.lowercase(Locale.ROOT) == FLOATING_LYRICS_LONG_LINE_WRAP) {
        FLOATING_LYRICS_LONG_LINE_WRAP
    } else {
        FLOATING_LYRICS_LONG_LINE_SCROLL
    }

fun normalizeFloatingLyricsLandscapeWidthDp(value: Float): Float =
    if (value.isFinite()) {
        value.coerceIn(MIN_FLOATING_LYRICS_MAX_WIDTH_DP, MAX_FLOATING_LYRICS_LANDSCAPE_WIDTH_DP)
    } else {
        DEFAULT_FLOATING_LYRICS_MAX_WIDTH_DP
    }

fun resolveFloatingLyricsWidthDp(preferences: FloatingLyricsPreferences, isLandscape: Boolean): Float =
    if (isLandscape) preferences.landscapeMaxWidthDp else preferences.maxWidthDp

fun normalizeFloatingLyricsAlignment(value: String?): String {
    return when (value?.trim()?.lowercase(Locale.ROOT)) {
        FLOATING_LYRICS_ALIGNMENT_LEFT -> FLOATING_LYRICS_ALIGNMENT_LEFT
        FLOATING_LYRICS_ALIGNMENT_RIGHT -> FLOATING_LYRICS_ALIGNMENT_RIGHT
        else -> FLOATING_LYRICS_ALIGNMENT_CENTER
    }
}

fun normalizeFloatingLyricsRenderStyle(value: String?): String {
    return when (value?.trim()?.lowercase(Locale.ROOT)) {
        FLOATING_LYRICS_RENDER_STYLE_OUTLINE -> FLOATING_LYRICS_RENDER_STYLE_OUTLINE
        else -> FLOATING_LYRICS_RENDER_STYLE_SHADOW
    }
}

fun normalizeFloatingLyricsColorHex(value: String?): String {
    val normalized = value
        ?.trim()
        ?.removePrefix("#")
        ?.uppercase(Locale.ROOT)
        .orEmpty()
    return normalized.takeIf { HEX_COLOR_REGEX.matches(it) }
        ?: DEFAULT_FLOATING_LYRICS_TEXT_COLOR
}

private fun defaultFloatingLyricsTranslationOutlineWidthDp(
    outlineWidthDp: Float = DEFAULT_FLOATING_LYRICS_OUTLINE_WIDTH_DP
): Float {
    val normalizedOutlineWidth = normalizeFloatingLyricsOutlineWidthDp(outlineWidthDp)
    if (normalizedOutlineWidth <= 0f) {
        return 0f
    }
    return normalizeFloatingLyricsOutlineWidthDp(
        (normalizedOutlineWidth * FLOATING_LYRICS_TRANSLATION_STYLE_SCALE)
            .coerceAtLeast(LEGACY_MIN_FLOATING_LYRICS_TRANSLATION_OUTLINE_WIDTH_DP)
    )
}
