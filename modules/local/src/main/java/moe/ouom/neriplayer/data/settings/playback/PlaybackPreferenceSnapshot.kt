package moe.ouom.neriplayer.data.settings.playback

/*
 * NeriPlayer - A unified Android player for streaming music and videos from multiple online platforms.
 * Copyright (C) 2025-2025 NeriPlayer developers
 * https://github.com/cwuom/NeriPlayer
 *
 * This software is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 3 of the License, or
 * (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this software.
 * If not, see <https://www.gnu.org/licenses/>.
 *
 * File: moe.ouom.neriplayer.data.settings/PlaybackPreferenceSnapshot
 * Updated: 2026/4/5
 */

import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.logging.logFailure
import moe.ouom.neriplayer.data.model.settings.playback.DEFAULT_MOBILE_DATA_BILI_AUDIO_QUALITY
import moe.ouom.neriplayer.data.model.settings.playback.DEFAULT_MOBILE_DATA_NETEASE_AUDIO_QUALITY
import moe.ouom.neriplayer.data.model.settings.playback.DEFAULT_MOBILE_DATA_YOUTUBE_AUDIO_QUALITY
import moe.ouom.neriplayer.data.model.settings.playback.PlaybackPreferenceSnapshot
import moe.ouom.neriplayer.data.settings.SettingsKeys
import moe.ouom.neriplayer.data.settings.dataStore
import moe.ouom.neriplayer.data.model.settings.lyrics.DEFAULT_AMLL_TTML_LYRIC_OFFSET_MS
import moe.ouom.neriplayer.data.model.settings.lyrics.DEFAULT_BILI_CC_SUBTITLE_LYRIC_OFFSET_MS
import moe.ouom.neriplayer.data.model.settings.lyrics.DEFAULT_CLOUD_MUSIC_LYRIC_OFFSET_MS
import moe.ouom.neriplayer.data.model.settings.lyrics.DEFAULT_KUGOU_LYRIC_OFFSET_MS
import moe.ouom.neriplayer.data.model.settings.lyrics.DEFAULT_LRCLIB_LYRIC_OFFSET_MS
import moe.ouom.neriplayer.data.model.settings.lyrics.DEFAULT_LYRIC_SOURCE
import moe.ouom.neriplayer.data.model.settings.lyrics.DEFAULT_QQ_MUSIC_LYRIC_OFFSET_MS
import moe.ouom.neriplayer.data.settings.lyrics.LyricSourcePreferencePolicy
import moe.ouom.neriplayer.lyrics.offset.normalizeLyricDefaultOffsetMs
import moe.ouom.neriplayer.data.settings.storage.CacheSizePolicy
import moe.ouom.neriplayer.data.model.settings.usb.DEFAULT_USB_EXCLUSIVE_BACKGROUND_BUFFER_MS
import moe.ouom.neriplayer.data.model.settings.usb.DEFAULT_USB_EXCLUSIVE_BIT_DEPTH_COMPATIBILITY
import moe.ouom.neriplayer.data.model.settings.usb.DEFAULT_USB_EXCLUSIVE_BIT_DEPTH_MODE
import moe.ouom.neriplayer.data.model.settings.usb.DEFAULT_USB_EXCLUSIVE_BIT_PERFECT
import moe.ouom.neriplayer.data.model.settings.usb.DEFAULT_USB_EXCLUSIVE_BUFFER_PROFILE
import moe.ouom.neriplayer.data.model.settings.usb.DEFAULT_USB_EXCLUSIVE_CHANNEL_COMPATIBILITY
import moe.ouom.neriplayer.data.model.settings.usb.DEFAULT_USB_EXCLUSIVE_FOREGROUND_BUFFER_MS
import moe.ouom.neriplayer.data.model.settings.usb.DEFAULT_USB_EXCLUSIVE_SAMPLE_RATE_COMPATIBILITY
import moe.ouom.neriplayer.data.model.settings.usb.DEFAULT_USB_EXCLUSIVE_SAMPLE_RATE_MODE
import moe.ouom.neriplayer.data.model.settings.usb.DEFAULT_USB_EXCLUSIVE_UNSUPPORTED_FORMAT_POLICY
import moe.ouom.neriplayer.data.model.settings.usb.DEFAULT_USB_EXCLUSIVE_VOLUME_RISK_THRESHOLD_DBFS
import moe.ouom.neriplayer.data.model.settings.usb.UsbExclusiveBitDepthMode
import moe.ouom.neriplayer.data.model.settings.usb.UsbExclusiveBufferProfile
import moe.ouom.neriplayer.data.model.settings.usb.UsbExclusivePreferences
import moe.ouom.neriplayer.data.model.settings.usb.UsbExclusiveSampleRateMode
import moe.ouom.neriplayer.data.model.settings.usb.UsbExclusiveUnsupportedFormatPolicy
import moe.ouom.neriplayer.data.model.settings.usb.normalizeUsbExclusiveBackgroundBufferMs
import moe.ouom.neriplayer.data.model.settings.usb.normalizeUsbExclusiveDeviceKey
import moe.ouom.neriplayer.data.model.settings.usb.normalizeUsbExclusiveForegroundBufferMs
import moe.ouom.neriplayer.data.model.settings.usb.normalizeUsbExclusiveVolumeRiskThresholdDbfs
import moe.ouom.neriplayer.data.settings.usb.putUsbExclusivePreferences
import moe.ouom.neriplayer.data.settings.usb.readUsbExclusivePreferences
import moe.ouom.neriplayer.data.settings.usb.toUsbExclusivePreferences
import android.content.Context
import android.content.SharedPreferences
import androidx.datastore.preferences.core.Preferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.data.model.playback.DEFAULT_PLAYBACK_LOUDNESS_GAIN_MB
import moe.ouom.neriplayer.data.model.playback.DEFAULT_PLAYBACK_PITCH
import moe.ouom.neriplayer.data.model.playback.DEFAULT_PLAYBACK_SPEED
import moe.ouom.neriplayer.data.model.playback.DEFAULT_PLAYBACK_VOLUME_BALANCE
import moe.ouom.neriplayer.data.model.playback.PlaybackEqualizerPresetId
import moe.ouom.neriplayer.data.model.playback.PlaybackSoundConfig
import moe.ouom.neriplayer.data.model.playback.decodePlaybackEqualizerBandLevels
import moe.ouom.neriplayer.data.model.playback.encodePlaybackEqualizerBandLevels
import moe.ouom.neriplayer.data.model.playback.normalizePlaybackLoudnessGainMb
import moe.ouom.neriplayer.data.model.playback.normalizePlaybackPitch
import moe.ouom.neriplayer.data.model.playback.normalizePlaybackSpeed
import moe.ouom.neriplayer.data.model.playback.normalizePlaybackVolumeBalance
import moe.ouom.neriplayer.data.model.playback.effects.AudioEffectsSettings
import moe.ouom.neriplayer.data.model.playback.effects.resolveAudioEffectsSettings
import androidx.core.content.edit

private const val PLAYBACK_SNAPSHOT_PREFS = "playback_snapshot_cache"
private const val PLAYBACK_SNAPSHOT_SCHEMA_VERSION = 5
private const val PLAYBACK_SNAPSHOT_SCHEMA_VERSION_KEY = "schema_version"
private const val PLAYBACK_SNAPSHOT_READY_KEY = "ready"
private const val PLAYBACK_AUDIO_QUALITY_KEY = "audio_quality"
private const val PLAYBACK_YOUTUBE_AUDIO_QUALITY_KEY = "youtube_audio_quality"
private const val PLAYBACK_BILI_AUDIO_QUALITY_KEY = "bili_audio_quality"
private const val PLAYBACK_MOBILE_DATA_DOWNGRADE_QUALITY_KEY = "mobile_data_downgrade_quality"
private const val PLAYBACK_MOBILE_DATA_FOLLOW_DEFAULT_AUDIO_QUALITY_KEY =
    "mobile_data_follow_default_audio_quality"
private const val PLAYBACK_MOBILE_DATA_NETEASE_AUDIO_QUALITY_KEY =
    "mobile_data_netease_audio_quality"
private const val PLAYBACK_MOBILE_DATA_YOUTUBE_AUDIO_QUALITY_KEY =
    "mobile_data_youtube_audio_quality"
private const val PLAYBACK_MOBILE_DATA_BILI_AUDIO_QUALITY_KEY =
    "mobile_data_bili_audio_quality"
private const val PLAYBACK_KEEP_PROGRESS_KEY = "keep_last_playback_progress"
private const val PLAYBACK_REMEMBER_LONG_FORM_PROGRESS_KEY =
    "remember_long_form_playback_progress"
private const val PLAYBACK_KEEP_MODE_STATE_KEY = "keep_playback_mode_state"
private const val PLAYBACK_NETEASE_AUTO_SOURCE_SWITCH_KEY = "netease_auto_source_switch"
private const val PLAYBACK_NETEASE_LOCAL_SOURCE_FALLBACK_KEY = "netease_local_source_fallback"
private const val PLAYBACK_FADE_IN_KEY = "playback_fade_in"
private const val PLAYBACK_CROSSFADE_NEXT_KEY = "playback_crossfade_next"
private const val PLAYBACK_SLEEP_TIMER_FINISH_CURRENT_ON_EXPIRY_KEY =
    "playback_sleep_timer_finish_current_on_expiry"
private const val PLAYBACK_FADE_IN_DURATION_KEY = "playback_fade_in_duration_ms"
private const val PLAYBACK_FADE_OUT_DURATION_KEY = "playback_fade_out_duration_ms"
private const val PLAYBACK_CROSSFADE_IN_DURATION_KEY = "playback_crossfade_in_duration_ms"
private const val PLAYBACK_CROSSFADE_OUT_DURATION_KEY = "playback_crossfade_out_duration_ms"
private const val PLAYBACK_SPEED_KEY = "playback_speed"
private const val PLAYBACK_PITCH_KEY = "playback_pitch"
private const val PLAYBACK_LOUDNESS_KEY = "playback_loudness_gain_mb"
private const val PLAYBACK_VOLUME_BALANCE_KEY = "playback_volume_balance"
private const val PLAYBACK_VOLUME_NORMALIZATION_KEY = "playback_volume_normalization_enabled"
private const val PLAYBACK_HIGH_RESOLUTION_OUTPUT_KEY =
    "playback_high_resolution_output_enabled"
private const val PLAYBACK_EQUALIZER_ENABLED_KEY = "playback_equalizer_enabled"
private const val PLAYBACK_EQUALIZER_PRESET_KEY = "playback_equalizer_preset"
private const val PLAYBACK_EQUALIZER_LEVELS_KEY = "playback_equalizer_custom_band_levels"
private const val PLAYBACK_AUDIO_EFFECTS_SETTINGS_KEY = "audio_effects_settings"
private const val PLAYBACK_STOP_ON_BLUETOOTH_KEY = "stop_on_bluetooth_disconnect"
private const val PLAYBACK_USB_EXCLUSIVE_KEY = "usb_exclusive_playback"
private const val PLAYBACK_USB_EXCLUSIVE_DEVICE_KEY = "usb_exclusive_device_key"
private const val PLAYBACK_USB_EXCLUSIVE_BIT_PERFECT_KEY = "usb_exclusive_bit_perfect"
private const val PLAYBACK_ALLOW_MIXED_KEY = "allow_mixed_playback"
private const val PLAYBACK_PREEMPT_AUDIO_FOCUS_KEY = "preempt_audio_focus"
private const val PLAYBACK_MAX_CACHE_SIZE_BYTES_KEY = "max_cache_size_bytes"
private const val PLAYBACK_CLOUD_MUSIC_LYRIC_OFFSET_KEY = "cloud_music_lyric_default_offset_ms"
private const val PLAYBACK_QQ_MUSIC_LYRIC_OFFSET_KEY = "qq_music_lyric_default_offset_ms"
private const val PLAYBACK_KUGOU_LYRIC_OFFSET_KEY = "kugou_lyric_default_offset_ms"
private const val PLAYBACK_LRCLIB_LYRIC_OFFSET_KEY = "lrclib_lyric_default_offset_ms"
private const val PLAYBACK_AMLL_TTML_LYRIC_OFFSET_KEY = "amll_ttml_lyric_default_offset_ms"
private const val PLAYBACK_BILI_CC_SUBTITLE_LYRIC_OFFSET_KEY = "bili_cc_subtitle_lyric_default_offset_ms"
private const val PLAYBACK_LYRICON_ENABLED_KEY = "lyricon_enabled"
private const val PLAYBACK_AMLL_LYRICS_ENABLED_KEY = "amll_lyrics_enabled"
private const val PLAYBACK_PREFER_WORD_TIMED_LYRICS_KEY = "prefer_word_timed_lyrics"
private const val PLAYBACK_DEFAULT_LYRIC_SOURCE_KEY = "default_lyric_source"
private const val TAG = "PlaybackPreferences"
private val playbackPreferenceSnapshotWarmScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
private val playbackPreferenceSnapshotWarmLock = Any()
private val playbackPreferenceSnapshotPersistenceLock = Any()

@Volatile
private var playbackPreferenceSnapshotWarmScheduled = false

suspend fun readPlaybackPreferenceSnapshot(context: Context): PlaybackPreferenceSnapshot {
    return runCatching {
        context.dataStore.data.first().toPlaybackPreferenceSnapshot()
    }.logFailure(TAG) { "Failed to load playback settings, using the cached or default values" }.getOrElse {
        readCachedPlaybackPreferenceSnapshot(context) ?: PlaybackPreferenceSnapshot()
    }.also { snapshot ->
        persistPlaybackPreferenceSnapshot(context, snapshot)
    }
}

fun readPlaybackPreferenceSnapshotSync(context: Context): PlaybackPreferenceSnapshot {
    readPlaybackPreferenceSnapshotCached(context)?.let { return it }
    schedulePlaybackPreferenceSnapshotWarm(context.applicationContext ?: context)
    return PlaybackPreferenceSnapshot()
}

fun readPlaybackPreferenceSnapshotCached(context: Context): PlaybackPreferenceSnapshot? {
    return readCachedPlaybackPreferenceSnapshot(context)
}

private fun schedulePlaybackPreferenceSnapshotWarm(context: Context) {
    if (readCachedPlaybackPreferenceSnapshot(context) != null) {
        return
    }
    synchronized(playbackPreferenceSnapshotWarmLock) {
        if (playbackPreferenceSnapshotWarmScheduled) {
            return
        }
        playbackPreferenceSnapshotWarmScheduled = true
    }
    NPLogger.i(TAG, "No cached playback settings yet, using default quality and lyric settings until they load")
    playbackPreferenceSnapshotWarmScope.launch {
        try {
            val snapshot = context.dataStore.data.first().toPlaybackPreferenceSnapshot()
            persistPlaybackPreferenceSnapshot(context, snapshot)
        } catch (error: Exception) {
            // 这里只做后台补热，失败时继续让调用方走默认值
            NPLogger.w(TAG, "Failed to warm playback settings, playback keeps using defaults", error)
        } finally {
            playbackPreferenceSnapshotWarmScheduled = false
        }
    }
}

internal suspend fun updatePlaybackPreferenceSnapshot(
    context: Context,
    transform: (PlaybackPreferenceSnapshot) -> PlaybackPreferenceSnapshot
) {
    val currentSnapshot = runCatching {
        context.dataStore.data.first().toPlaybackPreferenceSnapshot()
    }.logFailure(TAG) { "Failed to load playback settings, using the cached or default values" }.getOrElse {
        readCachedPlaybackPreferenceSnapshot(context) ?: PlaybackPreferenceSnapshot()
    }
    persistPlaybackPreferenceSnapshot(context, transform(currentSnapshot))
}

fun persistPlaybackPreferenceSnapshot(
    context: Context,
    snapshot: PlaybackPreferenceSnapshot
) {
    synchronized(playbackPreferenceSnapshotPersistenceLock) {
        val normalizedSnapshot = snapshot.sanitized()
        val matchesCache = runCatching {
            readCachedPlaybackPreferenceSnapshot(context) == normalizedSnapshot
        }.getOrDefault(false)
        if (matchesCache) return@synchronized
        persistNormalizedPlaybackPreferenceSnapshot(context, normalizedSnapshot)
    }
}

private fun persistNormalizedPlaybackPreferenceSnapshot(
    context: Context,
    normalizedSnapshot: PlaybackPreferenceSnapshot
) {
    val encodedBandLevels = encodePlaybackEqualizerBandLevels(
        normalizedSnapshot.playbackEqualizerCustomBandLevels
    )
    context.getSharedPreferences(PLAYBACK_SNAPSHOT_PREFS, Context.MODE_PRIVATE)
        .edit {
            putBoolean(PLAYBACK_SNAPSHOT_READY_KEY, true)
                .putInt(PLAYBACK_SNAPSHOT_SCHEMA_VERSION_KEY, PLAYBACK_SNAPSHOT_SCHEMA_VERSION)
                .putString(PLAYBACK_AUDIO_QUALITY_KEY, normalizedSnapshot.audioQuality)
                .putString(
                    PLAYBACK_YOUTUBE_AUDIO_QUALITY_KEY,
                    normalizedSnapshot.youtubeAudioQuality
                )
                .putString(PLAYBACK_BILI_AUDIO_QUALITY_KEY, normalizedSnapshot.biliAudioQuality)
                .putBoolean(
                    PLAYBACK_MOBILE_DATA_FOLLOW_DEFAULT_AUDIO_QUALITY_KEY,
                    normalizedSnapshot.mobileDataFollowDefaultAudioQuality
                )
                .putString(
                    PLAYBACK_MOBILE_DATA_NETEASE_AUDIO_QUALITY_KEY,
                    normalizedSnapshot.mobileDataNeteaseAudioQuality
                )
                .putString(
                    PLAYBACK_MOBILE_DATA_YOUTUBE_AUDIO_QUALITY_KEY,
                    normalizedSnapshot.mobileDataYouTubeAudioQuality
                )
                .putString(
                    PLAYBACK_MOBILE_DATA_BILI_AUDIO_QUALITY_KEY,
                    normalizedSnapshot.mobileDataBiliAudioQuality
                )
                .putBoolean(PLAYBACK_KEEP_PROGRESS_KEY, normalizedSnapshot.keepLastPlaybackProgress)
                .putBoolean(
                    PLAYBACK_REMEMBER_LONG_FORM_PROGRESS_KEY,
                    normalizedSnapshot.rememberLongFormPlaybackProgress
                )
                .putBoolean(PLAYBACK_KEEP_MODE_STATE_KEY, normalizedSnapshot.keepPlaybackModeState)
                .putBoolean(
                    PLAYBACK_NETEASE_AUTO_SOURCE_SWITCH_KEY,
                    normalizedSnapshot.neteaseAutoSourceSwitch
                )
                .putBoolean(
                    PLAYBACK_NETEASE_LOCAL_SOURCE_FALLBACK_KEY,
                    normalizedSnapshot.neteaseLocalSourceFallback
                )
                .putBoolean(PLAYBACK_FADE_IN_KEY, normalizedSnapshot.playbackFadeIn)
                .putBoolean(PLAYBACK_CROSSFADE_NEXT_KEY, normalizedSnapshot.playbackCrossfadeNext)
                .putBoolean(
                    PLAYBACK_SLEEP_TIMER_FINISH_CURRENT_ON_EXPIRY_KEY,
                    normalizedSnapshot.sleepTimerFinishCurrentOnExpiry
                )
                .putLong(PLAYBACK_FADE_IN_DURATION_KEY, normalizedSnapshot.playbackFadeInDurationMs)
                .putLong(
                    PLAYBACK_FADE_OUT_DURATION_KEY,
                    normalizedSnapshot.playbackFadeOutDurationMs
                )
                .putLong(
                    PLAYBACK_CROSSFADE_IN_DURATION_KEY,
                    normalizedSnapshot.playbackCrossfadeInDurationMs
                )
                .putLong(
                    PLAYBACK_CROSSFADE_OUT_DURATION_KEY,
                    normalizedSnapshot.playbackCrossfadeOutDurationMs
                )
                .putFloat(PLAYBACK_SPEED_KEY, normalizedSnapshot.playbackSpeed)
                .putFloat(PLAYBACK_PITCH_KEY, normalizedSnapshot.playbackPitch)
                .putInt(PLAYBACK_LOUDNESS_KEY, normalizedSnapshot.playbackLoudnessGainMb)
                .putFloat(PLAYBACK_VOLUME_BALANCE_KEY, normalizedSnapshot.playbackVolumeBalance)
                .putBoolean(
                    PLAYBACK_VOLUME_NORMALIZATION_KEY,
                    normalizedSnapshot.playbackVolumeNormalizationEnabled
                )
                .putBoolean(
                    PLAYBACK_HIGH_RESOLUTION_OUTPUT_KEY,
                    normalizedSnapshot.playbackHighResolutionOutputEnabled
                )
                .putBoolean(
                    PLAYBACK_EQUALIZER_ENABLED_KEY,
                    normalizedSnapshot.playbackEqualizerEnabled
                )
                .putString(
                    PLAYBACK_EQUALIZER_PRESET_KEY,
                    normalizedSnapshot.playbackEqualizerPreset
                )
                .putString(PLAYBACK_EQUALIZER_LEVELS_KEY, encodedBandLevels)
                .putString(
                    PLAYBACK_AUDIO_EFFECTS_SETTINGS_KEY,
                    normalizedSnapshot.audioEffectsSettingsJson
                )
                .putBoolean(
                    PLAYBACK_STOP_ON_BLUETOOTH_KEY,
                    normalizedSnapshot.stopOnBluetoothDisconnect
                )
                .putBoolean(
                    PLAYBACK_USB_EXCLUSIVE_KEY,
                    normalizedSnapshot.usbExclusivePlayback
                )
                .putString(
                    PLAYBACK_USB_EXCLUSIVE_DEVICE_KEY,
                    normalizedSnapshot.usbExclusiveDeviceKey
                )
                .putBoolean(
                    PLAYBACK_USB_EXCLUSIVE_BIT_PERFECT_KEY,
                    normalizedSnapshot.usbExclusiveBitPerfect
                )
                .putUsbExclusivePreferences(normalizedSnapshot.toUsbExclusivePreferences())
                .putBoolean(PLAYBACK_ALLOW_MIXED_KEY, normalizedSnapshot.allowMixedPlayback)
                .putBoolean(
                    PLAYBACK_PREEMPT_AUDIO_FOCUS_KEY,
                    normalizedSnapshot.preemptAudioFocus
                )
                .putLong(
                    PLAYBACK_CLOUD_MUSIC_LYRIC_OFFSET_KEY,
                    normalizedSnapshot.cloudMusicLyricDefaultOffsetMs
                )
                .putLong(
                    PLAYBACK_QQ_MUSIC_LYRIC_OFFSET_KEY,
                    normalizedSnapshot.qqMusicLyricDefaultOffsetMs
                )
                .putLong(
                    PLAYBACK_KUGOU_LYRIC_OFFSET_KEY,
                    normalizedSnapshot.kugouLyricDefaultOffsetMs
                )
                .putLong(
                    PLAYBACK_LRCLIB_LYRIC_OFFSET_KEY,
                    normalizedSnapshot.lrclibLyricDefaultOffsetMs
                )
                .putLong(
                    PLAYBACK_AMLL_TTML_LYRIC_OFFSET_KEY,
                    normalizedSnapshot.amllTtmlLyricDefaultOffsetMs
                )
                .putLong(
                    PLAYBACK_BILI_CC_SUBTITLE_LYRIC_OFFSET_KEY,
                    normalizedSnapshot.biliCcSubtitleLyricDefaultOffsetMs
                )
                .putBoolean(PLAYBACK_LYRICON_ENABLED_KEY, normalizedSnapshot.lyriconEnabled)
                .putBoolean(
                    PLAYBACK_AMLL_LYRICS_ENABLED_KEY,
                    normalizedSnapshot.amllLyricsEnabled
                )
                .putBoolean(
                    PLAYBACK_PREFER_WORD_TIMED_LYRICS_KEY,
                    normalizedSnapshot.preferWordTimedLyrics
                )
                .putString(
                    PLAYBACK_DEFAULT_LYRIC_SOURCE_KEY,
                    normalizedSnapshot.defaultLyricSource
                )
                .putLong(PLAYBACK_MAX_CACHE_SIZE_BYTES_KEY, normalizedSnapshot.maxCacheSizeBytes)
        }
}

fun Preferences.toPlaybackPreferenceSnapshot(): PlaybackPreferenceSnapshot {
    val legacyMobileDataQuality = this[SettingsKeys.MOBILE_DATA_DOWNGRADE_QUALITY]
    return PlaybackPreferenceSnapshot(
        audioQuality = valueOr(SettingsKeys.AUDIO_QUALITY, "exhigh"),
        youtubeAudioQuality = valueOr(SettingsKeys.YOUTUBE_AUDIO_QUALITY, "high"),
        biliAudioQuality = valueOr(SettingsKeys.BILI_AUDIO_QUALITY, "high"),
        mobileDataFollowDefaultAudioQuality = valueOr(
            SettingsKeys.MOBILE_DATA_FOLLOW_DEFAULT_AUDIO_QUALITY,
            legacyMobileDataFollowsDefaultQuality(legacyMobileDataQuality)
        ),
        mobileDataNeteaseAudioQuality = normalizeMobileDataNeteaseAudioQuality(
            valueOrNullable(
                SettingsKeys.MOBILE_DATA_NETEASE_AUDIO_QUALITY,
                resolveLegacyMobileDataNeteaseAudioQuality(legacyMobileDataQuality)
            )
        ),
        mobileDataYouTubeAudioQuality = normalizeMobileDataYouTubeAudioQuality(
            valueOrNullable(
                SettingsKeys.MOBILE_DATA_YOUTUBE_AUDIO_QUALITY,
                resolveLegacyMobileDataYouTubeAudioQuality(legacyMobileDataQuality)
            )
        ),
        mobileDataBiliAudioQuality = normalizeMobileDataBiliAudioQuality(
            valueOrNullable(
                SettingsKeys.MOBILE_DATA_BILI_AUDIO_QUALITY,
                resolveLegacyMobileDataBiliAudioQuality(legacyMobileDataQuality)
            )
        ),
        keepLastPlaybackProgress = valueOr(SettingsKeys.KEEP_LAST_PLAYBACK_PROGRESS, true),
        rememberLongFormPlaybackProgress = valueOr(SettingsKeys.REMEMBER_LONG_FORM_PLAYBACK_PROGRESS, true),
        keepPlaybackModeState = valueOr(SettingsKeys.KEEP_PLAYBACK_MODE_STATE, true),
        neteaseAutoSourceSwitch = valueOr(SettingsKeys.NETEASE_AUTO_SOURCE_SWITCH, false),
        neteaseLocalSourceFallback = valueOr(SettingsKeys.NETEASE_LOCAL_SOURCE_FALLBACK, false),
        playbackFadeIn = valueOr(SettingsKeys.PLAYBACK_FADE_IN, true),
        playbackCrossfadeNext = valueOr(SettingsKeys.PLAYBACK_CROSSFADE_NEXT, true),
        sleepTimerFinishCurrentOnExpiry = valueOr(SettingsKeys.PLAYBACK_SLEEP_TIMER_FINISH_CURRENT_ON_EXPIRY, false),
        playbackFadeInDurationMs = valueOr(SettingsKeys.PLAYBACK_FADE_IN_DURATION_MS, 500L),
        playbackFadeOutDurationMs = valueOr(SettingsKeys.PLAYBACK_FADE_OUT_DURATION_MS, 500L),
        playbackCrossfadeInDurationMs = valueOr(SettingsKeys.PLAYBACK_CROSSFADE_IN_DURATION_MS, 500L),
        playbackCrossfadeOutDurationMs = valueOr(SettingsKeys.PLAYBACK_CROSSFADE_OUT_DURATION_MS, 500L),
        playbackSpeed = valueOr(SettingsKeys.PLAYBACK_SPEED, DEFAULT_PLAYBACK_SPEED),
        playbackPitch = valueOr(SettingsKeys.PLAYBACK_PITCH, DEFAULT_PLAYBACK_PITCH),
        playbackLoudnessGainMb = valueOr(SettingsKeys.PLAYBACK_LOUDNESS_GAIN_MB, DEFAULT_PLAYBACK_LOUDNESS_GAIN_MB),
        playbackVolumeBalance = valueOr(SettingsKeys.PLAYBACK_VOLUME_BALANCE, DEFAULT_PLAYBACK_VOLUME_BALANCE),
        playbackVolumeNormalizationEnabled = valueOr(SettingsKeys.PLAYBACK_VOLUME_NORMALIZATION_ENABLED, false),
        playbackHighResolutionOutputEnabled = valueOr(SettingsKeys.PLAYBACK_HIGH_RESOLUTION_OUTPUT_ENABLED, false),
        playbackEqualizerEnabled = valueOr(SettingsKeys.PLAYBACK_EQUALIZER_ENABLED, false),
        playbackEqualizerPreset = valueOr(SettingsKeys.PLAYBACK_EQUALIZER_PRESET, PlaybackEqualizerPresetId.FLAT),
        playbackEqualizerCustomBandLevels = decodePlaybackEqualizerBandLevels(
            this[SettingsKeys.PLAYBACK_EQUALIZER_CUSTOM_BAND_LEVELS]
        ),
        audioEffectsSettingsJson = valueOr(SettingsKeys.AUDIO_EFFECTS_SETTINGS, ""),
        stopOnBluetoothDisconnect = valueOr(SettingsKeys.STOP_ON_BLUETOOTH_DISCONNECT, true),
        usbExclusivePlayback = valueOr(SettingsKeys.USB_EXCLUSIVE_PLAYBACK, false),
        usbExclusiveDeviceKey = normalizeUsbExclusiveDeviceKey(
            this[SettingsKeys.USB_EXCLUSIVE_DEVICE_KEY]
        ),
        usbExclusiveSampleRateMode =
            valueOr(SettingsKeys.USB_EXCLUSIVE_SAMPLE_RATE_MODE, DEFAULT_USB_EXCLUSIVE_SAMPLE_RATE_MODE),
        usbExclusiveBitDepthMode =
            valueOr(SettingsKeys.USB_EXCLUSIVE_BIT_DEPTH_MODE, DEFAULT_USB_EXCLUSIVE_BIT_DEPTH_MODE),
        usbExclusiveBitPerfect = valueOr(SettingsKeys.USB_EXCLUSIVE_BIT_PERFECT, DEFAULT_USB_EXCLUSIVE_BIT_PERFECT),
        usbExclusiveBufferProfile =
            valueOr(SettingsKeys.USB_EXCLUSIVE_BUFFER_PROFILE, DEFAULT_USB_EXCLUSIVE_BUFFER_PROFILE),
        usbExclusiveUnsupportedFormatPolicy = valueOr(
            SettingsKeys.USB_EXCLUSIVE_UNSUPPORTED_FORMAT_POLICY,
            DEFAULT_USB_EXCLUSIVE_UNSUPPORTED_FORMAT_POLICY
        ),
        usbExclusiveSampleRateCompatibility = valueOr(
            SettingsKeys.USB_EXCLUSIVE_SAMPLE_RATE_COMPATIBILITY,
            DEFAULT_USB_EXCLUSIVE_SAMPLE_RATE_COMPATIBILITY
        ),
        usbExclusiveBitDepthCompatibility =
            valueOr(SettingsKeys.USB_EXCLUSIVE_BIT_DEPTH_COMPATIBILITY, DEFAULT_USB_EXCLUSIVE_BIT_DEPTH_COMPATIBILITY),
        usbExclusiveChannelCompatibility =
            valueOr(SettingsKeys.USB_EXCLUSIVE_CHANNEL_COMPATIBILITY, DEFAULT_USB_EXCLUSIVE_CHANNEL_COMPATIBILITY),
        usbExclusiveForegroundBufferMs =
            valueOr(SettingsKeys.USB_EXCLUSIVE_FOREGROUND_BUFFER_MS, DEFAULT_USB_EXCLUSIVE_FOREGROUND_BUFFER_MS),
        usbExclusiveBackgroundBufferMs =
            valueOr(SettingsKeys.USB_EXCLUSIVE_BACKGROUND_BUFFER_MS, DEFAULT_USB_EXCLUSIVE_BACKGROUND_BUFFER_MS),
        usbExclusiveVolumeRiskThresholdDbfs = valueOr(
            SettingsKeys.USB_EXCLUSIVE_VOLUME_RISK_THRESHOLD_DBFS,
            DEFAULT_USB_EXCLUSIVE_VOLUME_RISK_THRESHOLD_DBFS
        ),
        allowMixedPlayback = valueOr(SettingsKeys.ALLOW_MIXED_PLAYBACK, false),
        preemptAudioFocus = valueOr(SettingsKeys.PREEMPT_AUDIO_FOCUS, true),
        cloudMusicLyricDefaultOffsetMs =
            valueOr(SettingsKeys.CLOUD_MUSIC_LYRIC_DEFAULT_OFFSET_MS, DEFAULT_CLOUD_MUSIC_LYRIC_OFFSET_MS),
        qqMusicLyricDefaultOffsetMs =
            valueOr(SettingsKeys.QQ_MUSIC_LYRIC_DEFAULT_OFFSET_MS, DEFAULT_QQ_MUSIC_LYRIC_OFFSET_MS),
        kugouLyricDefaultOffsetMs = valueOr(SettingsKeys.KUGOU_LYRIC_DEFAULT_OFFSET_MS, DEFAULT_KUGOU_LYRIC_OFFSET_MS),
        lrclibLyricDefaultOffsetMs =
            valueOr(SettingsKeys.LRCLIB_LYRIC_DEFAULT_OFFSET_MS, DEFAULT_LRCLIB_LYRIC_OFFSET_MS),
        amllTtmlLyricDefaultOffsetMs =
            valueOr(SettingsKeys.AMLL_TTML_LYRIC_DEFAULT_OFFSET_MS, DEFAULT_AMLL_TTML_LYRIC_OFFSET_MS),
        biliCcSubtitleLyricDefaultOffsetMs =
            valueOr(
                SettingsKeys.BILI_CC_SUBTITLE_LYRIC_DEFAULT_OFFSET_MS,
                DEFAULT_BILI_CC_SUBTITLE_LYRIC_OFFSET_MS
            ),
        lyriconEnabled = valueOr(SettingsKeys.LYRICON_ENABLED, false),
        amllLyricsEnabled = valueOr(SettingsKeys.AMLL_LYRICS_ENABLED, true),
        preferWordTimedLyrics = valueOr(SettingsKeys.PREFER_WORD_TIMED_LYRICS, true),
        defaultLyricSource = valueOr(SettingsKeys.DEFAULT_LYRIC_SOURCE, DEFAULT_LYRIC_SOURCE),
        maxCacheSizeBytes = valueOr(SettingsKeys.MAX_CACHE_SIZE_BYTES, CacheSizePolicy.DEFAULT_CACHE_SIZE_BYTES)
    ).sanitized()
}

private fun readCachedPlaybackPreferenceSnapshot(context: Context): PlaybackPreferenceSnapshot? {
    val prefs = context.getSharedPreferences(PLAYBACK_SNAPSHOT_PREFS, Context.MODE_PRIVATE)
    return prefs.takeIf(::hasCurrentPlaybackSnapshot)?.toCachedPlaybackPreferenceSnapshot()
}

private fun hasCurrentPlaybackSnapshot(prefs: SharedPreferences): Boolean =
    prefs.getBoolean(PLAYBACK_SNAPSHOT_READY_KEY, false) &&
        prefs.getInt(PLAYBACK_SNAPSHOT_SCHEMA_VERSION_KEY, 1) >= PLAYBACK_SNAPSHOT_SCHEMA_VERSION

private fun SharedPreferences.toCachedPlaybackPreferenceSnapshot(): PlaybackPreferenceSnapshot {
    val prefs = this
    val legacyMobileDataQuality = prefs.getString(
        PLAYBACK_MOBILE_DATA_DOWNGRADE_QUALITY_KEY,
        null
    )
    val usbExclusivePreferences = prefs.readUsbExclusivePreferences()
    return PlaybackPreferenceSnapshot(
        audioQuality = prefs.stringOr(PLAYBACK_AUDIO_QUALITY_KEY, "exhigh"),
        youtubeAudioQuality = prefs.stringOr(PLAYBACK_YOUTUBE_AUDIO_QUALITY_KEY, "high"),
        biliAudioQuality = prefs.stringOr(PLAYBACK_BILI_AUDIO_QUALITY_KEY, "high"),
        mobileDataFollowDefaultAudioQuality = prefs.cachedMobileDataFollowsDefaultQuality(legacyMobileDataQuality),
        mobileDataNeteaseAudioQuality = normalizeMobileDataNeteaseAudioQuality(
            prefs.storedStringOr(
                PLAYBACK_MOBILE_DATA_NETEASE_AUDIO_QUALITY_KEY,
                DEFAULT_MOBILE_DATA_NETEASE_AUDIO_QUALITY,
                resolveLegacyMobileDataNeteaseAudioQuality(legacyMobileDataQuality)
            )
        ),
        mobileDataYouTubeAudioQuality = normalizeMobileDataYouTubeAudioQuality(
            prefs.storedStringOr(
                PLAYBACK_MOBILE_DATA_YOUTUBE_AUDIO_QUALITY_KEY,
                DEFAULT_MOBILE_DATA_YOUTUBE_AUDIO_QUALITY,
                resolveLegacyMobileDataYouTubeAudioQuality(legacyMobileDataQuality)
            )
        ),
        mobileDataBiliAudioQuality = normalizeMobileDataBiliAudioQuality(
            prefs.storedStringOr(
                PLAYBACK_MOBILE_DATA_BILI_AUDIO_QUALITY_KEY,
                DEFAULT_MOBILE_DATA_BILI_AUDIO_QUALITY,
                resolveLegacyMobileDataBiliAudioQuality(legacyMobileDataQuality)
            )
        ),
        keepLastPlaybackProgress = prefs.getBoolean(PLAYBACK_KEEP_PROGRESS_KEY, true),
        rememberLongFormPlaybackProgress = prefs.getBoolean(
            PLAYBACK_REMEMBER_LONG_FORM_PROGRESS_KEY,
            true
        ),
        keepPlaybackModeState = prefs.getBoolean(PLAYBACK_KEEP_MODE_STATE_KEY, true),
        neteaseAutoSourceSwitch =
            prefs.getBoolean(PLAYBACK_NETEASE_AUTO_SOURCE_SWITCH_KEY, false),
        neteaseLocalSourceFallback =
            prefs.getBoolean(PLAYBACK_NETEASE_LOCAL_SOURCE_FALLBACK_KEY, false),
        playbackFadeIn = prefs.getBoolean(PLAYBACK_FADE_IN_KEY, true),
        playbackCrossfadeNext = prefs.getBoolean(PLAYBACK_CROSSFADE_NEXT_KEY, true),
        sleepTimerFinishCurrentOnExpiry = prefs.getBoolean(
            PLAYBACK_SLEEP_TIMER_FINISH_CURRENT_ON_EXPIRY_KEY,
            false
        ),
        playbackFadeInDurationMs = prefs.getLong(PLAYBACK_FADE_IN_DURATION_KEY, 500L),
        playbackFadeOutDurationMs = prefs.getLong(PLAYBACK_FADE_OUT_DURATION_KEY, 500L),
        playbackCrossfadeInDurationMs =
            prefs.getLong(PLAYBACK_CROSSFADE_IN_DURATION_KEY, 500L),
        playbackCrossfadeOutDurationMs =
            prefs.getLong(PLAYBACK_CROSSFADE_OUT_DURATION_KEY, 500L),
        playbackSpeed = prefs.getFloat(PLAYBACK_SPEED_KEY, DEFAULT_PLAYBACK_SPEED),
        playbackPitch = prefs.getFloat(PLAYBACK_PITCH_KEY, DEFAULT_PLAYBACK_PITCH),
        playbackLoudnessGainMb = prefs.getInt(
            PLAYBACK_LOUDNESS_KEY,
            DEFAULT_PLAYBACK_LOUDNESS_GAIN_MB
        ),
        playbackVolumeBalance = prefs.getFloat(
            PLAYBACK_VOLUME_BALANCE_KEY,
            DEFAULT_PLAYBACK_VOLUME_BALANCE
        ),
        playbackVolumeNormalizationEnabled = prefs.getBoolean(
            PLAYBACK_VOLUME_NORMALIZATION_KEY,
            false
        ),
        playbackHighResolutionOutputEnabled = prefs.getBoolean(
            PLAYBACK_HIGH_RESOLUTION_OUTPUT_KEY,
            false
        ),
        playbackEqualizerEnabled =
            prefs.getBoolean(PLAYBACK_EQUALIZER_ENABLED_KEY, false),
        playbackEqualizerPreset = prefs.stringOr(PLAYBACK_EQUALIZER_PRESET_KEY, PlaybackEqualizerPresetId.FLAT),
        playbackEqualizerCustomBandLevels = decodePlaybackEqualizerBandLevels(
            prefs.getString(PLAYBACK_EQUALIZER_LEVELS_KEY, null)
        ),
        audioEffectsSettingsJson = prefs.stringOr(PLAYBACK_AUDIO_EFFECTS_SETTINGS_KEY, ""),
        stopOnBluetoothDisconnect = prefs.getBoolean(PLAYBACK_STOP_ON_BLUETOOTH_KEY, true),
        usbExclusivePlayback = prefs.getBoolean(PLAYBACK_USB_EXCLUSIVE_KEY, false),
        usbExclusiveDeviceKey = normalizeUsbExclusiveDeviceKey(
            prefs.getString(
                PLAYBACK_USB_EXCLUSIVE_DEVICE_KEY,
                usbExclusivePreferences.selectedDeviceKey
            )
        ),
        usbExclusiveSampleRateMode = usbExclusivePreferences.sampleRateMode.storageValue,
        usbExclusiveBitDepthMode = usbExclusivePreferences.bitDepthMode.storageValue,
        usbExclusiveBitPerfect = usbExclusivePreferences.bitPerfect,
        usbExclusiveBufferProfile = usbExclusivePreferences.bufferProfile.storageValue,
        usbExclusiveUnsupportedFormatPolicy =
            usbExclusivePreferences.unsupportedFormatPolicy.storageValue,
        usbExclusiveSampleRateCompatibility =
            usbExclusivePreferences.sampleRateCompatibilityEnabled,
        usbExclusiveBitDepthCompatibility =
            usbExclusivePreferences.bitDepthCompatibilityEnabled,
        usbExclusiveChannelCompatibility =
            usbExclusivePreferences.channelCompatibilityEnabled,
        usbExclusiveForegroundBufferMs = usbExclusivePreferences.foregroundBufferMs,
        usbExclusiveBackgroundBufferMs = usbExclusivePreferences.backgroundBufferMs,
        usbExclusiveVolumeRiskThresholdDbfs = usbExclusivePreferences.volumeRiskThresholdDbfs,
        allowMixedPlayback = prefs.getBoolean(PLAYBACK_ALLOW_MIXED_KEY, false),
        preemptAudioFocus = prefs.getBoolean(PLAYBACK_PREEMPT_AUDIO_FOCUS_KEY, true),
        cloudMusicLyricDefaultOffsetMs = prefs.getLong(
            PLAYBACK_CLOUD_MUSIC_LYRIC_OFFSET_KEY,
            DEFAULT_CLOUD_MUSIC_LYRIC_OFFSET_MS
        ),
        qqMusicLyricDefaultOffsetMs = prefs.getLong(
            PLAYBACK_QQ_MUSIC_LYRIC_OFFSET_KEY,
            DEFAULT_QQ_MUSIC_LYRIC_OFFSET_MS
        ),
        kugouLyricDefaultOffsetMs = prefs.getLong(
            PLAYBACK_KUGOU_LYRIC_OFFSET_KEY,
            DEFAULT_KUGOU_LYRIC_OFFSET_MS
        ),
        lrclibLyricDefaultOffsetMs = prefs.getLong(
            PLAYBACK_LRCLIB_LYRIC_OFFSET_KEY,
            DEFAULT_LRCLIB_LYRIC_OFFSET_MS
        ),
        amllTtmlLyricDefaultOffsetMs = prefs.getLong(
            PLAYBACK_AMLL_TTML_LYRIC_OFFSET_KEY,
            DEFAULT_AMLL_TTML_LYRIC_OFFSET_MS
        ),
        biliCcSubtitleLyricDefaultOffsetMs = prefs.getLong(
            PLAYBACK_BILI_CC_SUBTITLE_LYRIC_OFFSET_KEY,
            DEFAULT_BILI_CC_SUBTITLE_LYRIC_OFFSET_MS
        ),
        lyriconEnabled = prefs.getBoolean(PLAYBACK_LYRICON_ENABLED_KEY, false),
        amllLyricsEnabled = prefs.getBoolean(PLAYBACK_AMLL_LYRICS_ENABLED_KEY, true),
        preferWordTimedLyrics = prefs.getBoolean(PLAYBACK_PREFER_WORD_TIMED_LYRICS_KEY, true),
        defaultLyricSource = prefs.stringOr(PLAYBACK_DEFAULT_LYRIC_SOURCE_KEY, DEFAULT_LYRIC_SOURCE),
        maxCacheSizeBytes = prefs.getLong(
            PLAYBACK_MAX_CACHE_SIZE_BYTES_KEY,
            CacheSizePolicy.DEFAULT_CACHE_SIZE_BYTES
        )
    ).sanitized()
}

private fun legacyMobileDataFollowsDefaultQuality(legacyMobileDataQuality: String?): Boolean =
    resolveLegacyMobileDataFollowDefaultAudioQuality(legacyMobileDataQuality) ?: true

private fun SharedPreferences.cachedMobileDataFollowsDefaultQuality(legacyMobileDataQuality: String?): Boolean =
    if (contains(PLAYBACK_MOBILE_DATA_FOLLOW_DEFAULT_AUDIO_QUALITY_KEY)) {
        getBoolean(PLAYBACK_MOBILE_DATA_FOLLOW_DEFAULT_AUDIO_QUALITY_KEY, true)
    } else {
        legacyMobileDataFollowsDefaultQuality(legacyMobileDataQuality)
    }

private fun SharedPreferences.stringOr(key: String, fallback: String): String = getString(key, fallback) ?: fallback

private fun SharedPreferences.storedStringOr(key: String, default: String, missing: String?): String? =
    if (contains(key)) getString(key, default) else missing

private fun <T : Any> Preferences.valueOr(key: Preferences.Key<T>, fallback: T): T = this[key] ?: fallback

private fun <T : Any> Preferences.valueOrNullable(key: Preferences.Key<T>, fallback: T?): T? = this[key] ?: fallback

fun PlaybackPreferenceSnapshot.sanitized(): PlaybackPreferenceSnapshot {
    return copy(
        audioQuality = audioQuality.trim().ifBlank { "exhigh" },
        youtubeAudioQuality = youtubeAudioQuality.trim().ifBlank { "high" },
        biliAudioQuality = biliAudioQuality.trim().ifBlank { "high" },
        mobileDataNeteaseAudioQuality =
            normalizeMobileDataNeteaseAudioQuality(mobileDataNeteaseAudioQuality),
        mobileDataYouTubeAudioQuality =
            normalizeMobileDataYouTubeAudioQuality(mobileDataYouTubeAudioQuality),
        mobileDataBiliAudioQuality =
            normalizeMobileDataBiliAudioQuality(mobileDataBiliAudioQuality),
        playbackFadeInDurationMs = playbackFadeInDurationMs.coerceAtLeast(0L),
        playbackFadeOutDurationMs = playbackFadeOutDurationMs.coerceAtLeast(0L),
        playbackCrossfadeInDurationMs = playbackCrossfadeInDurationMs.coerceAtLeast(0L),
        playbackCrossfadeOutDurationMs = playbackCrossfadeOutDurationMs.coerceAtLeast(0L),
        playbackSpeed = normalizePlaybackSpeed(playbackSpeed),
        playbackPitch = normalizePlaybackPitch(playbackPitch),
        playbackLoudnessGainMb = normalizePlaybackLoudnessGainMb(playbackLoudnessGainMb),
        playbackVolumeBalance = normalizePlaybackVolumeBalance(playbackVolumeBalance),
        playbackEqualizerPreset = playbackEqualizerPreset.trim()
            .ifBlank { PlaybackEqualizerPresetId.FLAT },
        usbExclusiveSampleRateMode = UsbExclusiveSampleRateMode
            .fromStorageValue(usbExclusiveSampleRateMode)
            .storageValue,
        usbExclusiveDeviceKey = normalizeUsbExclusiveDeviceKey(usbExclusiveDeviceKey),
        usbExclusiveBitDepthMode = UsbExclusiveBitDepthMode
            .fromStorageValue(usbExclusiveBitDepthMode)
            .storageValue,
        usbExclusiveBitPerfect = usbExclusiveBitPerfect,
        usbExclusiveBufferProfile = UsbExclusiveBufferProfile
            .fromStorageValue(usbExclusiveBufferProfile)
            .storageValue,
        usbExclusiveUnsupportedFormatPolicy = UsbExclusiveUnsupportedFormatPolicy
            .fromStorageValue(usbExclusiveUnsupportedFormatPolicy)
            .storageValue,
        usbExclusiveForegroundBufferMs = normalizeUsbExclusiveForegroundBufferMs(
            usbExclusiveForegroundBufferMs
        ),
        usbExclusiveBackgroundBufferMs = normalizeUsbExclusiveBackgroundBufferMs(
            usbExclusiveBackgroundBufferMs
        ),
        usbExclusiveVolumeRiskThresholdDbfs = normalizeUsbExclusiveVolumeRiskThresholdDbfs(
            usbExclusiveVolumeRiskThresholdDbfs
        ),
        cloudMusicLyricDefaultOffsetMs = normalizeLyricDefaultOffsetMs(cloudMusicLyricDefaultOffsetMs),
        qqMusicLyricDefaultOffsetMs = normalizeLyricDefaultOffsetMs(qqMusicLyricDefaultOffsetMs),
        kugouLyricDefaultOffsetMs = normalizeLyricDefaultOffsetMs(kugouLyricDefaultOffsetMs),
        lrclibLyricDefaultOffsetMs = normalizeLyricDefaultOffsetMs(lrclibLyricDefaultOffsetMs),
        amllTtmlLyricDefaultOffsetMs = normalizeLyricDefaultOffsetMs(amllTtmlLyricDefaultOffsetMs),
        biliCcSubtitleLyricDefaultOffsetMs = normalizeLyricDefaultOffsetMs(
            biliCcSubtitleLyricDefaultOffsetMs
        ),
        defaultLyricSource = LyricSourcePreferencePolicy.normalize(defaultLyricSource),
        maxCacheSizeBytes = CacheSizePolicy.normalizeCacheSizeBytes(maxCacheSizeBytes)
    )
}

fun PlaybackPreferenceSnapshot.toAudioEffectsSettings(): AudioEffectsSettings = resolveAudioEffectsSettings(
    raw = audioEffectsSettingsJson,
    legacyEqualizerEnabled = playbackEqualizerEnabled,
    legacyPresetId = playbackEqualizerPreset,
    legacyCustomBandLevelsMb = playbackEqualizerCustomBandLevels,
    legacyLoudnessGainMb = playbackLoudnessGainMb
)

fun Preferences.toAudioEffectsSettings(): AudioEffectsSettings = resolveAudioEffectsSettings(
    raw = this[SettingsKeys.AUDIO_EFFECTS_SETTINGS],
    legacyEqualizerEnabled = this[SettingsKeys.PLAYBACK_EQUALIZER_ENABLED] ?: false,
    legacyPresetId = this[SettingsKeys.PLAYBACK_EQUALIZER_PRESET] ?: PlaybackEqualizerPresetId.FLAT,
    legacyCustomBandLevelsMb = decodePlaybackEqualizerBandLevels(
        this[SettingsKeys.PLAYBACK_EQUALIZER_CUSTOM_BAND_LEVELS]
    ),
    legacyLoudnessGainMb = this[SettingsKeys.PLAYBACK_LOUDNESS_GAIN_MB] ?: DEFAULT_PLAYBACK_LOUDNESS_GAIN_MB
)

fun PlaybackPreferenceSnapshot.toPlaybackSoundConfig(): PlaybackSoundConfig {
    val normalizedSnapshot = sanitized()
    return PlaybackSoundConfig(
        speed = normalizedSnapshot.playbackSpeed,
        pitch = normalizedSnapshot.playbackPitch,
        volumeBalance = normalizedSnapshot.playbackVolumeBalance,
        volumeNormalizationEnabled = normalizedSnapshot.playbackVolumeNormalizationEnabled
    )
}
