package moe.ouom.neriplayer.ui.screen.tab.settings.component.floating

import android.content.res.Configuration
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.BorderColor
import androidx.compose.material.icons.outlined.BorderOuter
import androidx.compose.material.icons.outlined.BorderStyle
import androidx.compose.material.icons.outlined.FormatAlignCenter
import androidx.compose.material.icons.outlined.FormatColorFill
import androidx.compose.material.icons.outlined.FormatColorText
import androidx.compose.material.icons.outlined.LineWeight
import androidx.compose.material.icons.outlined.MotionPhotosOff
import androidx.compose.material.icons.outlined.Opacity
import androidx.compose.material.icons.outlined.ScreenRotation
import androidx.compose.material.icons.outlined.StayCurrentLandscape
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material.icons.outlined.WidthFull
import android.os.Build
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.outlined.StayCurrentPortrait
import moe.ouom.neriplayer.ui.component.control.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.foundation.lazy.LazyListScope
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsPage
import moe.ouom.neriplayer.ui.settings.route.AppLyricSettingsActions
import moe.ouom.neriplayer.ui.settings.route.AppLyricsSettingsState
import androidx.compose.runtime.Composable
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.ViewModel
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.settings.lyrics.FLOATING_LYRICS_ALIGNMENT_CENTER
import moe.ouom.neriplayer.data.model.settings.lyrics.FLOATING_LYRICS_ALIGNMENT_LEFT
import moe.ouom.neriplayer.data.model.settings.lyrics.FLOATING_LYRICS_ALIGNMENT_RIGHT
import moe.ouom.neriplayer.data.model.settings.lyrics.FLOATING_LYRICS_RENDER_STYLE_OUTLINE
import moe.ouom.neriplayer.data.model.settings.lyrics.FLOATING_LYRICS_RENDER_STYLE_SHADOW
import moe.ouom.neriplayer.data.model.settings.lyrics.FloatingLyricsPreferences
import moe.ouom.neriplayer.data.model.settings.lyrics.MAX_FLOATING_LYRICS_ALPHA
import moe.ouom.neriplayer.data.model.settings.lyrics.MAX_FLOATING_LYRICS_FONT_SIZE_SP
import moe.ouom.neriplayer.data.model.settings.lyrics.MAX_FLOATING_LYRICS_LANDSCAPE_WIDTH_DP
import moe.ouom.neriplayer.data.model.settings.lyrics.MAX_FLOATING_LYRICS_MAX_WIDTH_DP
import moe.ouom.neriplayer.data.model.settings.lyrics.MAX_FLOATING_LYRICS_OUTLINE_WIDTH_DP
import moe.ouom.neriplayer.data.model.settings.lyrics.MIN_FLOATING_LYRICS_ALPHA
import moe.ouom.neriplayer.data.model.settings.lyrics.MIN_FLOATING_LYRICS_FONT_SIZE_SP
import moe.ouom.neriplayer.data.model.settings.lyrics.MIN_FLOATING_LYRICS_MAX_WIDTH_DP
import moe.ouom.neriplayer.data.model.settings.lyrics.MIN_FLOATING_LYRICS_OUTLINE_WIDTH_DP
import moe.ouom.neriplayer.ui.screen.tab.settings.page.MiuixSettingsSectionCard
import moe.ouom.neriplayer.ui.screen.tab.settings.page.MiuixSettingsSectionIntro
import kotlin.math.roundToInt

private val RenderStyles = listOf(FLOATING_LYRICS_RENDER_STYLE_SHADOW, FLOATING_LYRICS_RENDER_STYLE_OUTLINE)
private val Alignments = listOf(
    FLOATING_LYRICS_ALIGNMENT_LEFT,
    FLOATING_LYRICS_ALIGNMENT_CENTER,
    FLOATING_LYRICS_ALIGNMENT_RIGHT
)

/** 两个三级页的列表内容，放在 SettingsScreen 外面，避免它继续变长 */
internal fun floatingLyricsDetailPageItems(
    state: AppLyricsSettingsState,
    actions: AppLyricSettingsActions
): Map<SettingsPage, LazyListScope.() -> Unit> {
    val preferences = state.lyricPresentation.floatingLyricsPreferences
    val onPreferencesChange = actions.onFloatingLyricsPreferencesChange
    return mapOf(
        SettingsPage.FloatingLyricsStyle to {
            item(key = "${SettingsPage.FloatingLyricsStyle.name}:content") {
                FloatingLyricsStylePage(preferences, onPreferencesChange, Modifier.animateItem())
            }
        },
        SettingsPage.FloatingLyricsPosition to {
            item(key = "${SettingsPage.FloatingLyricsPosition.name}:content") {
                FloatingLyricsPositionPage(preferences, onPreferencesChange, Modifier.animateItem())
            }
        }
    )
}

/** 三级页：排版、文字效果与不透明度 */
@Composable
internal fun FloatingLyricsStylePage(
    preferences: FloatingLyricsPreferences,
    onPreferencesChange: (FloatingLyricsPreferences) -> Unit,
    modifier: Modifier = Modifier
) {
    val editor = rememberFloatingLyricsEditor(preferences, onPreferencesChange)
    val current = editor.committed
    val preview = editor.preview
    val usesShadow = current.renderStyle == FLOATING_LYRICS_RENDER_STYLE_SHADOW
    val effectValueRes = if (usesShadow) {
        CoreCommonR.string.settings_floating_lyrics_shadow_blur_value
    } else {
        CoreCommonR.string.settings_floating_lyrics_outline_width_value
    }
    FloatingLyricsDetailColumn(
        preview = preview,
        isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE,
        modifier = modifier
    ) {
        MiuixSettingsSectionCard {
            MiuixSettingsSectionIntro(title = stringResource(CoreCommonR.string.settings_floating_lyrics_group_layout))
            FloatingLyricsLayoutSettings(
                preferences = current,
                onSentenceCountChange = { count -> editor.update { it.copy(sentenceCount = count) } },
                onLongLineModeChange = { mode -> editor.update { it.copy(longLineMode = mode) } }
            )
            FloatingLyricsSwitchListItem(
                title = stringResource(CoreCommonR.string.settings_floating_lyrics_show_translation),
                description = stringResource(CoreCommonR.string.settings_floating_lyrics_show_translation_desc),
                icon = Icons.Outlined.Translate,
                checked = current.showTranslation,
                onCheckedChange = { show -> editor.update { it.copy(showTranslation = show) } }
            )
            FloatingLyricsSwitchListItem(
                title = stringResource(CoreCommonR.string.settings_floating_lyrics_disable_reveal_animation),
                description = stringResource(CoreCommonR.string.settings_floating_lyrics_disable_reveal_animation_desc),
                icon = Icons.Outlined.MotionPhotosOff,
                checked = !current.revealAnimationEnabled,
                onCheckedChange = { disabled -> editor.update { it.copy(revealAnimationEnabled = !disabled) } }
            )
        }
        MiuixSettingsSectionCard {
            MiuixSettingsSectionIntro(title = stringResource(CoreCommonR.string.settings_floating_lyrics_group_text))
            FloatingLyricsColorPicker(
                titleRes = CoreCommonR.string.settings_floating_lyrics_text_color,
                icon = Icons.Outlined.FormatColorText,
                selectedColorHex = current.textColorHex,
                onColorSelected = { hex -> editor.update { it.copy(textColorHex = hex) } }
            )
            FloatingLyricsSegmentedListItem(
                title = stringResource(CoreCommonR.string.settings_floating_lyrics_render_style),
                icon = Icons.Outlined.BorderStyle,
                labels = listOf(
                    stringResource(CoreCommonR.string.settings_floating_lyrics_render_shadow),
                    stringResource(CoreCommonR.string.settings_floating_lyrics_render_outline)
                ),
                selectedIndex = RenderStyles.indexOf(current.renderStyle).coerceAtLeast(0),
                onSelectedIndexChange = { index -> editor.update { it.copy(renderStyle = RenderStyles[index]) } }
            )
            FloatingLyricsColorPicker(
                titleRes = if (usesShadow) {
                    CoreCommonR.string.settings_floating_lyrics_shadow_color
                } else {
                    CoreCommonR.string.settings_floating_lyrics_outline_color
                },
                icon = if (usesShadow) Icons.Outlined.FormatColorFill else Icons.Outlined.BorderColor,
                selectedColorHex = current.outlineColorHex,
                onColorSelected = { hex -> editor.update { it.copy(outlineColorHex = hex) } }
            )
            FloatingLyricsSliderListItem(
                title = stringResource(CoreCommonR.string.settings_floating_lyrics_font_size),
                valueText = stringResource(
                    CoreCommonR.string.settings_floating_lyrics_font_size_value,
                    preview.fontSizeSp.roundToInt()
                ),
                icon = Icons.Outlined.TextFields,
                value = preview.fontSizeSp,
                valueRange = MIN_FLOATING_LYRICS_FONT_SIZE_SP..MAX_FLOATING_LYRICS_FONT_SIZE_SP,
                steps = 23,
                onValueChange = { value -> editor.drag { it.copy(fontSizeSp = value.roundToInt().toFloat()) } },
                onValueChangeFinished = editor::commitDrag
            )
            FloatingLyricsSliderListItem(
                title = stringResource(
                    if (usesShadow) {
                        CoreCommonR.string.settings_floating_lyrics_lyric_shadow_blur
                    } else {
                        CoreCommonR.string.settings_floating_lyrics_lyric_outline_width
                    }
                ),
                valueText = stringResource(effectValueRes, preview.outlineWidthDp),
                icon = if (usesShadow) Icons.Outlined.AutoAwesome else Icons.Outlined.LineWeight,
                value = preview.outlineWidthDp,
                valueRange = MIN_FLOATING_LYRICS_OUTLINE_WIDTH_DP..MAX_FLOATING_LYRICS_OUTLINE_WIDTH_DP,
                steps = 0,
                onValueChange = { value -> editor.drag { it.copy(outlineWidthDp = value) } },
                onValueChangeFinished = editor::commitDrag
            )
            FloatingLyricsSliderListItem(
                title = stringResource(
                    if (usesShadow) {
                        CoreCommonR.string.settings_floating_lyrics_translation_shadow_blur
                    } else {
                        CoreCommonR.string.settings_floating_lyrics_translation_outline_width
                    }
                ),
                valueText = stringResource(effectValueRes, preview.translationOutlineWidthDp),
                icon = if (usesShadow) Icons.Outlined.AutoAwesome else Icons.Outlined.BorderOuter,
                value = preview.translationOutlineWidthDp,
                valueRange = MIN_FLOATING_LYRICS_OUTLINE_WIDTH_DP..MAX_FLOATING_LYRICS_OUTLINE_WIDTH_DP,
                steps = 0,
                onValueChange = { value -> editor.drag { it.copy(translationOutlineWidthDp = value) } },
                onValueChangeFinished = editor::commitDrag
            )
        }
        MiuixSettingsSectionCard {
            MiuixSettingsSectionIntro(title = stringResource(CoreCommonR.string.settings_floating_lyrics_group_opacity))
            FloatingLyricsSliderListItem(
                title = stringResource(CoreCommonR.string.settings_floating_lyrics_lyric_alpha),
                valueText = stringResource(
                    CoreCommonR.string.settings_floating_lyrics_alpha_value,
                    (preview.lyricAlpha * 100f).roundToInt()
                ),
                icon = Icons.Outlined.Opacity,
                value = preview.lyricAlpha,
                valueRange = MIN_FLOATING_LYRICS_ALPHA..MAX_FLOATING_LYRICS_ALPHA,
                steps = 19,
                onValueChange = { value -> editor.drag { it.copy(lyricAlpha = value) } },
                onValueChangeFinished = editor::commitDrag
            )
            FloatingLyricsSliderListItem(
                title = stringResource(CoreCommonR.string.settings_floating_lyrics_translation_alpha),
                valueText = stringResource(
                    CoreCommonR.string.settings_floating_lyrics_alpha_value,
                    (preview.translationAlpha * 100f).roundToInt()
                ),
                icon = Icons.Outlined.FormatColorFill,
                value = preview.translationAlpha,
                valueRange = MIN_FLOATING_LYRICS_ALPHA..MAX_FLOATING_LYRICS_ALPHA,
                steps = 19,
                onValueChange = { value -> editor.drag { it.copy(translationAlpha = value) } },
                onValueChangeFinished = editor::commitDrag
            )
            if (current.isOpacityCappedByClickThrough()) {
                Text(
                    text = stringResource(CoreCommonR.string.settings_floating_lyrics_opacity_capped),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp)
                )
            }
        }
    }
}

/** 三级页：宽度、屏幕位置与对齐；横竖屏位置分开保存 */
@Composable
internal fun FloatingLyricsPositionPage(
    preferences: FloatingLyricsPreferences,
    onPreferencesChange: (FloatingLyricsPreferences) -> Unit,
    modifier: Modifier = Modifier
) {
    val liveEditSession = viewModel { FloatingLyricsLiveEditSession() }
    val editor = rememberFloatingLyricsEditor(preferences, onPreferencesChange, draft = liveEditSession.draft)
    val preview = editor.preview
    val deviceLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    var editingLandscape by rememberSaveable(deviceLandscape) { mutableStateOf(deviceLandscape) }
    val positionX = if (editingLandscape) preview.landscapePositionX else preview.positionX
    val positionY = if (editingLandscape) preview.landscapePositionY else preview.positionY
    var liveEditorLandscape by liveEditSession.landscape
    FloatingLyricsDetailColumn(preview = preview, isLandscape = editingLandscape, modifier = modifier) {
        MiuixSettingsSectionCard {
            MiuixSettingsSectionIntro(
                title = stringResource(CoreCommonR.string.settings_floating_lyrics_live_adjust),
                description = stringResource(CoreCommonR.string.settings_floating_lyrics_live_adjust_desc)
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                LiveAdjustButton(
                    text = stringResource(CoreCommonR.string.settings_floating_lyrics_live_adjust_portrait),
                    icon = Icons.Outlined.StayCurrentPortrait,
                    onClick = { liveEditorLandscape = false },
                    modifier = Modifier.weight(1f)
                )
                LiveAdjustButton(
                    text = stringResource(CoreCommonR.string.settings_floating_lyrics_live_adjust_landscape),
                    icon = Icons.Outlined.StayCurrentLandscape,
                    onClick = { liveEditorLandscape = true },
                    modifier = Modifier.weight(1f)
                )
            }
        }
        MiuixSettingsSectionCard {
            MiuixSettingsSectionIntro(title = stringResource(CoreCommonR.string.settings_floating_lyrics_group_size))
            FloatingLyricsSliderListItem(
                title = stringResource(CoreCommonR.string.settings_floating_lyrics_max_width),
                valueText = stringResource(CoreCommonR.string.settings_floating_lyrics_max_width_value, preview.maxWidthDp),
                icon = Icons.Outlined.WidthFull,
                value = preview.maxWidthDp,
                valueRange = MIN_FLOATING_LYRICS_MAX_WIDTH_DP..MAX_FLOATING_LYRICS_MAX_WIDTH_DP,
                steps = 0,
                onValueChange = { value -> editor.drag { it.copy(maxWidthDp = value) } },
                onValueChangeFinished = editor::commitDrag
            )
            FloatingLyricsSliderListItem(
                title = stringResource(CoreCommonR.string.settings_floating_lyrics_landscape_max_width),
                valueText = stringResource(
                    CoreCommonR.string.settings_floating_lyrics_max_width_value,
                    preview.landscapeMaxWidthDp
                ),
                icon = Icons.Outlined.StayCurrentLandscape,
                value = preview.landscapeMaxWidthDp,
                valueRange = MIN_FLOATING_LYRICS_MAX_WIDTH_DP..MAX_FLOATING_LYRICS_LANDSCAPE_WIDTH_DP,
                steps = 0,
                onValueChange = { value -> editor.drag { it.copy(landscapeMaxWidthDp = value) } },
                onValueChangeFinished = editor::commitDrag
            )
        }
        MiuixSettingsSectionCard {
            MiuixSettingsSectionIntro(
                title = stringResource(CoreCommonR.string.settings_floating_lyrics_group_position),
                description = stringResource(CoreCommonR.string.settings_floating_lyrics_group_position_desc)
            )
            FloatingLyricsSegmentedListItem(
                title = stringResource(CoreCommonR.string.settings_floating_lyrics_orientation),
                icon = Icons.Outlined.ScreenRotation,
                labels = listOf(
                    stringResource(CoreCommonR.string.settings_floating_lyrics_orientation_portrait),
                    stringResource(CoreCommonR.string.settings_floating_lyrics_orientation_landscape)
                ),
                selectedIndex = if (editingLandscape) 1 else 0,
                onSelectedIndexChange = { index -> editingLandscape = index == 1 }
            )
            FloatingLyricsSliderListItem(
                title = stringResource(CoreCommonR.string.settings_floating_lyrics_position_x),
                valueText = stringResource(CoreCommonR.string.settings_floating_lyrics_position_value, positionX * 100f),
                icon = Icons.Outlined.SwapHoriz,
                value = positionX,
                valueRange = 0f..1f,
                steps = 0,
                onValueChange = { value ->
                    editor.drag {
                        if (editingLandscape) it.copy(landscapePositionX = value) else it.copy(positionX = value)
                    }
                },
                onValueChangeFinished = editor::commitDrag
            )
            FloatingLyricsSliderListItem(
                title = stringResource(CoreCommonR.string.settings_floating_lyrics_position_y),
                valueText = stringResource(CoreCommonR.string.settings_floating_lyrics_position_value, positionY * 100f),
                icon = Icons.Outlined.SwapVert,
                value = positionY,
                valueRange = 0f..1f,
                steps = 0,
                onValueChange = { value ->
                    editor.drag {
                        if (editingLandscape) it.copy(landscapePositionY = value) else it.copy(positionY = value)
                    }
                },
                onValueChangeFinished = editor::commitDrag
            )
            FloatingLyricsSegmentedListItem(
                title = stringResource(CoreCommonR.string.settings_floating_lyrics_alignment),
                icon = Icons.Outlined.FormatAlignCenter,
                labels = listOf(
                    stringResource(CoreCommonR.string.settings_floating_lyrics_align_left),
                    stringResource(CoreCommonR.string.settings_floating_lyrics_align_center),
                    stringResource(CoreCommonR.string.settings_floating_lyrics_align_right)
                ),
                selectedIndex = Alignments.indexOf(editor.committed.alignment).takeIf { it >= 0 } ?: 1,
                onSelectedIndexChange = { index -> editor.update { it.copy(alignment = Alignments[index]) } }
            )
        }
    }
    liveEditorLandscape?.let { landscape ->
        FloatingLyricsPositionEditor(
            preferences = editor.preview,
            landscape = landscape,
            onChange = { next -> editor.drag { next } },
            onCancel = {
                editor.discardDraft()
                liveEditorLandscape = null
            },
            onDone = {
                editor.commitDrag()
                editingLandscape = landscape
                liveEditorLandscape = null
            }
        )
    }
}

@Composable
private fun LiveAdjustButton(text: String, icon: ImageVector, onClick: () -> Unit, modifier: Modifier) {
    FilledTonalButton(onClick = onClick, modifier = modifier.heightIn(min = 52.dp)) {
        Icon(imageVector = icon, contentDescription = null, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(8.dp))
        Text(text)
    }
}

@Composable
private fun FloatingLyricsDetailColumn(
    preview: FloatingLyricsPreferences,
    isLandscape: Boolean,
    modifier: Modifier,
    content: @Composable () -> Unit
) {
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        MiuixSettingsSectionCard {
            FloatingLyricsPreview(
                preferences = preview,
                isLandscape = isLandscape,
                modifier = Modifier.padding(12.dp)
            )
        }
        content()
    }
}

/** Android 12 起系统会把可穿透的悬浮窗压到 80% 不透明度 */
internal fun FloatingLyricsPreferences.isOpacityCappedByClickThrough(
    sdkInt: Int = Build.VERSION.SDK_INT
): Boolean = !longPressDragEnabled && clickThroughEnabled && sdkInt >= Build.VERSION_CODES.S

/**
 * 实景调整的打开状态和草稿放在 ViewModel 里：平板转屏会在单栏和分栏两套组合树之间切换，
 * 页面内的状态会随旧分支一起销毁，编辑器会被关掉或丢掉刚拖好的位置
 */
internal class FloatingLyricsLiveEditSession : ViewModel() {
    val landscape = mutableStateOf<Boolean?>(null)
    val draft = FloatingLyricsDraft()
}
