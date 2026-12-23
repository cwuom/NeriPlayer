package moe.ouom.neriplayer.data.settings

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
 * File: moe.ouom.neriplayer.data.settings/SettingsRepository
 * Created: 2025/8/8
 */

import moe.ouom.neriplayer.data.model.settings.lyrics.LyricCardStyle
import moe.ouom.neriplayer.data.model.settings.playback.PlaybackToolbarItem
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.combine
import moe.ouom.neriplayer.common.locale.DeviceLocale
import moe.ouom.neriplayer.common.locale.DeviceRegion
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.data.model.youtube.playback.YouTubePlaybackSourcePreference
import moe.ouom.neriplayer.platform.youtube.settings.YouTubePlaybackSourcePreferencePolicy
import moe.ouom.neriplayer.data.model.settings.appearance.AdvancedBlurQuality
import moe.ouom.neriplayer.data.settings.appearance.AdvancedBlurQualityPreference
import moe.ouom.neriplayer.data.settings.appearance.ThemeDefaults
import moe.ouom.neriplayer.data.settings.appearance.UiDensityScalePreference
import moe.ouom.neriplayer.data.settings.appearance.isCurrentBuildDimensity
import moe.ouom.neriplayer.data.settings.appearance.isCurrentDeviceEntryLevelBlurDevice
import moe.ouom.neriplayer.data.settings.appearance.persistThemeDynamicColor
import moe.ouom.neriplayer.data.settings.appearance.persistThemeFollowSystemDark
import moe.ouom.neriplayer.data.settings.appearance.persistThemeForceDark
import moe.ouom.neriplayer.data.settings.appearance.persistThemeModeSnapshot
import moe.ouom.neriplayer.data.settings.appearance.persistThemeUiStyle
import moe.ouom.neriplayer.data.settings.navigation.synchronizeStartDestinationSnapshot
import moe.ouom.neriplayer.data.settings.bootstrap.synchronizeBootstrapSettingsSnapshot
import moe.ouom.neriplayer.data.model.settings.lyrics.DEFAULT_AMLL_TTML_LYRIC_OFFSET_MS
import moe.ouom.neriplayer.data.model.settings.lyrics.DEFAULT_BILI_CC_SUBTITLE_LYRIC_OFFSET_MS
import moe.ouom.neriplayer.data.model.settings.lyrics.DEFAULT_CLOUD_MUSIC_LYRIC_OFFSET_MS
import moe.ouom.neriplayer.data.model.settings.lyrics.DEFAULT_KUGOU_LYRIC_OFFSET_MS
import moe.ouom.neriplayer.data.model.settings.lyrics.DEFAULT_LRCLIB_LYRIC_OFFSET_MS
import moe.ouom.neriplayer.data.model.settings.lyrics.DEFAULT_LYRIC_LINE_SPACING_SCALE
import moe.ouom.neriplayer.data.model.settings.lyrics.DEFAULT_QQ_MUSIC_LYRIC_OFFSET_MS
import moe.ouom.neriplayer.data.model.settings.lyrics.FLOATING_LYRICS_ALIGNMENT_CENTER
import moe.ouom.neriplayer.data.model.settings.lyrics.FLOATING_LYRICS_RENDER_STYLE_SHADOW
import moe.ouom.neriplayer.data.model.settings.lyrics.FloatingLyricsPreferences
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricFontScaleTarget
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricFontScales
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricSourcePreference
import moe.ouom.neriplayer.data.model.settings.lyrics.BluetoothMetadataMode
import moe.ouom.neriplayer.data.settings.lyrics.LyricSourcePreferencePolicy
import moe.ouom.neriplayer.data.model.settings.lyrics.normalizeFloatingLyricsPosition
import moe.ouom.neriplayer.data.model.settings.lyrics.normalizeFloatingLyricsMaxWidthDp
import moe.ouom.neriplayer.lyrics.offset.normalizeLyricDefaultOffsetMs
import moe.ouom.neriplayer.data.settings.lyrics.normalizeLyricFontScale
import moe.ouom.neriplayer.data.model.settings.lyrics.normalizeLyricLineSpacingScale
import moe.ouom.neriplayer.data.model.settings.lyrics.resolveFloatingLyricsLyricAlpha
import moe.ouom.neriplayer.data.model.settings.lyrics.resolveFloatingLyricsTranslationAlpha
import moe.ouom.neriplayer.data.model.settings.lyrics.resolveFloatingLyricsTranslationOutlineWidthDp
import moe.ouom.neriplayer.data.settings.lyrics.resolveLyricFontScales
import moe.ouom.neriplayer.data.model.settings.playback.PlaybackControlLayoutPreferences
import moe.ouom.neriplayer.data.settings.playback.normalizeMobileDataBiliAudioQuality
import moe.ouom.neriplayer.data.settings.playback.normalizeMobileDataNeteaseAudioQuality
import moe.ouom.neriplayer.data.settings.playback.normalizeMobileDataYouTubeAudioQuality
import moe.ouom.neriplayer.data.settings.playback.resolveLegacyMobileDataBiliAudioQuality
import moe.ouom.neriplayer.data.settings.playback.resolveLegacyMobileDataFollowDefaultAudioQuality
import moe.ouom.neriplayer.data.settings.playback.resolveLegacyMobileDataNeteaseAudioQuality
import moe.ouom.neriplayer.data.settings.playback.resolveLegacyMobileDataYouTubeAudioQuality
import moe.ouom.neriplayer.data.settings.playback.resolvePlaybackControlLayoutPreferences
import moe.ouom.neriplayer.data.settings.playback.updatePlaybackPreferenceSnapshot
import moe.ouom.neriplayer.data.settings.storage.CacheSizePolicy
import moe.ouom.neriplayer.data.model.settings.usb.UsbExclusiveBitDepthMode
import moe.ouom.neriplayer.data.model.settings.usb.UsbExclusiveBufferProfile
import moe.ouom.neriplayer.data.model.settings.usb.UsbExclusivePreferences
import moe.ouom.neriplayer.data.model.settings.usb.UsbExclusiveSampleRateMode
import moe.ouom.neriplayer.data.settings.usb.UsbExclusiveSettingsStore
import moe.ouom.neriplayer.data.model.settings.usb.UsbExclusiveUnsupportedFormatPolicy
import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import moe.ouom.neriplayer.common.storage.directory.ManagedDownloadDirectoryIdentity
import moe.ouom.neriplayer.core.download.policy.settings.normalizeDownloadFileNameTemplate
import moe.ouom.neriplayer.data.model.playback.DEFAULT_PLAYBACK_PITCH
import moe.ouom.neriplayer.data.model.playback.DEFAULT_PLAYBACK_LOUDNESS_GAIN_MB
import moe.ouom.neriplayer.data.model.playback.DEFAULT_PLAYBACK_SPEED
import moe.ouom.neriplayer.data.model.playback.DEFAULT_PLAYBACK_VOLUME_BALANCE
import moe.ouom.neriplayer.data.model.playback.PlaybackLoudnessSourceOffsets
import moe.ouom.neriplayer.data.model.playback.PlaybackEqualizerPresetId
import moe.ouom.neriplayer.data.model.playback.decodePlaybackEqualizerBandLevels
import moe.ouom.neriplayer.data.model.playback.encodePlaybackEqualizerBandLevels
import moe.ouom.neriplayer.data.model.playback.normalizePlaybackLoudnessGainMb
import moe.ouom.neriplayer.data.model.playback.normalizePlaybackPitch
import moe.ouom.neriplayer.data.model.playback.normalizePlaybackSpeed
import moe.ouom.neriplayer.data.model.playback.normalizePlaybackVolumeBalance
import moe.ouom.neriplayer.data.model.playback.effects.AudioEffectsSettings
import moe.ouom.neriplayer.data.model.playback.effects.AudioEffectsSettingsCodec
import moe.ouom.neriplayer.data.model.settings.home.HomeMajorSectionIds
import moe.ouom.neriplayer.data.model.settings.home.ContentRegion
import moe.ouom.neriplayer.data.model.settings.home.InternationalHomeFeedKindIds
import moe.ouom.neriplayer.data.model.settings.home.InternationalHomeLayout
import moe.ouom.neriplayer.data.model.settings.home.InternationalHomeSectionIds
import moe.ouom.neriplayer.data.model.settings.home.HomeRadarSubSectionIds
import moe.ouom.neriplayer.data.model.settings.home.HomeRecommendedSubSectionIds
import moe.ouom.neriplayer.data.model.settings.home.HomeTrendingSubSectionIds
import moe.ouom.neriplayer.data.model.settings.home.applyHomeSectionOrder
import moe.ouom.neriplayer.data.model.settings.home.encodeHomeSectionHidden
import moe.ouom.neriplayer.data.model.settings.home.encodeHomeSectionOrder
import moe.ouom.neriplayer.data.model.settings.home.parseHomeSectionHidden
import moe.ouom.neriplayer.data.model.settings.home.parseHomeSectionOrder
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsKeys
import moe.ouom.neriplayer.data.model.settings.playback.FavoriteTarget
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsRepository
import moe.ouom.neriplayer.data.settings.playback.toAudioEffectsSettings
import moe.ouom.neriplayer.ksp.annotations.AutoSettingSpec
import java.util.Locale

private val USB_EXCLUSIVE_BACKGROUND_PERMISSION_PROMPT_SUPPRESSED =
    booleanPreferencesKey("usb_exclusive_background_permission_prompt_suppressed")
private val NOW_PLAYING_CONTROL_PLACEMENT =
    intPreferencesKey("nowplaying_control_placement")
private val NOW_PLAYING_CONTROL_SIZE =
    intPreferencesKey("nowplaying_control_size")
private val LYRICS_CONTROL_SIZE =
    intPreferencesKey("lyrics_control_size")
private val XIAOMI_SUPER_ISLAND_SETTINGS =
    stringPreferencesKey("xiaomi_super_island_settings")
private val FAVORITE_SYNC_ACCOUNT = longPreferencesKey("favorite_sync_netease_account")
private val FAVORITE_SYNC_SHARED_IDS = stringSetPreferencesKey("favorite_sync_netease_shared_ids")

class SettingsRepository(private val context: Context) {
    private val autoSettingsRepository = AutoSettingsRepository(context)
    private val autoSettingSpecRepository = AutoSettingSpecRepository(context)
    private val usbExclusiveSettingsStore = UsbExclusiveSettingsStore(context)
    private val isDimensityBuild = isCurrentBuildDimensity()
    private val isEntryLevelBlurBuild by lazy { isCurrentDeviceEntryLevelBlurDevice(context) }

    val defaultPlaybackControlLayoutPreferences: PlaybackControlLayoutPreferences
        get() = defaultPlaybackControlLayoutPreferences(context.resources.configuration.smallestScreenWidthDp)

    val defaultLyricFontScales: LyricFontScales
        get() = defaultLyricFontScales(context.resources.configuration.smallestScreenWidthDp)

    private fun <T> dataStoreSettingFlow(transform: (Preferences) -> T): Flow<T> {
        return context.dataStore.data
            .map(transform)
            .distinctUntilChanged()
    }

    private fun <T> deviceDefaultSettingFlow(transform: (Preferences, smallestScreenWidthDp: Int) -> T): Flow<T> =
        combine(context.dataStore.data, context.smallestScreenWidthDpFlow(), transform).distinctUntilChanged()

    fun <T> settingFlow(setting: AutoSettingSpec<T>): Flow<T> {
        return autoSettingSpecRepository.flow(setting)
    }

    suspend fun <T> setSetting(setting: AutoSettingSpec<T>, value: T) {
        autoSettingSpecRepository.set(setting, value)
    }

    val uiStyleFlow: Flow<UiStyle> =
        dataStoreSettingFlow { UiStyle.fromStorage(it[SettingsKeys.UI_STYLE]) }

    val favoriteTargetFlow: Flow<FavoriteTarget> =
        dataStoreSettingFlow { FavoriteTarget.fromStorage(it[AutoSettingsKeys.FAVORITE_TARGET]) }

    suspend fun setFavoriteTarget(target: FavoriteTarget) {
        context.dataStore.edit { preferences ->
            if (FavoriteTarget.fromStorage(preferences[AutoSettingsKeys.FAVORITE_TARGET]) == target) return@edit
            preferences[AutoSettingsKeys.FAVORITE_TARGET] = target.name
            preferences.remove(FAVORITE_SYNC_ACCOUNT)
            preferences.remove(FAVORITE_SYNC_SHARED_IDS)
        }
    }

    suspend fun sharedNeteaseFavoriteIds(accountId: Long): Set<Long> {
        val preferences = context.dataStore.data.first()
        if (preferences[FAVORITE_SYNC_ACCOUNT] != accountId) return emptySet()
        return preferences[FAVORITE_SYNC_SHARED_IDS].orEmpty().mapNotNullTo(mutableSetOf()) { it.toLongOrNull() }
    }

    suspend fun setSharedNeteaseFavoriteIds(accountId: Long, ids: Set<Long>) {
        context.dataStore.edit { preferences ->
            if (FavoriteTarget.fromStorage(preferences[AutoSettingsKeys.FAVORITE_TARGET]) != FavoriteTarget.BOTH) return@edit
            preferences[FAVORITE_SYNC_ACCOUNT] = accountId
            preferences[FAVORITE_SYNC_SHARED_IDS] = ids.mapTo(mutableSetOf()) { it.toString() }
        }
    }

    val liquidGlassEnabledFlow: Flow<Boolean> =
        dataStoreSettingFlow { it[SettingsKeys.LIQUID_GLASS_ENABLED] ?: true }

    suspend fun setLiquidGlassEnabled(value: Boolean) {
        context.dataStore.edit { it[SettingsKeys.LIQUID_GLASS_ENABLED] = value }
    }

    val enhancedVisualEffectsEnabledFlow: Flow<Boolean> =
        dataStoreSettingFlow { it[SettingsKeys.ENHANCED_VISUAL_EFFECTS_ENABLED] ?: true }

    val predictiveBackPreviewEnabledFlow: Flow<Boolean> =
        settingFlow(AutoSettingsSchema.motion.predictiveBackPreviewEnabled)

    val nowPlayingImmersiveModeFlow: Flow<Boolean> =
        settingFlow(AutoSettingsSchema.display.nowPlayingImmersiveMode)

    suspend fun setNowPlayingImmersiveMode(value: Boolean) {
        setSetting(AutoSettingsSchema.display.nowPlayingImmersiveMode, value)
    }

    val dynamicColorFlow: Flow<Boolean> =
        dataStoreSettingFlow { it[SettingsKeys.DYNAMIC_COLOR] ?: true }

    val forceDarkFlow: Flow<Boolean> =
        dataStoreSettingFlow { it[SettingsKeys.FORCE_DARK] ?: false }

    val followSystemDarkFlow: Flow<Boolean> =
        dataStoreSettingFlow { it[SettingsKeys.FOLLOW_SYSTEM_DARK] ?: true }

    val showCoverSourceBadgeFlow: Flow<Boolean> =
        autoSettingsRepository.showCoverSourceBadgeFlow

    val nowPlayingCoverLyricsEnabledFlow: Flow<Boolean> =
        autoSettingsRepository.nowPlayingCoverLyricsEnabledFlow

    val nowPlayingToolbarDockEnabledFlow: Flow<Boolean> =
        autoSettingsRepository.nowPlayingToolbarDockEnabledFlow

    val nowPlayingToolbarItemsFlow = autoSettingsRepository.nowPlayingToolbarItemsFlow
        .map { PlaybackToolbarItem.decode(it) }.distinctUntilChanged()

    suspend fun setNowPlayingToolbarItems(items: List<PlaybackToolbarItem>) {
        autoSettingsRepository.setNowPlayingToolbarItems(PlaybackToolbarItem.encode(items))
    }

    val lyricCardStyleFlow: Flow<LyricCardStyle> =
        autoSettingsRepository.lyricCardStyleFlow.map(LyricCardStyle::decode).distinctUntilChanged()

    suspend fun setLyricCardStyle(style: LyricCardStyle) {
        autoSettingsRepository.setLyricCardStyle(style.encode())
    }

    val playbackControlLayoutPreferencesFlow: Flow<PlaybackControlLayoutPreferences> =
        deviceDefaultSettingFlow { preferences, smallestScreenWidthDp ->
            resolvePlaybackControlLayoutPreferences(
                nowPlayingPlacementValue = preferences[NOW_PLAYING_CONTROL_PLACEMENT],
                nowPlayingSizeValue = preferences[NOW_PLAYING_CONTROL_SIZE],
                lyricsSizeValue = preferences[LYRICS_CONTROL_SIZE],
                defaults = defaultPlaybackControlLayoutPreferences(smallestScreenWidthDp)
            )
        }

    val nowPlayingKeepScreenOnFlow: Flow<Boolean> =
        autoSettingsRepository.nowPlayingKeepScreenOnFlow

    val nowPlayingSongTitleMarqueeEnabledFlow: Flow<Boolean> =
        autoSettingsRepository.nowPlayingSongTitleMarqueeEnabledFlow

    val nowPlayingProgressShowQualitySwitchFlow: Flow<Boolean> =
        autoSettingsRepository.nowPlayingProgressShowQualitySwitchFlow

    val nowPlayingProgressShowAudioCodecFlow: Flow<Boolean> =
        autoSettingsRepository.nowPlayingProgressShowAudioCodecFlow

    val nowPlayingProgressShowAudioSpecFlow: Flow<Boolean> =
        autoSettingsRepository.nowPlayingProgressShowAudioSpecFlow

    val silentGitHubSyncFailureFlow: Flow<Boolean> =
        autoSettingsRepository.silentGitHubSyncFailureFlow

    val audioQualityFlow: Flow<String> =
        dataStoreSettingFlow { it[SettingsKeys.AUDIO_QUALITY] ?: "exhigh" }

    val youtubeAudioQualityFlow: Flow<String> =
        dataStoreSettingFlow { it[SettingsKeys.YOUTUBE_AUDIO_QUALITY] ?: "high" }

    val youtubePlaybackSourceFlow: Flow<YouTubePlaybackSourcePreference> =
        settingFlow(AutoSettingsSchema.playback.youtubePlaybackSource)
            .map(YouTubePlaybackSourcePreferencePolicy::fromStorage)

    val biliAudioQualityFlow: Flow<String> =
        dataStoreSettingFlow { it[SettingsKeys.BILI_AUDIO_QUALITY] ?: "high" }

    val mobileDataFollowDefaultAudioQualityFlow: Flow<Boolean> =
        dataStoreSettingFlow { prefs ->
            prefs[SettingsKeys.MOBILE_DATA_FOLLOW_DEFAULT_AUDIO_QUALITY]
                ?: resolveLegacyMobileDataFollowDefaultAudioQuality(
                    prefs[SettingsKeys.MOBILE_DATA_DOWNGRADE_QUALITY]
                )
                ?: true
        }

    val mobileDataNeteaseAudioQualityFlow: Flow<String> =
        dataStoreSettingFlow { prefs ->
            normalizeMobileDataNeteaseAudioQuality(
                prefs[SettingsKeys.MOBILE_DATA_NETEASE_AUDIO_QUALITY]
                    ?: resolveLegacyMobileDataNeteaseAudioQuality(
                        prefs[SettingsKeys.MOBILE_DATA_DOWNGRADE_QUALITY]
                    )
            )
        }

    val mobileDataYouTubeAudioQualityFlow: Flow<String> =
        dataStoreSettingFlow { prefs ->
            normalizeMobileDataYouTubeAudioQuality(
                prefs[SettingsKeys.MOBILE_DATA_YOUTUBE_AUDIO_QUALITY]
                    ?: resolveLegacyMobileDataYouTubeAudioQuality(
                        prefs[SettingsKeys.MOBILE_DATA_DOWNGRADE_QUALITY]
                    )
            )
        }

    val mobileDataBiliAudioQualityFlow: Flow<String> =
        dataStoreSettingFlow { prefs ->
            normalizeMobileDataBiliAudioQuality(
                prefs[SettingsKeys.MOBILE_DATA_BILI_AUDIO_QUALITY]
                    ?: resolveLegacyMobileDataBiliAudioQuality(
                        prefs[SettingsKeys.MOBILE_DATA_DOWNGRADE_QUALITY]
                    )
            )
        }

    val mobileDataHighRiskPromptEnabledFlow: Flow<Boolean> =
        autoSettingsRepository.mobileDataHighRiskPromptEnabledFlow

    val devModeEnabledFlow: Flow<Boolean> =
        autoSettingsRepository.devModeEnabledFlow

    val alwaysRecordLogsEnabledFlow: Flow<Boolean> =
        settingFlow(AutoSettingsSchema.general.alwaysRecordLogsEnabled)

    val exploreSearchHistoryEnabledFlow: Flow<Boolean> =
        settingFlow(AutoSettingsSchema.general.exploreSearchHistoryEnabled)

    val usbDeviceAttachHandlingEnabledFlow: Flow<Boolean> =
        settingFlow(AutoSettingsSchema.general.usbDeviceAttachHandlingEnabled)

    val localLibraryAutoRefreshEnabledFlow: Flow<Boolean> =
        settingFlow(AutoSettingsSchema.general.localLibraryAutoRefreshEnabled)

    val playbackServiceIdleShutdownMinutesFlow: Flow<Int> =
        autoSettingsRepository.playbackServiceIdleShutdownMinutesFlow

    val playbackLoudnessMaxBoostDbFlow: Flow<Int> =
        autoSettingsRepository.playbackLoudnessMaxBoostDbFlow

    val playbackLoudnessSourceOffsetsFlow: Flow<PlaybackLoudnessSourceOffsets> =
        combine(
            autoSettingsRepository.playbackLoudnessOffsetNeteaseDbFlow,
            autoSettingsRepository.playbackLoudnessOffsetBilibiliDbFlow,
            autoSettingsRepository.playbackLoudnessOffsetYoutubeMusicDbFlow,
            autoSettingsRepository.playbackLoudnessOffsetLocalDbFlow
        ) { netease, bilibili, youtubeMusic, local ->
            PlaybackLoudnessSourceOffsets(
                neteaseDb = netease,
                bilibiliDb = bilibili,
                youtubeMusicDb = youtubeMusic,
                localDb = local
            )
        }.distinctUntilChanged()

    val preferHighRefreshRateFlow: Flow<Boolean> =
        settingFlow(AutoSettingsSchema.general.preferHighRefreshRate)

    val themeSeedColorFlow: Flow<String> =
        dataStoreSettingFlow { it[SettingsKeys.THEME_SEED_COLOR] ?: ThemeDefaults.DEFAULT_SEED_COLOR_HEX }

    val themeColorPaletteFlow: Flow<List<String>> =
        dataStoreSettingFlow { prefs ->
            parseColorPalette(prefs[SettingsKeys.THEME_COLOR_PALETTE])
        }

    val themePaletteStyleFlow: Flow<String> =
        dataStoreSettingFlow {
            ThemeDefaults.normalizePaletteStyle(it[SettingsKeys.THEME_PALETTE_STYLE])
        }

    val themeColorSpecFlow: Flow<String> =
        dataStoreSettingFlow {
            ThemeDefaults.normalizeColorSpec(it[SettingsKeys.THEME_COLOR_SPEC])
        }

    val lyricBlurEnabledFlow: Flow<Boolean> =
        autoSettingsRepository.lyricBlurEnabledFlow

    val lyricBlurAmountFlow: Flow<Float> =
        autoSettingsRepository.lyricBlurAmountFlow

    val cloudMusicLyricDefaultOffsetMsFlow: Flow<Long> =
        dataStoreSettingFlow {
            normalizeLyricDefaultOffsetMs(
                it[SettingsKeys.CLOUD_MUSIC_LYRIC_DEFAULT_OFFSET_MS]
                    ?: DEFAULT_CLOUD_MUSIC_LYRIC_OFFSET_MS
            )
        }

    val qqMusicLyricDefaultOffsetMsFlow: Flow<Long> =
        dataStoreSettingFlow {
            normalizeLyricDefaultOffsetMs(
                it[SettingsKeys.QQ_MUSIC_LYRIC_DEFAULT_OFFSET_MS]
                    ?: DEFAULT_QQ_MUSIC_LYRIC_OFFSET_MS
            )
        }

    val kugouLyricDefaultOffsetMsFlow: Flow<Long> =
        dataStoreSettingFlow {
            normalizeLyricDefaultOffsetMs(
                it[SettingsKeys.KUGOU_LYRIC_DEFAULT_OFFSET_MS]
                    ?: DEFAULT_KUGOU_LYRIC_OFFSET_MS
            )
        }

    val lrclibLyricDefaultOffsetMsFlow: Flow<Long> =
        dataStoreSettingFlow {
            normalizeLyricDefaultOffsetMs(
                it[SettingsKeys.LRCLIB_LYRIC_DEFAULT_OFFSET_MS]
                    ?: DEFAULT_LRCLIB_LYRIC_OFFSET_MS
            )
        }

    val amllTtmlLyricDefaultOffsetMsFlow: Flow<Long> =
        dataStoreSettingFlow {
            normalizeLyricDefaultOffsetMs(
                it[SettingsKeys.AMLL_TTML_LYRIC_DEFAULT_OFFSET_MS]
                    ?: DEFAULT_AMLL_TTML_LYRIC_OFFSET_MS
            )
        }

    val biliCcSubtitleLyricDefaultOffsetMsFlow: Flow<Long> =
        dataStoreSettingFlow {
            normalizeLyricDefaultOffsetMs(
                it[SettingsKeys.BILI_CC_SUBTITLE_LYRIC_DEFAULT_OFFSET_MS]
                    ?: DEFAULT_BILI_CC_SUBTITLE_LYRIC_OFFSET_MS
            )
        }

    val advancedLyricsEnabledFlow: Flow<Boolean> =
        autoSettingsRepository.advancedLyricsEnabledFlow

    val coherentFeedbackEnabledFlow: Flow<Boolean> =
        autoSettingsRepository.coherentFeedbackEnabledFlow

    val lyriconEnabledFlow: Flow<Boolean> =
        autoSettingsRepository.lyriconEnabledFlow

    val amllLyricsEnabledFlow: Flow<Boolean> =
        autoSettingsRepository.amllLyricsEnabledFlow

    val preferWordTimedLyricsFlow: Flow<Boolean> =
        settingFlow(AutoSettingsSchema.lyricSource.preferWordTimedLyrics)

    val defaultLyricSourceFlow: Flow<LyricSourcePreference> =
        settingFlow(AutoSettingsSchema.lyricSource.defaultLyricSource)
            .map(LyricSourcePreferencePolicy::fromStorage)

    val biliCcSubtitleLyricsEnabledFlow: Flow<Boolean> =
        settingFlow(AutoSettingsSchema.lyricSource.biliCcSubtitleLyricsEnabled)

    val biliCcSubtitleLanguageFlow: Flow<String> =
        settingFlow(AutoSettingsSchema.lyricSource.biliCcSubtitleLanguage)

    val biliCcSubtitleAiOnlyEnabledFlow: Flow<Boolean> =
        settingFlow(AutoSettingsSchema.lyricSource.biliCcSubtitleAiOnlyEnabled)

    val liveUpdateLyricEnabledFlow: Flow<Boolean> =
        autoSettingsRepository.liveUpdateLyricEnabledFlow

    val statusBarLyricsEnabledFlow : Flow<Boolean> =
        autoSettingsRepository.statusBarLyricsFlow

    val externalBluetoothLyricsEnabledFlow: Flow<Boolean> =
        autoSettingsRepository.externalBluetoothLyricsEnabledFlow

    val externalBluetoothTranslationEnabledFlow: Flow<Boolean> =
        autoSettingsRepository.externalBluetoothTranslationEnabledFlow

    val bluetoothMetadataModeFlow: Flow<BluetoothMetadataMode> =
        settingFlow(AutoSettingsSchema.lyrics.bluetoothMetadataMode)
            .map(BluetoothMetadataMode::fromStorage)

    val dynamicIslandLyricsEnabledFlow: Flow<Boolean> =
        settingFlow(AutoSettingsSchema.lyrics.dynamicIslandLyricsEnabled)

    val xiaomiSuperIslandLyricEnabledFlow: Flow<Boolean> =
        autoSettingsRepository.xiaomiSuperIslandLyricEnabledFlow

    val colorOsLockscreenLyricsEnabledFlow: Flow<Boolean> =
        autoSettingsRepository.colorOsLockscreenLyricsEnabledFlow

    val xiaomiSuperIslandSettingsFlow: Flow<XiaomiSuperIslandSettings> =
        dataStoreSettingFlow { XiaomiSuperIslandSettings.decode(it[XIAOMI_SUPER_ISLAND_SETTINGS]) }

    val floatingLyricsPreferencesFlow: Flow<FloatingLyricsPreferences> =
        dataStoreSettingFlow { prefs -> prefs.toFloatingLyricsPreferences() }

    val advancedBlurEnabledFlow: Flow<Boolean> =
        autoSettingsRepository.advancedBlurEnabledFlow

    val enhancedAdvancedBlurEnabledFlow: Flow<Boolean> =
        autoSettingsRepository.enhancedAdvancedBlurEnabledFlow

    val enhancedAdvancedBlurRadiusDpFlow: Flow<Float> =
        autoSettingsRepository.enhancedAdvancedBlurRadiusDpFlow

    val advancedBlurQualityFlow: Flow<AdvancedBlurQuality> =
        dataStoreSettingFlow { preferences ->
            AdvancedBlurQualityPreference.resolve(
                value = preferences[SettingsKeys.ADVANCED_BLUR_QUALITY],
                isDimensityDevice = isDimensityBuild,
                isEntryLevelDevice = isEntryLevelBlurBuild
            )
        }

    val nowPlayingAudioReactiveEnabledFlow: Flow<Boolean> =
        autoSettingsRepository.nowPlayingAudioReactiveEnabledFlow

    val nowPlayingDynamicBackgroundEnabledFlow: Flow<Boolean> =
        autoSettingsRepository.nowPlayingDynamicBackgroundEnabledFlow

    val nowPlayingCoverBlurBackgroundEnabledFlow: Flow<Boolean> =
        autoSettingsRepository.nowPlayingCoverBlurBackgroundEnabledFlow

    val nowPlayingCoverBlurAmountFlow: Flow<Float> =
        autoSettingsRepository.nowPlayingCoverBlurAmountFlow

    val nowPlayingCoverBlurDarkenFlow: Flow<Float> =
        autoSettingsRepository.nowPlayingCoverBlurDarkenFlow

    val lyricFontScaleFlow: Flow<Float> =
        dataStoreSettingFlow {
            normalizeLyricFontScale(it[SettingsKeys.LYRIC_FONT_SCALE] ?: 1.0f)
        }

    val lyricLineSpacingScaleFlow: Flow<Float> =
        dataStoreSettingFlow {
            normalizeLyricLineSpacingScale(
                it[SettingsKeys.LYRIC_LINE_SPACING_SCALE] ?: DEFAULT_LYRIC_LINE_SPACING_SCALE
            )
        }

    val lyricFontScalesFlow: Flow<LyricFontScales> =
        deviceDefaultSettingFlow { prefs, smallestScreenWidthDp ->
            resolveLyricFontScales(
                legacyScale = prefs[SettingsKeys.LYRIC_FONT_SCALE],
                coverLyric = prefs[SettingsKeys.NOWPLAYING_COVER_LYRIC_FONT_SCALE],
                coverTranslation = prefs[SettingsKeys.NOWPLAYING_COVER_TRANSLATION_FONT_SCALE],
                lyricsPageLyric = prefs[SettingsKeys.LYRICS_PAGE_LYRIC_FONT_SCALE],
                lyricsPageTranslation = prefs[SettingsKeys.LYRICS_PAGE_TRANSLATION_FONT_SCALE],
                defaults = defaultLyricFontScales(smallestScreenWidthDp)
            )
        }

    // 保留请求值，车载模式变化时由显示层重新裁剪
    val uiDensityScaleFlow: Flow<Float> =
        autoSettingsRepository.uiDensityScaleFlow

    private fun normalizeUiDensityScale(scale: Float): Float {
        val configuration = context.resources.configuration
        return UiDensityScalePreference.forDevice(configuration.smallestScreenWidthDp, configuration.uiMode)
            .normalize(scale)
    }

    val bypassProxyFlow: Flow<Boolean> =
        dataStoreSettingFlow { it[SettingsKeys.BYPASS_PROXY] ?: true }

    val backgroundImageUriFlow: Flow<String?> =
        dataStoreSettingFlow { it[SettingsKeys.BACKGROUND_IMAGE_URI] }

    val downloadDirectoryUriFlow: Flow<String?> =
        dataStoreSettingFlow { it[SettingsKeys.DOWNLOAD_DIRECTORY_URI] }

    val downloadDirectoryLabelFlow: Flow<String?> =
        dataStoreSettingFlow { it[SettingsKeys.DOWNLOAD_DIRECTORY_LABEL] }

    val downloadFileNameTemplateFlow: Flow<String?> =
        dataStoreSettingFlow {
            normalizeDownloadFileNameTemplate(it[SettingsKeys.DOWNLOAD_FILE_NAME_TEMPLATE])
        }

    val downloadMetadataPostProcessingEnabledFlow: Flow<Boolean> =
        autoSettingsRepository.downloadMetadataPostProcessingEnabledFlow

    val backgroundImageBlurFlow: Flow<Float> =
        autoSettingsRepository.backgroundImageBlurFlow

    val backgroundImageAlphaFlow: Flow<Float> =
        autoSettingsRepository.backgroundImageAlphaFlow

    val hapticFeedbackEnabledFlow: Flow<Boolean> =
        autoSettingsRepository.hapticFeedbackEnabledFlow

    val disclaimerAcceptedFlow: Flow<Boolean?> =
        startupProgressFlow(STARTUP_PROGRESS_DISCLAIMER_KEY) { prefs ->
            prefs[SettingsKeys.DISCLAIMER_ACCEPTED_V2] ?: false
        }

    val startupOnboardingCompletedFlow: Flow<Boolean?> =
        startupProgressFlow(STARTUP_PROGRESS_ONBOARDING_KEY) { prefs ->
            prefs[SettingsKeys.STARTUP_ONBOARDING_COMPLETED] ?: false
        }

    /** Emits the cached completion first (or null while loading), then the DataStore value. */
    private fun startupProgressFlow(
        cacheKey: String,
        read: (Preferences) -> Boolean
    ): Flow<Boolean?> = flow {
        emit(readStartupProgressCompleted(context, cacheKey))
        emitAll(
            dataStoreSettingFlow(read).onEach { value ->
                persistStartupProgress(context, cacheKey, value)
            }
        )
    }

    val maxCacheSizeBytesFlow: Flow<Long> =
        dataStoreSettingFlow {
            CacheSizePolicy.normalizeCacheSizeBytes(
                it[SettingsKeys.MAX_CACHE_SIZE_BYTES] ?: CacheSizePolicy.DEFAULT_CACHE_SIZE_BYTES
            )
        }

    val showLyricTranslationFlow: Flow<Boolean> =
        autoSettingsRepository.showLyricTranslationFlow

    val lyricTranslationUsePhoneticFlow: Flow<Boolean> =
        autoSettingsRepository.lyricTranslationUsePhoneticFlow

    val defaultStartDestinationFlow: Flow<String> =
        autoSettingsRepository.defaultStartDestinationFlow

    val autoShowKeyboardFlow: Flow<Boolean> =
        autoSettingsRepository.autoShowKeyboardFlow

    val alwaysUseNewTabStyleFlow: Flow<Boolean> =
        autoSettingsRepository.alwaysUseNewTabStyleFlow

    val homeCardContinueFlow: Flow<Boolean> =
        autoSettingsRepository.homeCardContinueFlow

    val homeCardTrendingFlow: Flow<Boolean> =
        autoSettingsRepository.homeCardTrendingFlow

    val homeCardRadarFlow: Flow<Boolean> =
        autoSettingsRepository.homeCardRadarFlow

    val homeCardRecommendedFlow: Flow<Boolean> =
        autoSettingsRepository.homeCardRecommendedFlow

    val homeCardBilibiliFlow: Flow<Boolean> =
        autoSettingsRepository.homeCardBilibiliFlow

    val internationalHomeLayoutFlow: Flow<InternationalHomeLayout> =
        dataStoreSettingFlow(Preferences::toInternationalHomeLayout)

    val homeMajorOrderFlow: Flow<List<String>> =
        autoSettingsRepository.homeMajorOrderFlow.map { raw ->
            parseHomeSectionOrder(raw, HomeMajorSectionIds.DEFAULT_ORDER)
        }.distinctUntilChanged()

    val homeTrendingOrderFlow: Flow<List<String>> =
        autoSettingsRepository.homeTrendingOrderFlow.map { raw ->
            parseHomeSectionOrder(raw, HomeTrendingSubSectionIds.DEFAULT_ORDER)
        }.distinctUntilChanged()

    val homeTrendingHiddenFlow: Flow<Set<String>> =
        autoSettingsRepository.homeTrendingHiddenFlow.map { raw ->
            parseHomeSectionHidden(raw, HomeTrendingSubSectionIds.DEFAULT_ORDER)
        }.distinctUntilChanged()

    val homeRadarOrderFlow: Flow<List<String>> =
        autoSettingsRepository.homeRadarOrderFlow.map { raw ->
            parseHomeSectionOrder(raw, HomeRadarSubSectionIds.DEFAULT_ORDER)
        }.distinctUntilChanged()

    val homeRadarHiddenFlow: Flow<Set<String>> =
        autoSettingsRepository.homeRadarHiddenFlow.map { raw ->
            parseHomeSectionHidden(raw, HomeRadarSubSectionIds.DEFAULT_ORDER)
        }.distinctUntilChanged()

    val homeRecommendedOrderFlow: Flow<List<String>> =
        autoSettingsRepository.homeRecommendedOrderFlow.map { raw ->
            parseHomeSectionOrder(raw, HomeRecommendedSubSectionIds.DEFAULT_ORDER)
        }.distinctUntilChanged()

    val homeRecommendedHiddenFlow: Flow<Set<String>> =
        autoSettingsRepository.homeRecommendedHiddenFlow.map { raw ->
            parseHomeSectionHidden(raw, HomeRecommendedSubSectionIds.DEFAULT_ORDER)
        }.distinctUntilChanged()

    /** 媒体库标签的自定义顺序，空列表表示跟随默认顺序。 */
    val libraryTabOrderFlow: Flow<List<String>> =
        autoSettingsRepository.libraryTabOrderFlow.map { raw ->
            raw.split(",").map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        }.distinctUntilChanged()

    val playbackFadeInFlow: Flow<Boolean> =
        dataStoreSettingFlow { it[SettingsKeys.PLAYBACK_FADE_IN] ?: true }

    val playbackCrossfadeNextFlow: Flow<Boolean> =
        dataStoreSettingFlow { it[SettingsKeys.PLAYBACK_CROSSFADE_NEXT] ?: true }

    val sleepTimerFinishCurrentOnExpiryFlow: Flow<Boolean> =
        dataStoreSettingFlow {
            it[SettingsKeys.PLAYBACK_SLEEP_TIMER_FINISH_CURRENT_ON_EXPIRY] ?: false
        }

    val playbackFadeInDurationMsFlow: Flow<Long> =
        dataStoreSettingFlow { it[SettingsKeys.PLAYBACK_FADE_IN_DURATION_MS] ?: 500L }

    val playbackFadeOutDurationMsFlow: Flow<Long> =
        dataStoreSettingFlow { it[SettingsKeys.PLAYBACK_FADE_OUT_DURATION_MS] ?: 500L }

    val playbackCrossfadeInDurationMsFlow: Flow<Long> =
        dataStoreSettingFlow { it[SettingsKeys.PLAYBACK_CROSSFADE_IN_DURATION_MS] ?: 500L }

    val playbackCrossfadeOutDurationMsFlow: Flow<Long> =
        dataStoreSettingFlow { it[SettingsKeys.PLAYBACK_CROSSFADE_OUT_DURATION_MS] ?: 500L }

    val playbackSpeedFlow: Flow<Float> =
        dataStoreSettingFlow {
            normalizePlaybackSpeed(it[SettingsKeys.PLAYBACK_SPEED] ?: DEFAULT_PLAYBACK_SPEED)
        }

    val playbackPitchFlow: Flow<Float> =
        dataStoreSettingFlow {
            normalizePlaybackPitch(it[SettingsKeys.PLAYBACK_PITCH] ?: DEFAULT_PLAYBACK_PITCH)
        }

    val playbackEqualizerEnabledFlow: Flow<Boolean> =
        dataStoreSettingFlow { it[SettingsKeys.PLAYBACK_EQUALIZER_ENABLED] ?: false }

    val playbackEqualizerPresetFlow: Flow<String> =
        dataStoreSettingFlow {
            it[SettingsKeys.PLAYBACK_EQUALIZER_PRESET] ?: PlaybackEqualizerPresetId.FLAT
        }

    val playbackEqualizerCustomBandLevelsFlow: Flow<List<Int>> =
        dataStoreSettingFlow {
            decodePlaybackEqualizerBandLevels(it[SettingsKeys.PLAYBACK_EQUALIZER_CUSTOM_BAND_LEVELS])
        }

    val playbackLoudnessGainMbFlow: Flow<Int> =
        dataStoreSettingFlow {
            normalizePlaybackLoudnessGainMb(
                it[SettingsKeys.PLAYBACK_LOUDNESS_GAIN_MB] ?: DEFAULT_PLAYBACK_LOUDNESS_GAIN_MB
            )
        }

    val playbackVolumeBalanceFlow: Flow<Float> =
        dataStoreSettingFlow {
            normalizePlaybackVolumeBalance(
                it[SettingsKeys.PLAYBACK_VOLUME_BALANCE] ?: DEFAULT_PLAYBACK_VOLUME_BALANCE
            )
        }

    val playbackVolumeNormalizationEnabledFlow: Flow<Boolean> =
        dataStoreSettingFlow {
            it[SettingsKeys.PLAYBACK_VOLUME_NORMALIZATION_ENABLED] ?: false
        }

    val playbackHighResolutionOutputEnabledFlow: Flow<Boolean> =
        dataStoreSettingFlow {
            it[SettingsKeys.PLAYBACK_HIGH_RESOLUTION_OUTPUT_ENABLED] ?: false
        }

    val audioEffectsSettingsFlow: Flow<AudioEffectsSettings> =
        dataStoreSettingFlow { it.toAudioEffectsSettings() }

    val usbExclusiveFloatingKeepAliveFlow: Flow<Boolean> =
        dataStoreSettingFlow { it[SettingsKeys.USB_EXCLUSIVE_FLOATING_KEEP_ALIVE] ?: false }

    val keepLastPlaybackProgressFlow: Flow<Boolean> =
        dataStoreSettingFlow { it[SettingsKeys.KEEP_LAST_PLAYBACK_PROGRESS] ?: true }

    val rememberLongFormPlaybackProgressFlow: Flow<Boolean> =
        dataStoreSettingFlow {
            it[SettingsKeys.REMEMBER_LONG_FORM_PLAYBACK_PROGRESS] ?: true
        }

    val keepPlaybackModeStateFlow: Flow<Boolean> =
        dataStoreSettingFlow { it[SettingsKeys.KEEP_PLAYBACK_MODE_STATE] ?: true }

    val neteaseAutoSourceSwitchFlow: Flow<Boolean> =
        dataStoreSettingFlow { it[SettingsKeys.NETEASE_AUTO_SOURCE_SWITCH] ?: false }

    val neteaseLocalSourceFallbackFlow: Flow<Boolean> =
        dataStoreSettingFlow { it[SettingsKeys.NETEASE_LOCAL_SOURCE_FALLBACK] ?: false }

    val stopOnBluetoothDisconnectFlow: Flow<Boolean> =
        dataStoreSettingFlow { it[SettingsKeys.STOP_ON_BLUETOOTH_DISCONNECT] ?: true }

    val usbExclusivePlaybackFlow: Flow<Boolean> =
        dataStoreSettingFlow { it[SettingsKeys.USB_EXCLUSIVE_PLAYBACK] ?: false }

    val usbExclusiveBackgroundPermissionPromptSuppressedFlow: Flow<Boolean> =
        dataStoreSettingFlow {
            it[USB_EXCLUSIVE_BACKGROUND_PERMISSION_PROMPT_SUPPRESSED] ?: false
        }

    val usbExclusivePreferencesFlow: Flow<UsbExclusivePreferences> =
        usbExclusiveSettingsStore.preferencesFlow

    val usbExclusiveSampleRateModeFlow: Flow<UsbExclusiveSampleRateMode> =
        usbExclusiveSettingsStore.sampleRateModeFlow

    val usbExclusiveDeviceKeyFlow: Flow<String> =
        usbExclusiveSettingsStore.selectedDeviceKeyFlow

    val usbExclusiveBitDepthModeFlow: Flow<UsbExclusiveBitDepthMode> =
        usbExclusiveSettingsStore.bitDepthModeFlow

    val usbExclusiveBufferProfileFlow: Flow<UsbExclusiveBufferProfile> =
        usbExclusiveSettingsStore.bufferProfileFlow

    val usbExclusiveUnsupportedFormatPolicyFlow: Flow<UsbExclusiveUnsupportedFormatPolicy> =
        usbExclusiveSettingsStore.unsupportedFormatPolicyFlow

    val usbExclusiveSampleRateCompatibilityFlow: Flow<Boolean> =
        usbExclusiveSettingsStore.sampleRateCompatibilityFlow

    val usbExclusiveBitDepthCompatibilityFlow: Flow<Boolean> =
        usbExclusiveSettingsStore.bitDepthCompatibilityFlow

    val usbExclusiveChannelCompatibilityFlow: Flow<Boolean> =
        usbExclusiveSettingsStore.channelCompatibilityFlow

    val usbExclusiveForegroundBufferMsFlow: Flow<Int> =
        usbExclusiveSettingsStore.foregroundBufferMsFlow

    val usbExclusiveBackgroundBufferMsFlow: Flow<Int> =
        usbExclusiveSettingsStore.backgroundBufferMsFlow

    val allowMixedPlaybackFlow: Flow<Boolean> =
        dataStoreSettingFlow { it[SettingsKeys.ALLOW_MIXED_PLAYBACK] ?: false }

    val preemptAudioFocusFlow: Flow<Boolean> =
        dataStoreSettingFlow { it[SettingsKeys.PREEMPT_AUDIO_FOCUS] ?: true }

    val contentRegionFlow: Flow<ContentRegion> =
        dataStoreSettingFlow { it.contentRegion }

    /** 是否按海外用户安排首页、搜索和平台顺序；没有手动选过就看本机信息 */
    val internationalizationEnabledFlow: Flow<Boolean> = combine(
        dataStoreSettingFlow { it.contentRegion to it.keepsPreviousRegion },
        DeviceRegion.observe(context)
    ) { (region, keepsPrevious), detectedMainland ->
        when (region) {
            ContentRegion.MAINLAND_CHINA -> false
            ContentRegion.INTERNATIONAL -> true
            ContentRegion.AUTOMATIC ->
                if (keepsPrevious) previouslyInternational()
                else !(detectedMainland ?: DeviceRegion.read(context).isMainlandChina)
        }
    }.distinctUntilChanged()

    /** 旧版本只看系统语言 */
    private fun previouslyInternational(): Boolean = DeviceLocale.read(context).language != "zh"

    val youtubeEnabledFlow: Flow<Boolean> =
        settingFlow(AutoSettingsSchema.general.youtubeEnabled)

    suspend fun setUiStyle(value: UiStyle) {
        context.dataStore.edit { it[SettingsKeys.UI_STYLE] = value.storageValue }
        persistThemeUiStyle(context, value)
    }

    suspend fun setDynamicColor(value: Boolean) {
        context.dataStore.edit { it[SettingsKeys.DYNAMIC_COLOR] = value }
        persistThemeDynamicColor(context, value)
    }

    suspend fun setForceDark(value: Boolean) {
        context.dataStore.edit { it[SettingsKeys.FORCE_DARK] = value }
        persistThemeForceDark(context, value)
    }

    suspend fun setFollowSystemDark(value: Boolean) {
        context.dataStore.edit { it[SettingsKeys.FOLLOW_SYSTEM_DARK] = value }
        persistThemeFollowSystemDark(context, value)
    }

    suspend fun setThemeMode(
        followSystemDark: Boolean,
        forceDark: Boolean
    ) {
        context.dataStore.edit {
            it[SettingsKeys.FOLLOW_SYSTEM_DARK] = followSystemDark
            it[SettingsKeys.FORCE_DARK] = forceDark
        }
        persistThemeModeSnapshot(
            context = context,
            followSystemDark = followSystemDark,
            forceDark = forceDark
        )
    }

    suspend fun setShowCoverSourceBadge(enabled: Boolean) {
        autoSettingsRepository.setShowCoverSourceBadge(enabled)
    }

    suspend fun setNowPlayingToolbarDockEnabled(enabled: Boolean) {
        autoSettingsRepository.setNowPlayingToolbarDockEnabled(enabled)
    }

    suspend fun setNowPlayingKeepScreenOn(enabled: Boolean) {
        autoSettingsRepository.setNowPlayingKeepScreenOn(enabled)
    }

    suspend fun setNowPlayingProgressShowQualitySwitch(enabled: Boolean) {
        autoSettingsRepository.setNowPlayingProgressShowQualitySwitch(enabled)
    }

    suspend fun setNowPlayingProgressShowAudioCodec(enabled: Boolean) {
        autoSettingsRepository.setNowPlayingProgressShowAudioCodec(enabled)
    }

    suspend fun setNowPlayingProgressShowAudioSpec(enabled: Boolean) {
        autoSettingsRepository.setNowPlayingProgressShowAudioSpec(enabled)
    }

    suspend fun setSilentGitHubSyncFailure(enabled: Boolean) {
        autoSettingsRepository.setSilentGitHubSyncFailure(enabled)
    }

    suspend fun setDisclaimerAccepted(accepted: Boolean) {
        context.dataStore.edit { it[SettingsKeys.DISCLAIMER_ACCEPTED_V2] = accepted }
        persistStartupProgress(context, STARTUP_PROGRESS_DISCLAIMER_KEY, accepted)
    }

    suspend fun setStartupOnboardingCompleted(completed: Boolean) {
        context.dataStore.edit { it[SettingsKeys.STARTUP_ONBOARDING_COMPLETED] = completed }
        persistStartupProgress(context, STARTUP_PROGRESS_ONBOARDING_KEY, completed)
    }

    suspend fun setAudioQuality(value: String) {
        context.dataStore.edit { it[SettingsKeys.AUDIO_QUALITY] = value }
        updatePlaybackPreferenceSnapshot(context) { it.copy(audioQuality = value) }
    }

    suspend fun setYouTubeAudioQuality(value: String) {
        context.dataStore.edit { it[SettingsKeys.YOUTUBE_AUDIO_QUALITY] = value }
        updatePlaybackPreferenceSnapshot(context) { it.copy(youtubeAudioQuality = value) }
    }

    suspend fun setYouTubePlaybackSource(source: YouTubePlaybackSourcePreference) {
        setSetting(
            setting = AutoSettingsSchema.playback.youtubePlaybackSource,
            value = source.storageValue
        )
    }

    suspend fun setPreferWordTimedLyrics(enabled: Boolean) {
        setSetting(
            setting = AutoSettingsSchema.lyricSource.preferWordTimedLyrics,
            value = enabled
        )
    }

    suspend fun setDefaultLyricSource(source: LyricSourcePreference) {
        setSetting(
            setting = AutoSettingsSchema.lyricSource.defaultLyricSource,
            value = source.storageValue
        )
    }

    suspend fun setBiliCcSubtitleLyricsEnabled(enabled: Boolean) {
        setSetting(
            setting = AutoSettingsSchema.lyricSource.biliCcSubtitleLyricsEnabled,
            value = enabled
        )
    }

    suspend fun setBiliCcSubtitleLanguage(language: String) {
        setSetting(
            setting = AutoSettingsSchema.lyricSource.biliCcSubtitleLanguage,
            value = language.trim()
        )
    }

    suspend fun setBiliCcSubtitleAiOnlyEnabled(enabled: Boolean) {
        setSetting(
            setting = AutoSettingsSchema.lyricSource.biliCcSubtitleAiOnlyEnabled,
            value = enabled
        )
    }

    suspend fun setBiliAudioQuality(value: String) {
        context.dataStore.edit { it[SettingsKeys.BILI_AUDIO_QUALITY] = value }
        updatePlaybackPreferenceSnapshot(context) { it.copy(biliAudioQuality = value) }
    }

    suspend fun setMobileDataFollowDefaultAudioQuality(enabled: Boolean) {
        context.dataStore.edit {
            it[SettingsKeys.MOBILE_DATA_FOLLOW_DEFAULT_AUDIO_QUALITY] = enabled
        }
        updatePlaybackPreferenceSnapshot(context) {
            it.copy(mobileDataFollowDefaultAudioQuality = enabled)
        }
    }

    suspend fun setMobileDataNeteaseAudioQuality(value: String) {
        val normalized = normalizeMobileDataNeteaseAudioQuality(value)
        context.dataStore.edit {
            it[SettingsKeys.MOBILE_DATA_NETEASE_AUDIO_QUALITY] = normalized
        }
        updatePlaybackPreferenceSnapshot(context) {
            it.copy(mobileDataNeteaseAudioQuality = normalized)
        }
    }

    suspend fun setMobileDataYouTubeAudioQuality(value: String) {
        val normalized = normalizeMobileDataYouTubeAudioQuality(value)
        context.dataStore.edit {
            it[SettingsKeys.MOBILE_DATA_YOUTUBE_AUDIO_QUALITY] = normalized
        }
        updatePlaybackPreferenceSnapshot(context) {
            it.copy(mobileDataYouTubeAudioQuality = normalized)
        }
    }

    suspend fun setMobileDataBiliAudioQuality(value: String) {
        val normalized = normalizeMobileDataBiliAudioQuality(value)
        context.dataStore.edit {
            it[SettingsKeys.MOBILE_DATA_BILI_AUDIO_QUALITY] = normalized
        }
        updatePlaybackPreferenceSnapshot(context) {
            it.copy(mobileDataBiliAudioQuality = normalized)
        }
    }

    suspend fun setMobileDataHighRiskPromptEnabled(enabled: Boolean) {
        autoSettingsRepository.setMobileDataHighRiskPromptEnabled(enabled)
    }

    suspend fun setDevModeEnabled(enabled: Boolean) {
        autoSettingsRepository.setDevModeEnabled(enabled)
    }

    suspend fun setAlwaysRecordLogsEnabled(enabled: Boolean) {
        setSetting(AutoSettingsSchema.general.alwaysRecordLogsEnabled, enabled)
    }

    suspend fun setThemeSeedColor(hex: String) {
        // 归一非法 hex, 避免坏值落库后每次主题组合崩溃
        context.dataStore.edit {
            it[SettingsKeys.THEME_SEED_COLOR] = ThemeDefaults.sanitizeSeedColorHex(hex)
        }
    }

    suspend fun setThemePaletteStyle(style: String) {
        context.dataStore.edit {
            it[SettingsKeys.THEME_PALETTE_STYLE] = ThemeDefaults.normalizePaletteStyle(style)
        }
    }

    suspend fun setThemeColorSpec(spec: String) {
        context.dataStore.edit {
            it[SettingsKeys.THEME_COLOR_SPEC] = ThemeDefaults.normalizeColorSpec(spec)
        }
    }


    suspend fun addThemePaletteColor(hex: String) {
        val normalized = normalizeHex(hex) ?: return
        if (ThemeDefaults.PRESET_SET.contains(normalized)) return  // 预设不可 新增/覆盖
        updateThemePalette { current ->
            if (current.any { it.equals(normalized, ignoreCase = true) }) current else current + normalized
        }
    }

    suspend fun removeThemePaletteColor(hex: String) {
        val normalized = normalizeHex(hex) ?: return
        if (ThemeDefaults.PRESET_SET.contains(normalized)) return  // 预设不可删除
        updateThemePalette { current ->
            current.filterNot { it.equals(normalized, ignoreCase = true) }
        }
    }

    private fun mergePresetAndCustom(customs: List<String>): List<String> {
        val customClean = customs
            .mapNotNull(::normalizeHex)
            .map { it.uppercase(Locale.ROOT) }
            .filterNot { ThemeDefaults.PRESET_SET.contains(it) }
            .distinct()
        return ThemeDefaults.PRESET_COLORS + customClean
    }

    private suspend fun updateThemePalette(transform: (List<String>) -> List<String>) {
        context.dataStore.edit { prefs ->
            val current = parseColorPalette(prefs[SettingsKeys.THEME_COLOR_PALETTE])
            val updated = transform(current)

            val final = mergePresetAndCustom(updated)

            val hasCustom = final.any { !ThemeDefaults.PRESET_SET.contains(it.uppercase(Locale.ROOT)) }
            if (!hasCustom) {
                prefs.remove(SettingsKeys.THEME_COLOR_PALETTE)
            } else {
                prefs[SettingsKeys.THEME_COLOR_PALETTE] = final.joinToString(",")
            }
        }
    }

    suspend fun setLyricBlurEnabled(enabled: Boolean) {
        autoSettingsRepository.setLyricBlurEnabled(enabled)
    }

    suspend fun setLyricBlurAmount(amount: Float) {
        autoSettingsRepository.setLyricBlurAmount(amount)
    }

    suspend fun setCloudMusicLyricDefaultOffsetMs(offsetMs: Long) {
        val normalized = normalizeLyricDefaultOffsetMs(offsetMs)
        context.dataStore.edit {
            it[SettingsKeys.CLOUD_MUSIC_LYRIC_DEFAULT_OFFSET_MS] = normalized
        }
        updatePlaybackPreferenceSnapshot(context) {
            it.copy(cloudMusicLyricDefaultOffsetMs = normalized)
        }
    }

    suspend fun setQqMusicLyricDefaultOffsetMs(offsetMs: Long) {
        val normalized = normalizeLyricDefaultOffsetMs(offsetMs)
        context.dataStore.edit {
            it[SettingsKeys.QQ_MUSIC_LYRIC_DEFAULT_OFFSET_MS] = normalized
        }
        updatePlaybackPreferenceSnapshot(context) {
            it.copy(qqMusicLyricDefaultOffsetMs = normalized)
        }
    }

    suspend fun setKugouLyricDefaultOffsetMs(offsetMs: Long) {
        val normalized = normalizeLyricDefaultOffsetMs(offsetMs)
        context.dataStore.edit {
            it[SettingsKeys.KUGOU_LYRIC_DEFAULT_OFFSET_MS] = normalized
        }
        updatePlaybackPreferenceSnapshot(context) {
            it.copy(kugouLyricDefaultOffsetMs = normalized)
        }
    }

    suspend fun setLrclibLyricDefaultOffsetMs(offsetMs: Long) {
        val normalized = normalizeLyricDefaultOffsetMs(offsetMs)
        context.dataStore.edit {
            it[SettingsKeys.LRCLIB_LYRIC_DEFAULT_OFFSET_MS] = normalized
        }
        updatePlaybackPreferenceSnapshot(context) {
            it.copy(lrclibLyricDefaultOffsetMs = normalized)
        }
    }

    suspend fun setAmllTtmlLyricDefaultOffsetMs(offsetMs: Long) {
        val normalized = normalizeLyricDefaultOffsetMs(offsetMs)
        context.dataStore.edit {
            it[SettingsKeys.AMLL_TTML_LYRIC_DEFAULT_OFFSET_MS] = normalized
        }
        updatePlaybackPreferenceSnapshot(context) {
            it.copy(amllTtmlLyricDefaultOffsetMs = normalized)
        }
    }

    suspend fun setBiliCcSubtitleLyricDefaultOffsetMs(offsetMs: Long) {
        val normalized = normalizeLyricDefaultOffsetMs(offsetMs)
        context.dataStore.edit {
            it[SettingsKeys.BILI_CC_SUBTITLE_LYRIC_DEFAULT_OFFSET_MS] = normalized
        }
        updatePlaybackPreferenceSnapshot(context) {
            it.copy(biliCcSubtitleLyricDefaultOffsetMs = normalized)
        }
    }

    suspend fun resetLyricDefaultOffsets() {
        context.dataStore.edit {
            it[SettingsKeys.CLOUD_MUSIC_LYRIC_DEFAULT_OFFSET_MS] = DEFAULT_CLOUD_MUSIC_LYRIC_OFFSET_MS
            it[SettingsKeys.QQ_MUSIC_LYRIC_DEFAULT_OFFSET_MS] = DEFAULT_QQ_MUSIC_LYRIC_OFFSET_MS
            it[SettingsKeys.KUGOU_LYRIC_DEFAULT_OFFSET_MS] = DEFAULT_KUGOU_LYRIC_OFFSET_MS
            it[SettingsKeys.LRCLIB_LYRIC_DEFAULT_OFFSET_MS] = DEFAULT_LRCLIB_LYRIC_OFFSET_MS
            it[SettingsKeys.AMLL_TTML_LYRIC_DEFAULT_OFFSET_MS] = DEFAULT_AMLL_TTML_LYRIC_OFFSET_MS
            it[SettingsKeys.BILI_CC_SUBTITLE_LYRIC_DEFAULT_OFFSET_MS] = DEFAULT_BILI_CC_SUBTITLE_LYRIC_OFFSET_MS
        }
        updatePlaybackPreferenceSnapshot(context) {
            it.copy(
                cloudMusicLyricDefaultOffsetMs = DEFAULT_CLOUD_MUSIC_LYRIC_OFFSET_MS,
                qqMusicLyricDefaultOffsetMs = DEFAULT_QQ_MUSIC_LYRIC_OFFSET_MS,
                kugouLyricDefaultOffsetMs = DEFAULT_KUGOU_LYRIC_OFFSET_MS,
                lrclibLyricDefaultOffsetMs = DEFAULT_LRCLIB_LYRIC_OFFSET_MS,
                amllTtmlLyricDefaultOffsetMs = DEFAULT_AMLL_TTML_LYRIC_OFFSET_MS,
                biliCcSubtitleLyricDefaultOffsetMs = DEFAULT_BILI_CC_SUBTITLE_LYRIC_OFFSET_MS
            )
        }
    }

    suspend fun setAdvancedLyricsEnabled(enabled: Boolean) {
        autoSettingsRepository.setAdvancedLyricsEnabled(enabled)
    }

    suspend fun setCoherentFeedbackEnabled(enabled: Boolean) {
        autoSettingsRepository.setCoherentFeedbackEnabled(enabled)
    }

    suspend fun setLyriconEnabled(enabled: Boolean) {
        autoSettingsRepository.setLyriconEnabled(enabled)
        updatePlaybackPreferenceSnapshot(context) { it.copy(lyriconEnabled = enabled) }
    }

    suspend fun setExternalBluetoothLyricsEnabled(enabled: Boolean) {
        autoSettingsRepository.setExternalBluetoothLyricsEnabled(enabled)
    }

    suspend fun setExternalBluetoothTranslationEnabled(enabled: Boolean) {
        autoSettingsRepository.setExternalBluetoothTranslationEnabled(enabled)
    }

    suspend fun setBluetoothMetadataMode(mode: BluetoothMetadataMode) {
        setSetting(AutoSettingsSchema.lyrics.bluetoothMetadataMode, mode.storageValue)
    }

    suspend fun setDynamicIslandLyricsEnabled(enabled: Boolean) {
        if (enabled) {
            setExternalBluetoothLyricsEnabled(true)
            setExternalBluetoothTranslationEnabled(true)
        }
        setSetting(AutoSettingsSchema.lyrics.dynamicIslandLyricsEnabled, enabled)
    }

    suspend fun setXiaomiSuperIslandLyricEnabled(enabled: Boolean) {
        setSetting(AutoSettingsSchema.lyrics.xiaomiSuperIslandLyricEnabled, enabled)
    }

    suspend fun setColorOsLockscreenLyricsEnabled(enabled: Boolean) {
        autoSettingsRepository.setColorOsLockscreenLyricsEnabled(enabled)
    }

    suspend fun setXiaomiSuperIslandSettings(settings: XiaomiSuperIslandSettings) {
        context.dataStore.edit {
            it[XIAOMI_SUPER_ISLAND_SETTINGS] = settings.sanitized().encode()
        }
    }

    suspend fun setFloatingLyricsPreferences(preferences: FloatingLyricsPreferences) {
        val normalized = preferences.normalized()
        context.dataStore.edit { prefs ->
            prefs[SettingsKeys.FLOATING_LYRICS_ENABLED] = normalized.enabled
            prefs[SettingsKeys.FLOATING_LYRICS_HIDE_IN_APP] = normalized.hideInApp
            prefs[SettingsKeys.FLOATING_LYRICS_LONG_PRESS_DRAG_ENABLED] =
                normalized.longPressDragEnabled
            prefs[SettingsKeys.FLOATING_LYRICS_CLICK_THROUGH_ENABLED] =
                normalized.clickThroughEnabled
            prefs[SettingsKeys.FLOATING_LYRICS_TEXT_COLOR] = normalized.textColorHex
            prefs[SettingsKeys.FLOATING_LYRICS_RENDER_STYLE] = normalized.renderStyle
            prefs[SettingsKeys.FLOATING_LYRICS_OUTLINE_COLOR] = normalized.outlineColorHex
            prefs[SettingsKeys.FLOATING_LYRICS_FONT_SIZE_SP] = normalized.fontSizeSp
            prefs[SettingsKeys.FLOATING_LYRICS_OUTLINE_WIDTH_DP] = normalized.outlineWidthDp
            prefs[SettingsKeys.FLOATING_LYRICS_LYRIC_ALPHA] = normalized.lyricAlpha
            prefs[SettingsKeys.FLOATING_LYRICS_TRANSLATION_OUTLINE_WIDTH_DP] =
                normalized.translationOutlineWidthDp
            prefs[SettingsKeys.FLOATING_LYRICS_TRANSLATION_ALPHA] =
                normalized.translationAlpha
            prefs[SettingsKeys.FLOATING_LYRICS_MAX_WIDTH_DP] = normalized.maxWidthDp
            prefs[SettingsKeys.FLOATING_LYRICS_LANDSCAPE_MAX_WIDTH_DP] = normalized.landscapeMaxWidthDp
            prefs[SettingsKeys.FLOATING_LYRICS_SENTENCE_COUNT] = normalized.sentenceCount
            prefs[SettingsKeys.FLOATING_LYRICS_LONG_LINE_MODE] = normalized.longLineMode
            prefs[SettingsKeys.FLOATING_LYRICS_POSITION_X] = normalized.positionX
            prefs[SettingsKeys.FLOATING_LYRICS_POSITION_Y] = normalized.positionY
            prefs[SettingsKeys.FLOATING_LYRICS_LANDSCAPE_POSITION_X] = normalized.landscapePositionX
            prefs[SettingsKeys.FLOATING_LYRICS_LANDSCAPE_POSITION_Y] = normalized.landscapePositionY
            prefs[SettingsKeys.FLOATING_LYRICS_ALIGNMENT] = normalized.alignment
            prefs[SettingsKeys.FLOATING_LYRICS_SHOW_TRANSLATION] = normalized.showTranslation
            prefs[SettingsKeys.FLOATING_LYRICS_REVEAL_ANIMATION_ENABLED] =
                normalized.revealAnimationEnabled
        }
    }

    suspend fun setFloatingLyricsEnabled(enabled: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[SettingsKeys.FLOATING_LYRICS_ENABLED] = enabled
        }
    }

    suspend fun setFloatingLyricsPosition(
        positionX: Float,
        positionY: Float,
        isLandscape: Boolean
    ) {
        val normalizedX = normalizeFloatingLyricsPosition(positionX)
        val normalizedY = normalizeFloatingLyricsPosition(positionY)
        context.dataStore.edit { prefs ->
            if (isLandscape) {
                prefs[SettingsKeys.FLOATING_LYRICS_LANDSCAPE_POSITION_X] = normalizedX
                prefs[SettingsKeys.FLOATING_LYRICS_LANDSCAPE_POSITION_Y] = normalizedY
            } else {
                prefs[SettingsKeys.FLOATING_LYRICS_POSITION_X] = normalizedX
                prefs[SettingsKeys.FLOATING_LYRICS_POSITION_Y] = normalizedY
            }
        }
    }

    suspend fun setAdvancedBlurEnabled(enabled: Boolean) {
        autoSettingsRepository.setAdvancedBlurEnabled(enabled)
    }

    suspend fun setEnhancedAdvancedBlurEnabled(enabled: Boolean) {
        autoSettingsRepository.setEnhancedAdvancedBlurEnabled(enabled)
    }

    suspend fun setEnhancedAdvancedBlurRadiusDp(radiusDp: Float) {
        autoSettingsRepository.setEnhancedAdvancedBlurRadiusDp(radiusDp)
    }

    suspend fun setAdvancedBlurQuality(quality: AdvancedBlurQuality) {
        autoSettingsRepository.setAdvancedBlurQuality(quality.storageValue)
    }

    suspend fun setNowPlayingAudioReactiveEnabled(enabled: Boolean) {
        autoSettingsRepository.setNowPlayingAudioReactiveEnabled(enabled)
    }

    suspend fun setNowPlayingDynamicBackgroundEnabled(enabled: Boolean) {
        autoSettingsRepository.setNowPlayingDynamicBackgroundEnabled(enabled)
    }

    suspend fun setNowPlayingCoverBlurBackgroundEnabled(enabled: Boolean) {
        autoSettingsRepository.setNowPlayingCoverBlurBackgroundEnabled(enabled)
    }

    suspend fun setNowPlayingCoverBlurAmount(amount: Float) {
        autoSettingsRepository.setNowPlayingCoverBlurAmount(amount)
    }

    suspend fun setNowPlayingCoverBlurDarken(amount: Float) {
        autoSettingsRepository.setNowPlayingCoverBlurDarken(amount)
    }

    suspend fun setLyricFontScale(scale: Float) {
        context.dataStore.edit { it[SettingsKeys.LYRIC_FONT_SCALE] = normalizeLyricFontScale(scale) }
    }

    suspend fun setLyricLineSpacingScale(scale: Float) {
        context.dataStore.edit {
            it[SettingsKeys.LYRIC_LINE_SPACING_SCALE] = normalizeLyricLineSpacingScale(scale)
        }
    }

    suspend fun setLyricFontScale(target: LyricFontScaleTarget, scale: Float) {
        val key = when (target) {
            LyricFontScaleTarget.COVER_LYRIC -> SettingsKeys.NOWPLAYING_COVER_LYRIC_FONT_SCALE
            LyricFontScaleTarget.COVER_TRANSLATION ->
                SettingsKeys.NOWPLAYING_COVER_TRANSLATION_FONT_SCALE
            LyricFontScaleTarget.LYRICS_PAGE_LYRIC -> SettingsKeys.LYRICS_PAGE_LYRIC_FONT_SCALE
            LyricFontScaleTarget.LYRICS_PAGE_TRANSLATION ->
                SettingsKeys.LYRICS_PAGE_TRANSLATION_FONT_SCALE
        }
        context.dataStore.edit { it[key] = normalizeLyricFontScale(scale) }
    }

    suspend fun setPlaybackControlLayoutPreferences(
        preferences: PlaybackControlLayoutPreferences
    ) {
        context.dataStore.edit {
            it[NOW_PLAYING_CONTROL_PLACEMENT] = preferences.nowPlayingPlacement.ordinal
            it[NOW_PLAYING_CONTROL_SIZE] = preferences.nowPlayingSize.ordinal
            it[LYRICS_CONTROL_SIZE] = preferences.lyricsSize.ordinal
        }
    }

    suspend fun setUiDensityScale(scale: Float) {
        autoSettingsRepository.setUiDensityScale(normalizeUiDensityScale(scale))
    }

    suspend fun setBypassProxy(enabled: Boolean) {
        context.dataStore.edit { it[SettingsKeys.BYPASS_PROXY] = enabled }
        synchronizeBootstrapSettingsSnapshot(context)
    }

    suspend fun setHapticFeedbackEnabled(enabled: Boolean) {
        autoSettingsRepository.setHapticFeedbackEnabled(enabled)
    }

    suspend fun setBackgroundImageUri(uri: String?) {
        context.dataStore.edit {
            if (uri == null) {
                it.remove(SettingsKeys.BACKGROUND_IMAGE_URI)
            } else {
                it[SettingsKeys.BACKGROUND_IMAGE_URI] = uri
            }
        }
    }

    suspend fun setDownloadDirectoryUri(uri: String?) {
        val normalizedUri = ManagedDownloadDirectoryIdentity.normalizeConfiguredDirectoryUri(uri)
        context.dataStore.edit {
            if (normalizedUri == null) {
                it.remove(SettingsKeys.DOWNLOAD_DIRECTORY_URI)
            } else {
                it[SettingsKeys.DOWNLOAD_DIRECTORY_URI] = normalizedUri
            }
        }
        synchronizeBootstrapSettingsSnapshot(context)
    }

    suspend fun setBackgroundImageBlur(blur: Float) {
        autoSettingsRepository.setBackgroundImageBlur(blur)
    }

    suspend fun setBackgroundImageAlpha(alpha: Float) {
        autoSettingsRepository.setBackgroundImageAlpha(alpha)
    }

    suspend fun setMaxCacheSizeBytes(bytes: Long) {
        val normalized = CacheSizePolicy.normalizeCacheSizeBytes(bytes)
        context.dataStore.edit { it[SettingsKeys.MAX_CACHE_SIZE_BYTES] = normalized }
        updatePlaybackPreferenceSnapshot(context) { it.copy(maxCacheSizeBytes = normalized) }
    }

    suspend fun setDownloadDirectory(uri: String?, label: String?) {
        val normalizedUri = ManagedDownloadDirectoryIdentity.normalizeConfiguredDirectoryUri(uri)
        context.dataStore.edit {
            if (normalizedUri.isNullOrBlank()) {
                it.remove(SettingsKeys.DOWNLOAD_DIRECTORY_URI)
                it.remove(SettingsKeys.DOWNLOAD_DIRECTORY_LABEL)
            } else {
                it[SettingsKeys.DOWNLOAD_DIRECTORY_URI] = normalizedUri
                if (label.isNullOrBlank()) {
                    it.remove(SettingsKeys.DOWNLOAD_DIRECTORY_LABEL)
                } else {
                    it[SettingsKeys.DOWNLOAD_DIRECTORY_LABEL] = label
                }
            }
        }
        synchronizeBootstrapSettingsSnapshot(context)
    }

    suspend fun setDownloadFileNameTemplate(template: String?) {
        val normalized = normalizeDownloadFileNameTemplate(template)
        context.dataStore.edit {
            if (normalized == null) {
                it.remove(SettingsKeys.DOWNLOAD_FILE_NAME_TEMPLATE)
            } else {
                it[SettingsKeys.DOWNLOAD_FILE_NAME_TEMPLATE] = normalized
            }
        }
        synchronizeBootstrapSettingsSnapshot(context)
    }

    suspend fun setDownloadMetadataPostProcessingEnabled(enabled: Boolean) {
        autoSettingsRepository.setDownloadMetadataPostProcessingEnabled(enabled)
    }

    suspend fun setShowLyricTranslation(enabled: Boolean) {
        autoSettingsRepository.setShowLyricTranslation(enabled)
    }

    /** 在线歌词带的翻译都是中文，界面不是中文的新用户默认不显示；自己选过的不动 */
    suspend fun hideLyricTranslationUnlessChosen() {
        context.dataStore.edit {
            if (SettingsKeys.SHOW_LYRIC_TRANSLATION !in it) it[SettingsKeys.SHOW_LYRIC_TRANSLATION] = false
        }
    }

    suspend fun setLyricTranslationUsePhonetic(enabled: Boolean) {
        autoSettingsRepository.setLyricTranslationUsePhonetic(enabled)
    }

    /** 将设置更新与启动缓存发布串行化，避免旧观察事件覆盖新选择 */
    suspend fun setDefaultStartDestination(route: String) {
        synchronizeStartDestinationSnapshot(context) {
            autoSettingsRepository.setDefaultStartDestination(route)
        }
    }

    suspend fun setAutoShowKeyboard(enabled: Boolean) {
        autoSettingsRepository.setAutoShowKeyboard(enabled)
    }

    suspend fun setHomeCardContinue(enabled: Boolean) {
        autoSettingsRepository.setHomeCardContinue(enabled)
    }

    suspend fun setHomeCardTrending(enabled: Boolean) {
        autoSettingsRepository.setHomeCardTrending(enabled)
    }

    suspend fun setHomeCardRadar(enabled: Boolean) {
        autoSettingsRepository.setHomeCardRadar(enabled)
    }

    suspend fun setHomeCardRecommended(enabled: Boolean) {
        autoSettingsRepository.setHomeCardRecommended(enabled)
    }

    suspend fun setHomeCardBilibili(enabled: Boolean) {
        autoSettingsRepository.setHomeCardBilibili(enabled)
    }

    suspend fun setInternationalHomeOrder(order: List<String>) {
        val normalized = applyHomeSectionOrder(InternationalHomeSectionIds.DEFAULT_ORDER, order, emptySet())
        context.dataStore.edit { it[AutoSettingsKeys.INTERNATIONAL_HOME_ORDER] = encodeHomeSectionOrder(normalized) }
    }

    suspend fun setInternationalHomeSectionVisible(id: String, visible: Boolean) {
        if (id !in InternationalHomeSectionIds.DEFAULT_ORDER) return
        updateHomeSectionHiddenAtomically(
            key = AutoSettingsKeys.INTERNATIONAL_HOME_HIDDEN,
            defaults = InternationalHomeSectionIds.DEFAULT_ORDER,
            id = id,
            visible = visible
        )
    }

    suspend fun setInternationalHomeFeedKindVisible(id: String, visible: Boolean) {
        if (id !in InternationalHomeFeedKindIds.DEFAULT_ORDER) return
        updateHomeSectionHiddenAtomically(
            key = AutoSettingsKeys.INTERNATIONAL_HOME_FEED_HIDDEN,
            defaults = InternationalHomeFeedKindIds.DEFAULT_ORDER,
            id = id,
            visible = visible
        )
    }

    suspend fun setHomeMajorOrder(order: List<String>) {
        autoSettingsRepository.setHomeMajorOrder(
            encodeHomeSectionOrder(order.ifEmpty { HomeMajorSectionIds.DEFAULT_ORDER })
        )
    }

    suspend fun setLibraryTabOrder(order: List<String>) {
        autoSettingsRepository.setLibraryTabOrder(order.joinToString(","))
    }

    suspend fun setHomeTrendingOrder(order: List<String>) {
        autoSettingsRepository.setHomeTrendingOrder(
            encodeHomeSectionOrder(order.ifEmpty { HomeTrendingSubSectionIds.DEFAULT_ORDER })
        )
    }

    suspend fun setHomeRadarOrder(order: List<String>) {
        autoSettingsRepository.setHomeRadarOrder(
            encodeHomeSectionOrder(order.ifEmpty { HomeRadarSubSectionIds.DEFAULT_ORDER })
        )
    }

    suspend fun setHomeRecommendedOrder(order: List<String>) {
        autoSettingsRepository.setHomeRecommendedOrder(
            encodeHomeSectionOrder(order.ifEmpty { HomeRecommendedSubSectionIds.DEFAULT_ORDER })
        )
    }

    suspend fun setHomeTrendingSubSectionVisible(id: String, visible: Boolean) {
        updateHomeSectionHiddenAtomically(
            key = AutoSettingsKeys.HOME_TRENDING_HIDDEN,
            defaults = HomeTrendingSubSectionIds.DEFAULT_ORDER,
            id = id,
            visible = visible
        )
    }

    suspend fun setHomeRadarSubSectionVisible(id: String, visible: Boolean) {
        updateHomeSectionHiddenAtomically(
            key = AutoSettingsKeys.HOME_RADAR_HIDDEN,
            defaults = HomeRadarSubSectionIds.DEFAULT_ORDER,
            id = id,
            visible = visible
        )
    }

    suspend fun setHomeRecommendedSubSectionVisible(id: String, visible: Boolean) {
        updateHomeSectionHiddenAtomically(
            key = AutoSettingsKeys.HOME_RECOMMENDED_HIDDEN,
            defaults = HomeRecommendedSubSectionIds.DEFAULT_ORDER,
            id = id,
            visible = visible
        )
    }

    private suspend fun updateHomeSectionHiddenAtomically(
        key: Preferences.Key<String>,
        defaults: List<String>,
        id: String,
        visible: Boolean
    ) {
        context.dataStore.edit { prefs ->
            val hidden = parseHomeSectionHidden(prefs[key], defaults).toMutableSet()
            if (visible) hidden.remove(id) else hidden.add(id)
            prefs[key] = encodeHomeSectionHidden(hidden)
        }
    }

    suspend fun setPlaybackFadeIn(enabled: Boolean) {
        context.dataStore.edit { it[SettingsKeys.PLAYBACK_FADE_IN] = enabled }
        updatePlaybackPreferenceSnapshot(context) { it.copy(playbackFadeIn = enabled) }
    }

    suspend fun setPlaybackCrossfadeNext(enabled: Boolean) {
        context.dataStore.edit { it[SettingsKeys.PLAYBACK_CROSSFADE_NEXT] = enabled }
        updatePlaybackPreferenceSnapshot(context) { it.copy(playbackCrossfadeNext = enabled) }
    }

    suspend fun setSleepTimerFinishCurrentOnExpiry(enabled: Boolean) {
        context.dataStore.edit {
            it[SettingsKeys.PLAYBACK_SLEEP_TIMER_FINISH_CURRENT_ON_EXPIRY] = enabled
        }
        updatePlaybackPreferenceSnapshot(context) {
            it.copy(sleepTimerFinishCurrentOnExpiry = enabled)
        }
    }

    suspend fun setPlaybackFadeInDurationMs(durationMs: Long) {
        val normalized = durationMs.coerceAtLeast(0L)
        context.dataStore.edit { it[SettingsKeys.PLAYBACK_FADE_IN_DURATION_MS] = normalized }
        updatePlaybackPreferenceSnapshot(context) {
            it.copy(playbackFadeInDurationMs = normalized)
        }
    }

    suspend fun setPlaybackFadeOutDurationMs(durationMs: Long) {
        val normalized = durationMs.coerceAtLeast(0L)
        context.dataStore.edit { it[SettingsKeys.PLAYBACK_FADE_OUT_DURATION_MS] = normalized }
        updatePlaybackPreferenceSnapshot(context) {
            it.copy(playbackFadeOutDurationMs = normalized)
        }
    }

    suspend fun setPlaybackCrossfadeInDurationMs(durationMs: Long) {
        val normalized = durationMs.coerceAtLeast(0L)
        context.dataStore.edit { it[SettingsKeys.PLAYBACK_CROSSFADE_IN_DURATION_MS] = normalized }
        updatePlaybackPreferenceSnapshot(context) {
            it.copy(playbackCrossfadeInDurationMs = normalized)
        }
    }

    suspend fun setPlaybackCrossfadeOutDurationMs(durationMs: Long) {
        val normalized = durationMs.coerceAtLeast(0L)
        context.dataStore.edit { it[SettingsKeys.PLAYBACK_CROSSFADE_OUT_DURATION_MS] = normalized }
        updatePlaybackPreferenceSnapshot(context) {
            it.copy(playbackCrossfadeOutDurationMs = normalized)
        }
    }

    suspend fun setPlaybackSpeed(speed: Float) {
        val normalized = normalizePlaybackSpeed(speed)
        context.dataStore.edit {
            it[SettingsKeys.PLAYBACK_SPEED] = normalized
        }
        updatePlaybackPreferenceSnapshot(context) { it.copy(playbackSpeed = normalized) }
    }

    suspend fun setPlaybackPitch(pitch: Float) {
        val normalized = normalizePlaybackPitch(pitch)
        context.dataStore.edit {
            it[SettingsKeys.PLAYBACK_PITCH] = normalized
        }
        updatePlaybackPreferenceSnapshot(context) { it.copy(playbackPitch = normalized) }
    }

    suspend fun setPlaybackEqualizerEnabled(enabled: Boolean) {
        context.dataStore.edit {
            it[SettingsKeys.PLAYBACK_EQUALIZER_ENABLED] = enabled
        }
        updatePlaybackPreferenceSnapshot(context) {
            it.copy(playbackEqualizerEnabled = enabled)
        }
    }

    suspend fun setPlaybackEqualizerPreset(presetId: String) {
        context.dataStore.edit {
            it[SettingsKeys.PLAYBACK_EQUALIZER_PRESET] = presetId
        }
        updatePlaybackPreferenceSnapshot(context) {
            it.copy(playbackEqualizerPreset = presetId)
        }
    }

    suspend fun setPlaybackEqualizerCustomBandLevels(levelsMb: List<Int>) {
        val normalizedLevels = levelsMb.toList()
        context.dataStore.edit { prefs ->
            val encoded = encodePlaybackEqualizerBandLevels(normalizedLevels)
            if (encoded.isNullOrBlank()) {
                prefs.remove(SettingsKeys.PLAYBACK_EQUALIZER_CUSTOM_BAND_LEVELS)
            } else {
                prefs[SettingsKeys.PLAYBACK_EQUALIZER_CUSTOM_BAND_LEVELS] = encoded
            }
        }
        updatePlaybackPreferenceSnapshot(context) {
            it.copy(playbackEqualizerCustomBandLevels = normalizedLevels)
        }
    }

    suspend fun setPlaybackLoudnessGainMb(levelMb: Int) {
        val normalized = normalizePlaybackLoudnessGainMb(levelMb)
        context.dataStore.edit {
            it[SettingsKeys.PLAYBACK_LOUDNESS_GAIN_MB] = normalized
        }
        updatePlaybackPreferenceSnapshot(context) {
            it.copy(playbackLoudnessGainMb = normalized)
        }
    }

    suspend fun setPlaybackVolumeBalance(balance: Float) {
        val normalized = normalizePlaybackVolumeBalance(balance)
        context.dataStore.edit {
            it[SettingsKeys.PLAYBACK_VOLUME_BALANCE] = normalized
        }
        updatePlaybackPreferenceSnapshot(context) {
            it.copy(playbackVolumeBalance = normalized)
        }
    }

    suspend fun setPlaybackVolumeNormalizationEnabled(enabled: Boolean) {
        context.dataStore.edit {
            it[SettingsKeys.PLAYBACK_VOLUME_NORMALIZATION_ENABLED] = enabled
        }
        updatePlaybackPreferenceSnapshot(context) {
            it.copy(playbackVolumeNormalizationEnabled = enabled)
        }
    }

    suspend fun setPlaybackHighResolutionOutputEnabled(enabled: Boolean) {
        context.dataStore.edit {
            it[SettingsKeys.PLAYBACK_HIGH_RESOLUTION_OUTPUT_ENABLED] = enabled
        }
        updatePlaybackPreferenceSnapshot(context) {
            it.copy(playbackHighResolutionOutputEnabled = enabled)
        }
    }

    suspend fun setAudioEffectsSettings(settings: AudioEffectsSettings) {
        val encoded = AudioEffectsSettingsCodec.encode(settings)
        context.dataStore.edit { it[SettingsKeys.AUDIO_EFFECTS_SETTINGS] = encoded }
        updatePlaybackPreferenceSnapshot(context) { it.copy(audioEffectsSettingsJson = encoded) }
    }

    suspend fun setUsbExclusiveFloatingKeepAlive(enabled: Boolean) {
        context.dataStore.edit { it[SettingsKeys.USB_EXCLUSIVE_FLOATING_KEEP_ALIVE] = enabled }
    }

    suspend fun setKeepLastPlaybackProgress(enabled: Boolean) {
        context.dataStore.edit { it[SettingsKeys.KEEP_LAST_PLAYBACK_PROGRESS] = enabled }
        updatePlaybackPreferenceSnapshot(context) {
            it.copy(keepLastPlaybackProgress = enabled)
        }
    }

    suspend fun setRememberLongFormPlaybackProgress(enabled: Boolean) {
        context.dataStore.edit {
            it[SettingsKeys.REMEMBER_LONG_FORM_PLAYBACK_PROGRESS] = enabled
        }
        updatePlaybackPreferenceSnapshot(context) {
            it.copy(rememberLongFormPlaybackProgress = enabled)
        }
    }

    suspend fun setKeepPlaybackModeState(enabled: Boolean) {
        context.dataStore.edit { it[SettingsKeys.KEEP_PLAYBACK_MODE_STATE] = enabled }
        updatePlaybackPreferenceSnapshot(context) {
            it.copy(keepPlaybackModeState = enabled)
        }
    }

    suspend fun setNeteaseAutoSourceSwitch(enabled: Boolean) {
        context.dataStore.edit { it[SettingsKeys.NETEASE_AUTO_SOURCE_SWITCH] = enabled }
        updatePlaybackPreferenceSnapshot(context) {
            it.copy(neteaseAutoSourceSwitch = enabled)
        }
    }

    suspend fun setNeteaseLocalSourceFallback(enabled: Boolean) {
        context.dataStore.edit { it[SettingsKeys.NETEASE_LOCAL_SOURCE_FALLBACK] = enabled }
        updatePlaybackPreferenceSnapshot(context) {
            it.copy(neteaseLocalSourceFallback = enabled)
        }
    }

    suspend fun setNeteasePlaybackSourceFallback(enabled: Boolean) {
        context.dataStore.edit {
            it[SettingsKeys.NETEASE_AUTO_SOURCE_SWITCH] = enabled
            it[SettingsKeys.NETEASE_LOCAL_SOURCE_FALLBACK] = enabled
        }
        updatePlaybackPreferenceSnapshot(context) {
            it.copy(
                neteaseAutoSourceSwitch = enabled,
                neteaseLocalSourceFallback = enabled
            )
        }
    }

    suspend fun setStopOnBluetoothDisconnect(enabled: Boolean) {
        context.dataStore.edit { it[SettingsKeys.STOP_ON_BLUETOOTH_DISCONNECT] = enabled }
        updatePlaybackPreferenceSnapshot(context) {
            it.copy(stopOnBluetoothDisconnect = enabled)
        }
    }

    suspend fun setUsbExclusivePlayback(enabled: Boolean) {
        context.dataStore.edit { it[SettingsKeys.USB_EXCLUSIVE_PLAYBACK] = enabled }
        updatePlaybackPreferenceSnapshot(context) {
            it.copy(usbExclusivePlayback = enabled)
        }
    }

    suspend fun setUsbExclusiveBackgroundPermissionPromptSuppressed(suppressed: Boolean) {
        context.dataStore.edit {
            it[USB_EXCLUSIVE_BACKGROUND_PERMISSION_PROMPT_SUPPRESSED] = suppressed
        }
    }

    suspend fun setUsbExclusiveSampleRateMode(mode: UsbExclusiveSampleRateMode) {
        usbExclusiveSettingsStore.setSampleRateMode(mode)
    }

    suspend fun setUsbExclusiveDeviceKey(deviceKey: String) {
        usbExclusiveSettingsStore.setSelectedDeviceKey(deviceKey)
    }

    suspend fun setUsbExclusiveBitDepthMode(mode: UsbExclusiveBitDepthMode) {
        usbExclusiveSettingsStore.setBitDepthMode(mode)
    }

    suspend fun setUsbExclusiveBitPerfect(enabled: Boolean) {
        usbExclusiveSettingsStore.setBitPerfect(enabled)
    }

    suspend fun setUsbExclusiveBufferProfile(profile: UsbExclusiveBufferProfile) {
        usbExclusiveSettingsStore.setBufferProfile(profile)
    }

    suspend fun setUsbExclusiveUnsupportedFormatPolicy(
        policy: UsbExclusiveUnsupportedFormatPolicy
    ) {
        usbExclusiveSettingsStore.setUnsupportedFormatPolicy(policy)
    }

    suspend fun setUsbExclusiveSampleRateCompatibility(enabled: Boolean) {
        usbExclusiveSettingsStore.setSampleRateCompatibilityEnabled(enabled)
    }

    suspend fun setUsbExclusiveBitDepthCompatibility(enabled: Boolean) {
        usbExclusiveSettingsStore.setBitDepthCompatibilityEnabled(enabled)
    }

    suspend fun setUsbExclusiveChannelCompatibility(enabled: Boolean) {
        usbExclusiveSettingsStore.setChannelCompatibilityEnabled(enabled)
    }

    suspend fun setUsbExclusiveForegroundBufferMs(bufferMs: Int) {
        usbExclusiveSettingsStore.setForegroundBufferMs(bufferMs)
    }

    suspend fun setUsbExclusiveBackgroundBufferMs(bufferMs: Int) {
        usbExclusiveSettingsStore.setBackgroundBufferMs(bufferMs)
    }

    suspend fun setUsbExclusiveVolumeRiskThresholdDbfs(thresholdDbfs: Int) {
        usbExclusiveSettingsStore.setVolumeRiskThresholdDbfs(thresholdDbfs)
    }

    suspend fun setUsbExclusivePreferences(preferences: UsbExclusivePreferences) {
        usbExclusiveSettingsStore.setPreferences(preferences)
    }

    suspend fun setAllowMixedPlayback(enabled: Boolean) {
        context.dataStore.edit { it[SettingsKeys.ALLOW_MIXED_PLAYBACK] = enabled }
        updatePlaybackPreferenceSnapshot(context) {
            it.copy(allowMixedPlayback = enabled)
        }
    }

    suspend fun setPreemptAudioFocus(enabled: Boolean) {
        context.dataStore.edit { it[SettingsKeys.PREEMPT_AUDIO_FOCUS] = enabled }
        updatePlaybackPreferenceSnapshot(context) {
            it.copy(preemptAudioFocus = enabled)
        }
    }

    suspend fun setContentRegion(region: ContentRegion) {
        context.dataStore.edit {
            // 亲手选过“自动”，就按新的判断来
            it[SettingsKeys.CONTENT_REGION_DETECTION_READY] = true
            when (region) {
                ContentRegion.AUTOMATIC -> it.remove(SettingsKeys.INTERNATIONALIZATION_ENABLED)
                else -> it[SettingsKeys.INTERNATIONALIZATION_ENABLED] = region == ContentRegion.INTERNATIONAL
            }
        }
    }

    /**
     * 已经在用的人升级后如果判断结果变了，就把原来的结果存成手动选择，
     * 免得首页突然换成另一个平台；新安装的不受影响。存好之前由 [keepsPreviousRegion] 沿用旧结果
     */
    suspend fun keepContentRegionAfterUpgrade() {
        context.dataStore.edit {
            val keepsPrevious = it.keepsPreviousRegion
            it[SettingsKeys.CONTENT_REGION_DETECTION_READY] = true
            val previous = previouslyInternational()
            if (keepsPrevious && previous == DeviceRegion.read(context).isMainlandChina) {
                it[SettingsKeys.INTERNATIONALIZATION_ENABLED] = previous
            }
        }
    }

    suspend fun setYouTubeEnabled(enabled: Boolean) {
        setSetting(AutoSettingsSchema.general.youtubeEnabled, enabled)
    }
}

private val Preferences.contentRegion: ContentRegion
    get() = when (this[SettingsKeys.INTERNATIONALIZATION_ENABLED]) {
        null -> ContentRegion.AUTOMATIC
        true -> ContentRegion.INTERNATIONAL
        false -> ContentRegion.MAINLAND_CHINA
    }

/** 旧版本留下的设置（包括刚恢复的旧备份）还没转成新的地区判断 */
private val Preferences.keepsPreviousRegion: Boolean
    get() = this[SettingsKeys.CONTENT_REGION_DETECTION_READY] != true &&
        this[SettingsKeys.STARTUP_ONBOARDING_COMPLETED] == true &&
        contentRegion == ContentRegion.AUTOMATIC

fun Preferences.toInternationalHomeLayout(): InternationalHomeLayout {
    val sections = InternationalHomeSectionIds.DEFAULT_ORDER
    return InternationalHomeLayout(
        order = parseHomeSectionOrder(this[AutoSettingsKeys.INTERNATIONAL_HOME_ORDER], sections),
        hidden = parseHomeSectionHidden(this[AutoSettingsKeys.INTERNATIONAL_HOME_HIDDEN], sections),
        hiddenFeedKinds = parseHomeSectionHidden(
            this[AutoSettingsKeys.INTERNATIONAL_HOME_FEED_HIDDEN],
            InternationalHomeFeedKindIds.DEFAULT_ORDER
        )
    )
}

private val HEX_COLOR_REGEX = Regex("^[0-9A-F]{6}$")

private fun normalizeHex(candidate: String): String? {
    val normalized = candidate.trim().removePrefix("#").uppercase(Locale.ROOT)
    return normalized.takeIf { HEX_COLOR_REGEX.matches(it) }
}

private fun parseColorPalette(raw: String?): List<String> {
    if (raw.isNullOrBlank()) return ThemeDefaults.PRESET_COLORS
    val parsed = raw.split(',')
        .mapNotNull(::normalizeHex)
        .distinct()
    return parsed.ifEmpty { ThemeDefaults.PRESET_COLORS }
}

internal fun Preferences.toFloatingLyricsPreferences(): FloatingLyricsPreferences {
    val outlineWidthDp = valueOr(SettingsKeys.FLOATING_LYRICS_OUTLINE_WIDTH_DP, 1.6f)
    val positionX = valueOr(SettingsKeys.FLOATING_LYRICS_POSITION_X, 0.1f)
    val positionY = valueOr(SettingsKeys.FLOATING_LYRICS_POSITION_Y, 0.7f)
    val maxWidthDp = normalizeFloatingLyricsMaxWidthDp(valueOr(SettingsKeys.FLOATING_LYRICS_MAX_WIDTH_DP, 280f))
    return FloatingLyricsPreferences(
        enabled = valueOr(SettingsKeys.FLOATING_LYRICS_ENABLED, false),
        hideInApp = valueOr(SettingsKeys.FLOATING_LYRICS_HIDE_IN_APP, false),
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
        lineSpacingScale = valueOr(SettingsKeys.LYRIC_LINE_SPACING_SCALE, DEFAULT_LYRIC_LINE_SPACING_SCALE)
    ).normalized()
}

private fun <T : Any> Preferences.valueOr(key: Preferences.Key<T>, fallback: T): T = this[key] ?: fallback
