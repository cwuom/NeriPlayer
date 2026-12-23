package moe.ouom.neriplayer.ui.screen.tab.settings.appearance

import android.os.Build
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.datastore.preferences.core.Preferences
import kotlin.math.absoluteValue
import kotlin.math.roundToInt
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricFontScaleTarget
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricFontScales
import moe.ouom.neriplayer.data.model.settings.lyrics.MAX_LYRIC_LINE_SPACING_SCALE
import moe.ouom.neriplayer.data.model.settings.lyrics.MIN_LYRIC_LINE_SPACING_SCALE
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsKeys
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsMetadata
import moe.ouom.neriplayer.data.settings.lyrics.MAX_LYRIC_FONT_SCALE
import moe.ouom.neriplayer.data.settings.lyrics.MIN_LYRIC_FONT_SCALE
import moe.ouom.neriplayer.data.settings.lyrics.normalizeLyricFontScale
import moe.ouom.neriplayer.ui.screen.tab.settings.component.LazyAnimatedVisibility
import moe.ouom.neriplayer.ui.screen.tab.settings.component.SettingSliderRow
import moe.ouom.neriplayer.ui.screen.tab.settings.component.SettingSwitchRow
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsSlider
import moe.ouom.neriplayer.ui.screen.tab.settings.page.MiuixSettingsSectionIntro
import moe.ouom.neriplayer.ui.settings.AutoSettingsListItem

@Composable
internal fun LyricLineSpacingSettings(scale: Float, onScaleChange: (Float) -> Unit) {
    SettingSliderRow(
        key = AutoSettingsKeys.LYRIC_LINE_SPACING_SCALE,
        value = scale,
        valueText = { value ->
            stringResource(CoreCommonR.string.settings_lyrics_font_scale_value, (value * 100).roundToInt())
        },
        valueRange = MIN_LYRIC_LINE_SPACING_SCALE..MAX_LYRIC_LINE_SPACING_SCALE,
        steps = 14,
        onValueCommitted = onScaleChange
    )
}

/** Text sizes, kept apart for the lyrics on the cover page and on the lyrics page. */
@Composable
internal fun LyricFontScaleSettings(scales: LyricFontScales, onScaleChange: (LyricFontScaleTarget, Float) -> Unit) {
    MiuixSettingsSectionIntro(
        title = stringResource(CoreCommonR.string.settings_lyrics_cover_page_section),
        description = stringResource(CoreCommonR.string.settings_lyrics_cover_page_section_desc)
    )
    LyricFontScaleRow(AutoSettingsKeys.NOWPLAYING_COVER_LYRIC_FONT_SCALE, scales.coverLyric) {
        onScaleChange(LyricFontScaleTarget.COVER_LYRIC, it)
    }
    LyricFontScaleRow(AutoSettingsKeys.NOWPLAYING_COVER_TRANSLATION_FONT_SCALE, scales.coverTranslation) {
        onScaleChange(LyricFontScaleTarget.COVER_TRANSLATION, it)
    }
    MiuixSettingsSectionIntro(
        title = stringResource(CoreCommonR.string.settings_lyrics_page_section),
        description = stringResource(CoreCommonR.string.settings_lyrics_page_section_desc)
    )
    LyricFontScaleRow(AutoSettingsKeys.LYRICS_PAGE_LYRIC_FONT_SCALE, scales.lyricsPageLyric) {
        onScaleChange(LyricFontScaleTarget.LYRICS_PAGE_LYRIC, it)
    }
    LyricFontScaleRow(AutoSettingsKeys.LYRICS_PAGE_TRANSLATION_FONT_SCALE, scales.lyricsPageTranslation) {
        onScaleChange(LyricFontScaleTarget.LYRICS_PAGE_TRANSLATION, it)
    }
}

@Composable
internal fun LyricBlurSettings(
    enabled: Boolean,
    onEnabledChange: (Boolean) -> Unit,
    amount: Float,
    onAmountChange: (Float) -> Unit
) {
    SettingSwitchRow(
        key = AutoSettingsKeys.LYRIC_BLUR_ENABLED,
        checked = enabled,
        onCheckedChange = onEnabledChange,
        description = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) null else {
            stringResource(CoreCommonR.string.lyrics_blur_desc) + " · " +
                stringResource(CoreCommonR.string.lyrics_blur_low_cost_hint)
        }
    )
    LazyAnimatedVisibility(visible = enabled) {
        SettingSliderRow(
            key = AutoSettingsKeys.LYRIC_BLUR_AMOUNT,
            value = amount,
            valueText = { current -> stringResource(CoreCommonR.string.lyrics_blur_current, current) },
            valueRange = 0f..8f,
            steps = 79,
            onValueCommitted = onAmountChange
        )
    }
}

@Composable
private fun LyricFontScaleRow(
    key: Preferences.Key<Float>,
    currentScale: Float,
    onScaleCommit: (Float) -> Unit
) {
    var pendingScale by remember(key.name) {
        mutableFloatStateOf(normalizeLyricFontScale(currentScale))
    }

    LaunchedEffect(currentScale) {
        val normalizedScale = normalizeLyricFontScale(currentScale)
        if ((pendingScale - normalizedScale).absoluteValue > 0.001f) {
            pendingScale = normalizedScale
        }
    }

    AutoSettingsListItem(
        setting = AutoSettingsMetadata.requireSetting(key),
        supportingContent = {
            Column(Modifier.fillMaxWidth()) {
                Text(
                    text = stringResource(
                        CoreCommonR.string.settings_lyrics_font_scale_value,
                        (pendingScale * 100).roundToInt()
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                MiuixSettingsSlider(
                    value = pendingScale,
                    onValueChange = { pendingScale = it },
                    onValueChangeFinished = {
                        onScaleCommit(normalizeLyricFontScale(pendingScale))
                    },
                    valueRange = MIN_LYRIC_FONT_SCALE..MAX_LYRIC_FONT_SCALE,
                    steps = 10
                )
            }
        }
    )
}
