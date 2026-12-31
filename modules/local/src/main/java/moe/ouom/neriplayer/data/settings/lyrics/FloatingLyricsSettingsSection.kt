package moe.ouom.neriplayer.data.settings.lyrics

import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.settings.lyrics.FLOATING_LYRICS_ALIGNMENT_CENTER
import moe.ouom.neriplayer.data.model.settings.lyrics.FLOATING_LYRICS_RENDER_STYLE_SHADOW
import moe.ouom.neriplayer.ksp.annotations.AutoSetting
import moe.ouom.neriplayer.ksp.annotations.AutoSettingIcon
import moe.ouom.neriplayer.ksp.annotations.SettingAccessMode
import moe.ouom.neriplayer.ksp.annotations.SettingUiType
import moe.ouom.neriplayer.ksp.annotations.SettingValueType
import moe.ouom.neriplayer.ksp.annotations.autoSetting

/** 悬浮歌词配置项，由 AutoSettingsSchema.lyrics 继承；单独成文件以免主 schema 超过模块的行数上限 */
abstract class FloatingLyricsSettingsSection protected constructor() {
    @AutoSetting(
        key = "floating_lyrics_enabled",
        type = SettingValueType.Boolean,
        defaultBoolean = false,
        order = 14,
        ui = SettingUiType.Custom,
        access = SettingAccessMode.KeyOnly
    )
    val floatingLyricsEnabled = autoSetting(
        titleRes = CoreCommonR.string.settings_floating_lyrics_title,
        descriptionRes = CoreCommonR.string.settings_floating_lyrics_desc,
        icon = AutoSettingIcon.Subtitles
    )

    @AutoSetting(
        key = "floating_lyrics_hide_on_pause",
        type = SettingValueType.Boolean,
        defaultBoolean = false,
        order = 15,
        ui = SettingUiType.Custom,
        access = SettingAccessMode.KeyOnly
    )
    val floatingLyricsHideOnPause = autoSetting(
        titleRes = CoreCommonR.string.settings_floating_lyrics_hide_on_pause,
        descriptionRes = CoreCommonR.string.settings_floating_lyrics_hide_on_pause_desc,
        icon = AutoSettingIcon.Subtitles
    )

    @AutoSetting(
        key = "floating_lyrics_hide_in_app",
        type = SettingValueType.Boolean,
        defaultBoolean = false,
        order = 15,
        ui = SettingUiType.Custom,
        access = SettingAccessMode.KeyOnly
    )
    val floatingLyricsHideInApp = Unit

    @AutoSetting(
        key = "floating_lyrics_long_press_drag_enabled",
        type = SettingValueType.Boolean,
        defaultBoolean = true,
        order = 16,
        ui = SettingUiType.Custom,
        access = SettingAccessMode.KeyOnly
    )
    val floatingLyricsLongPressDragEnabled = Unit

    @AutoSetting(
        key = "floating_lyrics_click_through_enabled",
        type = SettingValueType.Boolean,
        defaultBoolean = true,
        order = 16,
        ui = SettingUiType.Custom,
        access = SettingAccessMode.KeyOnly
    )
    val floatingLyricsClickThroughEnabled = Unit

    @AutoSetting(
        key = "floating_lyrics_text_color",
        type = SettingValueType.String,
        defaultString = "FFFFFF",
        order = 16,
        ui = SettingUiType.Custom,
        access = SettingAccessMode.KeyOnly
    )
    val floatingLyricsTextColor = Unit

    @AutoSetting(
        key = "floating_lyrics_render_style",
        type = SettingValueType.String,
        defaultString = FLOATING_LYRICS_RENDER_STYLE_SHADOW,
        order = 17,
        ui = SettingUiType.Custom,
        access = SettingAccessMode.KeyOnly
    )
    val floatingLyricsRenderStyle = Unit

    @AutoSetting(
        key = "floating_lyrics_outline_color",
        type = SettingValueType.String,
        defaultString = "121212",
        order = 17,
        ui = SettingUiType.Custom,
        access = SettingAccessMode.KeyOnly
    )
    val floatingLyricsOutlineColor = Unit

    @AutoSetting(
        key = "floating_lyrics_font_size_sp",
        type = SettingValueType.Float,
        defaultFloat = 22f,
        order = 18,
        ui = SettingUiType.Custom,
        access = SettingAccessMode.KeyOnly
    )
    val floatingLyricsFontSizeSp = Unit

    @AutoSetting(
        key = "floating_lyrics_outline_width_dp",
        type = SettingValueType.Float,
        defaultFloat = 1.6f,
        order = 19,
        ui = SettingUiType.Custom,
        access = SettingAccessMode.KeyOnly
    )
    val floatingLyricsOutlineWidthDp = Unit

    @AutoSetting(
        key = "floating_lyrics_lyric_alpha",
        type = SettingValueType.Float,
        defaultFloat = 1f,
        order = 19,
        ui = SettingUiType.Custom,
        access = SettingAccessMode.KeyOnly
    )
    val floatingLyricsLyricAlpha = Unit

    @AutoSetting(
        key = "floating_lyrics_translation_outline_width_dp",
        type = SettingValueType.Float,
        defaultFloat = 1.152f,
        order = 19,
        ui = SettingUiType.Custom,
        access = SettingAccessMode.KeyOnly
    )
    val floatingLyricsTranslationOutlineWidthDp = Unit

    @AutoSetting(
        key = "floating_lyrics_translation_alpha",
        type = SettingValueType.Float,
        defaultFloat = 0.72f,
        order = 19,
        ui = SettingUiType.Custom,
        access = SettingAccessMode.KeyOnly
    )
    val floatingLyricsTranslationAlpha = Unit

    @AutoSetting(
        key = "floating_lyrics_max_width_dp",
        type = SettingValueType.Float,
        defaultFloat = 280f,
        order = 20,
        ui = SettingUiType.Custom,
        access = SettingAccessMode.KeyOnly
    )
    val floatingLyricsMaxWidthDp = Unit

    @AutoSetting(
        key = "floating_lyrics_position_x",
        type = SettingValueType.Float,
        defaultFloat = 0.1f,
        order = 21,
        ui = SettingUiType.Custom,
        access = SettingAccessMode.KeyOnly
    )
    val floatingLyricsPositionX = Unit

    @AutoSetting(
        key = "floating_lyrics_position_y",
        type = SettingValueType.Float,
        defaultFloat = 0.7f,
        order = 22,
        ui = SettingUiType.Custom,
        access = SettingAccessMode.KeyOnly
    )
    val floatingLyricsPositionY = Unit

    @AutoSetting(
        key = "floating_lyrics_landscape_position_x",
        type = SettingValueType.Float,
        defaultFloat = 0.1f,
        order = 23,
        ui = SettingUiType.Custom,
        access = SettingAccessMode.KeyOnly
    )
    val floatingLyricsLandscapePositionX = Unit

    @AutoSetting(
        key = "floating_lyrics_landscape_position_y",
        type = SettingValueType.Float,
        defaultFloat = 0.7f,
        order = 24,
        ui = SettingUiType.Custom,
        access = SettingAccessMode.KeyOnly
    )
    val floatingLyricsLandscapePositionY = Unit

    @AutoSetting(
        key = "floating_lyrics_alignment",
        type = SettingValueType.String,
        defaultString = FLOATING_LYRICS_ALIGNMENT_CENTER,
        order = 23,
        ui = SettingUiType.Custom,
        access = SettingAccessMode.KeyOnly
    )
    val floatingLyricsAlignment = Unit

    @AutoSetting(
        key = "floating_lyrics_show_translation",
        type = SettingValueType.Boolean,
        defaultBoolean = true,
        order = 24,
        ui = SettingUiType.Custom,
        access = SettingAccessMode.KeyOnly
    )
    val floatingLyricsShowTranslation = Unit

    @AutoSetting(
        key = "floating_lyrics_reveal_animation_enabled",
        type = SettingValueType.Boolean,
        defaultBoolean = true,
        order = 25,
        ui = SettingUiType.Custom,
        access = SettingAccessMode.KeyOnly
    )
    val floatingLyricsRevealAnimationEnabled = Unit

    @AutoSetting(
        key = "floating_lyrics_sentence_count",
        type = SettingValueType.Int,
        defaultInt = 1,
        order = 25,
        ui = SettingUiType.Custom,
        access = SettingAccessMode.KeyOnly
    )
    val floatingLyricsSentenceCount = Unit

    @AutoSetting(
        key = "floating_lyrics_long_line_mode",
        type = SettingValueType.String,
        defaultString = "scroll",
        order = 25,
        ui = SettingUiType.Custom,
        access = SettingAccessMode.KeyOnly
    )
    val floatingLyricsLongLineMode = Unit

    @AutoSetting(
        key = "floating_lyrics_landscape_max_width_dp",
        type = SettingValueType.Float,
        defaultFloat = 280f,
        order = 25,
        ui = SettingUiType.Custom,
        access = SettingAccessMode.KeyOnly
    )
    val floatingLyricsLandscapeMaxWidthDp = Unit

    @AutoSetting(
        key = "floating_lyrics_side_island_enabled",
        type = SettingValueType.Boolean,
        defaultBoolean = false,
        order = 26,
        ui = SettingUiType.Custom,
        access = SettingAccessMode.KeyOnly
    )
    val floatingLyricsSideIslandEnabled = Unit

    @AutoSetting(
        key = "floating_lyrics_side_island_on_right_edge",
        type = SettingValueType.Boolean,
        defaultBoolean = true,
        order = 26,
        ui = SettingUiType.Custom,
        access = SettingAccessMode.KeyOnly
    )
    val floatingLyricsSideIslandOnRightEdge = Unit

    @AutoSetting(
        key = "floating_lyrics_side_island_position_y",
        type = SettingValueType.Float,
        defaultFloat = 0.22f,
        order = 26,
        ui = SettingUiType.Custom,
        access = SettingAccessMode.KeyOnly
    )
    val floatingLyricsSideIslandPositionY = Unit

    @AutoSetting(
        key = "floating_lyrics_side_island_collapsed",
        type = SettingValueType.Boolean,
        defaultBoolean = false,
        order = 26,
        ui = SettingUiType.Custom,
        access = SettingAccessMode.KeyOnly
    )
    val floatingLyricsSideIslandCollapsed = Unit
}
