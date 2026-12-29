package moe.ouom.neriplayer.data.settings.appearance

import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.settings.lyrics.DEFAULT_LYRIC_LINE_SPACING_SCALE
import moe.ouom.neriplayer.data.model.settings.playback.NowPlayingStyle
import moe.ouom.neriplayer.ksp.annotations.AutoSetting
import moe.ouom.neriplayer.ksp.annotations.AutoSettingIcon
import moe.ouom.neriplayer.ksp.annotations.SettingAccessMode
import moe.ouom.neriplayer.ksp.annotations.SettingUiType
import moe.ouom.neriplayer.ksp.annotations.SettingValueType
import moe.ouom.neriplayer.ksp.annotations.autoSetting
import moe.ouom.neriplayer.ksp.annotations.autoSettingsSection
import moe.ouom.neriplayer.ksp.annotations.autoSwitchSetting

/*
 * 显示与歌词外观
 *
 * 放封面, 播放页文案, 歌词显示和背景图这类纯显示偏好
 * 图片选择和 Slider 需要自定义 UI, 但 key, 默认值, 备份和元数据仍在这里统一登记
 */
abstract class DisplaySettingsSection protected constructor() {
    @AutoSetting(
        key = "show_cover_source_badge",
        type = SettingValueType.Boolean,
        defaultBoolean = true,
        order = 10,
        ui = SettingUiType.Switch
    )
    val showCoverSourceBadge = autoSetting(
        titleRes = CoreCommonR.string.settings_cover_source_badge,
        descriptionRes = CoreCommonR.string.settings_cover_source_badge_desc,
        icon = AutoSettingIcon.Info
    )

    @AutoSetting(order = 15)
    val alwaysUseNewTabStyle = autoSwitchSetting(
        key = "always_use_new_tab_style",
        defaultValue = true,
        titleRes = CoreCommonR.string.settings_always_use_new_tab_style,
        descriptionRes = CoreCommonR.string.settings_always_use_new_tab_style_desc,
        icon = AutoSettingIcon.Tab
    )

    @AutoSetting(order = 18)
    val miniPlayerAutoHideOnScroll = autoSwitchSetting(
        key = "mini_player_auto_hide_on_scroll",
        defaultValue = false,
        titleRes = CoreCommonR.string.settings_mini_player_auto_hide_on_scroll,
        descriptionRes = CoreCommonR.string.settings_mini_player_auto_hide_on_scroll_desc,
        icon = AutoSettingIcon.PlaylistPlay
    )

    @AutoSetting(order = 25)
    val nowPlayingSongTitleMarqueeEnabled = autoSwitchSetting(
        key = "nowplaying_song_title_marquee_enabled",
        defaultValue = true,
        titleRes = CoreCommonR.string.settings_nowplaying_song_title_marquee,
        descriptionRes = CoreCommonR.string.settings_nowplaying_song_title_marquee_desc,
        icon = AutoSettingIcon.FormatSize
    )

    @AutoSetting(
        key = "nowplaying_keep_screen_on",
        type = SettingValueType.Boolean,
        defaultBoolean = true,
        order = 30,
        ui = SettingUiType.Switch
    )
    val nowPlayingKeepScreenOn = autoSetting(
        titleRes = CoreCommonR.string.settings_nowplaying_keep_screen_on,
        descriptionRes = CoreCommonR.string.settings_nowplaying_keep_screen_on_desc,
        icon = AutoSettingIcon.Brightness4
    )

    @AutoSetting(
        key = "nowplaying_toolbar_dock_enabled",
        type = SettingValueType.Boolean,
        defaultBoolean = true,
        order = 40,
        ui = SettingUiType.Switch
    )
    val nowPlayingToolbarDockEnabled = autoSetting(
        titleRes = CoreCommonR.string.settings_nowplaying_toolbar_dock,
        descriptionRes = CoreCommonR.string.settings_nowplaying_toolbar_dock_desc,
        icon = AutoSettingIcon.Home
    )

    @AutoSetting(
        key = "nowplaying_toolbar_items",
        type = SettingValueType.String,
        defaultString = "",
        order = 41,
        ui = SettingUiType.Custom,
        access = SettingAccessMode.Wrapped
    )
    val nowPlayingToolbarItems = autoSetting(
        titleRes = CoreCommonR.string.settings_toolbar_items,
        descriptionRes = CoreCommonR.string.settings_toolbar_items_desc
    )

    // 歌词图片的样式在制作图片时调整，设置页里没有入口
    @AutoSetting(key = "lyric_card_style", type = SettingValueType.String, defaultString = "", order = 43, access = SettingAccessMode.Wrapped)
    val lyricCardStyle = autoSetting()

    @AutoSetting(
        key = "nowplaying_style",
        type = SettingValueType.String,
        defaultString = NowPlayingStyle.DEFAULT_ID,
        order = 39,
        ui = SettingUiType.Custom,
        access = SettingAccessMode.Wrapped
    )
    val nowPlayingStyle = autoSetting(
        titleRes = CoreCommonR.string.settings_nowplaying_style,
        descriptionRes = CoreCommonR.string.settings_nowplaying_style_desc
    )

    @AutoSetting(order = 42)
    val nowPlayingImmersiveMode = autoSwitchSetting(
        key = "nowplaying_immersive_mode",
        defaultValue = false,
        titleRes = CoreCommonR.string.settings_nowplaying_immersive_mode,
        descriptionRes = CoreCommonR.string.settings_nowplaying_immersive_mode_desc,
        icon = AutoSettingIcon.Layers
    )

    @AutoSetting(order = 45)
    val nowPlayingCoverLyricsEnabled = autoSwitchSetting(
        key = "nowplaying_cover_lyrics_enabled",
        defaultValue = true,
        titleRes = CoreCommonR.string.settings_nowplaying_cover_lyrics,
        descriptionRes = CoreCommonR.string.settings_nowplaying_cover_lyrics_desc,
        iconRes = CoreCommonR.drawable.ic_lyrics_24
    )

    @AutoSetting(
        key = "nowplaying_progress_show_quality_switch",
        type = SettingValueType.Boolean,
        defaultBoolean = true,
        order = 50,
        ui = SettingUiType.Switch
    )
    val nowPlayingProgressShowQualitySwitch = autoSetting(
        titleRes = CoreCommonR.string.settings_nowplaying_progress_quality_switch,
        descriptionRes = CoreCommonR.string.settings_nowplaying_progress_quality_switch_desc,
        icon = AutoSettingIcon.Tune
    )

    @AutoSetting(
        key = "nowplaying_progress_show_audio_codec",
        type = SettingValueType.Boolean,
        defaultBoolean = true,
        order = 60,
        ui = SettingUiType.Switch
    )
    val nowPlayingProgressShowAudioCodec = autoSetting(
        titleRes = CoreCommonR.string.settings_nowplaying_progress_audio_codec,
        descriptionRes = CoreCommonR.string.settings_nowplaying_progress_audio_codec_desc,
        icon = AutoSettingIcon.Audiotrack
    )

    @AutoSetting(
        key = "nowplaying_progress_show_audio_spec",
        type = SettingValueType.Boolean,
        defaultBoolean = true,
        order = 70,
        ui = SettingUiType.Switch
    )
    val nowPlayingProgressShowAudioSpec = autoSetting(
        titleRes = CoreCommonR.string.settings_nowplaying_progress_audio_spec,
        descriptionRes = CoreCommonR.string.settings_nowplaying_progress_audio_spec_desc,
        icon = AutoSettingIcon.Analytics
    )

    @AutoSetting(
        key = "lyric_font_scale",
        type = SettingValueType.Float,
        defaultFloat = 1.0f,
        order = 80,
        ui = SettingUiType.Custom,
        access = SettingAccessMode.KeyOnly
    )
    val lyricFontScale = autoSetting(
        titleRes = CoreCommonR.string.lyrics_font_size
    )

    @AutoSetting(
        key = "nowplaying_cover_lyric_font_scale",
        type = SettingValueType.Float,
        defaultFloat = 1.0f,
        order = 81,
        ui = SettingUiType.Custom,
        access = SettingAccessMode.KeyOnly
    )
    val nowPlayingCoverLyricFontScale = autoSetting(
        titleRes = CoreCommonR.string.settings_lyrics_cover_lyric_font_size,
        icon = AutoSettingIcon.FormatSize
    )

    @AutoSetting(
        key = "nowplaying_cover_translation_font_scale",
        type = SettingValueType.Float,
        defaultFloat = 1.0f,
        order = 82,
        ui = SettingUiType.Custom,
        access = SettingAccessMode.KeyOnly
    )
    val nowPlayingCoverTranslationFontScale = autoSetting(
        titleRes = CoreCommonR.string.settings_lyrics_cover_translation_font_size,
        icon = AutoSettingIcon.Translate
    )

    @AutoSetting(
        key = "lyrics_page_lyric_font_scale",
        type = SettingValueType.Float,
        defaultFloat = 1.0f,
        order = 83,
        ui = SettingUiType.Custom,
        access = SettingAccessMode.KeyOnly
    )
    val lyricsPageLyricFontScale = autoSetting(
        titleRes = CoreCommonR.string.settings_lyrics_page_lyric_font_size,
        icon = AutoSettingIcon.FormatSize
    )

    @AutoSetting(
        key = "lyrics_page_translation_font_scale",
        type = SettingValueType.Float,
        defaultFloat = 1.0f,
        order = 84,
        ui = SettingUiType.Custom,
        access = SettingAccessMode.KeyOnly
    )
    val lyricsPageTranslationFontScale = autoSetting(
        titleRes = CoreCommonR.string.settings_lyrics_page_translation_font_size,
        icon = AutoSettingIcon.Translate
    )

    @AutoSetting(
        key = "lyric_line_spacing_scale",
        type = SettingValueType.Float,
        defaultFloat = DEFAULT_LYRIC_LINE_SPACING_SCALE,
        order = 85,
        ui = SettingUiType.Custom,
        access = SettingAccessMode.KeyOnly
    )
    val lyricLineSpacingScale = autoSetting(
        titleRes = CoreCommonR.string.settings_lyrics_line_spacing,
        descriptionRes = CoreCommonR.string.settings_lyrics_line_spacing_desc,
        icon = AutoSettingIcon.FormatLineSpacing
    )

    @AutoSetting(
        key = "background_image_uri",
        type = SettingValueType.String,
        defaultString = "",
        order = 100,
        ui = SettingUiType.Custom,
        access = SettingAccessMode.KeyOnly
    )
    val backgroundImageUri = autoSetting(
        titleRes = CoreCommonR.string.background_custom
    )

    @AutoSetting(
        key = "background_image_blur",
        type = SettingValueType.Float,
        defaultFloat = 0f,
        order = 110,
        ui = SettingUiType.Custom
    )
    val backgroundImageBlur = autoSetting(
        titleRes = CoreCommonR.string.background_blur
    )

    @AutoSetting(
        key = "background_image_alpha",
        type = SettingValueType.Float,
        defaultFloat = 0.3f,
        order = 120,
        ui = SettingUiType.Custom
    )
    val backgroundImageAlpha = autoSetting(
        titleRes = CoreCommonR.string.background_opacity
    )

    @AutoSetting(
        key = "show_lyric_translation",
        type = SettingValueType.Boolean,
        defaultBoolean = true,
        order = 130,
        ui = SettingUiType.Switch
    )
    val showLyricTranslation = autoSetting(
        titleRes = CoreCommonR.string.settings_show_lyric_translation,
        descriptionRes = CoreCommonR.string.settings_show_lyric_translation_desc,
        icon = AutoSettingIcon.Public
    )

    @AutoSetting(
        key = "lyric_translation_use_phonetic",
        type = SettingValueType.Boolean,
        defaultBoolean = false,
        order = 140,
        ui = SettingUiType.Switch
    )
    val lyricTranslationUsePhonetic = autoSetting(
        titleRes = CoreCommonR.string.lyrics_translation_use_phonetic,
        descriptionRes = CoreCommonR.string.lyrics_translation_use_phonetic_desc,
        icon = AutoSettingIcon.RecordVoiceOver
    )

    @AutoSetting(
        key = "lyric_chinese_conversion_enabled",
        type = SettingValueType.Boolean,
        defaultBoolean = false,
        order = 150,
        ui = SettingUiType.Switch
    )
    val lyricChineseConversionEnabled = autoSwitchSetting(
        key = "lyric_chinese_conversion_enabled",
        defaultValue = false,
        titleRes = CoreCommonR.string.settings_lyric_chinese_conversion,
        descriptionRes = CoreCommonR.string.settings_lyric_chinese_conversion_desc,
        icon = AutoSettingIcon.Translate
    )

    protected fun displaySectionMetadata() = autoSettingsSection(
        titleRes = CoreCommonR.string.settings_display,
        descriptionRes = CoreCommonR.string.settings_display_desc,
        icon = AutoSettingIcon.Info
    )
}
