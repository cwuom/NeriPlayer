package moe.ouom.neriplayer.data.settings

import androidx.datastore.preferences.core.Preferences
import moe.ouom.neriplayer.data.model.settings.lyrics.DEFAULT_LYRIC_LINE_SPACING_SCALE
import moe.ouom.neriplayer.data.model.settings.lyrics.FLOATING_LYRICS_ALIGNMENT_CENTER
import moe.ouom.neriplayer.data.model.settings.lyrics.FLOATING_LYRICS_RENDER_STYLE_SHADOW
import moe.ouom.neriplayer.data.model.settings.lyrics.FloatingLyricsPreferences
import moe.ouom.neriplayer.data.model.settings.lyrics.normalizeFloatingLyricsMaxWidthDp
import moe.ouom.neriplayer.data.model.settings.lyrics.resolveFloatingLyricsLyricAlpha
import moe.ouom.neriplayer.data.model.settings.lyrics.resolveFloatingLyricsTranslationAlpha
import moe.ouom.neriplayer.data.model.settings.lyrics.resolveFloatingLyricsTranslationOutlineWidthDp
import moe.ouom.neriplayer.data.settings.lyrics.toFloatingLyricsSideIsland

internal fun Preferences.toFloatingLyricsPreferences(): FloatingLyricsPreferences {
    val outlineWidthDp = valueOr(SettingsKeys.FLOATING_LYRICS_OUTLINE_WIDTH_DP, 1.6f)
    val positionX = valueOr(SettingsKeys.FLOATING_LYRICS_POSITION_X, 0.1f)
    val positionY = valueOr(SettingsKeys.FLOATING_LYRICS_POSITION_Y, 0.7f)
    val maxWidthDp = normalizeFloatingLyricsMaxWidthDp(valueOr(SettingsKeys.FLOATING_LYRICS_MAX_WIDTH_DP, 280f))
    return FloatingLyricsPreferences(
        enabled = valueOr(SettingsKeys.FLOATING_LYRICS_ENABLED, false),
        hideInApp = valueOr(SettingsKeys.FLOATING_LYRICS_HIDE_IN_APP, false),
        hideOnPause = valueOr(SettingsKeys.FLOATING_LYRICS_HIDE_ON_PAUSE, false),
        longPressDragEnabled = valueOr(SettingsKeys.FLOATING_LYRICS_LONG_PRESS_DRAG_ENABLED, true),
        clickThroughEnabled = valueOr(SettingsKeys.FLOATING_LYRICS_CLICK_THROUGH_ENABLED, true),
        textColorHex = valueOr(SettingsKeys.FLOATING_LYRICS_TEXT_COLOR, "FFFFFF"),
        renderStyle = valueOr(SettingsKeys.FLOATING_LYRICS_RENDER_STYLE, FLOATING_LYRICS_RENDER_STYLE_SHADOW),
        outlineColorHex = valueOr(SettingsKeys.FLOATING_LYRICS_OUTLINE_COLOR, "121212"),
        fontSizeSp = valueOr(SettingsKeys.FLOATING_LYRICS_FONT_SIZE_SP, 22f),
        outlineWidthDp = outlineWidthDp,
        lyricAlpha = resolveFloatingLyricsLyricAlpha(this[SettingsKeys.FLOATING_LYRICS_LYRIC_ALPHA]),
        translationOutlineWidthDp = resolveFloatingLyricsTranslationOutlineWidthDp(
            this[SettingsKeys.FLOATING_LYRICS_TRANSLATION_OUTLINE_WIDTH_DP],
            outlineWidthDp
        ),
        translationAlpha = resolveFloatingLyricsTranslationAlpha(
            this[SettingsKeys.FLOATING_LYRICS_TRANSLATION_ALPHA]
        ),
        maxWidthDp = maxWidthDp,
        landscapeMaxWidthDp = valueOr(
            SettingsKeys.FLOATING_LYRICS_LANDSCAPE_MAX_WIDTH_DP,
            maxWidthDp
        ),
        sentenceCount = valueOr(SettingsKeys.FLOATING_LYRICS_SENTENCE_COUNT, 1),
        longLineMode = valueOr(SettingsKeys.FLOATING_LYRICS_LONG_LINE_MODE, "scroll"),
        positionX = positionX,
        positionY = positionY,
        landscapePositionX = valueOr(SettingsKeys.FLOATING_LYRICS_LANDSCAPE_POSITION_X, positionX),
        landscapePositionY = valueOr(SettingsKeys.FLOATING_LYRICS_LANDSCAPE_POSITION_Y, positionY),
        alignment = valueOr(SettingsKeys.FLOATING_LYRICS_ALIGNMENT, FLOATING_LYRICS_ALIGNMENT_CENTER),
        showTranslation = valueOr(SettingsKeys.FLOATING_LYRICS_SHOW_TRANSLATION, true),
        revealAnimationEnabled = valueOr(SettingsKeys.FLOATING_LYRICS_REVEAL_ANIMATION_ENABLED, true),
        lineSpacingScale = valueOr(SettingsKeys.LYRIC_LINE_SPACING_SCALE, DEFAULT_LYRIC_LINE_SPACING_SCALE),
        sideIsland = toFloatingLyricsSideIsland()
    ).normalized()
}

private fun <T : Any> Preferences.valueOr(key: Preferences.Key<T>, fallback: T): T = this[key] ?: fallback
