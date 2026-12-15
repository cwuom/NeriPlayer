package moe.ouom.neriplayer.core.player.lyrics

import android.app.Application
import android.content.Context
import moe.ouom.neriplayer.core.player.lyrics.floating.FloatingLyricsContent
import moe.ouom.neriplayer.data.model.settings.lyrics.FloatingLyricsPreferences
import kotlin.math.roundToInt

object FloatingLyricsOverlayManager {
    private val controller = FloatingLyricsOverlayController()

    fun initialize(app: Application) = controller.initialize(app)

    fun setPositionChangeListener(listener: ((Float, Float, Boolean) -> Unit)?) =
        controller.setPositionChangeListener(listener)

    fun setTemporarilyHidden(hidden: Boolean) = controller.setTemporarilyHidden(hidden)

    fun updatePreferences(nextPreferences: FloatingLyricsPreferences) = controller.updatePreferences(nextPreferences)

    fun updateContent(line: String?, translation: String?) = controller.updateContent(line, translation)

    internal fun updateContent(content: FloatingLyricsContent) = controller.updateContent(content)

    fun updatePlaybackState(isPlaying: Boolean) = controller.updatePlaybackState(isPlaying)

    fun release() = controller.release()

    fun hasOverlayPermission(context: Context): Boolean = controller.hasOverlayPermission(context)

    fun openOverlayPermissionSettings(context: Context): Boolean = controller.openOverlayPermissionSettings(context)
}

internal fun resolveFloatingLyricsAlphaByte(alpha: Float): Int {
    return when {
        !alpha.isFinite() -> 0
        alpha <= 0f -> 0
        alpha >= 1f -> 255
        else -> (alpha * 255f).roundToInt().coerceIn(0, 255)
    }
}

fun resolveFloatingLyricsEffectAlpha(alpha: Float): Float {
    val normalizedAlpha = alpha.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0f
    return normalizedAlpha * normalizedAlpha
}

internal fun resolveFloatingLyricsColorWithAlpha(color: Int, alpha: Float): Int {
    val requestedAlpha = resolveFloatingLyricsAlphaByte(alpha)
    return (color and 0x00FFFFFF) or (requestedAlpha shl 24)
}

internal data class FloatingLyricsOverlayText(
    val lyric: String,
    val translation: String,
    val showTranslation: Boolean,
    val revealAnimationEnabled: Boolean,
    val revealDurationMs: Long?
)

internal fun resolveFloatingLyricsOverlayText(
    preferences: FloatingLyricsPreferences,
    lyricLine: String?,
    translationLine: String?
): FloatingLyricsOverlayText {
    val lyric = lyricLine.orEmpty()
    val translation = visibleFloatingLyricsTranslation(preferences.showTranslation, translationLine)
    return FloatingLyricsOverlayText(
        lyric = lyric,
        translation = translation,
        showTranslation = translation.isNotEmpty(),
        revealAnimationEnabled = preferences.revealAnimationEnabled,
        revealDurationMs = floatingLyricsRevealDurationMs(preferences.revealAnimationEnabled, lyric, translation)
    )
}

private fun visibleFloatingLyricsTranslation(showTranslation: Boolean, translationLine: String?): String {
    if (!showTranslation || translationLine == null || translationLine.isBlank()) return ""
    return translationLine
}

private fun floatingLyricsRevealDurationMs(enabled: Boolean, lyric: String, translation: String): Long? {
    if (!enabled) return null
    return maxOf(
        AnimatedOutlinedLyricTextView.resolveRevealDurationMs(lyric),
        AnimatedOutlinedLyricTextView.resolveRevealDurationMs(translation)
    )
}

internal data class FloatingLyricsDragPosition(val x: Float, val y: Float)

internal fun isFloatingLyricsLandscape(screenWidthPx: Int, screenHeightPx: Int): Boolean {
    return screenWidthPx > screenHeightPx
}

internal fun resolveFloatingLyricsDragPosition(
    xPx: Int,
    yPx: Int,
    horizontalRangePx: Int,
    verticalRange: IntRange
): FloatingLyricsDragPosition {
    val safeHorizontalRange = horizontalRangePx.coerceAtLeast(0)
    val x = if (safeHorizontalRange == 0) {
        0f
    } else {
        xPx.coerceIn(0, safeHorizontalRange) / safeHorizontalRange.toFloat()
    }
    val yRangeSize = (verticalRange.last - verticalRange.first).coerceAtLeast(1)
    val y = (yPx.coerceIn(verticalRange.first, verticalRange.last) - verticalRange.first) /
        yRangeSize.toFloat()
    return FloatingLyricsDragPosition(x = x, y = y)
}
