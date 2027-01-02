package moe.ouom.neriplayer.data.settings

import moe.ouom.neriplayer.data.model.settings.appearance.FavoriteHeartColors
import moe.ouom.neriplayer.data.model.settings.appearance.FavoriteHeartSource
import moe.ouom.neriplayer.data.settings.appearance.DEFAULT_ADVANCED_BLUR_QUALITY
import moe.ouom.neriplayer.data.settings.appearance.DEFAULT_ENHANCED_ADVANCED_BLUR_RADIUS_DP
import android.content.Context
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsBackupKeys
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsKeys
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsMetadata
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsRepository
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsScopes
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsSections
import moe.ouom.neriplayer.data.model.settings.home.HomeMajorSectionIds
import moe.ouom.neriplayer.data.model.settings.home.HomeRadarSubSectionIds
import moe.ouom.neriplayer.data.model.settings.home.HomeRecommendedSubSectionIds
import moe.ouom.neriplayer.data.model.settings.home.HomeTrendingSubSectionIds
import moe.ouom.neriplayer.data.model.settings.home.encodeHomeSectionHidden
import moe.ouom.neriplayer.data.model.settings.home.encodeHomeSectionOrder
import moe.ouom.neriplayer.data.model.settings.home.parseHomeSectionHidden
import moe.ouom.neriplayer.data.model.settings.home.parseHomeSectionOrder
import moe.ouom.neriplayer.ksp.annotations.AutoSettingIcon
import moe.ouom.neriplayer.ksp.annotations.SettingAccessMode
import moe.ouom.neriplayer.ksp.annotations.SettingUiType
import moe.ouom.neriplayer.ksp.annotations.SettingValueType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

class AutoSettingsGeneratedTest {
    @Test
    fun colorOsLockscreenLyricsIsRegisteredForPersistenceAndBackup() {
        val setting = AutoSettingsMetadata.setting("coloros_lockscreen_lyrics_enabled")
        assertEquals(AutoSettingsSections.lyrics, setting?.section)
        assertTrue(AutoSettingsBackupKeys.booleanKeys.any { it.name == "coloros_lockscreen_lyrics_enabled" })
    }

    @Test
    fun gitHubProxyConsentStaysOnThisDevice() {
        assertFalse(AutoSettingsBackupKeys.booleanKeys.any { it.name == "app_update_github_proxy_enabled" })
        assertFalse(AutoSettingsBackupKeys.stringKeys.any { it.name == "app_update_github_proxy_address" })
        assertTrue(AutoSettingsBackupKeys.stringKeys.any { it.name == "app_update_channel" })
    }

    @Test
    fun homeBilibiliVisibilityIsRegisteredForPersistenceAndBackup() {
        val setting = AutoSettingsMetadata.setting("home_card_bilibili")
        assertEquals(AutoSettingsSections.personalization, setting?.section)
        assertTrue(AutoSettingsBackupKeys.booleanKeys.any { it.name == "home_card_bilibili" })
    }

    @Test
    fun homeSectionOrderKeysAreRegisteredAsCustomStringSettings() {
        listOf(
            "home_major_order",
            "home_trending_order",
            "home_trending_hidden",
            "home_radar_order",
            "home_radar_hidden",
            "home_recommended_order",
            "home_recommended_hidden"
        ).forEach { keyName ->
            val metadata = AutoSettingsMetadata.setting(keyName)
            assertEquals(SettingValueType.String, metadata?.valueType)
            assertEquals(SettingUiType.Custom, metadata?.ui)
            assertEquals(AutoSettingsSections.personalization, metadata?.section)
            assertTrue(
                "home section setting should be exportable: $keyName",
                AutoSettingsBackupKeys.stringKeys.any { it.name == keyName }
            )
        }
    }

    @Test
    fun songSubtitlesAreOnByDefaultAndKeepTheChoiceAcrossRepositories() = runBlocking {
        val key = AutoSettingsKeys.SHOW_SONG_SUBTITLES
        val metadata = AutoSettingsMetadata.requireSetting(key)
        assertEquals(SettingUiType.Switch, metadata.ui)
        assertEquals(AutoSettingsSections.personalization, metadata.section)
        assertTrue(key in AutoSettingsBackupKeys.booleanKeys)
        val context = IsolatedSettingsDataStore.context(
            moe.ouom.neriplayer.data.testing.InMemorySharedPreferencesRegistry()
        )
        IsolatedSettingsDataStore.withEmptySettings(context) {
            val repository = SettingsRepository(context)
            assertTrue(repository.showSongSubtitlesFlow.first())
            repository.setShowSongSubtitles(false)
            assertFalse(SettingsRepository(context).showSongSubtitlesFlow.first())
            repository.setShowSongSubtitles(true)
            assertTrue(SettingsRepository(context).showSongSubtitlesFlow.first())
        }
    }

    @Test
    fun favoriteHeartChoicesAreBackedUpAndUnreadableOnesFallBack() = runBlocking {
        assertTrue(AutoSettingsKeys.FAVORITE_HEART_ENABLED in AutoSettingsBackupKeys.booleanKeys)
        assertTrue(AutoSettingsKeys.FAVORITE_HEART_FILLED in AutoSettingsBackupKeys.booleanKeys)
        assertTrue(AutoSettingsKeys.FAVORITE_HEART_COLOR in AutoSettingsBackupKeys.stringKeys)
        assertTrue(AutoSettingsKeys.FAVORITE_HEART_SOURCE in AutoSettingsBackupKeys.stringKeys)
        val context = IsolatedSettingsDataStore.context(
            moe.ouom.neriplayer.data.testing.InMemorySharedPreferencesRegistry()
        )
        IsolatedSettingsDataStore.withEmptySettings(context) {
            val repository = SettingsRepository(context)
            assertTrue(repository.favoriteHeartEnabledFlow.first())
            assertTrue(repository.favoriteHeartFilledFlow.first())
            assertEquals(FavoriteHeartColors.DEFAULT, repository.favoriteHeartColorFlow.first())
            assertEquals(FavoriteHeartSource.BOTH, repository.favoriteHeartSourceFlow.first())

            repository.setFavoriteHeartColor("#ff5c8a")
            repository.setFavoriteHeartSource(FavoriteHeartSource.NETEASE)
            assertEquals("FF5C8A", repository.favoriteHeartColorFlow.first())
            assertEquals(FavoriteHeartSource.NETEASE, repository.favoriteHeartSourceFlow.first())

            repository.setFavoriteHeartColor(FavoriteHeartColors.THEME)
            assertEquals(FavoriteHeartColors.THEME, repository.favoriteHeartColorFlow.first())

            repository.setFavoriteHeartColor("red")
            assertEquals(FavoriteHeartColors.DEFAULT, repository.favoriteHeartColorFlow.first())
        }
    }

    @Test
    fun libraryTabOrderIsBackedUpAndDefaultsToTheRegionOrder() = runBlocking {
        val metadata = AutoSettingsMetadata.setting("library_tab_order")
        assertEquals(SettingValueType.String, metadata?.valueType)
        assertEquals(SettingUiType.Custom, metadata?.ui)
        assertEquals(AutoSettingsSections.personalization, metadata?.section)
        assertTrue(AutoSettingsBackupKeys.stringKeys.any { it.name == "library_tab_order" })

        val context = IsolatedSettingsDataStore.context(
            moe.ouom.neriplayer.data.testing.InMemorySharedPreferencesRegistry()
        )
        IsolatedSettingsDataStore.withEmptySettings(context) {
            val repository = SettingsRepository(context)
            assertEquals(emptyList<String>(), repository.libraryTabOrderFlow.first())

            repository.setLibraryTabOrder(listOf("favorite", "local", "favorite", " bilibili "))
            assertEquals(listOf("favorite", "local", "bilibili"), SettingsRepository(context).libraryTabOrderFlow.first())

            repository.setLibraryTabOrder(emptyList())
            assertEquals(emptyList<String>(), repository.libraryTabOrderFlow.first())
        }
    }

    @Test
    fun exploreAndModSourceOrdersAreStoredSeparatelyAndBackedUp() = runBlocking {
        assertEquals(SettingUiType.Custom, AutoSettingsMetadata.setting("explore_source_order")?.ui)
        listOf("explore_source_order", "mod_source_order").forEach { key ->
            assertTrue(key, AutoSettingsBackupKeys.stringKeys.any { it.name == key })
        }
        val context = IsolatedSettingsDataStore.context(
            moe.ouom.neriplayer.data.testing.InMemorySharedPreferencesRegistry()
        )
        IsolatedSettingsDataStore.withEmptySettings(context) {
            val repository = SettingsRepository(context)
            repository.sourceOrders.setExploreSourceOrder(listOf("mods", "netease"))
            repository.sourceOrders.setModSourceOrder(listOf("com.example.b", "com.example.a"))
            assertEquals(listOf("mods", "netease"), repository.sourceOrders.exploreSourceOrderFlow.first())
            assertEquals(listOf("com.example.b", "com.example.a"), repository.sourceOrders.modSourceOrderFlow.first())

            repository.sourceOrders.setExploreSourceOrder(emptyList())
            assertEquals(emptyList<String>(), repository.sourceOrders.exploreSourceOrderFlow.first())
        }
    }

    @Test
    fun homeSectionOrderDefaultsMatchTheSectionDefaults() = runBlocking {
        val context = IsolatedSettingsDataStore.context(
            moe.ouom.neriplayer.data.testing.InMemorySharedPreferencesRegistry()
        )
        IsolatedSettingsDataStore.withEmptySettings(context) {
            assertEquals(
                encodeHomeSectionOrder(HomeMajorSectionIds.DEFAULT_ORDER),
                AutoSettingsRepository(context).homeMajorOrderFlow.first()
            )
        }
        assertEquals(
            HomeTrendingSubSectionIds.DEFAULT_ORDER,
            parseHomeSectionOrder(
                "top_soaring,personalized_new_songs,top_hot,top_new",
                HomeTrendingSubSectionIds.DEFAULT_ORDER
            )
        )
        assertEquals(
            HomeRadarSubSectionIds.DEFAULT_ORDER,
            parseHomeSectionOrder(
                "daily_recommend,private_fm,personal_radar,radar_playlists",
                HomeRadarSubSectionIds.DEFAULT_ORDER
            )
        )
        assertEquals(
            HomeRecommendedSubSectionIds.DEFAULT_ORDER,
            parseHomeSectionOrder(
                "personalized,daily_resource,high_quality,hot_playlists,acg_playlists",
                HomeRecommendedSubSectionIds.DEFAULT_ORDER
            )
        )
        assertEquals(
            emptySet<String>(),
            parseHomeSectionHidden("", HomeTrendingSubSectionIds.DEFAULT_ORDER)
        )
        assertEquals(
            emptySet<String>(),
            parseHomeSectionHidden("", HomeRadarSubSectionIds.DEFAULT_ORDER)
        )
        assertEquals(
            emptySet<String>(),
            parseHomeSectionHidden("", HomeRecommendedSubSectionIds.DEFAULT_ORDER)
        )
    }

    @Test
    fun homeSectionOrderEncodingRoundTripsThroughTheRepositoryCodecs() {
        assertEquals(
            "radar,continue",
            encodeHomeSectionOrder(listOf("radar", "continue"))
        )
        assertEquals(
            "private_fm",
            encodeHomeSectionHidden(setOf("private_fm"))
        )
        assertEquals(
            listOf("radar", "continue"),
            parseHomeSectionOrder(
                encodeHomeSectionOrder(listOf("radar", "continue")),
                HomeMajorSectionIds.DEFAULT_ORDER
            ).take(2)
        )
        assertEquals(
            setOf("private_fm"),
            parseHomeSectionHidden(
                encodeHomeSectionHidden(setOf("private_fm")),
                HomeRadarSubSectionIds.DEFAULT_ORDER
            )
        )
    }

    @Test
    fun homeBilibiliVisibilityDefaultsOnAndRetainsAnExplicitOptOut() = runBlocking {
        val filesDir = File.createTempFile("neriplayer-home-bilibili", "").apply {
            delete()
            mkdirs()
            deleteOnExit()
        }
        val context = mock(Context::class.java)
        `when`(context.filesDir).thenReturn(filesDir)
        `when`(context.applicationContext).thenReturn(context)
        val repository = AutoSettingsRepository(context)

        assertTrue(repository.homeCardBilibiliFlow.first())
        repository.setHomeCardBilibili(false)
        assertEquals(false, AutoSettingsRepository(context).homeCardBilibiliFlow.first())
        repository.setHomeCardBilibili(true)
        assertTrue(repository.homeCardBilibiliFlow.first())
    }

    @Test
    fun generatedBackupKeysCoverSettingsSchema() {
        val booleanKeyNames = AutoSettingsBackupKeys.booleanKeys.map { it.name }.toSet()
        val floatKeyNames = AutoSettingsBackupKeys.floatKeys.map { it.name }.toSet()
        val intKeyNames = AutoSettingsBackupKeys.intKeys.map { it.name }.toSet()
        val longKeyNames = AutoSettingsBackupKeys.longKeys.map { it.name }.toSet()
        val stringKeyNames = AutoSettingsBackupKeys.stringKeys.map { it.name }.toSet()

        assertTrue(
            "display switch should be exportable",
            "nowplaying_keep_screen_on" in booleanKeyNames
        )
        assertTrue(
            "song title marquee switch should be exportable",
            "nowplaying_song_title_marquee_enabled" in booleanKeyNames
        )
        assertTrue(
            "general switch should be exportable",
            "haptic_feedback_enabled" in booleanKeyNames
        )
        assertTrue(
            "explore search history switch should be exportable",
            "explore_search_history_enabled" in booleanKeyNames
        )
        assertTrue(
            "local library auto refresh switch should be exportable",
            "local_library_auto_refresh_enabled" in booleanKeyNames
        )
        assertTrue(
            "USB attach handling switch should be exportable",
            "usb_device_attach_handling_enabled" in booleanKeyNames
        )
        assertTrue(
            "display tab switch should be exportable",
            "always_use_new_tab_style" in booleanKeyNames
        )
        assertTrue(
            "general idle shutdown duration should be exportable",
            "playback_service_idle_shutdown_minutes" in intKeyNames
        )
        assertTrue(
            "motion switch should be exportable",
            "advanced_lyrics_enabled" in booleanKeyNames
        )
        assertTrue(
            "coherent feedback choice should be exportable",
            "coherent_feedback_enabled" in booleanKeyNames
        )
        assertTrue(
            "enhanced advanced blur choice should be exportable",
            "enhanced_advanced_blur_enabled" in booleanKeyNames
        )
        assertTrue(
            "enhanced advanced blur radius should be exportable",
            "enhanced_advanced_blur_radius_dp" in floatKeyNames
        )
        assertTrue(
            "advanced blur quality should be exportable",
            "advanced_blur_quality" in stringKeyNames
        )
        assertTrue(
            "backup switch should be exportable",
            "silent_github_sync_failure" in booleanKeyNames
        )
        assertTrue(
            "key-only setting should still be exportable",
            "dynamic_color" in booleanKeyNames
        )
        assertTrue(
            "general float should be exportable",
            "ui_density_scale" in floatKeyNames
        )
        listOf(
            "nowplaying_cover_lyric_font_scale",
            "nowplaying_cover_translation_font_scale",
            "lyrics_page_lyric_font_scale",
            "lyrics_page_translation_font_scale",
            "lyric_line_spacing_scale"
        ).forEach { keyName ->
            assertTrue(
                "lyric scale should be exportable: $keyName",
                keyName in floatKeyNames
            )
        }
        assertTrue(
            "playback long should be exportable",
            "max_cache_size_bytes" in longKeyNames
        )
        assertTrue(
            "volume normalization should be exportable",
            "playback_volume_normalization_enabled" in booleanKeyNames
        )
        assertTrue(
            "high resolution output should be exportable",
            "playback_high_resolution_output_enabled" in booleanKeyNames
        )
        assertTrue(
            "compatible playback should be exportable",
            "compatible_playback_enabled" in booleanKeyNames
        )
        assertTrue(
            "skipping disliked songs should be exportable",
            "dislike_list_in_playback_enabled" in booleanKeyNames
        )
        listOf(
            "playback_loudness_max_boost_db",
            "playback_loudness_offset_netease_db",
            "playback_loudness_offset_bilibili_db",
            "playback_loudness_offset_youtube_music_db",
            "playback_loudness_offset_local_db"
        ).forEach { keyName ->
            assertTrue("loudness tuning should be exportable: $keyName", keyName in intKeyNames)
        }
        assertTrue(
            "theme string should be exportable",
            "theme_color_palette_v2" in stringKeyNames
        )
        assertFalse(
            "device-local custom font path should not be exportable",
            "custom_font_path" in stringKeyNames
        )
        assertFalse(
            "device-local custom font name should not be exportable",
            "custom_font_name" in stringKeyNames
        )
        assertTrue(
            "floating lyrics render style should be exportable",
            "floating_lyrics_render_style" in stringKeyNames
        )
        assertTrue(
            "floating lyrics long-press drag switch should be exportable",
            "floating_lyrics_long_press_drag_enabled" in booleanKeyNames
        )
        listOf(
            "floating_lyrics_landscape_position_x",
            "floating_lyrics_landscape_position_y"
        ).forEach { keyName ->
            assertTrue(
                "landscape floating lyrics position should be exportable: $keyName",
                keyName in floatKeyNames
            )
        }
        assertTrue(
            "download string should be exportable",
            "download_directory_uri" in stringKeyNames
        )
        assertTrue(
            "display lyrics switch should be exportable",
            "show_lyric_translation" in booleanKeyNames
        )
        assertTrue(
            "cover lyric font scale should be exportable",
            "nowplaying_cover_lyric_font_scale" in floatKeyNames
        )
        assertTrue(
            "cover translation font scale should be exportable",
            "nowplaying_cover_translation_font_scale" in floatKeyNames
        )
        assertTrue(
            "lyrics page lyric font scale should be exportable",
            "lyrics_page_lyric_font_scale" in floatKeyNames
        )
        assertTrue(
            "lyrics page translation font scale should be exportable",
            "lyrics_page_translation_font_scale" in floatKeyNames
        )
        assertTrue(
            "external bluetooth lyrics switch should be exportable",
            "external_bluetooth_lyrics_enabled" in booleanKeyNames
        )
        assertTrue(
            "external bluetooth translation switch should be exportable",
            "external_bluetooth_translation_enabled" in booleanKeyNames
        )
        assertTrue(
            "dynamic island lyrics switch should be exportable",
            "dynamic_island_lyrics_enabled" in booleanKeyNames
        )
    }

    @Test
    fun generatedSectionConstantsCoverSettingsScopes() {
        assertEquals("general", AutoSettingsSections.general)
        assertEquals("theme", AutoSettingsSections.theme)
        assertEquals("audioQuality", AutoSettingsSections.audioQuality)
        assertEquals("personalization", AutoSettingsSections.personalization)
        assertEquals("display", AutoSettingsSections.display)
        assertEquals("motion", AutoSettingsSections.motion)
        assertEquals("lyrics", AutoSettingsSections.lyrics)
        assertEquals("lyricSource", AutoSettingsSections.lyricSource)
        assertEquals("network", AutoSettingsSections.network)
        assertEquals("download", AutoSettingsSections.download)
        assertEquals("trafficManagement", AutoSettingsSections.trafficManagement)
        assertEquals("storage", AutoSettingsSections.storage)
        assertEquals("backup", AutoSettingsSections.backup)
        assertEquals("playback", AutoSettingsSections.playback)
        assertEquals("appUpdate", AutoSettingsSections.appUpdate)
    }

    @Test
    fun generatedMetadataCoversSectionsAndCustomSettings() {
        val sectionKeys = AutoSettingsMetadata.sections.map { it.key }

        assertEquals(
            listOf(
                AutoSettingsSections.general,
                AutoSettingsSections.theme,
                AutoSettingsSections.audioQuality,
                AutoSettingsSections.personalization,
                AutoSettingsSections.display,
                AutoSettingsSections.motion,
                AutoSettingsSections.lyrics,
                AutoSettingsSections.lyricSource,
                AutoSettingsSections.network,
                AutoSettingsSections.download,
                AutoSettingsSections.trafficManagement,
                AutoSettingsSections.storage,
                AutoSettingsSections.backup,
                AutoSettingsSections.playback,
                AutoSettingsSections.appUpdate
            ),
            sectionKeys
        )
        assertEquals(
            CoreCommonR.string.settings_playback,
            AutoSettingsMetadata.section(AutoSettingsSections.playback)?.titleRes
        )
        assertEquals(
            CoreCommonR.string.settings_general,
            AutoSettingsMetadata.requireSection(AutoSettingsSections.general).titleRes
        )
        assertEquals(
            CoreCommonR.string.settings_general_desc,
            AutoSettingsMetadata.requireSection(AutoSettingsSections.general).descriptionRes
        )
        assertEquals(
            AutoSettingIcon.Settings,
            AutoSettingsMetadata.requireSection(AutoSettingsSections.general).icon
        )
        assertEquals(
            AutoSettingIcon.Palette,
            AutoSettingsMetadata.requireSection(AutoSettingsSections.theme).icon
        )
        assertEquals(
            AutoSettingIcon.Audiotrack,
            AutoSettingsMetadata.requireSection(AutoSettingsSections.audioQuality).icon
        )
        assertEquals(
            AutoSettingIcon.PlaylistPlay,
            AutoSettingsMetadata.requireSection(AutoSettingsSections.playback).icon
        )
        assertEquals(
            AutoSettingIcon.Sync,
            AutoSettingsMetadata.requireSection(AutoSettingsSections.backup).icon
        )
        assertEquals(
            CoreCommonR.string.settings_traffic_management,
            AutoSettingsMetadata.requireSection(AutoSettingsSections.trafficManagement).titleRes
        )
        assertEquals(
            AutoSettingIcon.Analytics,
            AutoSettingsMetadata.requireSection(AutoSettingsSections.trafficManagement).icon
        )

        val playbackFade = AutoSettingsMetadata.setting("playback_fade_in")
        assertEquals(SettingUiType.Custom, playbackFade?.ui)
        assertEquals(SettingAccessMode.KeyOnly, playbackFade?.access)
        assertEquals(CoreCommonR.string.settings_playback_fade_in, playbackFade?.titleRes)
        val favoriteTargetSetting = AutoSettingsSchema.playback.favoriteTarget
        val favoriteTargetMetadata =
            AutoSettingsMetadata.requireSetting(AutoSettingsKeys.FAVORITE_TARGET)
        assertEquals(favoriteTargetSetting.key, AutoSettingsKeys.FAVORITE_TARGET.name)
        assertEquals(favoriteTargetSetting.key, favoriteTargetMetadata.keyName)
        assertEquals(SettingValueType.String, favoriteTargetMetadata.valueType)
        assertEquals(SettingAccessMode.KeyOnly, favoriteTargetMetadata.access)
        assertEquals("LOCAL", favoriteTargetSetting.defaultValue)
        assertEquals(CoreCommonR.string.favorite_target_title, favoriteTargetMetadata.titleRes)
        assertTrue(
            AutoSettingsBackupKeys.stringKeys.none { it.name == AutoSettingsKeys.FAVORITE_TARGET.name }
        )

        val highResolutionOutput =
            AutoSettingsMetadata.setting("playback_high_resolution_output_enabled")
        assertEquals(SettingValueType.Boolean, highResolutionOutput?.valueType)
        assertEquals(SettingUiType.Custom, highResolutionOutput?.ui)
        assertEquals(SettingAccessMode.KeyOnly, highResolutionOutput?.access)
        assertEquals(AutoSettingsSections.playback, highResolutionOutput?.section)

        val audioQuality = AutoSettingsMetadata.setting("audio_quality")
        assertEquals(SettingValueType.String, audioQuality?.valueType)
        assertEquals(SettingUiType.Custom, audioQuality?.ui)
        assertEquals(AutoSettingsSections.audioQuality, audioQuality?.section)

        val uiDensityScale = AutoSettingsMetadata.setting("ui_density_scale")
        assertEquals(SettingValueType.Float, uiDensityScale?.valueType)
        assertEquals(SettingUiType.Custom, uiDensityScale?.ui)
        assertEquals(AutoSettingsSections.general, uiDensityScale?.section)
        assertEquals(AutoSettingIcon.ZoomInMap, uiDensityScale?.icon)

        val displaySettings = AutoSettingsMetadata.settingsIn(AutoSettingsSections.display)
        assertTrue(
            "display metadata should include both generated switches and custom rows",
            displaySettings.any { it.keyName == "background_image_uri" && it.ui == SettingUiType.Custom }
        )
        assertTrue(
            "display metadata should include generated switch rows",
            displaySettings.any { it.keyName == "show_lyric_translation" && it.ui == SettingUiType.Switch }
        )

        val lyricsSettings = AutoSettingsMetadata.settingsIn(AutoSettingsSections.lyrics)
        assertTrue(
            "lyrics metadata should include Lyricon switch",
            lyricsSettings.any { it.keyName == "lyricon_enabled" && it.ui == SettingUiType.Switch }
        )
        assertTrue(
            "lyrics metadata should include AMLL lyrics switch",
            lyricsSettings.any {
                it.keyName == "amll_lyrics_enabled" &&
                    it.valueType == SettingValueType.Boolean &&
                    it.ui == SettingUiType.Switch
            }
        )
        assertTrue(
            "lyrics metadata should include status bar lyrics switch",
            lyricsSettings.any {
                it.keyName == "status_bar_lyrics_enabled" &&
                    it.valueType == SettingValueType.Boolean &&
                    it.ui == SettingUiType.Switch
            }
        )
        assertTrue(
            "lyrics metadata should include external bluetooth lyrics switch",
            lyricsSettings.any {
                it.keyName == "external_bluetooth_lyrics_enabled" &&
                    it.ui == SettingUiType.Switch
            }
        )
        assertTrue(
            "lyrics metadata should include external bluetooth translation switch",
            lyricsSettings.any {
                it.keyName == "external_bluetooth_translation_enabled" &&
                    it.ui == SettingUiType.Switch
            }
        )
        assertTrue(
            "lyrics metadata should include dynamic island lyrics switch",
            lyricsSettings.any {
                it.keyName == "dynamic_island_lyrics_enabled" &&
                    it.ui == SettingUiType.Custom
            }
        )
        assertTrue(
            "lyrics metadata should include source offset sliders",
            lyricsSettings.any { it.keyName == "cloud_music_lyric_default_offset_ms" && it.ui == SettingUiType.Custom }
        )
        assertTrue(lyricsSettings.any { it.keyName == "kugou_lyric_default_offset_ms" && it.ui == SettingUiType.Custom })
        assertTrue(lyricsSettings.any { it.keyName == "lrclib_lyric_default_offset_ms" && it.ui == SettingUiType.Custom })
        assertTrue(lyricsSettings.any { it.keyName == "amll_ttml_lyric_default_offset_ms" && it.ui == SettingUiType.Custom })
    }

    @Test
    fun generatedSectionScopesExposeConvenientMetadataAccess() {
        val displayScope = AutoSettingsScopes.display

        assertEquals(AutoSettingsSections.display, displayScope.key)
        assertEquals(AutoSettingsMetadata.requireSection(AutoSettingsSections.display), displayScope.info)
        assertTrue(
            "display scope should expose section settings",
            displayScope.settings.any { it.keyName == "show_lyric_translation" }
        )
        assertEquals(
            AutoSettingsMetadata.requireSetting(SettingsKeys.SHOW_LYRIC_TRANSLATION),
            displayScope.settings.first { it.keyName == "show_lyric_translation" }
        )
    }

    @Test
    fun generatedSettingsKeysKeepLegacyNames() {
        assertEquals("dev_mode_enabled", SettingsKeys.KEY_DEV_MODE.name)
        assertEquals("theme_color_palette_v2", SettingsKeys.THEME_COLOR_PALETTE.name)
    }

    @Test
    fun sourceFirstSettingSpecExposesDatastoreKeyAndDefaultValue() {
        val setting = AutoSettingsSchema.general.hapticFeedbackEnabled

        assertEquals("haptic_feedback_enabled", setting.preferencesKey.name)
        assertEquals(true, setting.defaultValue)
    }

    @Test
    fun playbackFadeInSettingUsesPlaybackMetadata() {
        val metadata = AutoSettingsMetadata.requireSetting(SettingsKeys.PLAYBACK_FADE_IN)

        assertEquals("playback_fade_in", metadata.keyName)
        assertEquals(SettingValueType.Boolean, metadata.valueType)
        assertEquals(SettingUiType.Custom, metadata.ui)
        assertEquals(SettingAccessMode.KeyOnly, metadata.access)
        assertEquals(AutoSettingsSections.playback, metadata.section)
    }

    @Test
    fun playbackCrossfadeNextSettingUsesPlaybackMetadata() {
        val metadata = AutoSettingsMetadata.requireSetting(SettingsKeys.PLAYBACK_CROSSFADE_NEXT)

        assertEquals("playback_crossfade_next", metadata.keyName)
        assertEquals(SettingValueType.Boolean, metadata.valueType)
        assertEquals(SettingUiType.Custom, metadata.ui)
        assertEquals(SettingAccessMode.KeyOnly, metadata.access)
        assertEquals(AutoSettingsSections.playback, metadata.section)
    }

    @Test
    fun inheritedPlaybackSectionKeepsEveryGeneratedSetting() {
        val settings = AutoSettingsMetadata.settingsIn(AutoSettingsSections.playback)

        assertEquals(64, settings.size)
        assertEquals(64, settings.map { it.keyName }.toSet().size)
        assertEquals(
            SettingUiType.Custom,
            AutoSettingsMetadata.requireSetting(SettingsKeys.PLAYBACK_LOUDNESS_MAX_BOOST_DB).ui
        )
        // 分源偏移在同一个对话框里编辑, 不应作为独立条目出现在设置搜索中
        assertEquals(
            SettingUiType.None,
            AutoSettingsMetadata.requireSetting(SettingsKeys.PLAYBACK_LOUDNESS_OFFSET_BILIBILI_DB).ui
        )
        assertTrue(settings.any { it.keyName == "netease_play_history_sync_enabled" })
        assertTrue(settings.any { it.keyName == "bili_play_history_sync_enabled" })
        assertTrue(settings.any { it.keyName == "server_play_history_sync_enabled" })
        assertFalse(AutoSettingsSchema.playback.serverFavoriteSyncEnabled.defaultValue)
        assertFalse(AutoSettingsSchema.playback.autoPrepareSongsEnabled.defaultValue)
        assertFalse(AutoSettingsSchema.playback.spatialAudioEnabled.defaultValue)
        assertFalse(AutoSettingsSchema.playback.spatialAudioEnabled.defaultValue)
        assertFalse(AutoSettingsSchema.playback.spatialAppRenderEnabled.defaultValue)
        assertEquals(7, AutoSettingsSchema.playback.lanHostPermissions.defaultValue)
        assertEquals(0, AutoSettingsSchema.playback.lanNudgeMs.defaultValue)
        assertEquals("favorite_target", settings.first().keyName)
        assertEquals(
            AutoSettingsSections.playback,
            AutoSettingsMetadata.requireSetting(SettingsKeys.AUDIO_EFFECTS_SETTINGS).section
        )
        assertEquals(
            AutoSettingsSections.playback,
            AutoSettingsMetadata.requireSetting(SettingsKeys.USB_EXCLUSIVE_FLOATING_KEEP_ALIVE).section
        )
        assertEquals(
            AutoSettingsSchema.playback.youtubePlaybackSource.key,
            AutoSettingsMetadata.requireSetting(SettingsKeys.YOUTUBE_PLAYBACK_SOURCE).keyName
        )
        assertEquals(
            AutoSettingsSchema.playback.biliSponsorBlockEnabled.key,
            AutoSettingsMetadata.requireSetting(SettingsKeys.BILI_SPONSOR_BLOCK_ENABLED).keyName
        )
        assertEquals(
            SettingAccessMode.KeyOnly,
            AutoSettingsMetadata.requireSetting(SettingsKeys.USB_EXCLUSIVE_PLAYBACK).access
        )
    }

    @Test
    fun neteasePlaylistSyncUsesADistinctIconFromMusicServerSync() {
        val playback = AutoSettingsSchema.playback
        assertNotEquals(playback.serverPlayHistorySyncEnabled.icon, playback.neteasePlaylistSyncEnabled.icon)
    }

    @Test
    fun neteasePlaylistSyncRequiresLocalOptIn() {
        val setting = AutoSettingsSchema.playback.neteasePlaylistSyncEnabled
        val metadata = AutoSettingsMetadata.requireSetting(AutoSettingsKeys.NETEASE_PLAYLIST_SYNC_ENABLED)
        assertEquals(setting.key, metadata.keyName)
        assertEquals(false, setting.defaultValue)
        assertEquals(SettingUiType.Custom, metadata.ui)
        assertEquals(AutoSettingsSections.playback, metadata.section)
        assertTrue(AutoSettingsBackupKeys.booleanKeys.none { it.name == setting.key })
    }

    @Test
    fun exploreSearchHistorySettingDefaultsToEnabled() {
        val setting = AutoSettingsSchema.general.exploreSearchHistoryEnabled

        assertEquals("explore_search_history_enabled", setting.preferencesKey.name)
        assertEquals(true, setting.defaultValue)
        assertEquals(SettingUiType.Switch, AutoSettingsMetadata.setting(setting.key)?.ui)
    }

    @Test
    fun localLibraryAutoRefreshDefaultsToEnabledInGeneralSettings() {
        val setting = AutoSettingsSchema.general.localLibraryAutoRefreshEnabled
        val metadata = AutoSettingsMetadata.setting(setting.key)

        assertEquals("local_library_auto_refresh_enabled", setting.preferencesKey.name)
        assertEquals(true, setting.defaultValue)
        assertEquals(SettingUiType.Switch, metadata?.ui)
        assertEquals(AutoSettingsSections.general, metadata?.section)
    }

    @Test
    fun askingForTheDownloadQualityIsOffByDefault() {
        val setting = AutoSettingsSchema.download.downloadAskAudioQuality
        val metadata = AutoSettingsMetadata.setting(setting.key)

        assertEquals("download_ask_audio_quality", setting.preferencesKey.name)
        assertEquals(false, setting.defaultValue)
        assertEquals(SettingUiType.Switch, metadata?.ui)
        assertEquals(AutoSettingsSections.download, metadata?.section)
    }

    @Test
    fun autoDownloadFavoritesDefaultsToDisabledInDownloadSettings() {
        val setting = AutoSettingsSchema.download.autoDownloadFavoritesEnabled
        val metadata = AutoSettingsMetadata.setting(setting.key)

        assertEquals("auto_download_favorites_enabled", setting.preferencesKey.name)
        assertEquals(false, setting.defaultValue)
        assertEquals(SettingUiType.Switch, metadata?.ui)
        assertEquals(AutoSettingsSections.download, metadata?.section)
    }

    @Test
    fun usbDeviceAttachHandlingDefaultsToEnabledInGeneralSettings() {
        val setting = AutoSettingsSchema.general.usbDeviceAttachHandlingEnabled
        val metadata = AutoSettingsMetadata.setting(setting.key)

        assertEquals("usb_device_attach_handling_enabled", setting.preferencesKey.name)
        assertEquals(true, setting.defaultValue)
        assertEquals(SettingValueType.Boolean, metadata?.valueType)
        assertEquals(SettingUiType.Switch, metadata?.ui)
        assertEquals(AutoSettingsSections.general, metadata?.section)
        assertEquals(AutoSettingIcon.Usb, metadata?.icon)
    }

    @Test
    fun highRefreshRateDefaultsToEnabledInGeneralSettings() {
        val setting = AutoSettingsSchema.general.preferHighRefreshRate
        val metadata = AutoSettingsMetadata.setting(setting.key)

        assertEquals("prefer_high_refresh_rate", setting.preferencesKey.name)
        assertEquals(true, setting.defaultValue)
        assertEquals(SettingValueType.Boolean, metadata?.valueType)
        assertEquals(SettingUiType.Switch, metadata?.ui)
        assertEquals(AutoSettingsSections.general, metadata?.section)
        assertEquals(AutoSettingIcon.AutoAwesome, metadata?.icon)
    }

    @Test
    fun hidingTabletNavigationRequiresAnOptInOnEachDevice() = runBlocking {
        val setting = AutoSettingsSchema.general.hideTabletNavigationBar
        val metadata = AutoSettingsMetadata.setting(setting.key)
        assertEquals(SettingUiType.Switch, metadata?.ui)
        assertEquals(AutoSettingsSections.general, metadata?.section)
        assertTrue(AutoSettingsBackupKeys.booleanKeys.none { it.name == setting.key })

        val context = IsolatedSettingsDataStore.context(
            moe.ouom.neriplayer.data.testing.InMemorySharedPreferencesRegistry()
        )
        IsolatedSettingsDataStore.withEmptySettings(context) {
            val repository = AutoSettingsRepository(context)
            assertEquals(false, repository.hideTabletNavigationBarFlow.first())
            repository.setHideTabletNavigationBar(true)
            assertTrue(context.autoSettingFlow(setting).first())
        }
    }

    @Test
    fun highRefreshRateStartsEnabledAndRetainsAnExplicitOptOut() = runBlocking {
        val context = IsolatedSettingsDataStore.context(
            moe.ouom.neriplayer.data.testing.InMemorySharedPreferencesRegistry()
        )
        IsolatedSettingsDataStore.withEmptySettings(context) {
            val repository = AutoSettingsRepository(context)
            assertTrue(repository.preferHighRefreshRateFlow.first())

            repository.setPreferHighRefreshRate(false)

            assertEquals(false, AutoSettingsRepository(context).preferHighRefreshRateFlow.first())
        }
    }

    @Test
    fun dynamicIslandLyricsDefaultsToEnabledInLyricsSettings() {
        val setting = AutoSettingsSchema.lyrics.dynamicIslandLyricsEnabled
        val metadata = AutoSettingsMetadata.setting("dynamic_island_lyrics_enabled")

        assertEquals("dynamic_island_lyrics_enabled", setting.preferencesKey.name)
        assertEquals(true, setting.defaultValue)
        assertEquals(SettingValueType.Boolean, metadata?.valueType)
        assertEquals(SettingUiType.Custom, metadata?.ui)
        assertEquals(AutoSettingsSections.lyrics, metadata?.section)
        assertEquals(AutoSettingIcon.AutoAwesome, metadata?.icon)
        assertNotEquals(
            AutoSettingsSchema.lyrics.amllLyricsEnabled.icon,
            metadata?.icon
        )
    }

    @Test
    fun standardizedLyricEmbeddingDefaultsToDisabled() {
        val setting = AutoSettingsSchema.download.standardizedLyricEmbeddingEnabled
        val metadata = AutoSettingsMetadata.setting(setting.key)

        assertEquals("standardized_lyric_embedding_enabled", setting.preferencesKey.name)
        assertEquals(false, setting.defaultValue)
        assertEquals(SettingValueType.Boolean, metadata?.valueType)
        assertEquals(SettingUiType.Switch, metadata?.ui)
        assertEquals(AutoSettingsSections.download, metadata?.section)
        assertEquals(AutoSettingIcon.LibraryMusic, metadata?.icon)
    }

    @Test
    fun alwaysUseNewTabStyleDefaultsOnAndUsesDisplaySwitch() {
        val setting = AutoSettingsSchema.display.alwaysUseNewTabStyle
        val metadata = AutoSettingsMetadata.setting("always_use_new_tab_style")

        assertEquals(true, setting.defaultValue)
        assertEquals(SettingValueType.Boolean, metadata?.valueType)
        assertEquals(SettingUiType.Switch, metadata?.ui)
        assertEquals(AutoSettingsSections.display, metadata?.section)
        assertEquals(AutoSettingIcon.Tab, metadata?.icon)
        assertEquals(
            1,
            AutoSettingsMetadata.settings.count { it.icon == AutoSettingIcon.Tab }
        )
    }

    @Test
    fun alwaysRecordLogsUsesStorageIcon() {
        val alwaysRecordLogs = AutoSettingsSchema.general.alwaysRecordLogsEnabled
        val metadata = AutoSettingsMetadata.setting(alwaysRecordLogs.key)

        assertEquals(AutoSettingIcon.Storage, alwaysRecordLogs.icon)
        assertEquals(AutoSettingIcon.Storage, metadata?.icon)
    }

    @Test
    fun lyricScaleSettingsUseCustomDisplayRows() {
        val expectedIcons = mapOf(
            "nowplaying_cover_lyric_font_scale" to AutoSettingIcon.FormatSize,
            "nowplaying_cover_translation_font_scale" to AutoSettingIcon.Translate,
            "lyrics_page_lyric_font_scale" to AutoSettingIcon.FormatSize,
            "lyrics_page_translation_font_scale" to AutoSettingIcon.Translate,
            "lyric_line_spacing_scale" to AutoSettingIcon.FormatLineSpacing
        )

        expectedIcons.forEach { (key, icon) ->
            val metadata = AutoSettingsMetadata.setting(key)

            assertEquals(SettingValueType.Float, metadata?.valueType)
            assertEquals(SettingUiType.Custom, metadata?.ui)
            assertEquals(SettingAccessMode.KeyOnly, metadata?.access)
            assertEquals(AutoSettingsSections.display, metadata?.section)
            assertEquals(icon, metadata?.icon)
        }
    }

    @Test
    fun lyricAppearanceSwitchesUseDistinctDedicatedIcons() {
        val translation = AutoSettingsSchema.display.showLyricTranslation
        val phonetic = AutoSettingsSchema.display.lyricTranslationUsePhonetic
        val otherDisplayIcons = AutoSettingsMetadata
            .settingsIn(AutoSettingsSections.display)
            .filter {
                it.keyName != "show_lyric_translation" &&
                    it.keyName != "lyric_translation_use_phonetic"
            }
            .map { it.icon }
            .filter { it != AutoSettingIcon.None }

        assertEquals(AutoSettingIcon.Public, translation.icon)
        assertEquals(AutoSettingIcon.RecordVoiceOver, phonetic.icon)
        assertTrue(translation.icon !in otherDisplayIcons)
        assertTrue(phonetic.icon !in otherDisplayIcons)
        assertNotEquals(translation.icon, phonetic.icon)
    }

    @Test
    fun coverLyricsSwitchUsesAUniqueDisplayIcon() {
        val setting = AutoSettingsSchema.display.nowPlayingCoverLyricsEnabled
        val metadata = AutoSettingsMetadata.setting("nowplaying_cover_lyrics_enabled")

        assertEquals(true, setting.defaultValue)
        assertEquals(SettingValueType.Boolean, metadata?.valueType)
        assertEquals(SettingUiType.Switch, metadata?.ui)
        assertEquals(AutoSettingsSections.display, metadata?.section)
        assertEquals(CoreCommonR.drawable.ic_lyrics_24, metadata?.iconRes)
        val visualIdentity = metadata?.let { it.iconRes to it.icon }
        val otherDisplayVisualIdentities = AutoSettingsMetadata
            .settingsIn(AutoSettingsSections.display)
            .filter { it.keyName != "nowplaying_cover_lyrics_enabled" }
            .map { it.iconRes to it.icon }
        assertTrue(
            "cover lyrics icon must be unique within display settings",
            visualIdentity !in otherDisplayVisualIdentities
        )
    }

    @Test
    fun longSongTitleMarqueeDefaultsToEnabled() {
        val setting = AutoSettingsSchema.display.nowPlayingSongTitleMarqueeEnabled
        val metadata = AutoSettingsMetadata.setting("nowplaying_song_title_marquee_enabled")

        assertEquals(true, setting.defaultValue)
        assertEquals(SettingValueType.Boolean, metadata?.valueType)
        assertEquals(SettingUiType.Switch, metadata?.ui)
        assertEquals(AutoSettingsSections.display, metadata?.section)
        assertEquals(AutoSettingIcon.FormatSize, metadata?.icon)
    }

    @Test
    fun enhancedAdvancedBlurDefaultsOffAndUsesCustomUi() {
        val setting = AutoSettingsSchema.motion.enhancedAdvancedBlurEnabled
        val metadata = AutoSettingsMetadata.setting("enhanced_advanced_blur_enabled")
        val radiusSetting = AutoSettingsSchema.motion.enhancedAdvancedBlurRadiusDp
        val radiusMetadata = AutoSettingsMetadata.setting("enhanced_advanced_blur_radius_dp")
        val qualitySetting = AutoSettingsSchema.motion.advancedBlurQuality
        val qualityMetadata = AutoSettingsMetadata.setting("advanced_blur_quality")

        assertEquals(false, setting.defaultValue)
        assertEquals(SettingUiType.Custom, metadata?.ui)
        assertEquals(AutoSettingsSections.motion, metadata?.section)
        assertEquals(AutoSettingIcon.Layers, metadata?.icon)
        val otherMotionIcons = AutoSettingsMetadata.settingsIn(AutoSettingsSections.motion)
            .filter { it.keyName != "enhanced_advanced_blur_enabled" }
            .map { it.icon }
            .filter { it != AutoSettingIcon.None }
        assertTrue(
            "enhanced advanced blur icon must be unique within motion settings",
            metadata?.icon !in otherMotionIcons
        )
        assertEquals(DEFAULT_ENHANCED_ADVANCED_BLUR_RADIUS_DP, radiusSetting.defaultValue)
        assertEquals(SettingValueType.Float, radiusMetadata?.valueType)
        assertEquals(SettingUiType.Custom, radiusMetadata?.ui)
        assertEquals(DEFAULT_ADVANCED_BLUR_QUALITY, qualitySetting.defaultValue)
        assertEquals(SettingValueType.String, qualityMetadata?.valueType)
        assertEquals(SettingUiType.Custom, qualityMetadata?.ui)
        assertEquals(AutoSettingsSections.motion, qualityMetadata?.section)
    }

    @Test
    fun coherentFeedbackDefaultsOffAndUsesGeneratedMotionSwitch() {
        val setting = AutoSettingsSchema.motion.coherentFeedbackEnabled
        val metadata = AutoSettingsMetadata.setting("coherent_feedback_enabled")

        assertEquals(false, setting.defaultValue)
        assertEquals(SettingValueType.Boolean, metadata?.valueType)
        assertEquals(SettingUiType.Switch, metadata?.ui)
        assertEquals(AutoSettingsSections.motion, metadata?.section)
        assertEquals(AutoSettingIcon.AdsClick, metadata?.icon)
        val otherMotionIcons = AutoSettingsMetadata.settingsIn(AutoSettingsSections.motion)
            .filter { it.keyName != "coherent_feedback_enabled" }
            .map { it.icon }
            .filter { it != AutoSettingIcon.None }
        assertTrue(
            "coherent feedback icon must be unique within motion settings",
            metadata?.icon !in otherMotionIcons
        )
    }

    @Test
    fun visibleDisplaySwitchesUseDistinctIcons() {
        val icons = AutoSettingsMetadata.settingsIn(AutoSettingsSections.display)
            .filter { it.ui == SettingUiType.Switch && it.icon != AutoSettingIcon.None }
            .map { it.icon }

        assertEquals(icons.size, icons.toSet().size)
        assertEquals(
            AutoSettingIcon.Audiotrack,
            AutoSettingsSchema.display.nowPlayingProgressShowAudioCodec.icon
        )
        assertEquals(
            AutoSettingIcon.Analytics,
            AutoSettingsSchema.display.nowPlayingProgressShowAudioSpec.icon
        )
    }

    @Test
    fun schemaKeepsOriginalIconSources() {
        assertEquals(
            AutoSettingIcon.AdsClick,
            AutoSettingsSchema.general.hapticFeedbackEnabled.icon
        )
        assertEquals(
            AutoSettingIcon.Info,
            AutoSettingsSchema.display.showCoverSourceBadge.icon
        )
        assertEquals(
            AutoSettingIcon.Public,
            AutoSettingsSchema.display.showLyricTranslation.icon
        )
        assertEquals(
            AutoSettingIcon.RecordVoiceOver,
            AutoSettingsSchema.display.lyricTranslationUsePhonetic.icon
        )
        assertEquals(
            CoreCommonR.drawable.ic_lyrics,
            AutoSettingsSchema.motion.advancedLyricsEnabled.iconRes
        )
        assertEquals(
            CoreCommonR.drawable.ic_lyricon,
            AutoSettingsSchema.lyrics.lyriconEnabled.iconRes
        )
        assertEquals(
            CoreCommonR.drawable.ic_statusbar,
            AutoSettingsSchema.lyrics.statusBarLyrics.iconRes
        )
        assertEquals(
            AutoSettingIcon.BluetoothAudio,
            AutoSettingsSchema.lyrics.externalBluetoothLyricsEnabled.icon
        )
        assertEquals(
            AutoSettingIcon.Translate,
            AutoSettingsSchema.lyrics.externalBluetoothTranslationEnabled.icon
        )
        assertEquals(
            AutoSettingIcon.AutoAwesome,
            AutoSettingsSchema.lyrics.dynamicIslandLyricsEnabled.icon
        )
        assertEquals(
            AutoSettingIcon.Error,
            AutoSettingsSchema.backup.silentGitHubSyncFailure.icon
        )
        assertEquals(
            CoreCommonR.drawable.ic_netease_cloud_music,
            AutoSettingsSchema.audioQuality.audioQuality.iconRes
        )
        assertEquals(
            CoreCommonR.drawable.ic_i18n,
            AutoSettingsSchema.general.internationalizationEnabled.iconRes
        )
        assertEquals(
            CoreCommonR.drawable.ic_youtube,
            AutoSettingsSchema.general.youtubeEnabled.iconRes
        )
    }

    @Test
    fun youtubeFeatureSwitchDefaultsToEnabled() {
        val setting = AutoSettingsSchema.general.youtubeEnabled

        assertEquals("youtube_enabled", setting.key)
        assertEquals(true, setting.defaultValue)
    }

    @Test
    fun externalBluetoothLyricsSwitchesDefaultToEnabled() {
        val filesDir = File.createTempFile("neriplayer-settings", "").apply {
            delete()
            mkdirs()
            deleteOnExit()
        }
        val context = mock(Context::class.java)
        `when`(context.filesDir).thenReturn(filesDir)
        `when`(context.applicationContext).thenReturn(context)
        val repository = AutoSettingsRepository(context)

        runBlocking {
            assertTrue(repository.externalBluetoothLyricsEnabledFlow.first())
            assertTrue(repository.externalBluetoothTranslationEnabledFlow.first())
        }
        assertEquals(
            SettingUiType.Switch,
            AutoSettingsMetadata.setting("external_bluetooth_lyrics_enabled")?.ui
        )
        assertEquals(
            SettingUiType.Switch,
            AutoSettingsMetadata.setting("external_bluetooth_translation_enabled")?.ui
        )
        assertEquals(
            AutoSettingsSections.lyrics,
            AutoSettingsMetadata.setting("external_bluetooth_lyrics_enabled")?.section
        )
        assertEquals(
            AutoSettingsSections.lyrics,
            AutoSettingsMetadata.setting("external_bluetooth_translation_enabled")?.section
        )
    }
}
