package moe.ouom.neriplayer.data.settings

import moe.ouom.neriplayer.data.settings.appearance.AdvancedBlurQualityPreference
import moe.ouom.neriplayer.data.settings.appearance.DEFAULT_ADVANCED_BLUR_QUALITY
import moe.ouom.neriplayer.data.settings.appearance.DEFAULT_ENHANCED_ADVANCED_BLUR_RADIUS_DP
import moe.ouom.neriplayer.data.settings.appearance.EnhancedAdvancedBlurPreference
import moe.ouom.neriplayer.data.settings.appearance.ThemeDefaults
import moe.ouom.neriplayer.data.settings.appearance.UiDensityScalePreference
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.data.settings.download.DEFAULT_DOWNLOAD_BILI_AUDIO_QUALITY
import moe.ouom.neriplayer.data.settings.download.DEFAULT_DOWNLOAD_NETEASE_AUDIO_QUALITY
import moe.ouom.neriplayer.data.settings.download.DEFAULT_DOWNLOAD_YOUTUBE_AUDIO_QUALITY
import moe.ouom.neriplayer.data.model.bilibili.subtitle.BILI_SUBTITLE_LANGUAGE_AUTO
import moe.ouom.neriplayer.data.model.settings.lyrics.DEFAULT_AMLL_TTML_LYRIC_OFFSET_MS
import moe.ouom.neriplayer.data.model.settings.lyrics.DEFAULT_BILI_CC_SUBTITLE_LYRIC_OFFSET_MS
import moe.ouom.neriplayer.data.model.settings.lyrics.DEFAULT_CLOUD_MUSIC_LYRIC_OFFSET_MS
import moe.ouom.neriplayer.data.model.settings.lyrics.DEFAULT_KUGOU_LYRIC_OFFSET_MS
import moe.ouom.neriplayer.data.model.settings.lyrics.DEFAULT_LRCLIB_LYRIC_OFFSET_MS
import moe.ouom.neriplayer.data.model.settings.lyrics.DEFAULT_LYRIC_LINE_SPACING_SCALE
import moe.ouom.neriplayer.data.model.settings.lyrics.DEFAULT_LYRIC_SOURCE
import moe.ouom.neriplayer.data.model.settings.lyrics.DEFAULT_QQ_MUSIC_LYRIC_OFFSET_MS
import moe.ouom.neriplayer.data.settings.lyrics.FloatingLyricsSettingsSection
import moe.ouom.neriplayer.data.settings.lyrics.LyricSourcePreferencePolicy
import moe.ouom.neriplayer.data.model.settings.playback.DEFAULT_MOBILE_DATA_BILI_AUDIO_QUALITY
import moe.ouom.neriplayer.data.model.settings.playback.DEFAULT_MOBILE_DATA_NETEASE_AUDIO_QUALITY
import moe.ouom.neriplayer.data.model.settings.playback.DEFAULT_MOBILE_DATA_YOUTUBE_AUDIO_QUALITY
import moe.ouom.neriplayer.data.model.settings.playback.NowPlayingStyle
import moe.ouom.neriplayer.data.settings.playback.DEFAULT_PLAYBACK_SERVICE_IDLE_SHUTDOWN_MINUTES
import moe.ouom.neriplayer.data.settings.playback.PlaybackServiceIdleShutdownPreference
import moe.ouom.neriplayer.data.settings.playback.PlaybackSettingsSection
import moe.ouom.neriplayer.data.settings.update.AppUpdateSettingsSection
import moe.ouom.neriplayer.data.settings.storage.StorageSettingsSection
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.settings.download.DEFAULT_DOWNLOAD_PARALLELISM
import moe.ouom.neriplayer.ksp.annotations.AutoSetting
import moe.ouom.neriplayer.ksp.annotations.AutoSettingIcon
import moe.ouom.neriplayer.ksp.annotations.AutoSettingsCatalog
import moe.ouom.neriplayer.ksp.annotations.AutoSettingsSection
import moe.ouom.neriplayer.ksp.annotations.SettingAccessMode
import moe.ouom.neriplayer.ksp.annotations.SettingUiType
import moe.ouom.neriplayer.ksp.annotations.SettingValueType
import moe.ouom.neriplayer.ksp.annotations.autoFloatSetting
import moe.ouom.neriplayer.ksp.annotations.autoIntSetting
import moe.ouom.neriplayer.ksp.annotations.autoSetting
import moe.ouom.neriplayer.ksp.annotations.autoSettingsSection
import moe.ouom.neriplayer.ksp.annotations.autoStringSetting
import moe.ouom.neriplayer.ksp.annotations.autoSwitchSetting

/*
 * 设置项统一登记表
 *
 * 新增 DataStore 设置时优先只改这里, KSP 会自动生成 SettingsKeys, 备份白名单
 * AutoSettingsRepository, section 常量, section scope 和可复用元数据
 *
 * 放置规则:
 * - 能被通用开关直接保存的 Boolean, 用 ui = Switch 和默认 access
 * - 有弹窗, Slider, 平台可用性判断, 多个设置互斥或额外持久化副作用的, 用 ui = Custom
 * - 启动快照, 主题快照, 播放快照, 路径权限这类不能绕过业务 setter 的, 用 access = KeyOnly
 * - 存的是文字但业务用自己的类型, 或写入时还要做别的事的, 用 access = Wrapped, 再到 SettingsRepository 里包一层
 * - 其余的读写函数会直接出现在 SettingsRepository 上, 不用再写转发
 * - 分类用嵌套 object 表达, 调用侧优先用 AutoSettingsScopes.display 这种 scope, 不要再手写 "display"
 * - 需要在旧代码保持原常量名的, 用 constantName 固定生成名
 * - Material 图标用 icon, 已有 drawable 资源用 iconRes
 * - 简单开关可用 @AutoSetting(order = x) + autoSwitchSetting(...), 业务侧可直接
 *   用 SettingsRepository.settingFlow/setSetting 读取这个源代码对象
 */
@AutoSettingsCatalog
object AutoSettingsSchema {
    /*
     * 基础行为
     *
     * 放和整 App 行为相关, 但不属于某个播放/下载子系统的设置
     * 主题即时切换, 首次启动状态和国际化检测有额外副作用, 不能让通用 setter 绕过
     */
    @AutoSettingsSection(
        order = 10
    )
    object general : TvSettingsSection() {
        val metadata = autoSettingsSection(
            titleRes = CoreCommonR.string.settings_general,
            descriptionRes = CoreCommonR.string.settings_general_desc,
            icon = AutoSettingIcon.Settings
        )

        @AutoSetting(
            key = "force_dark",
            type = SettingValueType.Boolean,
            defaultBoolean = false,
            order = 20,
            access = SettingAccessMode.KeyOnly
        )
        val forceDark = Unit

        @AutoSetting(
            key = "follow_system_dark",
            type = SettingValueType.Boolean,
            defaultBoolean = true,
            order = 30,
            access = SettingAccessMode.KeyOnly
        )
        val followSystemDark = Unit

        @AutoSetting(
            order = 40
        )
        val hapticFeedbackEnabled = autoSwitchSetting(
            key = "haptic_feedback_enabled",
            defaultValue = true,
            titleRes = CoreCommonR.string.settings_haptic,
            descriptionRes = CoreCommonR.string.settings_haptic_desc,
            icon = AutoSettingIcon.AdsClick
        )

        @AutoSetting(order = 41)
        val localLibraryAutoRefreshEnabled = autoSwitchSetting(
            key = "local_library_auto_refresh_enabled",
            defaultValue = true,
            titleRes = CoreCommonR.string.settings_local_library_auto_refresh,
            descriptionRes = CoreCommonR.string.settings_local_library_auto_refresh_desc,
            icon = AutoSettingIcon.LibraryMusic
        )

        @AutoSetting(order = 42)
        val exploreSearchHistoryEnabled = autoSwitchSetting(
            key = "explore_search_history_enabled",
            defaultValue = true,
            titleRes = CoreCommonR.string.settings_explore_search_history,
            descriptionRes = CoreCommonR.string.settings_explore_search_history_desc,
            icon = AutoSettingIcon.Keyboard
        )

        @AutoSetting(order = 43)
        val usbDeviceAttachHandlingEnabled = autoSwitchSetting(
            key = "usb_device_attach_handling_enabled",
            defaultValue = true,
            titleRes = CoreCommonR.string.settings_usb_device_attach_handling,
            descriptionRes = CoreCommonR.string.settings_usb_device_attach_handling_desc,
            icon = AutoSettingIcon.Usb
        )

        @AutoSetting(
            key = "ui_density_scale",
            type = SettingValueType.Float,
            defaultFloat = 1.0f,
            order = 44,
            ui = SettingUiType.Custom,
            normalizer = UiDensityScalePreference::class
        )
        val uiDensityScale = autoSetting(
            titleRes = CoreCommonR.string.settings_ui_scale_dpi,
            icon = AutoSettingIcon.ZoomInMap
        )

        @AutoSetting(
            key = "playback_service_idle_shutdown_minutes",
            type = SettingValueType.Int,
            defaultInt = DEFAULT_PLAYBACK_SERVICE_IDLE_SHUTDOWN_MINUTES,
            order = 45,
            ui = SettingUiType.Custom,
            normalizer = PlaybackServiceIdleShutdownPreference::class
        )
        val playbackServiceIdleShutdownMinutes = autoIntSetting(
            key = "playback_service_idle_shutdown_minutes",
            defaultValue = DEFAULT_PLAYBACK_SERVICE_IDLE_SHUTDOWN_MINUTES,
            titleRes = CoreCommonR.string.settings_playback_idle_shutdown,
            descriptionRes = CoreCommonR.string.settings_playback_idle_shutdown_desc,
            icon = AutoSettingIcon.Bolt
        )

        @AutoSetting(order = 46)
        val preferHighRefreshRate = autoSwitchSetting(
            key = "prefer_high_refresh_rate",
            defaultValue = true,
            titleRes = CoreCommonR.string.settings_prefer_high_refresh_rate,
            descriptionRes = CoreCommonR.string.settings_prefer_high_refresh_rate_desc,
            icon = AutoSettingIcon.AutoAwesome
        )

        // 部分车机上报的是普通平板配置，不能从其他设备的备份继承隐藏偏好
        @AutoSetting(order = 47, exportable = false)
        val hideTabletNavigationBar = autoSwitchSetting(
            key = "hide_tablet_navigation_bar",
            defaultValue = false,
            titleRes = CoreCommonR.string.settings_hide_tablet_navigation_bar,
            descriptionRes = CoreCommonR.string.settings_hide_tablet_navigation_bar_desc,
            icon = AutoSettingIcon.Home
        )

        @AutoSetting(order = 48)
        val localOnlyMode = autoSwitchSetting(
            key = "local_only_mode",
            defaultValue = false,
            titleRes = CoreCommonR.string.settings_local_only_mode,
            descriptionRes = CoreCommonR.string.settings_local_only_mode_desc,
            icon = AutoSettingIcon.Audiotrack
        )

        @AutoSetting(
            key = "dev_mode_enabled",
            type = SettingValueType.Boolean,
            defaultBoolean = false,
            constantName = "KEY_DEV_MODE",
            order = 50,
            ui = SettingUiType.Custom
        )
        val devModeEnabled = Unit

        @AutoSetting(
            order = 60
        )
        val alwaysRecordLogsEnabled = autoSwitchSetting(
            key = "always_record_logs_enabled",
            defaultValue = false,
            titleRes = CoreCommonR.string.settings_always_record_logs,
            descriptionRes = CoreCommonR.string.settings_always_record_logs_desc,
            icon = AutoSettingIcon.Storage
        )

        @AutoSetting(
            key = "disclaimer_accepted_v2",
            type = SettingValueType.Boolean,
            defaultBoolean = false,
            order = 70,
            access = SettingAccessMode.KeyOnly
        )
        val disclaimerAcceptedV2 = Unit

        @AutoSetting(
            key = "startup_onboarding_completed",
            type = SettingValueType.Boolean,
            defaultBoolean = false,
            order = 80,
            access = SettingAccessMode.KeyOnly
        )
        val startupOnboardingCompleted = Unit

        @AutoSetting(
            key = "internationalization_enabled",
            type = SettingValueType.Boolean,
            defaultBoolean = false,
            order = 90,
            access = SettingAccessMode.KeyOnly
        )
        val internationalizationEnabled = autoSetting(
            titleRes = CoreCommonR.string.settings_content_region,
            descriptionRes = CoreCommonR.string.settings_content_region_desc,
            iconRes = CoreCommonR.drawable.ic_i18n
        )

        @AutoSetting(
            key = "content_region_detection_ready",
            type = SettingValueType.Boolean,
            defaultBoolean = false,
            order = 91,
            access = SettingAccessMode.KeyOnly
        )
        val contentRegionDetectionReady = Unit

        @AutoSetting(
            order = 100
        )
        val youtubeEnabled = autoSwitchSetting(
            key = "youtube_enabled",
            defaultValue = true,
            titleRes = CoreCommonR.string.settings_youtube_enabled,
            descriptionRes = CoreCommonR.string.settings_youtube_enabled_desc,
            iconRes = CoreCommonR.drawable.ic_youtube
        )

        @AutoSetting(key = "youtube_content_language", type = SettingValueType.String, order = 101, access = SettingAccessMode.KeyOnly)
        val youtubeContentLanguage = Unit

        @AutoSetting(key = "youtube_content_country", type = SettingValueType.String, order = 102, access = SettingAccessMode.KeyOnly)
        val youtubeContentCountry = Unit

        @AutoSetting(key = "youtube_playlist_suggestion_source", type = SettingValueType.String, defaultString = "Both", order = 103, access = SettingAccessMode.KeyOnly)
        val youtubePlaylistSuggestionSource = Unit

        @AutoSetting(key = "youtube_hide_explicit", order = 104, access = SettingAccessMode.KeyOnly)
        val youtubeHideExplicit = Unit

        @AutoSetting(key = "youtube_hide_music_videos", order = 105, access = SettingAccessMode.KeyOnly)
        val youtubeHideMusicVideos = Unit

        @AutoSetting(order = 110)
        val biliSkipSegmentPromptEnabled = autoSwitchSetting(
            key = "bili_skip_segment_prompt_enabled",
            defaultValue = false,
            titleRes = CoreCommonR.string.settings_bili_skip_segment_prompt,
            descriptionRes = CoreCommonR.string.settings_bili_skip_segment_prompt_desc,
            icon = AutoSettingIcon.Info
        )

    }

    /*
     * 主题取色
     *
     * 只放主题色和调色盘这类纯视觉主题数据
     * 当前主题写入还会更新启动快照或触发页面动画, 因此先保留 KeyOnly
     */
    @AutoSettingsSection(
        order = 20
    )
    object theme {
        val metadata = autoSettingsSection(
            titleRes = CoreCommonR.string.settings_theme,
            descriptionRes = CoreCommonR.string.settings_theme_desc,
            icon = AutoSettingIcon.Palette
        )

        @AutoSetting(
            key = "dynamic_color",
            type = SettingValueType.Boolean,
            defaultBoolean = true,
            order = 5,
            ui = SettingUiType.Switch,
            access = SettingAccessMode.KeyOnly
        )
        val dynamicColor = autoSetting(
            titleRes = CoreCommonR.string.settings_dynamic_color,
            descriptionRes = CoreCommonR.string.settings_dynamic_color_desc,
            icon = AutoSettingIcon.Colorize
        )

        @AutoSetting(
            key = "theme_seed_color",
            type = SettingValueType.String,
            defaultString = ThemeDefaults.DEFAULT_SEED_COLOR_HEX,
            order = 10,
            access = SettingAccessMode.KeyOnly
        )
        val themeSeedColor = Unit

        @AutoSetting(
            key = "theme_color_palette_v2",
            type = SettingValueType.String,
            defaultString = "",
            constantName = "THEME_COLOR_PALETTE",
            order = 20,
            access = SettingAccessMode.KeyOnly
        )
        val themeColorPalette = Unit

        @AutoSetting(
            key = "theme_palette_style",
            type = SettingValueType.String,
            defaultString = ThemeDefaults.DEFAULT_PALETTE_STYLE,
            constantName = "THEME_PALETTE_STYLE",
            order = 30,
            access = SettingAccessMode.KeyOnly
        )
        val themePaletteStyle = Unit

        @AutoSetting(
            key = "theme_color_spec",
            type = SettingValueType.String,
            defaultString = ThemeDefaults.DEFAULT_COLOR_SPEC,
            constantName = "THEME_COLOR_SPEC",
            order = 40,
            access = SettingAccessMode.KeyOnly
        )
        val themeColorSpec = Unit

        @AutoSetting(
            key = "ui_style",
            type = SettingValueType.String,
            defaultString = UiStyle.DEFAULT_STORAGE_VALUE,
            constantName = "UI_STYLE",
            order = 1,
            ui = SettingUiType.Custom,
            access = SettingAccessMode.KeyOnly
        )
        val uiStyle = autoSetting(
            titleRes = CoreCommonR.string.settings_ui_style,
            descriptionRes = CoreCommonR.string.settings_ui_style_desc,
            icon = AutoSettingIcon.Palette
        )
    }

    /*
     * 音质偏好
     *
     * 放各平台默认音质选择, UI 通常是选项弹窗, 不是简单开关
     * 写入后还要同步播放启动快照, 所以这里统一标记为 Custom + KeyOnly
     */
    @AutoSettingsSection(
        order = 30
    )
    object audioQuality {
        val metadata = autoSettingsSection(
            titleRes = CoreCommonR.string.settings_audio_quality,
            descriptionRes = CoreCommonR.string.settings_audio_quality_expand,
            icon = AutoSettingIcon.Audiotrack
        )

        @AutoSetting(
            key = "audio_quality",
            type = SettingValueType.String,
            defaultString = "exhigh",
            order = 10,
            ui = SettingUiType.Custom,
            access = SettingAccessMode.KeyOnly
        )
        val audioQuality = autoSetting(
            titleRes = CoreCommonR.string.quality_netease_default,
            iconRes = CoreCommonR.drawable.ic_netease_cloud_music
        )

        @AutoSetting(
            key = "youtube_audio_quality",
            type = SettingValueType.String,
            defaultString = "high",
            order = 20,
            ui = SettingUiType.Custom,
            access = SettingAccessMode.KeyOnly
        )
        val youtubeAudioQuality = autoSetting(
            titleRes = CoreCommonR.string.quality_youtube_default,
            iconRes = CoreCommonR.drawable.ic_youtube
        )

        @AutoSetting(
            key = "bili_audio_quality",
            type = SettingValueType.String,
            defaultString = "high",
            order = 30,
            ui = SettingUiType.Custom,
            access = SettingAccessMode.KeyOnly
        )
        val biliAudioQuality = autoSetting(
            titleRes = CoreCommonR.string.quality_bili_default,
            iconRes = CoreCommonR.drawable.ic_bilibili
        )

        @AutoSetting(
            key = "mobile_data_follow_default_audio_quality",
            type = SettingValueType.Boolean,
            defaultBoolean = true,
            order = 40,
            ui = SettingUiType.Custom,
            access = SettingAccessMode.KeyOnly
        )
        val mobileDataFollowDefaultAudioQuality = autoSetting(
            titleRes = CoreCommonR.string.settings_mobile_data_follow_default_audio_quality,
            descriptionRes = CoreCommonR.string.settings_mobile_data_follow_default_audio_quality_desc,
            icon = AutoSettingIcon.Analytics
        )

        @AutoSetting(
            key = "mobile_data_netease_audio_quality",
            type = SettingValueType.String,
            defaultString = DEFAULT_MOBILE_DATA_NETEASE_AUDIO_QUALITY,
            order = 50,
            ui = SettingUiType.Custom,
            access = SettingAccessMode.KeyOnly
        )
        val mobileDataNeteaseAudioQuality = autoSetting(
            titleRes = CoreCommonR.string.settings_mobile_data_netease_audio_quality,
            iconRes = CoreCommonR.drawable.ic_netease_cloud_music
        )

        @AutoSetting(
            key = "mobile_data_youtube_audio_quality",
            type = SettingValueType.String,
            defaultString = DEFAULT_MOBILE_DATA_YOUTUBE_AUDIO_QUALITY,
            order = 60,
            ui = SettingUiType.Custom,
            access = SettingAccessMode.KeyOnly
        )
        val mobileDataYouTubeAudioQuality = autoSetting(
            titleRes = CoreCommonR.string.settings_mobile_data_youtube_audio_quality,
            iconRes = CoreCommonR.drawable.ic_youtube
        )

        @AutoSetting(
            key = "mobile_data_bili_audio_quality",
            type = SettingValueType.String,
            defaultString = DEFAULT_MOBILE_DATA_BILI_AUDIO_QUALITY,
            order = 70,
            ui = SettingUiType.Custom,
            access = SettingAccessMode.KeyOnly
        )
        val mobileDataBiliAudioQuality = autoSetting(
            titleRes = CoreCommonR.string.settings_mobile_data_bili_audio_quality,
            iconRes = CoreCommonR.drawable.ic_bilibili
        )

        @AutoSetting(
            key = "mobile_data_downgrade_quality",
            type = SettingValueType.String,
            defaultString = "low",
            order = 80,
            ui = SettingUiType.Custom,
            access = SettingAccessMode.KeyOnly
        )
        val mobileDataDowngradeQuality = autoSetting(
            titleRes = CoreCommonR.string.settings_mobile_data_downgrade_quality,
            descriptionRes = CoreCommonR.string.settings_mobile_data_downgrade_quality_desc,
            icon = AutoSettingIcon.Analytics
        )
    }

    /*
     * 个性化入口
     *
     * 放首页入口, 首页卡片, 输入体验这类不直接影响播放器内核的偏好
     * 复杂首页卡片会根据国际化状态换文案, 保留手写 UI 但元数据仍由这里生成
     */
    @AutoSettingsSection(
        order = 40
    )
    object personalization {
        val metadata = autoSettingsSection(
            titleRes = CoreCommonR.string.settings_personalization,
            descriptionRes = CoreCommonR.string.settings_personalization_expand,
            icon = AutoSettingIcon.Tune
        )

        @AutoSetting(
            key = "default_start_destination",
            type = SettingValueType.String,
            defaultString = "home",
            order = 10,
            ui = SettingUiType.Custom
        )
        val defaultStartDestination = autoSetting(
            titleRes = CoreCommonR.string.settings_default_start_screen,
            descriptionRes = CoreCommonR.string.settings_default_start_screen_desc
        )

        @AutoSetting(
            key = "auto_show_keyboard",
            type = SettingValueType.Boolean,
            defaultBoolean = false,
            order = 20,
            ui = SettingUiType.Switch
        )
        val autoShowKeyboard = autoSetting(
            titleRes = CoreCommonR.string.settings_auto_show_keyboard,
            descriptionRes = CoreCommonR.string.settings_auto_show_keyboard_desc,
            icon = AutoSettingIcon.Keyboard
        )

        @AutoSetting(
            key = "home_card_continue",
            type = SettingValueType.Boolean,
            defaultBoolean = true,
            order = 30,
            ui = SettingUiType.Custom
        )
        val homeCardContinue = autoSetting(
            titleRes = CoreCommonR.string.player_continue
        )

        @AutoSetting(
            key = "home_card_trending",
            type = SettingValueType.Boolean,
            defaultBoolean = true,
            order = 40,
            ui = SettingUiType.Custom
        )
        val homeCardTrending = autoSetting(
            titleRes = CoreCommonR.string.settings_home_card_netease_trending
        )

        @AutoSetting(
            key = "home_card_radar",
            type = SettingValueType.Boolean,
            defaultBoolean = true,
            order = 50,
            ui = SettingUiType.Custom
        )
        val homeCardRadar = autoSetting(
            titleRes = CoreCommonR.string.settings_home_card_netease_radar
        )

        @AutoSetting(
            key = "home_card_recommended",
            type = SettingValueType.Boolean,
            defaultBoolean = true,
            order = 60,
            ui = SettingUiType.Custom
        )
        val homeCardRecommended = autoSetting(
            titleRes = CoreCommonR.string.settings_home_card_netease_recommended
        )

        @AutoSetting(
            key = "home_card_podcast",
            type = SettingValueType.Boolean,
            defaultBoolean = true,
            order = 65,
            ui = SettingUiType.Custom
        )
        val homeCardPodcast = autoSetting(
            titleRes = CoreCommonR.string.podcast_tab
        )

        @AutoSetting(
            key = "home_card_bilibili",
            type = SettingValueType.Boolean,
            defaultBoolean = true,
            order = 70,
            ui = SettingUiType.Custom
        )
        val homeCardBilibili = autoSetting(
            titleRes = CoreCommonR.string.settings_home_card_bilibili
        )

        @AutoSetting(
            key = "home_major_order",
            type = SettingValueType.String,
            defaultString = "continue,radar,trending,podcast,recommended,bilibili",
            order = 71,
            ui = SettingUiType.Custom,
            access = SettingAccessMode.Wrapped
        )
        val homeMajorOrder = autoSetting(
            titleRes = CoreCommonR.string.settings_home_major_order,
            descriptionRes = CoreCommonR.string.settings_home_major_order_desc
        )

        @AutoSetting(
            key = "home_trending_order",
            type = SettingValueType.String,
            defaultString = "top_soaring,personalized_new_songs,top_hot,top_new",
            order = 72,
            ui = SettingUiType.Custom,
            access = SettingAccessMode.Wrapped
        )
        val homeTrendingOrder = autoSetting(
            titleRes = CoreCommonR.string.settings_home_trending_order,
            descriptionRes = CoreCommonR.string.settings_home_trending_order_desc
        )

        @AutoSetting(
            key = "home_trending_hidden",
            type = SettingValueType.String,
            defaultString = "",
            order = 73,
            ui = SettingUiType.Custom,
            access = SettingAccessMode.Wrapped
        )
        val homeTrendingHidden = autoSetting(
            titleRes = CoreCommonR.string.settings_home_trending_visible
        )

        @AutoSetting(
            key = "home_radar_order",
            type = SettingValueType.String,
            defaultString = "daily_recommend,private_fm,personal_radar,radar_playlists",
            order = 74,
            ui = SettingUiType.Custom,
            access = SettingAccessMode.Wrapped
        )
        val homeRadarOrder = autoSetting(
            titleRes = CoreCommonR.string.settings_home_radar_order,
            descriptionRes = CoreCommonR.string.settings_home_radar_order_desc
        )

        @AutoSetting(
            key = "home_radar_hidden",
            type = SettingValueType.String,
            defaultString = "",
            order = 75,
            ui = SettingUiType.Custom,
            access = SettingAccessMode.Wrapped
        )
        val homeRadarHidden = autoSetting(
            titleRes = CoreCommonR.string.settings_home_radar_visible
        )

        @AutoSetting(
            key = "home_recommended_order",
            type = SettingValueType.String,
            defaultString = "personalized,daily_resource,high_quality,hot_playlists,acg_playlists",
            order = 76,
            ui = SettingUiType.Custom,
            access = SettingAccessMode.Wrapped
        )
        val homeRecommendedOrder = autoSetting(
            titleRes = CoreCommonR.string.settings_home_recommended_order,
            descriptionRes = CoreCommonR.string.settings_home_recommended_order_desc
        )

        @AutoSetting(
            key = "home_recommended_hidden",
            type = SettingValueType.String,
            defaultString = "",
            order = 77,
            ui = SettingUiType.Custom,
            access = SettingAccessMode.Wrapped
        )
        val homeRecommendedHidden = autoSetting(
            titleRes = CoreCommonR.string.settings_home_recommended_visible
        )

        @AutoSetting(
            key = "home_podcast_order",
            type = SettingValueType.String,
            defaultString = "podcast_categories,podcast_recommended,podcast_hot",
            order = 82,
            ui = SettingUiType.Custom,
            access = SettingAccessMode.Wrapped
        )
        val homePodcastOrder = autoSetting(
            titleRes = CoreCommonR.string.settings_home_podcast_order,
            descriptionRes = CoreCommonR.string.settings_home_podcast_order_desc
        )

        @AutoSetting(
            key = "home_podcast_hidden",
            type = SettingValueType.String,
            defaultString = "",
            order = 83,
            ui = SettingUiType.Custom,
            access = SettingAccessMode.Wrapped
        )
        val homePodcastHidden = autoSetting(
            titleRes = CoreCommonR.string.settings_home_podcast_visible
        )

        @AutoSetting(
            key = "international_home_order",
            type = SettingValueType.String,
            order = 78,
            access = SettingAccessMode.KeyOnly
        )
        val internationalHomeOrder = autoSetting(titleRes = CoreCommonR.string.settings_home_major_order)

        @AutoSetting(
            key = "international_home_hidden",
            type = SettingValueType.String,
            order = 79,
            access = SettingAccessMode.KeyOnly
        )
        val internationalHomeHidden = autoSetting(titleRes = CoreCommonR.string.settings_personalization_home_section)

        @AutoSetting(
            key = "international_home_feed_hidden",
            type = SettingValueType.String,
            order = 80,
            access = SettingAccessMode.KeyOnly
        )
        val internationalHomeFeedHidden = autoSetting(titleRes = CoreCommonR.string.international_home_feed)

        // 空串表示跟随默认顺序，默认顺序随国际化开关变化，不能写死在这里
        @AutoSetting(
            key = "library_tab_order",
            type = SettingValueType.String,
            defaultString = "",
            order = 81,
            ui = SettingUiType.Custom,
            access = SettingAccessMode.Wrapped
        )
        val libraryTabOrder = autoSetting(
            titleRes = CoreCommonR.string.settings_library_tab_order,
            descriptionRes = CoreCommonR.string.settings_library_tab_order_desc
        )

        @AutoSetting(
            key = "explore_source_order",
            type = SettingValueType.String,
            defaultString = "",
            order = 82,
            ui = SettingUiType.Custom,
            access = SettingAccessMode.Wrapped
        )
        val exploreSourceOrder = autoSetting(
            titleRes = CoreCommonR.string.settings_explore_source_order,
            descriptionRes = CoreCommonR.string.settings_explore_source_order_desc
        )

        // 在探索页或媒体库里长按模组音源拖动，没有单独的设置项
        @AutoSetting(
            key = "mod_source_order",
            type = SettingValueType.String,
            defaultString = "",
            order = 83,
            ui = SettingUiType.None,
            access = SettingAccessMode.Wrapped
        )
        val modSourceOrder = autoSetting(titleRes = CoreCommonR.string.mod_source)

        // 开关在首页设置里，和内置的分区排在一起
        @AutoSetting(
            key = "mod_home_hidden",
            type = SettingValueType.String,
            defaultString = "",
            order = 84,
            ui = SettingUiType.None,
            access = SettingAccessMode.Wrapped
        )
        val modHomeHidden = autoSetting(titleRes = CoreCommonR.string.mod_source)
    }

    /*
     * 显示与歌词外观
     *
     * 放封面, 播放页文案, 歌词显示和背景图这类纯显示偏好
     * 图片选择和 Slider 需要自定义 UI, 但 key, 默认值, 备份和元数据仍在这里统一登记
     */
    @AutoSettingsSection(
        order = 50
    )
    object display {
        val metadata = autoSettingsSection(
            titleRes = CoreCommonR.string.settings_display,
            descriptionRes = CoreCommonR.string.settings_display_desc,
            icon = AutoSettingIcon.Info
        )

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
    }

    /*
     * 动效与歌词运动
     *
     * 放播放页动效, 歌词动效和模糊强度
     * 很多开关受 Android 版本或互斥关系影响, 所以复杂项只生成元数据, 不走通用开关
     */
    @AutoSettingsSection(
        order = 60
    )
    object motion {
        val metadata = autoSettingsSection(
            titleRes = CoreCommonR.string.settings_motion,
            descriptionRes = CoreCommonR.string.settings_motion_expand,
            icon = AutoSettingIcon.Bolt
        )

        @AutoSetting(
            key = "advanced_lyrics_enabled",
            type = SettingValueType.Boolean,
            defaultBoolean = true,
            order = 10,
            ui = SettingUiType.Switch
        )
        val advancedLyricsEnabled = autoSetting(
            titleRes = CoreCommonR.string.settings_advanced_lyrics,
            descriptionRes = CoreCommonR.string.settings_advanced_lyrics_desc,
            iconRes = CoreCommonR.drawable.ic_lyrics
        )

        @AutoSetting(
            key = "coherent_feedback_enabled",
            type = SettingValueType.Boolean,
            defaultBoolean = false,
            order = 15
        )
        val coherentFeedbackEnabled = autoSwitchSetting(
            key = "coherent_feedback_enabled",
            defaultValue = false,
            titleRes = CoreCommonR.string.settings_coherent_feedback,
            descriptionRes = CoreCommonR.string.settings_coherent_feedback_desc,
            icon = AutoSettingIcon.AdsClick
        )

        @AutoSetting(order = 17)
        val predictiveBackPreviewEnabled = autoSwitchSetting(
            key = "predictive_back_preview_enabled",
            defaultValue = false,
            titleRes = CoreCommonR.string.settings_predictive_back_preview,
            descriptionRes = CoreCommonR.string.settings_predictive_back_preview_desc,
            icon = AutoSettingIcon.ZoomInMap
        )

        @AutoSetting(
            key = "liquid_glass_enabled",
            type = SettingValueType.Boolean,
            defaultBoolean = true,
            order = 22,
            ui = SettingUiType.Custom
        )
        val liquidGlassEnabled = autoSetting(
            titleRes = CoreCommonR.string.settings_liquid_glass,
            descriptionRes = CoreCommonR.string.settings_liquid_glass_desc,
            icon = AutoSettingIcon.Brightness4
        )

        @AutoSetting(
            key = "enhanced_visual_effects_enabled",
            type = SettingValueType.Boolean,
            defaultBoolean = true,
            order = 18,
            ui = SettingUiType.Custom
        )
        val enhancedVisualEffectsEnabled = autoSetting(
            titleRes = CoreCommonR.string.settings_enhanced_visual_effects,
            descriptionRes = CoreCommonR.string.settings_enhanced_visual_effects_desc,
            icon = AutoSettingIcon.AutoAwesome
        )

        @AutoSetting(
            key = "advanced_blur_enabled",
            type = SettingValueType.Boolean,
            defaultBoolean = true,
            order = 20,
            ui = SettingUiType.Custom
        )
        val advancedBlurEnabled = autoSetting(
            titleRes = CoreCommonR.string.settings_advanced_blur,
            descriptionRes = CoreCommonR.string.settings_advanced_blur_desc,
            icon = AutoSettingIcon.BlurOn
        )

        @AutoSetting(
            key = "enhanced_advanced_blur_enabled",
            type = SettingValueType.Boolean,
            defaultBoolean = false,
            order = 25,
            ui = SettingUiType.Custom
        )
        val enhancedAdvancedBlurEnabled = autoSwitchSetting(
            key = "enhanced_advanced_blur_enabled",
            defaultValue = false,
            titleRes = CoreCommonR.string.settings_enhanced_advanced_blur,
            descriptionRes = CoreCommonR.string.settings_enhanced_advanced_blur_desc,
            icon = AutoSettingIcon.Layers
        )

        @AutoSetting(
            key = "enhanced_advanced_blur_radius_dp",
            type = SettingValueType.Float,
            defaultFloat = DEFAULT_ENHANCED_ADVANCED_BLUR_RADIUS_DP,
            order = 27,
            ui = SettingUiType.Custom,
            normalizer = EnhancedAdvancedBlurPreference::class
        )
        val enhancedAdvancedBlurRadiusDp = autoFloatSetting(
            key = "enhanced_advanced_blur_radius_dp",
            defaultValue = DEFAULT_ENHANCED_ADVANCED_BLUR_RADIUS_DP,
            titleRes = CoreCommonR.string.settings_enhanced_advanced_blur_radius
        )

        @AutoSetting(
            key = "advanced_blur_quality",
            type = SettingValueType.String,
            defaultString = DEFAULT_ADVANCED_BLUR_QUALITY,
            order = 28,
            ui = SettingUiType.Custom,
            normalizer = AdvancedBlurQualityPreference::class,
            access = SettingAccessMode.Wrapped
        )
        val advancedBlurQuality = autoStringSetting(
            key = "advanced_blur_quality",
            defaultValue = DEFAULT_ADVANCED_BLUR_QUALITY,
            titleRes = CoreCommonR.string.settings_advanced_blur_quality,
            descriptionRes = CoreCommonR.string.settings_advanced_blur_quality_desc,
            icon = AutoSettingIcon.Tune
        )

        @AutoSetting(
            key = "nowplaying_audio_reactive_enabled",
            type = SettingValueType.Boolean,
            defaultBoolean = true,
            order = 30,
            ui = SettingUiType.Custom
        )
        val nowPlayingAudioReactiveEnabled = autoSetting(
            titleRes = CoreCommonR.string.settings_nowplaying_audio_reactive,
            descriptionRes = CoreCommonR.string.settings_nowplaying_audio_reactive_desc,
            icon = AutoSettingIcon.Analytics
        )

        @AutoSetting(
            key = "nowplaying_dynamic_background_enabled",
            type = SettingValueType.Boolean,
            defaultBoolean = true,
            order = 40,
            ui = SettingUiType.Custom
        )
        val nowPlayingDynamicBackgroundEnabled = autoSetting(
            titleRes = CoreCommonR.string.settings_nowplaying_dynamic_background,
            descriptionRes = CoreCommonR.string.settings_nowplaying_dynamic_background_desc,
            icon = AutoSettingIcon.AutoAwesome
        )

        @AutoSetting(
            key = "nowplaying_cover_blur_background_enabled",
            type = SettingValueType.Boolean,
            defaultBoolean = false,
            order = 50,
            ui = SettingUiType.Custom
        )
        val nowPlayingCoverBlurBackgroundEnabled = autoSetting(
            titleRes = CoreCommonR.string.settings_nowplaying_cover_blur_background,
            descriptionRes = CoreCommonR.string.settings_nowplaying_cover_blur_background_desc,
            icon = AutoSettingIcon.Wallpaper
        )

        @AutoSetting(
            key = "nowplaying_cover_blur_amount",
            type = SettingValueType.Float,
            defaultFloat = 1.5f,
            order = 60,
            ui = SettingUiType.Custom
        )
        val nowPlayingCoverBlurAmount = autoSetting(
            titleRes = CoreCommonR.string.settings_nowplaying_cover_blur_amount
        )

        @AutoSetting(
            key = "nowplaying_cover_blur_darken",
            type = SettingValueType.Float,
            defaultFloat = 0.2f,
            order = 70,
            ui = SettingUiType.Custom
        )
        val nowPlayingCoverBlurDarken = autoSetting(
            titleRes = CoreCommonR.string.settings_nowplaying_cover_blur_darken
        )

        @AutoSetting(
            key = "lyric_blur_enabled",
            type = SettingValueType.Boolean,
            defaultBoolean = true,
            order = 80,
            ui = SettingUiType.Custom
        )
        val lyricBlurEnabled = autoSetting(
            titleRes = CoreCommonR.string.lyrics_blur_effect,
            descriptionRes = CoreCommonR.string.lyrics_blur_desc,
            icon = AutoSettingIcon.Subtitles
        )

        @AutoSetting(
            key = "lyric_blur_amount",
            type = SettingValueType.Float,
            defaultFloat = 1.5f,
            order = 90,
            ui = SettingUiType.Custom
        )
        val lyricBlurAmount = autoSetting(
            titleRes = CoreCommonR.string.lyrics_blur_amount
        )
    }

    /*
     * 歌词源设置
     *
     * 决定播放时歌词从哪里来, 以及是否为了逐词结果改变匹配顺序
     * 默认跟随平台并优先逐词，逐词候选排序可能与旧版不同
     */
    @AutoSettingsSection(
        order = 66
    )
    object lyricSource {
        val metadata = autoSettingsSection(
            titleRes = CoreCommonR.string.settings_lyric_source,
            descriptionRes = CoreCommonR.string.settings_lyric_source_desc,
            icon = AutoSettingIcon.Subtitles
        )

        @AutoSetting(
            key = "prefer_word_timed_lyrics",
            type = SettingValueType.Boolean,
            defaultBoolean = true,
            order = 10,
            ui = SettingUiType.Switch
        )
        val preferWordTimedLyrics = autoSwitchSetting(
            key = "prefer_word_timed_lyrics",
            defaultValue = true,
            titleRes = CoreCommonR.string.settings_prefer_word_timed_lyrics,
            descriptionRes = CoreCommonR.string.settings_prefer_word_timed_lyrics_desc,
            icon = AutoSettingIcon.Subtitles
        )

        @AutoSetting(
            key = "default_lyric_source",
            type = SettingValueType.String,
            defaultString = DEFAULT_LYRIC_SOURCE,
            order = 11,
            ui = SettingUiType.Custom,
            normalizer = LyricSourcePreferencePolicy::class,
            access = SettingAccessMode.Wrapped
        )
        val defaultLyricSource = autoStringSetting(
            key = "default_lyric_source",
            defaultValue = DEFAULT_LYRIC_SOURCE,
            titleRes = CoreCommonR.string.settings_default_lyric_source,
            descriptionRes = CoreCommonR.string.settings_default_lyric_source_desc,
            icon = AutoSettingIcon.LibraryMusic
        )

        @AutoSetting(
            key = "bili_cc_subtitle_lyrics_enabled",
            type = SettingValueType.Boolean,
            defaultBoolean = true,
            order = 12,
            ui = SettingUiType.Switch
        )
        val biliCcSubtitleLyricsEnabled = autoSwitchSetting(
            key = "bili_cc_subtitle_lyrics_enabled",
            defaultValue = true,
            titleRes = CoreCommonR.string.settings_bili_cc_subtitle_lyrics,
            descriptionRes = CoreCommonR.string.settings_bili_cc_subtitle_lyrics_desc,
            icon = AutoSettingIcon.Subtitles
        )

        @AutoSetting(
            key = "bili_cc_subtitle_language",
            type = SettingValueType.String,
            defaultString = BILI_SUBTITLE_LANGUAGE_AUTO,
            order = 13,
            ui = SettingUiType.Custom
        )
        val biliCcSubtitleLanguage = autoStringSetting(
            key = "bili_cc_subtitle_language",
            defaultValue = BILI_SUBTITLE_LANGUAGE_AUTO,
            titleRes = CoreCommonR.string.settings_bili_cc_subtitle_language,
            descriptionRes = CoreCommonR.string.settings_bili_cc_subtitle_language_desc,
            icon = AutoSettingIcon.Translate
        )

        @AutoSetting(
            key = "bili_cc_subtitle_ai_only_enabled",
            type = SettingValueType.Boolean,
            defaultBoolean = true,
            order = 14,
            ui = SettingUiType.Switch
        )
        val biliCcSubtitleAiOnlyEnabled = autoSwitchSetting(
            key = "bili_cc_subtitle_ai_only_enabled",
            defaultValue = true,
            titleRes = CoreCommonR.string.settings_bili_cc_subtitle_ai_only,
            descriptionRes = CoreCommonR.string.settings_bili_cc_subtitle_ai_only_desc,
            icon = AutoSettingIcon.AutoAwesome
        )

        // 要先下载模型，打开时由总控负责下载，所以不用自动生成的开关
        @AutoSetting(
            key = "lyric_word_alignment_enabled",
            type = SettingValueType.Boolean,
            defaultBoolean = false,
            order = 15,
            ui = SettingUiType.Custom,
            access = SettingAccessMode.Wrapped
        )
        val wordAlignmentEnabled = autoSwitchSetting(
            key = "lyric_word_alignment_enabled",
            defaultValue = false,
            titleRes = CoreCommonR.string.settings_lyric_word_alignment,
            descriptionRes = CoreCommonR.string.settings_lyric_word_alignment_desc,
            icon = AutoSettingIcon.Subtitles
        )

        // 跟着上面的开关走，关着时用不上
        @AutoSetting(
            key = "lyric_word_alignment_always_calibrate",
            type = SettingValueType.Boolean,
            defaultBoolean = false,
            order = 16,
            ui = SettingUiType.Custom
        )
        val wordAlignmentAlwaysCalibrate = autoSwitchSetting(
            key = "lyric_word_alignment_always_calibrate",
            defaultValue = false,
            titleRes = CoreCommonR.string.settings_lyric_always_calibrate,
            descriptionRes = CoreCommonR.string.settings_lyric_always_calibrate_desc,
            icon = AutoSettingIcon.Subtitles
        )
    }

    /*
     * 歌词设置
     *
     * 放歌词外观, 外部词幕适配和各来源默认歌词偏移
     * 偏移会影响已有歌曲的用户偏移重算, 所以保留手写入口
     */
    @AutoSettingsSection(
        order = 65
    )
    object lyrics : FloatingLyricsSettingsSection() {
        val metadata = autoSettingsSection(
            titleRes = CoreCommonR.string.settings_lyrics_offset,
            descriptionRes = CoreCommonR.string.settings_lyrics_offset_expand,
            icon = AutoSettingIcon.Subtitles
        )

        @AutoSetting(
            key = "lyricon_enabled",
            type = SettingValueType.Boolean,
            defaultBoolean = false,
            order = 10,
            ui = SettingUiType.Switch
        )
        val lyriconEnabled = autoSetting(
            titleRes = CoreCommonR.string.settings_lyric_api_enabled,
            descriptionRes = CoreCommonR.string.settings_lyric_api_enabled_desc,
            iconRes = CoreCommonR.drawable.ic_lyricon
        )

        @AutoSetting(
            key = "amll_lyrics_enabled",
            type = SettingValueType.Boolean,
            defaultBoolean = true,
            order = 11,
            ui = SettingUiType.Switch
        )
        val amllLyricsEnabled = autoSetting(
            titleRes = CoreCommonR.string.settings_amll_lyrics_enabled,
            descriptionRes = CoreCommonR.string.settings_amll_lyrics_enabled_desc,
            icon = AutoSettingIcon.Subtitles
        )

        @AutoSetting(
            key = "live_update_lyric_enabled",
            type = SettingValueType.Boolean,
            defaultBoolean = false,
            order = 12,
            ui = SettingUiType.Custom
        )
        val liveUpdateLyricEnabled = autoSwitchSetting(
            key = "live_update_lyric_enabled",
            defaultValue = false,
            titleRes = CoreCommonR.string.settings_live_update_lyric_enabled,
            descriptionRes = CoreCommonR.string.settings_live_update_lyric_enabled_desc,
            icon = AutoSettingIcon.Subtitles
        )

        @AutoSetting(
            key = "status_bar_lyrics_enabled",
            type = SettingValueType.Boolean,
            defaultBoolean = false,
            order = 13,
            ui = SettingUiType.Switch
        )
        val statusBarLyrics = autoSetting(
            titleRes = CoreCommonR.string.settings_status_bar_lyrics_title,
            descriptionRes = CoreCommonR.string.settings_status_bar_lyrics_summary,
            iconRes = CoreCommonR.drawable.ic_statusbar
        )

        @AutoSetting(
            key = "external_bluetooth_lyrics_enabled",
            type = SettingValueType.Boolean,
            defaultBoolean = true,
            order = 26,
            ui = SettingUiType.Switch
        )
        val externalBluetoothLyricsEnabled = autoSetting(
            titleRes = CoreCommonR.string.settings_external_bluetooth_lyrics_enabled,
            descriptionRes = CoreCommonR.string.settings_external_bluetooth_lyrics_enabled_desc,
            icon = AutoSettingIcon.BluetoothAudio
        )

        @AutoSetting(
            key = "external_bluetooth_translation_enabled",
            type = SettingValueType.Boolean,
            defaultBoolean = true,
            order = 27,
            ui = SettingUiType.Switch
        )
        val externalBluetoothTranslationEnabled = autoSetting(
            titleRes = CoreCommonR.string.settings_external_bluetooth_translation_enabled,
            descriptionRes = CoreCommonR.string.settings_external_bluetooth_translation_enabled_desc,
            icon = AutoSettingIcon.Translate
        )

        @AutoSetting(
            key = "bluetooth_metadata_mode",
            type = SettingValueType.String,
            defaultString = "song_and_lyrics",
            order = 29,
            ui = SettingUiType.Custom,
            access = SettingAccessMode.Wrapped
        )
        val bluetoothMetadataMode = autoStringSetting(
            key = "bluetooth_metadata_mode",
            defaultValue = "song_and_lyrics",
            titleRes = CoreCommonR.string.settings_bluetooth_metadata_mode,
            descriptionRes = CoreCommonR.string.settings_bluetooth_metadata_mode_desc,
            icon = AutoSettingIcon.BluetoothAudio
        )

        @AutoSetting(
            key = "dynamic_island_lyrics_enabled",
            type = SettingValueType.Boolean,
            defaultBoolean = true,
            order = 28,
            ui = SettingUiType.Custom
        )
        val dynamicIslandLyricsEnabled = autoSwitchSetting(
            key = "dynamic_island_lyrics_enabled",
            defaultValue = true,
            titleRes = CoreCommonR.string.settings_dynamic_island_lyrics_enabled,
            descriptionRes = CoreCommonR.string.settings_dynamic_island_lyrics_enabled_desc,
            icon = AutoSettingIcon.AutoAwesome
        )

        @AutoSetting(
            key = "coloros_lockscreen_lyrics_enabled",
            type = SettingValueType.Boolean,
            defaultBoolean = false,
            order = 30,
            ui = SettingUiType.Custom
        )
        val colorOsLockscreenLyricsEnabled = autoSwitchSetting(
            key = "coloros_lockscreen_lyrics_enabled",
            defaultValue = false,
            titleRes = CoreCommonR.string.settings_coloros_lockscreen_lyrics_enabled,
            descriptionRes = CoreCommonR.string.settings_coloros_lockscreen_lyrics_desc,
            icon = AutoSettingIcon.AutoAwesome
        )

        @AutoSetting(
            key = "xiaomi_super_island_lyric_enabled",
            type = SettingValueType.Boolean,
            defaultBoolean = false,
            order = 29,
            ui = SettingUiType.Custom
        )
        val xiaomiSuperIslandLyricEnabled = autoSwitchSetting(
            key = "xiaomi_super_island_lyric_enabled",
            defaultValue = false,
            titleRes = CoreCommonR.string.settings_xiaomi_super_island_lyric_enabled,
            descriptionRes = CoreCommonR.string.settings_xiaomi_super_island_lyric_enabled_desc,
            icon = AutoSettingIcon.AutoAwesome
        )

        @AutoSetting(
            key = "cloud_music_lyric_default_offset_ms",
            type = SettingValueType.Long,
            defaultLong = DEFAULT_CLOUD_MUSIC_LYRIC_OFFSET_MS,
            order = 20,
            ui = SettingUiType.Custom,
            access = SettingAccessMode.KeyOnly
        )
        val cloudMusicLyricDefaultOffsetMs = autoSetting(
            titleRes = CoreCommonR.string.settings_lyrics_offset_cloud_music,
            descriptionRes = CoreCommonR.string.settings_lyrics_offset_cloud_music_desc
        )

        @AutoSetting(
            key = "qq_music_lyric_default_offset_ms",
            type = SettingValueType.Long,
            defaultLong = DEFAULT_QQ_MUSIC_LYRIC_OFFSET_MS,
            order = 30,
            ui = SettingUiType.Custom,
            access = SettingAccessMode.KeyOnly
        )
        val qqMusicLyricDefaultOffsetMs = autoSetting(
            titleRes = CoreCommonR.string.settings_lyrics_offset_qq_music,
            descriptionRes = CoreCommonR.string.settings_lyrics_offset_qq_music_desc
        )

        @AutoSetting(
            key = "kugou_lyric_default_offset_ms",
            type = SettingValueType.Long,
            defaultLong = DEFAULT_KUGOU_LYRIC_OFFSET_MS,
            order = 40,
            ui = SettingUiType.Custom,
            access = SettingAccessMode.KeyOnly
        )
        val kugouLyricDefaultOffsetMs = autoSetting(
            titleRes = CoreCommonR.string.settings_lyrics_offset_kugou,
            descriptionRes = CoreCommonR.string.settings_lyrics_offset_kugou_desc
        )

        @AutoSetting(
            key = "lrclib_lyric_default_offset_ms",
            type = SettingValueType.Long,
            defaultLong = DEFAULT_LRCLIB_LYRIC_OFFSET_MS,
            order = 50,
            ui = SettingUiType.Custom,
            access = SettingAccessMode.KeyOnly
        )
        val lrclibLyricDefaultOffsetMs = autoSetting(
            titleRes = CoreCommonR.string.settings_lyrics_offset_lrclib,
            descriptionRes = CoreCommonR.string.settings_lyrics_offset_lrclib_desc
        )

        @AutoSetting(
            key = "amll_ttml_lyric_default_offset_ms",
            type = SettingValueType.Long,
            defaultLong = DEFAULT_AMLL_TTML_LYRIC_OFFSET_MS,
            order = 60,
            ui = SettingUiType.Custom,
            access = SettingAccessMode.KeyOnly
        )
        val amllTtmlLyricDefaultOffsetMs = autoSetting(
            titleRes = CoreCommonR.string.settings_lyrics_offset_amll_ttml,
            descriptionRes = CoreCommonR.string.settings_lyrics_offset_amll_ttml_desc
        )

        @AutoSetting(
            key = "bili_cc_subtitle_lyric_default_offset_ms",
            type = SettingValueType.Long,
            defaultLong = DEFAULT_BILI_CC_SUBTITLE_LYRIC_OFFSET_MS,
            order = 70,
            ui = SettingUiType.Custom,
            access = SettingAccessMode.KeyOnly
        )
        val biliCcSubtitleLyricDefaultOffsetMs = autoSetting(
            titleRes = CoreCommonR.string.settings_lyrics_offset_bili_cc_subtitle,
            descriptionRes = CoreCommonR.string.settings_lyrics_offset_bili_cc_subtitle_desc
        )
    }

    /*
     * 网络
     *
     * 放会影响网络栈启动快照的开关
     * 这些值可能在进程早期读取, 写入时必须同步 bootstrap snapshot
     */
    @AutoSettingsSection(
        order = 70
    )
    object network {
        val metadata = autoSettingsSection(
            titleRes = CoreCommonR.string.settings_network,
            descriptionRes = CoreCommonR.string.settings_network_expand,
            icon = AutoSettingIcon.Router
        )

        @AutoSetting(
            key = "bypass_proxy",
            type = SettingValueType.Boolean,
            defaultBoolean = true,
            order = 10,
            ui = SettingUiType.Custom,
            access = SettingAccessMode.KeyOnly
        )
        val bypassProxy = autoSetting(
            titleRes = CoreCommonR.string.settings_bypass_proxy,
            descriptionRes = CoreCommonR.string.settings_bypass_proxy_desc
        )

        @AutoSetting(order = 40, ui = SettingUiType.Custom)
        val listeningMcpPort = autoIntSetting(
            key = "listening_mcp_port",
            defaultValue = 8765,
            titleRes = CoreCommonR.string.mcp_title,
            descriptionRes = CoreCommonR.string.mcp_desc,
            icon = AutoSettingIcon.Share
        )

        // 这台设备上的授权，不能从别的设备的备份带过来
        @AutoSetting(order = 41, ui = SettingUiType.Custom, exportable = false)
        val listeningMcpMods = autoSwitchSetting(
            key = "listening_mcp_mods",
            defaultValue = false,
            titleRes = CoreCommonR.string.mcp_mods,
            descriptionRes = CoreCommonR.string.mcp_mods_desc,
            icon = AutoSettingIcon.Layers
        )

        @AutoSetting(order = 42, ui = SettingUiType.Custom, exportable = false)
        val listeningMcpUsbOnly = autoSwitchSetting(
            key = "listening_mcp_usb_only",
            defaultValue = false,
            titleRes = CoreCommonR.string.mcp_usb,
            descriptionRes = CoreCommonR.string.mcp_usb_desc,
            icon = AutoSettingIcon.Usb
        )

        @AutoSetting(key = "network_proxy_endpoint", type = SettingValueType.String, order = 20, ui = SettingUiType.Custom, access = SettingAccessMode.Wrapped)
        val proxyEndpoint = autoStringSetting(
            key = "network_proxy_endpoint",
            titleRes = CoreCommonR.string.settings_custom_proxy,
            descriptionRes = CoreCommonR.string.settings_custom_proxy_desc,
            icon = AutoSettingIcon.Router
        )

        @AutoSetting(key = "network_doh_endpoint", type = SettingValueType.String, order = 30, ui = SettingUiType.Custom, access = SettingAccessMode.Wrapped)
        val dohEndpoint = autoStringSetting(
            key = "network_doh_endpoint",
            titleRes = CoreCommonR.string.settings_dns_over_https,
            descriptionRes = CoreCommonR.string.settings_dns_over_https_desc,
            icon = AutoSettingIcon.Cloud
        )
    }

    /*
     * 下载路径与命名
     *
     * 放下载目录, 目录展示名和文件名模板
     * 目录权限, 迁移流程和快照同步都必须走手写业务入口
     */
    @AutoSettingsSection(
        order = 80
    )
    object download {
        val metadata = autoSettingsSection(
            titleRes = CoreCommonR.string.settings_download_management,
            descriptionRes = CoreCommonR.string.settings_download_expand,
            icon = AutoSettingIcon.Download
        )

        @AutoSetting(order = 10, access = SettingAccessMode.Wrapped)
        val downloadFollowPlaybackAudioQuality = autoSwitchSetting(
            key = "download_follow_playback_audio_quality",
            defaultValue = true,
            titleRes = CoreCommonR.string.settings_download_follow_playback_audio_quality,
            descriptionRes = CoreCommonR.string.settings_download_follow_playback_audio_quality_desc,
            icon = AutoSettingIcon.Audiotrack
        )

        @AutoSetting(
            key = "download_netease_audio_quality",
            type = SettingValueType.String,
            defaultString = DEFAULT_DOWNLOAD_NETEASE_AUDIO_QUALITY,
            order = 20,
            ui = SettingUiType.Custom,
            access = SettingAccessMode.KeyOnly
        )
        val downloadNeteaseAudioQuality = autoStringSetting(
            key = "download_netease_audio_quality",
            defaultValue = DEFAULT_DOWNLOAD_NETEASE_AUDIO_QUALITY,
            titleRes = CoreCommonR.string.settings_download_netease_audio_quality,
            iconRes = CoreCommonR.drawable.ic_netease_cloud_music
        )

        @AutoSetting(
            key = "download_youtube_audio_quality",
            type = SettingValueType.String,
            defaultString = DEFAULT_DOWNLOAD_YOUTUBE_AUDIO_QUALITY,
            order = 30,
            ui = SettingUiType.Custom,
            access = SettingAccessMode.KeyOnly
        )
        val downloadYouTubeAudioQuality = autoStringSetting(
            key = "download_youtube_audio_quality",
            defaultValue = DEFAULT_DOWNLOAD_YOUTUBE_AUDIO_QUALITY,
            titleRes = CoreCommonR.string.settings_download_youtube_audio_quality,
            iconRes = CoreCommonR.drawable.ic_youtube
        )

        @AutoSetting(
            key = "download_bili_audio_quality",
            type = SettingValueType.String,
            defaultString = DEFAULT_DOWNLOAD_BILI_AUDIO_QUALITY,
            order = 40,
            ui = SettingUiType.Custom,
            access = SettingAccessMode.KeyOnly
        )
        val downloadBiliAudioQuality = autoStringSetting(
            key = "download_bili_audio_quality",
            defaultValue = DEFAULT_DOWNLOAD_BILI_AUDIO_QUALITY,
            titleRes = CoreCommonR.string.settings_download_bili_audio_quality,
            iconRes = CoreCommonR.drawable.ic_bilibili
        )

        @AutoSetting(order = 45)
        val autoDownloadFavoritesEnabled = autoSwitchSetting(
            key = "auto_download_favorites_enabled",
            defaultValue = false,
            titleRes = CoreCommonR.string.settings_auto_download_favorites,
            descriptionRes = CoreCommonR.string.settings_auto_download_favorites_desc,
            icon = AutoSettingIcon.PlaylistFavorite
        )

        @AutoSetting(order = 50)
        val downloadMetadataPostProcessingEnabled = autoSwitchSetting(
            key = "download_metadata_post_processing_enabled",
            defaultValue = true,
            titleRes = CoreCommonR.string.settings_download_metadata_post_processing,
            descriptionRes = CoreCommonR.string.settings_download_metadata_post_processing_desc,
            icon = AutoSettingIcon.AutoAwesome
        )

        @AutoSetting(order = 60)
        val standardizedLyricEmbeddingEnabled = autoSwitchSetting(
            key = "standardized_lyric_embedding_enabled",
            defaultValue = false,
            titleRes = CoreCommonR.string.settings_standardized_lyric_embedding,
            descriptionRes = CoreCommonR.string.settings_standardized_lyric_embedding_desc,
            icon = AutoSettingIcon.LibraryMusic
        )

        @AutoSetting(
            order = 70,
            ui = SettingUiType.Custom,
            access = SettingAccessMode.Wrapped
        )
        val downloadParallelism = autoIntSetting(
            key = "download_parallelism",
            defaultValue = DEFAULT_DOWNLOAD_PARALLELISM,
            titleRes = CoreCommonR.string.settings_download_parallelism,
            descriptionRes = CoreCommonR.string.settings_download_parallelism_desc,
            icon = AutoSettingIcon.Tune
        )
    }

    /*
     * 流量管理
     *
     * 放流量统计展示和移动/漫游网络下的风险操作提示
     * 统计数据不进 DataStore, 只有用户偏好开关在这里登记
     */
    @AutoSettingsSection(
        order = 85
    )
    object trafficManagement {
        val metadata = autoSettingsSection(
            titleRes = CoreCommonR.string.settings_traffic_management,
            descriptionRes = CoreCommonR.string.settings_traffic_management_desc,
            icon = AutoSettingIcon.Analytics
        )

        @AutoSetting(order = 10)
        val mobileDataHighRiskPromptEnabled = autoSwitchSetting(
            key = "mobile_data_high_risk_prompt_enabled",
            defaultValue = true,
            titleRes = CoreCommonR.string.settings_mobile_data_high_risk_prompt,
            descriptionRes = CoreCommonR.string.settings_mobile_data_high_risk_prompt_desc,
            icon = AutoSettingIcon.Error
        )
    }

    /*
     * 存储与缓存
     *
     * 放缓存容量, 清理入口和本地存储展示相关的设置
     * 缓存容量会影响播放器启动快照, 保留手写 setter
     */
    @AutoSettingsSection(
        order = 90
    )
    object storage : StorageSettingsSection() {
        val metadata = autoSettingsSection(
            titleRes = CoreCommonR.string.settings_storage_cache,
            descriptionRes = CoreCommonR.string.settings_storage_expand,
            icon = AutoSettingIcon.Storage
        )
    }

    /*
     * 备份与同步
     *
     * 放配置导入导出, GitHub/WebDAV 同步和备份提示偏好
     * token, 远端配置和立即同步属于独立存储, 不进入 DataStore schema
     */
    @AutoSettingsSection(
        order = 100
    )
    object backup {
        val metadata = autoSettingsSection(
            titleRes = CoreCommonR.string.settings_backup_restore,
            descriptionRes = CoreCommonR.string.settings_backup_expand,
            icon = AutoSettingIcon.Sync
        )

        @AutoSetting(
            key = "silent_github_sync_failure",
            type = SettingValueType.Boolean,
            defaultBoolean = false,
            order = 10,
            ui = SettingUiType.Switch
        )
        val silentGitHubSyncFailure = autoSetting(
            titleRes = CoreCommonR.string.github_sync_silent_failure,
            descriptionRes = CoreCommonR.string.github_sync_silent_failure_desc,
            icon = AutoSettingIcon.Error
        )
    }

    /*
     * 播放行为
     *
     * 放播放器启动时就要知道的行为偏好, 比如淡入淡出, 状态恢复和音频焦点
     * 这些项会写 playback snapshot, 不能让通用 setter 直接绕过
     */
    @AutoSettingsSection(
        order = 110
    )
    object playback : PlaybackSettingsSection() {
        @AutoSetting(order = 991, ui = SettingUiType.Custom, access = SettingAccessMode.Wrapped)
        val lanHostPermissions = autoIntSetting(
            key = "lan_listen_host_permissions", defaultValue = 7,
            titleRes = CoreCommonR.string.lan_permissions, icon = AutoSettingIcon.Bolt
        )

        @AutoSetting(order = 990, ui = SettingUiType.Custom, access = SettingAccessMode.Wrapped)
        val lanNudgeMs = autoIntSetting(
            key = "lan_listen_nudge_ms", defaultValue = 0,
            titleRes = CoreCommonR.string.lan_nudge, icon = AutoSettingIcon.Bolt
        )

        val metadata = autoSettingsSection(
            titleRes = CoreCommonR.string.settings_playback,
            descriptionRes = CoreCommonR.string.settings_playback_expand,
            icon = AutoSettingIcon.PlaylistPlay
        )
    }

    @AutoSettingsSection(order = 120)
    object appUpdate : AppUpdateSettingsSection() { val metadata = appUpdateSectionMetadata() }
}
