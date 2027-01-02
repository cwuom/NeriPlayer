package moe.ouom.neriplayer.ui.screen.tab.settings.page

import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsPage.About
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsPage.Accounts
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsPage.Ai
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsPage.AppUpdate
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsPage.AudioQuality
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsPage.Backup
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsPage.Downloads
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsPage.ExternalLyrics
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsPage.General
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsPage.Language
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsPage.LyricOffsets
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsPage.Lyrics
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsPage.Motion
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsPage.Network
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsPage.NowPlaying
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsPage.Personalization
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsPage.Playback
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsPage.SpatialAudio
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsPage.Storage
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsPage.Theme
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsPage.ThemePalette
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsPage.UsbExclusive

/**
 * Every card of the settings pages, in the order it is shown, with the rows a search can land on.
 *
 * This is the only place that says where a setting lives: the page a search result opens, the card
 * it scrolls to and the order of the cards on the page all come from here. Moving a setting means
 * moving its row to another card and drawing it there.
 *
 * A row is a stored setting key, or `manual:…` for a row that is not backed by a single key.
 */
internal enum class SettingsCard(val page: SettingsPage, vararg rows: String) {
    AccountPlatforms(
        Accounts,
        "manual:netease_login", "manual:bili_login", "manual:youtube_login", "favorite_target",
        "netease_playlist_sync_enabled", "netease_play_history_sync_enabled",
        "bili_play_history_sync_enabled", "server_play_history_sync_enabled", "server_favorite_sync_enabled"
    ),

    BackupFiles(
        Backup,
        "manual:playlist_export", "manual:playlist_import", "manual:config_export", "manual:config_import"
    ),
    BackupHistory(Backup, "manual:backup_history"),
    BackupGitHub(Backup, "manual:github_sync", "manual:github_auto_sync", "silent_github_sync_failure"),
    BackupWebDav(Backup, "manual:webdav_sync", "manual:webdav_auto_sync"),
    BackupMessages(Backup, "manual:backup_messages"),

    ListenTogetherRooms(
        SettingsPage.ListenTogether,
        "manual:lan_listen_together", "manual:listen_together_join_room",
        "manual:listen_together_server", "manual:listen_together_nickname"
    ),

    PlaybackSession(
        Playback,
        "keep_last_playback_progress", "remember_long_form_playback_progress",
        "keep_playback_mode_state", "playback_sleep_timer_finish_current_on_expiry"
    ),
    PlaybackTransitions(Playback, "playback_fade_in", "playback_crossfade_next"),
    PlaybackOutput(
        Playback,
        "playback_high_resolution_output_enabled", "compatible_playback_enabled", "playback_volume_normalization_enabled",
        "playback_loudness_max_boost_db", "manual:playback_loudness_source_offsets", "playback_volume_balance"
    ),
    PlaybackOtherApps(
        Playback,
        "allow_mixed_playback", "preempt_audio_focus", "stop_on_bluetooth_disconnect",
        "playback_service_idle_shutdown_minutes"
    ),
    PlaybackSegments(Playback, "bili_sponsor_block_enabled", "bili_skip_segment_prompt_enabled"),
    PlaybackHeartbeat(Playback, "dislike_list_in_playback_enabled"),

    QualityDefault(AudioQuality, "audio_quality", "youtube_audio_quality", "bili_audio_quality"),
    QualityMobileData(
        AudioQuality,
        "mobile_data_follow_default_audio_quality", "mobile_data_netease_audio_quality",
        "mobile_data_youtube_audio_quality", "mobile_data_bili_audio_quality"
    ),
    QualitySource(
        AudioQuality,
        "youtube_playback_source", "netease_local_source_fallback", "netease_auto_source_switch"
    ),

    UsbExclusiveOutput(UsbExclusive, "usb_exclusive_playback"),
    UsbExclusiveDevice(UsbExclusive, "usb_device_attach_handling_enabled"),

    SpatialSwitch(SpatialAudio, "spatial_audio_enabled", "spatial_app_render_enabled", "manual:head_fit"),
    SpatialHeadphones(SpatialAudio, "manual:headphone_calibration"),
    SpatialPlacement(SpatialAudio, "manual:spatial_placement"),
    SpatialStrength(SpatialAudio, "manual:spatial_strength"),

    LyricsAppearance(
        Lyrics,
        "show_lyric_translation", "lyric_translation_use_phonetic", "lyric_chinese_conversion_enabled",
        "advanced_lyrics_enabled", "lyric_blur_enabled", "lyric_line_spacing_scale",
        "nowplaying_cover_lyric_font_scale", "nowplaying_cover_translation_font_scale",
        "lyrics_page_lyric_font_scale", "lyrics_page_translation_font_scale"
    ),
    LyricsSource(
        Lyrics,
        "prefer_word_timed_lyrics", "default_lyric_source", "amll_lyrics_enabled",
        "bili_cc_subtitle_lyrics_enabled", "bili_cc_subtitle_language", "bili_cc_subtitle_ai_only_enabled"
    ),
    LyricsMore(Lyrics),
    LyricSourceOffsets(
        LyricOffsets,
        "cloud_music_lyric_default_offset_ms", "qq_music_lyric_default_offset_ms",
        "kugou_lyric_default_offset_ms", "lrclib_lyric_default_offset_ms",
        "amll_ttml_lyric_default_offset_ms", "bili_cc_subtitle_lyric_default_offset_ms"
    ),

    ExternalFloating(ExternalLyrics, "floating_lyrics_enabled"),
    ExternalSystem(
        ExternalLyrics,
        "live_update_lyric_enabled", "status_bar_lyrics_enabled", "dynamic_island_lyrics_enabled",
        "xiaomi_super_island_lyric_enabled", "coloros_lockscreen_lyrics_enabled"
    ),
    ExternalDevices(
        ExternalLyrics,
        "external_bluetooth_lyrics_enabled", "external_bluetooth_translation_enabled",
        "bluetooth_metadata_mode", "lyricon_enabled"
    ),

    AiPrepare(Ai, "manual:song_prepare_queue", "auto_prepare_songs_enabled"),
    AiWordAlignment(Ai, "lyric_word_alignment_enabled", "lyric_word_alignment_always_calibrate"),
    AiVocalSeparation(Ai, "karaoke_settings"),
    AiSongAnalysis(Ai, "track_chorus_enabled", "track_mood_enabled", "track_insight_source"),

    ThemeStyle(Theme, "ui_style"),
    ThemeMode(Theme, "manual:theme_mode"),
    ThemeColor(Theme, "dynamic_color", "manual:theme_seed_color"),
    ThemeBackground(Theme, "background_image_uri", "background_image_blur", "background_image_alpha"),
    ThemeDisplay(
        Theme,
        "ui_density_scale",
        "custom_font_path",
        "prefer_high_refresh_rate",
        "hide_tablet_navigation_bar",
        "mini_player_auto_hide_on_scroll"
    ),
    PaletteStyle(ThemePalette, "manual:theme_palette_style"),
    PaletteSpec(ThemePalette, "manual:theme_color_spec"),

    NowPlayingStyle(NowPlaying, "nowplaying_style"),
    NowPlayingCover(
        NowPlaying,
        "show_cover_source_badge", "nowplaying_song_title_marquee_enabled",
        "nowplaying_immersive_mode", "nowplaying_cover_lyrics_enabled"
    ),
    NowPlayingProgress(
        NowPlaying,
        "nowplaying_progress_show_quality_switch", "nowplaying_progress_show_audio_codec",
        "nowplaying_progress_show_audio_spec"
    ),
    NowPlayingControls(
        NowPlaying,
        "nowplaying_keep_screen_on", "nowplaying_toolbar_dock_enabled", "nowplaying_toolbar_items",
        "nowplaying_control_placement", "nowplaying_control_size", "lyrics_control_size"
    ),
    NowPlayingBackground(
        NowPlaying,
        "nowplaying_cover_blur_background_enabled", "nowplaying_dynamic_background_enabled",
        "nowplaying_audio_reactive_enabled"
    ),

    HomeStart(Personalization, "default_start_destination", "auto_show_keyboard", "explore_search_history_enabled", "netease_podcast_enabled"),
    HomeSongTitles(Personalization, "show_song_subtitles"),
    FavoriteHeart(Personalization, "favorite_heart_enabled"),
    HomeSections(
        Personalization,
        "home_card_continue", "home_card_trending", "home_card_radar", "home_card_recommended",
        "home_card_podcast", "home_card_bilibili",
        "manual:international_home_spotlight", "manual:international_home_continue", "manual:international_home_feed",
        "manual:international_home_feed_track", "manual:international_home_feed_playlist",
        "manual:international_home_feed_album", "manual:international_home_feed_artist"
    ),
    HomeLibrary(Personalization, "library_tab_order"),
    HomeExplore(Personalization, "explore_source_order"),

    MotionGeneral(
        Motion,
        "coherent_feedback_enabled", "predictive_back_preview_enabled", "enhanced_visual_effects_enabled"
    ),
    MotionGlass(
        Motion,
        "advanced_blur_enabled", "liquid_glass_enabled", "advanced_blur_quality", "enhanced_advanced_blur_enabled"
    ),

    DownloadQuality(Downloads, "download_ask_audio_quality", "download_follow_playback_audio_quality"),
    DownloadTasks(
        Downloads,
        "auto_download_favorites_enabled", "download_metadata_post_processing_enabled", "download_parallelism"
    ),
    DownloadFolder(Downloads, "download_directory_uri", "download_file_name_template"),

    StorageLimit(Storage, "max_cache_size_bytes"),
    StorageCleanup(Storage, "manual:clear_cache"),

    NetworkConnection(Network, "bypass_proxy", "network_proxy_endpoint", "network_doh_endpoint"),
    NetworkTraffic(Network, "mobile_data_high_risk_prompt_enabled"),
    NetworkMcp(Network, "listening_mcp_port", "listening_mcp_mods", "listening_mcp_usb_only"),

    GeneralBasics(
        General,
        "local_only_mode", "haptic_feedback_enabled", "local_library_auto_refresh_enabled", "always_record_logs_enabled"
    ),

    LanguageBasics(
        Language,
        "manual:language", "manual:content_region", "youtube_enabled",
        "manual:youtube_content_language", "manual:youtube_content_country"
    ),
    LanguageDiscovery(Language, "manual:youtube_content_hide_explicit", "manual:youtube_content_hide_videos"),

    UpdateOptions(
        AppUpdate,
        "app_update_check_enabled", "app_update_channel", "app_update_delta_enabled",
        "app_update_github_proxy_enabled", "app_update_github_proxy_address"
    ),
    AboutBuild(About, "manual:about_debug", "manual:about_app_icon");

    val targets: List<String> = rows.map { if (':' in it) it else "setting:$it" }
}

private val CardsByPage: Map<SettingsPage, List<SettingsCard>> = SettingsCard.entries.groupBy(SettingsCard::page)

private val CardsByTarget: Map<String, SettingsCard> =
    SettingsCard.entries.flatMap { card -> card.targets.map { it to card } }.toMap()

internal val SettingsPage.cards: List<SettingsCard>
    get() = CardsByPage[this].orEmpty()

internal fun settingsCardOf(targetId: String): SettingsCard? = CardsByTarget[targetId]

/** What a page shows above its first card: normally just the header. */
private val SettingsPage.leadItems: Int
    get() = when (this) {
        Accounts -> 0
        // 状态卡片在设置卡片前面
        AppUpdate -> 2
        // 关于页没有通用页头：0 品牌区、1 更新入口、2 标题、3 构建信息
        About -> 3
        else -> 1
    }

internal data class SettingsSearchScrollAnchor(val itemIndex: Int)

/** The list item a search result scrolls to; a page result goes to the top of its page. */
internal fun settingsSearchScrollAnchor(page: SettingsPage, targetId: String): SettingsSearchScrollAnchor {
    if (targetId.startsWith("page:")) return SettingsSearchScrollAnchor(itemIndex = 0)
    val cardIndex = page.cards.indexOf(settingsCardOf(targetId)).coerceAtLeast(0)
    return SettingsSearchScrollAnchor(itemIndex = page.leadItems + cardIndex)
}
