package moe.ouom.neriplayer.data.settings.playback

import moe.ouom.neriplayer.platform.youtube.settings.DEFAULT_YOUTUBE_PLAYBACK_SOURCE
import moe.ouom.neriplayer.platform.youtube.settings.YouTubePlaybackSourcePreferencePolicy
import moe.ouom.neriplayer.data.model.settings.usb.DEFAULT_USB_EXCLUSIVE_BACKGROUND_BUFFER_MS
import moe.ouom.neriplayer.data.model.settings.usb.DEFAULT_USB_EXCLUSIVE_BIT_DEPTH_COMPATIBILITY
import moe.ouom.neriplayer.data.model.settings.usb.DEFAULT_USB_EXCLUSIVE_BIT_DEPTH_MODE
import moe.ouom.neriplayer.data.model.settings.usb.DEFAULT_USB_EXCLUSIVE_BIT_PERFECT
import moe.ouom.neriplayer.data.model.settings.usb.DEFAULT_USB_EXCLUSIVE_BUFFER_PROFILE
import moe.ouom.neriplayer.data.model.settings.usb.DEFAULT_USB_EXCLUSIVE_CHANNEL_COMPATIBILITY
import moe.ouom.neriplayer.data.model.settings.usb.DEFAULT_USB_EXCLUSIVE_DEVICE_KEY
import moe.ouom.neriplayer.data.model.settings.usb.DEFAULT_USB_EXCLUSIVE_FOREGROUND_BUFFER_MS
import moe.ouom.neriplayer.data.model.settings.usb.DEFAULT_USB_EXCLUSIVE_SAMPLE_RATE_COMPATIBILITY
import moe.ouom.neriplayer.data.model.settings.usb.DEFAULT_USB_EXCLUSIVE_SAMPLE_RATE_MODE
import moe.ouom.neriplayer.data.model.settings.usb.DEFAULT_USB_EXCLUSIVE_UNSUPPORTED_FORMAT_POLICY
import moe.ouom.neriplayer.data.model.settings.usb.DEFAULT_USB_EXCLUSIVE_VOLUME_RISK_THRESHOLD_DBFS
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.playback.DEFAULT_PLAYBACK_LOUDNESS_GAIN_MB
import moe.ouom.neriplayer.data.model.playback.DEFAULT_PLAYBACK_LOUDNESS_MAX_BOOST_DB
import moe.ouom.neriplayer.data.model.playback.DEFAULT_PLAYBACK_LOUDNESS_SOURCE_OFFSET_DB
import moe.ouom.neriplayer.data.model.playback.DEFAULT_PLAYBACK_PITCH
import moe.ouom.neriplayer.data.model.playback.DEFAULT_PLAYBACK_SPEED
import moe.ouom.neriplayer.data.model.playback.DEFAULT_PLAYBACK_VOLUME_BALANCE
import moe.ouom.neriplayer.data.model.playback.PlaybackEqualizerPresetId
import moe.ouom.neriplayer.ksp.annotations.AutoSetting
import moe.ouom.neriplayer.ksp.annotations.AutoSettingIcon
import moe.ouom.neriplayer.ksp.annotations.SettingAccessMode
import moe.ouom.neriplayer.ksp.annotations.SettingUiType
import moe.ouom.neriplayer.ksp.annotations.SettingValueType
import moe.ouom.neriplayer.ksp.annotations.autoIntSetting
import moe.ouom.neriplayer.ksp.annotations.autoSetting
import moe.ouom.neriplayer.ksp.annotations.autoStringSetting
import moe.ouom.neriplayer.ksp.annotations.autoSwitchSetting

abstract class PlaybackSettingsSection protected constructor() {
    @AutoSetting(
        key = "favorite_target",
        type = SettingValueType.String,
        defaultString = "LOCAL",
        order = 8,
        ui = SettingUiType.Custom,
        access = SettingAccessMode.KeyOnly,
        exportable = false
    )
    val favoriteTarget = autoStringSetting(
        key = "favorite_target",
        defaultValue = "LOCAL",
        titleRes = CoreCommonR.string.favorite_target_title,
        descriptionRes = CoreCommonR.string.favorite_target_description,
        iconRes = CoreCommonR.drawable.ic_baseline_favorite_24
    )

    @AutoSetting(order = 9, ui = SettingUiType.Custom, exportable = false)
    val neteasePlaylistSyncEnabled = autoSwitchSetting(
        key = "netease_playlist_sync_enabled",
        defaultValue = false,
        titleRes = CoreCommonR.string.settings_netease_playlist_sync,
        descriptionRes = CoreCommonR.string.settings_netease_playlist_sync_desc,
        icon = AutoSettingIcon.PlaylistFavorite
    )

    @AutoSetting(
        key = "playback_fade_in",
        type = SettingValueType.Boolean,
        defaultBoolean = true,
        order = 10,
        ui = SettingUiType.Custom,
        access = SettingAccessMode.KeyOnly
    )
    val playbackFadeIn = autoSetting(
        titleRes = CoreCommonR.string.settings_playback_fade_in,
        descriptionRes = CoreCommonR.string.settings_playback_fade_in_desc
    )

    @AutoSetting(
        key = "playback_crossfade_next",
        type = SettingValueType.Boolean,
        defaultBoolean = true,
        order = 20,
        ui = SettingUiType.Custom,
        access = SettingAccessMode.KeyOnly
    )
    val playbackCrossfadeNext = autoSetting(
        titleRes = CoreCommonR.string.settings_playback_crossfade_next,
        descriptionRes = CoreCommonR.string.settings_playback_crossfade_next_desc
    )

    @AutoSetting(
        key = "playback_sleep_timer_finish_current_on_expiry",
        type = SettingValueType.Boolean,
        defaultBoolean = false,
        order = 25,
        ui = SettingUiType.Custom,
        access = SettingAccessMode.KeyOnly
    )
    val sleepTimerFinishCurrentOnExpiry = autoSetting(
        titleRes = CoreCommonR.string.settings_playback_sleep_timer_finish_current_on_expiry,
        descriptionRes = CoreCommonR.string.settings_playback_sleep_timer_finish_current_on_expiry_desc
    )

    @AutoSetting(
        key = "playback_fade_in_duration_ms",
        type = SettingValueType.Long,
        defaultLong = 500L,
        order = 30,
        ui = SettingUiType.Custom,
        access = SettingAccessMode.KeyOnly
    )
    val playbackFadeInDurationMs = autoSetting(
        titleRes = CoreCommonR.string.settings_playback_fade_in_duration
    )

    @AutoSetting(
        key = "playback_fade_out_duration_ms",
        type = SettingValueType.Long,
        defaultLong = 500L,
        order = 40,
        ui = SettingUiType.Custom,
        access = SettingAccessMode.KeyOnly
    )
    val playbackFadeOutDurationMs = autoSetting(
        titleRes = CoreCommonR.string.settings_playback_fade_out_duration
    )

    @AutoSetting(
        key = "playback_crossfade_in_duration_ms",
        type = SettingValueType.Long,
        defaultLong = 500L,
        order = 50,
        ui = SettingUiType.Custom,
        access = SettingAccessMode.KeyOnly
    )
    val playbackCrossfadeInDurationMs = autoSetting(
        titleRes = CoreCommonR.string.settings_playback_crossfade_in_duration
    )

    @AutoSetting(
        key = "playback_crossfade_out_duration_ms",
        type = SettingValueType.Long,
        defaultLong = 500L,
        order = 60,
        ui = SettingUiType.Custom,
        access = SettingAccessMode.KeyOnly
    )
    val playbackCrossfadeOutDurationMs = autoSetting(
        titleRes = CoreCommonR.string.settings_playback_crossfade_out_duration
    )

    @AutoSetting(
        key = "playback_speed",
        type = SettingValueType.Float,
        defaultFloat = DEFAULT_PLAYBACK_SPEED,
        order = 70,
        ui = SettingUiType.Custom,
        access = SettingAccessMode.KeyOnly
    )
    val playbackSpeed = autoSetting(
        titleRes = CoreCommonR.string.player_play
    )

    @AutoSetting(
        key = "playback_pitch",
        type = SettingValueType.Float,
        defaultFloat = DEFAULT_PLAYBACK_PITCH,
        order = 80,
        ui = SettingUiType.Custom,
        access = SettingAccessMode.KeyOnly
    )
    val playbackPitch = autoSetting(
        titleRes = CoreCommonR.string.settings_playback
    )

    @AutoSetting(
        key = "playback_equalizer_enabled",
        type = SettingValueType.Boolean,
        defaultBoolean = false,
        order = 90,
        ui = SettingUiType.Custom,
        access = SettingAccessMode.KeyOnly
    )
    val playbackEqualizerEnabled = autoSetting(
        titleRes = CoreCommonR.string.settings_playback
    )

    @AutoSetting(
        key = "playback_equalizer_preset",
        type = SettingValueType.String,
        defaultString = PlaybackEqualizerPresetId.FLAT,
        order = 100,
        ui = SettingUiType.Custom,
        access = SettingAccessMode.KeyOnly
    )
    val playbackEqualizerPreset = autoSetting(
        titleRes = CoreCommonR.string.settings_playback
    )

    @AutoSetting(
        key = "playback_equalizer_custom_band_levels",
        type = SettingValueType.String,
        defaultString = "",
        order = 110,
        ui = SettingUiType.Custom,
        access = SettingAccessMode.KeyOnly
    )
    val playbackEqualizerCustomBandLevels = autoSetting(
        titleRes = CoreCommonR.string.settings_playback
    )

    @AutoSetting(
        key = "playback_loudness_gain_mb",
        type = SettingValueType.Int,
        defaultInt = DEFAULT_PLAYBACK_LOUDNESS_GAIN_MB,
        order = 120,
        ui = SettingUiType.Custom,
        access = SettingAccessMode.KeyOnly
    )
    val playbackLoudnessGainMb = autoSetting(
        titleRes = CoreCommonR.string.settings_playback
    )

    @AutoSetting(
        key = "playback_volume_normalization_enabled",
        type = SettingValueType.Boolean,
        defaultBoolean = false,
        order = 123,
        ui = SettingUiType.Custom,
        access = SettingAccessMode.KeyOnly
    )
    val playbackVolumeNormalizationEnabled = autoSetting(
        titleRes = CoreCommonR.string.settings_playback_volume_normalization,
        descriptionRes = CoreCommonR.string.settings_playback_volume_normalization_desc
    )

    @AutoSetting(
        key = "playback_high_resolution_output_enabled",
        type = SettingValueType.Boolean,
        defaultBoolean = false,
        order = 124,
        ui = SettingUiType.Custom,
        access = SettingAccessMode.KeyOnly
    )
    val playbackHighResolutionOutputEnabled = autoSetting(
        titleRes = CoreCommonR.string.settings_playback_high_resolution_output,
        descriptionRes = CoreCommonR.string.settings_playback_high_resolution_output_desc
    )

    @AutoSetting(order = 124)
    val compatiblePlaybackEnabled = autoSwitchSetting(
        key = "compatible_playback_enabled",
        defaultValue = false,
        titleRes = CoreCommonR.string.settings_compatible_playback,
        descriptionRes = CoreCommonR.string.settings_compatible_playback_desc,
        icon = AutoSettingIcon.Tune
    )

    @AutoSetting(
        key = "playback_volume_balance",
        type = SettingValueType.Float,
        defaultFloat = DEFAULT_PLAYBACK_VOLUME_BALANCE,
        order = 125,
        ui = SettingUiType.Custom,
        access = SettingAccessMode.KeyOnly
    )
    val playbackVolumeBalance = autoSetting(
        titleRes = CoreCommonR.string.settings_playback_volume_balance,
        descriptionRes = CoreCommonR.string.settings_playback_volume_balance_desc
    )

    @AutoSetting(
        key = "playback_loudness_max_boost_db",
        type = SettingValueType.Int,
        defaultInt = DEFAULT_PLAYBACK_LOUDNESS_MAX_BOOST_DB,
        order = 127,
        ui = SettingUiType.Custom,
        normalizer = PlaybackLoudnessMaxBoostPreference::class
    )
    val playbackLoudnessMaxBoostDb = autoIntSetting(
        key = "playback_loudness_max_boost_db",
        defaultValue = DEFAULT_PLAYBACK_LOUDNESS_MAX_BOOST_DB,
        titleRes = CoreCommonR.string.settings_playback_loudness_max_boost,
        descriptionRes = CoreCommonR.string.settings_playback_loudness_max_boost_desc,
        icon = AutoSettingIcon.Tune
    )

    @AutoSetting(
        key = "playback_loudness_offset_netease_db",
        type = SettingValueType.Int,
        defaultInt = DEFAULT_PLAYBACK_LOUDNESS_SOURCE_OFFSET_DB,
        order = 128,
        normalizer = PlaybackLoudnessSourceOffsetPreference::class
    )
    val playbackLoudnessOffsetNeteaseDb = autoIntSetting(
        key = "playback_loudness_offset_netease_db",
        defaultValue = DEFAULT_PLAYBACK_LOUDNESS_SOURCE_OFFSET_DB,
        titleRes = CoreCommonR.string.settings_playback_loudness_offset_netease
    )

    @AutoSetting(
        key = "playback_loudness_offset_bilibili_db",
        type = SettingValueType.Int,
        defaultInt = DEFAULT_PLAYBACK_LOUDNESS_SOURCE_OFFSET_DB,
        order = 129,
        normalizer = PlaybackLoudnessSourceOffsetPreference::class
    )
    val playbackLoudnessOffsetBilibiliDb = autoIntSetting(
        key = "playback_loudness_offset_bilibili_db",
        defaultValue = DEFAULT_PLAYBACK_LOUDNESS_SOURCE_OFFSET_DB,
        titleRes = CoreCommonR.string.settings_playback_loudness_offset_bilibili
    )

    @AutoSetting(
        key = "playback_loudness_offset_youtube_music_db",
        type = SettingValueType.Int,
        defaultInt = DEFAULT_PLAYBACK_LOUDNESS_SOURCE_OFFSET_DB,
        order = 132,
        normalizer = PlaybackLoudnessSourceOffsetPreference::class
    )
    val playbackLoudnessOffsetYoutubeMusicDb = autoIntSetting(
        key = "playback_loudness_offset_youtube_music_db",
        defaultValue = DEFAULT_PLAYBACK_LOUDNESS_SOURCE_OFFSET_DB,
        titleRes = CoreCommonR.string.settings_playback_loudness_offset_youtube_music
    )

    @AutoSetting(
        key = "playback_loudness_offset_local_db",
        type = SettingValueType.Int,
        defaultInt = DEFAULT_PLAYBACK_LOUDNESS_SOURCE_OFFSET_DB,
        order = 133,
        normalizer = PlaybackLoudnessSourceOffsetPreference::class
    )
    val playbackLoudnessOffsetLocalDb = autoIntSetting(
        key = "playback_loudness_offset_local_db",
        defaultValue = DEFAULT_PLAYBACK_LOUDNESS_SOURCE_OFFSET_DB,
        titleRes = CoreCommonR.string.settings_playback_loudness_offset_local
    )

    @AutoSetting(
        key = "audio_effects_settings",
        type = SettingValueType.String,
        defaultString = "",
        order = 126,
        access = SettingAccessMode.KeyOnly
    )
    val audioEffectsSettings = Unit

    // 卡拉 OK 的响度和性能设置，整体存成一段 JSON
    @AutoSetting(
        key = "karaoke_settings",
        type = SettingValueType.String,
        defaultString = "",
        order = 127,
        ui = SettingUiType.Custom,
        access = SettingAccessMode.KeyOnly
    )
    val karaokeSettings = autoStringSetting(key = "karaoke_settings")

    @AutoSetting(
        key = "keep_last_playback_progress",
        type = SettingValueType.Boolean,
        defaultBoolean = true,
        order = 130,
        ui = SettingUiType.Custom,
        access = SettingAccessMode.KeyOnly
    )
    val keepLastPlaybackProgress = autoSetting(
        titleRes = CoreCommonR.string.settings_keep_last_playback_progress,
        descriptionRes = CoreCommonR.string.settings_keep_last_playback_progress_desc
    )

    @AutoSetting(
        key = "remember_long_form_playback_progress",
        type = SettingValueType.Boolean,
        defaultBoolean = true,
        order = 131,
        ui = SettingUiType.Custom,
        access = SettingAccessMode.KeyOnly
    )
    val rememberLongFormPlaybackProgress = autoSetting(
        titleRes = CoreCommonR.string.settings_remember_long_form_playback_progress,
        descriptionRes = CoreCommonR.string.settings_remember_long_form_playback_progress_desc
    )

    @AutoSetting(
        key = "netease_auto_source_switch",
        type = SettingValueType.Boolean,
        defaultBoolean = false,
        order = 135,
        ui = SettingUiType.Custom,
        access = SettingAccessMode.KeyOnly
    )
    val neteaseAutoSourceSwitch = autoSetting(
        titleRes = CoreCommonR.string.settings_netease_auto_source_switch,
        descriptionRes = CoreCommonR.string.settings_netease_auto_source_switch_desc,
        iconRes = CoreCommonR.drawable.ic_bilibili
    )

    @AutoSetting(
        key = "netease_local_source_fallback",
        type = SettingValueType.Boolean,
        defaultBoolean = false,
        order = 136,
        ui = SettingUiType.Custom,
        access = SettingAccessMode.KeyOnly
    )
    val neteaseLocalSourceFallback = autoSetting(
        titleRes = CoreCommonR.string.settings_netease_local_source_fallback,
        descriptionRes = CoreCommonR.string.settings_netease_local_source_fallback_desc
    )

    @AutoSetting(
        key = "youtube_playback_source",
        type = SettingValueType.String,
        defaultString = DEFAULT_YOUTUBE_PLAYBACK_SOURCE,
        order = 137,
        ui = SettingUiType.Custom,
        normalizer = YouTubePlaybackSourcePreferencePolicy::class,
        access = SettingAccessMode.Wrapped
    )
    val youtubePlaybackSource = autoStringSetting(
        key = "youtube_playback_source",
        defaultValue = DEFAULT_YOUTUBE_PLAYBACK_SOURCE,
        titleRes = CoreCommonR.string.settings_youtube_playback_source,
        descriptionRes = CoreCommonR.string.settings_youtube_playback_source_desc,
        iconRes = CoreCommonR.drawable.ic_youtube
    )

    @AutoSetting(order = 138)
    val biliSponsorBlockEnabled = autoSwitchSetting(
        key = "bili_sponsor_block_enabled",
        defaultValue = false,
        titleRes = CoreCommonR.string.settings_bili_sponsor_block,
        descriptionRes = CoreCommonR.string.settings_bili_sponsor_block_desc,
        icon = AutoSettingIcon.AdsClick
    )

    @AutoSetting(order = 139)
    val trackChorusEnabled = autoSwitchSetting(
        key = "track_chorus_enabled",
        defaultValue = true,
        titleRes = CoreCommonR.string.settings_track_chorus,
        descriptionRes = CoreCommonR.string.settings_track_chorus_desc,
        icon = AutoSettingIcon.AutoAwesome
    )

    @AutoSetting(order = 141)
    val trackMoodEnabled = autoSwitchSetting(
        key = "track_mood_enabled",
        defaultValue = true,
        titleRes = CoreCommonR.string.settings_track_mood,
        descriptionRes = CoreCommonR.string.settings_track_mood_desc,
        icon = AutoSettingIcon.Palette
    )

    @AutoSetting(
        key = "track_insight_source",
        type = SettingValueType.String,
        defaultString = DEFAULT_TRACK_INSIGHT_SOURCE,
        order = 142,
        ui = SettingUiType.Custom,
        normalizer = TrackInsightSourcePolicy::class
    )
    val trackInsightSource = autoStringSetting(
        key = "track_insight_source",
        defaultValue = DEFAULT_TRACK_INSIGHT_SOURCE,
        titleRes = CoreCommonR.string.settings_track_insight_source,
        descriptionRes = CoreCommonR.string.settings_track_insight_source_desc,
        icon = AutoSettingIcon.Analytics
    )

    @AutoSetting(order = 143)
    val autoPrepareSongsEnabled = autoSwitchSetting(
        key = "auto_prepare_songs_enabled",
        defaultValue = false,
        titleRes = CoreCommonR.string.settings_auto_prepare,
        descriptionRes = CoreCommonR.string.settings_auto_prepare_desc,
        icon = AutoSettingIcon.AutoAwesome
    )

    @AutoSetting(order = 144)
    val spatialAudioEnabled = autoSwitchSetting(
        key = "spatial_audio_enabled",
        defaultValue = false,
        titleRes = CoreCommonR.string.settings_spatial_audio,
        descriptionRes = CoreCommonR.string.settings_spatial_audio_desc,
        icon = AutoSettingIcon.AutoAwesome
    )

    @AutoSetting(order = 145)
    val spatialAppRenderEnabled = autoSwitchSetting(
        key = "spatial_app_render_enabled",
        defaultValue = false,
        titleRes = CoreCommonR.string.spatial_app_render,
        descriptionRes = CoreCommonR.string.spatial_app_render_desc,
        icon = AutoSettingIcon.AutoAwesome
    )

    // 空间音频的个人设置，整体存成一段 JSON
    @AutoSetting(
        key = "spatial_taste",
        type = SettingValueType.String,
        defaultString = "",
        order = 146,
        ui = SettingUiType.Custom,
        access = SettingAccessMode.KeyOnly
    )
    val spatialTaste = autoStringSetting(key = "spatial_taste")

    @AutoSetting(
        key = "keep_playback_mode_state",
        type = SettingValueType.Boolean,
        defaultBoolean = true,
        order = 140,
        ui = SettingUiType.Custom,
        access = SettingAccessMode.KeyOnly
    )
    val keepPlaybackModeState = autoSetting(
        titleRes = CoreCommonR.string.settings_keep_playback_mode_state,
        descriptionRes = CoreCommonR.string.settings_keep_playback_mode_state_desc
    )

    @AutoSetting(
        key = "stop_on_bluetooth_disconnect",
        type = SettingValueType.Boolean,
        defaultBoolean = true,
        order = 150,
        ui = SettingUiType.Custom,
        access = SettingAccessMode.KeyOnly
    )
    val stopOnBluetoothDisconnect = autoSetting(
        titleRes = CoreCommonR.string.settings_stop_on_bluetooth_disconnect,
        descriptionRes = CoreCommonR.string.settings_stop_on_bluetooth_disconnect_desc
    )

    @AutoSetting(
        key = "usb_exclusive_playback",
        type = SettingValueType.Boolean,
        defaultBoolean = false,
        order = 160,
        ui = SettingUiType.Custom,
        access = SettingAccessMode.KeyOnly
    )
    val usbExclusivePlayback = autoSetting(
        titleRes = CoreCommonR.string.settings_usb_exclusive_playback,
        descriptionRes = CoreCommonR.string.settings_usb_exclusive_playback_desc
    )

    @AutoSetting(
        key = "usb_exclusive_device_key",
        type = SettingValueType.String,
        defaultString = DEFAULT_USB_EXCLUSIVE_DEVICE_KEY,
        order = 161,
        access = SettingAccessMode.KeyOnly
    )
    val usbExclusiveDeviceKey = Unit

    @AutoSetting(
        key = "usb_exclusive_sample_rate_mode",
        type = SettingValueType.String,
        defaultString = DEFAULT_USB_EXCLUSIVE_SAMPLE_RATE_MODE,
        order = 162,
        access = SettingAccessMode.KeyOnly
    )
    val usbExclusiveSampleRateMode = Unit

    @AutoSetting(
        key = "usb_exclusive_bit_depth_mode",
        type = SettingValueType.String,
        defaultString = DEFAULT_USB_EXCLUSIVE_BIT_DEPTH_MODE,
        order = 163,
        access = SettingAccessMode.KeyOnly
    )
    val usbExclusiveBitDepthMode = Unit

    @AutoSetting(
        key = "usb_exclusive_bit_perfect",
        type = SettingValueType.Boolean,
        defaultBoolean = DEFAULT_USB_EXCLUSIVE_BIT_PERFECT,
        order = 172,
        access = SettingAccessMode.KeyOnly
    )
    val usbExclusiveBitPerfect = Unit

    @AutoSetting(
        key = "usb_exclusive_buffer_profile",
        type = SettingValueType.String,
        defaultString = DEFAULT_USB_EXCLUSIVE_BUFFER_PROFILE,
        order = 164,
        access = SettingAccessMode.KeyOnly
    )
    val usbExclusiveBufferProfile = Unit

    @AutoSetting(
        key = "usb_exclusive_unsupported_format_policy",
        type = SettingValueType.String,
        defaultString = DEFAULT_USB_EXCLUSIVE_UNSUPPORTED_FORMAT_POLICY,
        order = 165,
        access = SettingAccessMode.KeyOnly
    )
    val usbExclusiveUnsupportedFormatPolicy = Unit

    @AutoSetting(
        key = "usb_exclusive_sample_rate_compatibility",
        type = SettingValueType.Boolean,
        defaultBoolean = DEFAULT_USB_EXCLUSIVE_SAMPLE_RATE_COMPATIBILITY,
        order = 166,
        access = SettingAccessMode.KeyOnly
    )
    val usbExclusiveSampleRateCompatibility = Unit

    @AutoSetting(
        key = "usb_exclusive_bit_depth_compatibility",
        type = SettingValueType.Boolean,
        defaultBoolean = DEFAULT_USB_EXCLUSIVE_BIT_DEPTH_COMPATIBILITY,
        order = 167,
        access = SettingAccessMode.KeyOnly
    )
    val usbExclusiveBitDepthCompatibility = Unit

    @AutoSetting(
        key = "usb_exclusive_channel_compatibility",
        type = SettingValueType.Boolean,
        defaultBoolean = DEFAULT_USB_EXCLUSIVE_CHANNEL_COMPATIBILITY,
        order = 168,
        access = SettingAccessMode.KeyOnly
    )
    val usbExclusiveChannelCompatibility = Unit

    @AutoSetting(
        key = "usb_exclusive_foreground_buffer_ms",
        type = SettingValueType.Int,
        defaultInt = DEFAULT_USB_EXCLUSIVE_FOREGROUND_BUFFER_MS,
        order = 169,
        access = SettingAccessMode.KeyOnly
    )
    val usbExclusiveForegroundBufferMs = Unit

    @AutoSetting(
        key = "usb_exclusive_background_buffer_ms",
        type = SettingValueType.Int,
        defaultInt = DEFAULT_USB_EXCLUSIVE_BACKGROUND_BUFFER_MS,
        order = 170,
        access = SettingAccessMode.KeyOnly
    )
    val usbExclusiveBackgroundBufferMs = Unit

    @AutoSetting(
        key = "usb_exclusive_volume_risk_threshold_dbfs",
        type = SettingValueType.Int,
        defaultInt = DEFAULT_USB_EXCLUSIVE_VOLUME_RISK_THRESHOLD_DBFS,
        order = 171,
        access = SettingAccessMode.KeyOnly
    )
    val usbExclusiveVolumeRiskThresholdDbfs = Unit

    @AutoSetting(
        key = "usb_exclusive_floating_keep_alive",
        type = SettingValueType.Boolean,
        defaultBoolean = false,
        order = 173,
        access = SettingAccessMode.KeyOnly
    )
    val usbExclusiveFloatingKeepAlive = Unit

    @AutoSetting(
        key = "allow_mixed_playback",
        type = SettingValueType.Boolean,
        defaultBoolean = false,
        order = 180,
        ui = SettingUiType.Custom,
        access = SettingAccessMode.KeyOnly
    )
    val allowMixedPlayback = autoSetting(
        titleRes = CoreCommonR.string.settings_allow_mixed_playback,
        descriptionRes = CoreCommonR.string.settings_allow_mixed_playback_desc
    )

    @AutoSetting(
        key = "preempt_audio_focus",
        type = SettingValueType.Boolean,
        defaultBoolean = true,
        order = 180,
        ui = SettingUiType.Custom,
        access = SettingAccessMode.KeyOnly
    )
    val preemptAudioFocus = autoSetting(
        titleRes = CoreCommonR.string.settings_preempt_audio_focus,
        descriptionRes = CoreCommonR.string.settings_preempt_audio_focus_desc
    )

    @AutoSetting(order = 181)
    val dislikeListInPlaybackEnabled = autoSwitchSetting(
        key = "dislike_list_in_playback_enabled",
        defaultValue = true,
        titleRes = CoreCommonR.string.settings_dislike_in_playback,
        descriptionRes = CoreCommonR.string.settings_dislike_in_playback_desc,
        icon = AutoSettingIcon.PlaylistPlay
    )

    // 会把收听行为发给第三方平台，必须由用户在账号页主动开启
    @AutoSetting(order = 190, ui = SettingUiType.Custom)
    val neteasePlayHistorySyncEnabled = autoSwitchSetting(
        key = "netease_play_history_sync_enabled",
        defaultValue = false,
        titleRes = CoreCommonR.string.settings_play_history_sync_netease,
        descriptionRes = CoreCommonR.string.settings_play_history_sync_netease_desc,
        iconRes = CoreCommonR.drawable.ic_netease_cloud_music
    )

    @AutoSetting(order = 191, ui = SettingUiType.Custom)
    val biliPlayHistorySyncEnabled = autoSwitchSetting(
        key = "bili_play_history_sync_enabled",
        defaultValue = false,
        titleRes = CoreCommonR.string.settings_play_history_sync_bili,
        descriptionRes = CoreCommonR.string.settings_play_history_sync_bili_desc,
        iconRes = CoreCommonR.drawable.ic_bilibili
    )

    @AutoSetting(order = 192, ui = SettingUiType.Custom)
    val serverPlayHistorySyncEnabled = autoSwitchSetting(
        key = "server_play_history_sync_enabled",
        defaultValue = false,
        titleRes = CoreCommonR.string.settings_play_history_sync_server,
        descriptionRes = CoreCommonR.string.settings_play_history_sync_server_desc,
        icon = AutoSettingIcon.LibraryMusic
    )

    // 会改动服务器上的喜欢列表，必须由用户主动开启
    @AutoSetting(order = 193, ui = SettingUiType.Custom, exportable = false)
    val serverFavoriteSyncEnabled = autoSwitchSetting(
        key = "server_favorite_sync_enabled",
        defaultValue = false,
        titleRes = CoreCommonR.string.settings_server_favorite_sync,
        descriptionRes = CoreCommonR.string.settings_server_favorite_sync_desc,
        iconRes = CoreCommonR.drawable.ic_baseline_favorite_24
    )
}
