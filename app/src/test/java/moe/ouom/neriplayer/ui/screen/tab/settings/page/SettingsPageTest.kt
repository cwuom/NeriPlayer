package moe.ouom.neriplayer.ui.screen.tab.settings.page

import android.content.res.Resources
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsMetadata
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsSections
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.search.SearchTextMatcher
import moe.ouom.neriplayer.ui.screen.tab.settings.component.playback.PLAYBACK_LOUDNESS_SOURCE_OFFSETS_TARGET_ID
import moe.ouom.neriplayer.ui.settings.unavailableSettingKeysForDevice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito
import org.mockito.stubbing.Answer

class SettingsPageTest {
    @Test
    fun tabletNavigationSearchFollowsSwitchAvailability() {
        val resources = settingsStringResources()
        val target = "setting:hide_tablet_navigation_bar"
        val entries = buildSettingsSearchEntries(
            resources,
            unavailableKeys = unavailableSettingKeysForDevice(tabletNavigationBarHidingSupported = true)
        )
        val control = entries.single { it.targetId == target }
        assertEquals(SettingsPage.General, control.page)
        for (query in listOf("导航栏", "navigation bar")) {
            assertTrue(control in searchSettingsEntries(entries, query, limit = 8))
        }
        val unsupported = buildSettingsSearchEntries(
            resources,
            unavailableKeys = unavailableSettingKeysForDevice(tabletNavigationBarHidingSupported = false)
        )
        assertTrue(unsupported.none { it.targetId == target })
    }

    @Test
    fun dockSearchOpensTheToolbarEditorEntry() {
        val setting = AutoSettingsMetadata.settings.first { it.keyName == "nowplaying_toolbar_items" }
        assertEquals(SettingsPage.NowPlaying, setting.settingsPage())
        assertEquals("setting:nowplaying_toolbar_items", setting.searchTargetId())
        val tokens = setting.searchTokens("", "")
        assertTrue(tokens.any { it.equals("dock", ignoreCase = true) })
        assertTrue(tokens.any { it == "工具栏" })
    }

    @Test
    fun colorOsLyricsSearchOpensExternalLyricsConfigurationCard() {
        val setting = AutoSettingsMetadata.settings.first {
            it.keyName == "coloros_lockscreen_lyrics_enabled"
        }
        assertEquals(SettingsPage.ExternalLyrics, setting.settingsPage())
        assertEquals("setting:coloros_lockscreen_lyrics_enabled", setting.searchTargetId())
        assertEquals(2, settingsSearchScrollAnchor(SettingsPage.ExternalLyrics, setting.searchTargetId()).itemIndex)
        assertTrue(setting.searchTokens("", "").any { it.equals("shizuku", ignoreCase = true) })
    }

    @Test
    fun settingsHomePageGroupsDoNotCaptureNullDuringEnumInitialization() {
        @Suppress("UNCHECKED_CAST")
        val groups = SettingsHomePageGroups as List<List<SettingsPage?>>

        groups.flatten().forEach { page ->
            assertNotNull(page)
        }
    }

    @Test
    fun schemaBackedPagesUseSourceMetadata() {
        assertEquals(AutoSettingsSchema.general.metadata.titleRes, SettingsPage.General.titleRes)
        assertEquals(AutoSettingsSchema.general.metadata.descriptionRes, SettingsPage.General.descriptionRes)
        assertEquals(AutoSettingsSchema.backup.metadata.titleRes, SettingsPage.Backup.titleRes)
        assertEquals(AutoSettingsSchema.backup.metadata.descriptionRes, SettingsPage.Backup.descriptionRes)
    }

    @Test
    fun usbExclusiveIsATopLevelPageInThePlaybackGroup() {
        assertEquals(null, SettingsPage.UsbExclusive.backTargetPage())
        assertEquals(null, SettingsPage.Playback.backTargetPage())
        assertTrue(SettingsHomePageGroups.first { SettingsPage.Playback in it }.contains(SettingsPage.UsbExclusive))
    }
    @Test
    fun displaySectionSettingsOpenPersonalizationPage() {
        assertEquals(SettingsPage.Personalization, settingsPageForSection(AutoSettingsSections.display))
    }

    @Test
    fun lyricSourceSettingsOpenPreferenceCardWithinLyricsPage() {
        assertEquals(SettingsPage.Lyrics, settingsPageForSection(AutoSettingsSections.lyricSource))
        assertEquals(
            2,
            settingsSearchScrollAnchor(SettingsPage.Lyrics, "setting:prefer_word_timed_lyrics").itemIndex
        )
        assertEquals(
            2,
            settingsSearchScrollAnchor(SettingsPage.Lyrics, "setting:default_lyric_source").itemIndex
        )
        assertEquals(
            2,
            settingsSearchScrollAnchor(SettingsPage.Lyrics, "setting:lyric_word_alignment_enabled").itemIndex
        )
        assertEquals(
            3,
            settingsSearchScrollAnchor(
                SettingsPage.Lyrics,
                "setting:cloud_music_lyric_default_offset_ms"
            ).itemIndex
        )
    }
    @Test
    fun lyricAppearanceSettingsOpenLyricsPage() {
        listOf(
            "show_lyric_translation",
            "lyric_translation_use_phonetic",
            "lyric_font_scale",
            "nowplaying_cover_lyric_font_scale",
            "nowplaying_cover_translation_font_scale",
            "lyrics_page_lyric_font_scale",
            "lyrics_page_translation_font_scale"
        ).forEach { keyName ->
            val setting = AutoSettingsMetadata.settings.first { it.keyName == keyName }

            assertEquals(AutoSettingsSections.display, setting.section)
            assertEquals(SettingsPage.Lyrics, setting.settingsPage())
        }
    }

    @Test
    fun floatingLyricsDetailPagesAreNestedUnderExternalLyrics() {
        listOf(SettingsPage.FloatingLyricsStyle, SettingsPage.FloatingLyricsPosition).forEach { page ->
            assertEquals(SettingsPage.ExternalLyrics, page.backTargetPage())
            assertTrue(SettingsHomePageGroups.none { page in it })
        }
        val floatingSwitch = AutoSettingsMetadata.settings.first { it.keyName == "floating_lyrics_enabled" }
        assertEquals(SettingsPage.ExternalLyrics, floatingSwitch.settingsPage())
        assertEquals(1, settingsSearchScrollAnchor(SettingsPage.ExternalLyrics, floatingSwitch.searchTargetId()).itemIndex)
    }

    @Test
    fun accountsPageIsPinnedAsTheFirstHomeItem() {
        assertEquals(SettingsPage.Accounts, SettingsHomePageGroups.first().first())
    }

    @Test
    fun accountSearchTargetsUseTheSinglePlatformCardsItem() {
        listOf("page:Accounts", "manual:netease_login", "manual:bili_login", "manual:youtube_login")
            .forEach { target ->
                assertEquals(0, settingsSearchScrollAnchor(SettingsPage.Accounts, target).itemIndex)
            }
    }

    @Test
    fun appearancePagesStayInOneHomeGroup() {
        val visualGroup = SettingsHomePageGroups.first {
            SettingsPage.Theme in it
        }

        assertEquals(
            listOf(
                SettingsPage.Theme,
                SettingsPage.NowPlaying,
                SettingsPage.Background,
                SettingsPage.Personalization,
                SettingsPage.Motion
            ),
            visualGroup
        )
    }
    @Test
    fun homeCardSettingsUseConcreteTitlesForSearch() {
        fun titleRes(keyName: String): Int {
            return AutoSettingsMetadata.settings.first { it.keyName == keyName }.titleRes
        }

        assertEquals(CoreCommonR.string.player_continue, titleRes("home_card_continue"))
        assertEquals(
            CoreCommonR.string.settings_home_card_netease_trending,
            titleRes("home_card_trending")
        )
        assertEquals(
            CoreCommonR.string.settings_home_card_netease_radar,
            titleRes("home_card_radar")
        )
        assertEquals(
            CoreCommonR.string.settings_home_card_netease_recommended,
            titleRes("home_card_recommended")
        )
    }

    @Test
    fun neteaseSourceFallbackSettingsOpenPlaybackSourcePage() {
        val autoSourceSwitch = AutoSettingsMetadata.settings.first {
            it.keyName == "netease_auto_source_switch"
        }
        val localSourceFallback = AutoSettingsMetadata.settings.first {
            it.keyName == "netease_local_source_fallback"
        }

        assertEquals(SettingsPage.PlaybackSource, autoSourceSwitch.settingsPage())
        assertEquals(SettingsPage.PlaybackSource, localSourceFallback.settingsPage())
    }

    @Test
    fun playHistorySyncSettingsOpenAccountsPage() {
        listOf(
            "netease_play_history_sync_enabled",
            "bili_play_history_sync_enabled",
            "server_play_history_sync_enabled"
        ).forEach { key ->
            val setting = AutoSettingsMetadata.settings.first { it.keyName == key }

            assertEquals(SettingsPage.Accounts, setting.settingsPage())
            assertEquals("setting:$key", setting.searchTargetId())
        }
    }

    @Test
    fun dynamicColorSettingOpensThemePage() {
        val dynamicColor = AutoSettingsMetadata.settings.first {
            it.keyName == "dynamic_color"
        }

        assertEquals(AutoSettingsSections.theme, dynamicColor.section)
        assertEquals(SettingsPage.Theme, dynamicColor.settingsPage())
        assertEquals("setting:dynamic_color", dynamicColor.searchTargetId())
    }

    @Test
    fun dynamicIslandLyricsSettingOpensExternalLyricsPage() {
        val dynamicIslandLyrics = AutoSettingsMetadata.settings.first {
            it.keyName == "dynamic_island_lyrics_enabled"
        }

        assertEquals(AutoSettingsSections.lyrics, dynamicIslandLyrics.section)
        assertEquals(SettingsPage.ExternalLyrics, dynamicIslandLyrics.settingsPage())
        assertEquals("setting:dynamic_island_lyrics_enabled", dynamicIslandLyrics.searchTargetId())
        val offset = AutoSettingsMetadata.settings.first { it.keyName == "kugou_lyric_default_offset_ms" }
        assertEquals(SettingsPage.Lyrics, offset.settingsPage())
    }
    @Test
    fun dynamicColorOnlyRedirectsHiddenThemeColorHighlight() {
        fun themeEntry(targetId: String): SettingsSearchEntry {
            return SettingsSearchEntry(
                id = targetId,
                page = SettingsPage.Theme,
                title = "主题",
                description = "主题",
                tokens = listOf(targetId),
                targetId = targetId,
                order = 0
            )
        }

        assertEquals(
            "manual:theme_palette_style",
            resolveSettingsSearchHighlightTarget(themeEntry("manual:theme_palette_style"), dynamicColor = true)
        )
        assertEquals(
            "manual:theme_color_spec",
            resolveSettingsSearchHighlightTarget(themeEntry("manual:theme_color_spec"), dynamicColor = true)
        )
        assertEquals(
            "setting:dynamic_color",
            resolveSettingsSearchHighlightTarget(themeEntry("manual:theme_seed_color"), dynamicColor = true)
        )
        assertEquals(
            "manual:theme_seed_color",
            resolveSettingsSearchHighlightTarget(themeEntry("manual:theme_seed_color"), dynamicColor = false)
        )
    }

    @Test
    fun themeSearchUsesSeparateColorCardAnchors() {
        assertEquals(
            1,
            settingsSearchScrollAnchor(
                page = SettingsPage.Theme,
                targetId = "setting:ui_style"
            ).itemIndex
        )
        assertEquals(
            2,
            settingsSearchScrollAnchor(
                page = SettingsPage.Theme,
                targetId = "manual:theme_mode"
            ).itemIndex
        )
        assertEquals(
            3,
            settingsSearchScrollAnchor(
                page = SettingsPage.Theme,
                targetId = "setting:dynamic_color"
            ).itemIndex
        )
        assertEquals(
            4,
            settingsSearchScrollAnchor(
                page = SettingsPage.Theme,
                targetId = "manual:theme_palette_style"
            ).itemIndex
        )
        assertEquals(
            5,
            settingsSearchScrollAnchor(
                page = SettingsPage.Theme,
                targetId = "manual:theme_color_spec"
            ).itemIndex
        )
    }

    @Test
    fun mobileDataQualitySearchHighlightsItsRequiredControlWhenHidden() {
        val entry = SettingsSearchEntry(
            id = "setting:mobile_data_bili_audio_quality",
            page = SettingsPage.AudioQuality,
            title = "哔哩哔哩流量音质",
            description = "",
            tokens = listOf("流量音质"),
            targetId = "setting:mobile_data_bili_audio_quality",
            order = 0
        )

        assertEquals(
            "setting:mobile_data_bili_audio_quality",
            resolveSettingsSearchHighlightTarget(
                entry = entry,
                dynamicColor = false,
                mobileDataFollowDefaultAudioQuality = false
            )
        )
        assertEquals(
            "setting:mobile_data_follow_default_audio_quality",
            resolveSettingsSearchHighlightTarget(
                entry = entry,
                dynamicColor = false,
                mobileDataFollowDefaultAudioQuality = true
            )
        )
    }

    @Test
    fun backgroundControlsHighlightTheirRequiredImageSettingWhenHidden() {
        val entry = SettingsSearchEntry(
            id = "setting:background_image_alpha",
            page = SettingsPage.Personalization,
            title = "背景透明度",
            description = "",
            tokens = listOf("透明度"),
            targetId = "setting:background_image_alpha",
            order = 0
        )

        assertEquals(
            "setting:background_image_alpha",
            resolveSettingsSearchHighlightTarget(
                entry = entry,
                dynamicColor = false,
                hasCustomBackground = true
            )
        )
        assertEquals(
            "setting:background_image_uri",
            resolveSettingsSearchHighlightTarget(
                entry = entry,
                dynamicColor = false,
                hasCustomBackground = false
            )
        )
    }

    @Test
    fun personalizationSearchUsesTheMatchingCardAnchor() {
        assertEquals(
            1,
            settingsSearchScrollAnchor(
                page = SettingsPage.Personalization,
                targetId = "setting:default_start_destination"
            ).itemIndex
        )
        assertEquals(
            2,
            settingsSearchScrollAnchor(
                page = SettingsPage.Personalization,
                targetId = "setting:home_card_radar"
            ).itemIndex
        )
        assertEquals(
            3,
            settingsSearchScrollAnchor(
                page = SettingsPage.Personalization,
                targetId = "setting:library_tab_order"
            ).itemIndex
        )
        assertEquals(
            4,
            settingsSearchScrollAnchor(
                page = SettingsPage.Personalization,
                targetId = "setting:explore_source_order"
            ).itemIndex
        )
        assertEquals(
            1,
            settingsSearchScrollAnchor(
                page = SettingsPage.NowPlaying,
                targetId = "setting:nowplaying_progress_show_audio_spec"
            ).itemIndex
        )
        assertEquals(
            1,
            settingsSearchScrollAnchor(
                page = SettingsPage.NowPlaying,
                targetId = "setting:nowplaying_song_title_marquee_enabled"
            ).itemIndex
        )
        assertEquals(
            2,
            settingsSearchScrollAnchor(
                page = SettingsPage.NowPlaying,
                targetId = "setting:nowplaying_toolbar_items"
            ).itemIndex
        )
        assertEquals(
            2,
            settingsSearchScrollAnchor(
                page = SettingsPage.NowPlaying,
                targetId = "setting:nowplaying_toolbar_dock_enabled"
            ).itemIndex
        )
        assertEquals(
            2,
            settingsSearchScrollAnchor(
                page = SettingsPage.NowPlaying,
                targetId = "setting:lyrics_control_size"
            ).itemIndex
        )
        assertEquals(
            1,
            settingsSearchScrollAnchor(
                page = SettingsPage.Background,
                targetId = "setting:background_image_uri"
            ).itemIndex
        )
        val marquee = AutoSettingsMetadata.settings.first { it.keyName == "nowplaying_song_title_marquee_enabled" }
        assertEquals(SettingsPage.NowPlaying, marquee.settingsPage())
        val background = AutoSettingsMetadata.settings.first { it.keyName == "background_image_uri" }
        assertEquals(SettingsPage.Background, background.settingsPage())
    }
    @Test
    fun lyricsSearchUsesAppearanceCardAnchor() {
        listOf(
            "setting:show_lyric_translation",
            "setting:lyric_translation_use_phonetic",
            "setting:lyric_font_scale",
            "setting:lyrics_page_lyric_font_scale",
            "setting:lyrics_page_translation_font_scale"
        ).forEach { targetId ->
            assertEquals(
                1,
                settingsSearchScrollAnchor(
                    page = SettingsPage.Lyrics,
                    targetId = targetId
                ).itemIndex
            )
        }
    }
    @Test
    fun generalSearchUsesDefaultAnchorForUiScale() {
        assertEquals(
            1,
            settingsSearchScrollAnchor(
                page = SettingsPage.General,
                targetId = "setting:ui_density_scale"
            ).itemIndex
        )
    }

    @Test
    fun automaticSyncSearchTargetsEachProviderControl() {
        val entries = listOf(
            SettingsSearchEntry(
                id = "manual:github_auto_sync",
                page = SettingsPage.Backup,
                title = "自动同步",
                description = "修改后自动同步到 GitHub",
                tokens = listOf("自动同步", "github", "zidongtongbu"),
                targetId = "manual:github_auto_sync",
                order = 0
            ),
            SettingsSearchEntry(
                id = "manual:webdav_auto_sync",
                page = SettingsPage.Backup,
                title = "自动同步",
                description = "修改后自动同步到 WebDAV",
                tokens = listOf("自动同步", "webdav", "zidongtongbu"),
                targetId = "manual:webdav_auto_sync",
                order = 1
            )
        )

        assertEquals(
            listOf("manual:github_auto_sync", "manual:webdav_auto_sync"),
            searchSettingsEntries(entries, "自动同步").map { it.targetId }
        )
    }

    @Test
    fun generalPageAliasesDoNotLeakLanguageIntoEveryGeneralSetting() {
        val haptic = AutoSettingsMetadata.settings.first {
            it.keyName == "haptic_feedback_enabled"
        }
        val tokens = haptic.searchTokens(
            title = "触感反馈",
            description = "开启后点击按钮时会有震动反馈"
        )

        assertNull(SearchTextMatcher.score("语言", tokens))
        assertNull(SearchTextMatcher.score("yuyan", tokens))
    }

    @Test
    fun languageQueryReturnsLanguageTargetWithoutHapticFeedback() {
        val haptic = AutoSettingsMetadata.settings.first {
            it.keyName == "haptic_feedback_enabled"
        }
        val entries = listOf(
            SettingsSearchEntry(
                id = "manual:language",
                page = SettingsPage.General,
                title = "语言",
                description = "选择语言",
                tokens = listOf("语言", "语言设置", "yuyan", "language"),
                targetId = "manual:language",
                order = 4
            ),
            SettingsSearchEntry(
                id = "setting:haptic_feedback_enabled",
                page = SettingsPage.General,
                title = "触感反馈",
                description = "开启后点击按钮时会有震动反馈",
                tokens = haptic.searchTokens(
                    title = "触感反馈",
                    description = "开启后点击按钮时会有震动反馈"
                ),
                targetId = "setting:haptic_feedback_enabled",
                order = 45
            )
        )

        assertEquals(
            listOf("manual:language"),
            searchSettingsEntries(entries, "语言").map { it.id }
        )
    }

    @Test
    fun backupSearchUsesProviderCardAnchors() {
        assertEquals(
            1,
            settingsSearchScrollAnchor(
                page = SettingsPage.Backup,
                targetId = "manual:playlist_export"
            ).itemIndex
        )
        assertEquals(
            1,
            settingsSearchScrollAnchor(
                page = SettingsPage.Backup,
                targetId = "manual:playlist_import"
            ).itemIndex
        )
        assertEquals(
            1,
            settingsSearchScrollAnchor(
                page = SettingsPage.Backup,
                targetId = "manual:config_export"
            ).itemIndex
        )
        assertEquals(
            1,
            settingsSearchScrollAnchor(
                page = SettingsPage.Backup,
                targetId = "manual:config_import"
            ).itemIndex
        )
        assertEquals(
            2,
            settingsSearchScrollAnchor(
                page = SettingsPage.Backup,
                targetId = "manual:backup_history"
            ).itemIndex
        )
        assertEquals(
            3,
            settingsSearchScrollAnchor(
                page = SettingsPage.Backup,
                targetId = "manual:github_sync"
            ).itemIndex
        )
        assertEquals(
            3,
            settingsSearchScrollAnchor(
                page = SettingsPage.Backup,
                targetId = "manual:github_auto_sync"
            ).itemIndex
        )
        assertEquals(
            3,
            settingsSearchScrollAnchor(
                page = SettingsPage.Backup,
                targetId = "setting:silent_github_sync_failure"
            ).itemIndex
        )
        assertEquals(
            4,
            settingsSearchScrollAnchor(
                page = SettingsPage.Backup,
                targetId = "manual:webdav_sync"
            ).itemIndex
        )
        assertEquals(
            4,
            settingsSearchScrollAnchor(
                page = SettingsPage.Backup,
                targetId = "manual:webdav_auto_sync"
            ).itemIndex
        )
    }

    @Test
    fun backupImportExportActionsAreSearchable() {
        val entries = manualSettingsSearchEntries(settingsStringResources())

        assertEquals(
            listOf("manual:playlist_export"),
            searchSettingsEntries(entries, "导出歌单").map { it.targetId }
        )
        assertEquals(
            listOf("manual:playlist_import"),
            searchSettingsEntries(entries, "drgd").map { it.targetId }
        )
        assertEquals(
            listOf("manual:config_export"),
            searchSettingsEntries(entries, "导出配置").map { it.targetId }
        )
        assertEquals(
            listOf("manual:config_import"),
            searchSettingsEntries(entries, "drpz").map { it.targetId }
        )
    }

    @Test
    fun loudnessTuningRowsAreSearchableAndAnchoredToTheAudioOutputCard() {
        val entries = buildSettingsSearchEntries(settingsStringResources())

        assertTrue(
            searchSettingsEntries(entries, "最大提升").any {
                it.targetId == "setting:playback_loudness_max_boost_db"
            }
        )
        assertEquals(
            listOf(PLAYBACK_LOUDNESS_SOURCE_OFFSETS_TARGET_ID),
            searchSettingsEntries(entries, "分源基准偏移").map { it.targetId }
        )
        assertTrue(
            "per-source sliders live in one dialog and must not show up as separate results",
            entries.none { it.targetId.startsWith("setting:playback_loudness_offset_") }
        )
        listOf(
            "setting:playback_loudness_max_boost_db",
            PLAYBACK_LOUDNESS_SOURCE_OFFSETS_TARGET_ID
        ).forEach { targetId ->
            assertEquals(
                targetId,
                settingsSearchScrollAnchor(
                    page = SettingsPage.Playback,
                    targetId = "setting:playback_volume_normalization_enabled"
                ).itemIndex,
                settingsSearchScrollAnchor(page = SettingsPage.Playback, targetId = targetId).itemIndex
            )
        }
    }

    @Test
    fun dynamicIslandLyricsSettingIsSearchable() {
        val entries = buildSettingsSearchEntries(settingsStringResources())

        assertTrue(
            searchSettingsEntries(entries, "dynamic island").any {
                it.targetId == "setting:dynamic_island_lyrics_enabled"
            }
        )
    }

    @Test
    fun neteaseFavoriteSearchOpensAccountSetting() {
        val entries = buildSettingsSearchEntries(settingsStringResources())
        assertTrue(searchSettingsEntries(entries, "网易云红心").any {
            it.page == SettingsPage.Accounts && it.targetId == "setting:favorite_target"
        })
        assertTrue(searchSettingsEntries(entries, "歌单红心").any {
            it.page == SettingsPage.Accounts && it.targetId == "setting:netease_playlist_sync_enabled"
        })
    }

    @Test
    fun internationalAndDomesticSearchExposeOnlyTheirOwnHomeEditor() {
        val resources = settingsStringResources()
        val domestic = buildSettingsSearchEntries(resources, internationalEnabled = false)
        val international = buildSettingsSearchEntries(resources, internationalEnabled = true)

        assertTrue(domestic.any { it.id == "setting:home_card_bilibili" })
        assertTrue(domestic.any { it.id == "setting:home_trending_order" })
        assertTrue(domestic.none { it.id.startsWith("manual:international_home_") })
        assertTrue(international.none { it.id.startsWith("setting:home_") })
        val order = international.single { it.id == "manual:international_home_order" }
        assertEquals("manual:international_home_spotlight", order.targetId)
        assertEquals(2, settingsSearchScrollAnchor(order.page, order.targetId).itemIndex)
    }

    @Test
    fun internationalHomeCardTitlesAreSearchable() {
        val entries = buildSettingsSearchEntries(settingsStringResources(), internationalEnabled = true)
        val expectedTargets = listOf(
            "spotlight" to "manual:international_home_spotlight",
            "今日精选" to "manual:international_home_spotlight",
            "continue" to "manual:international_home_continue",
            "继续播放" to "manual:international_home_continue",
            "recommendations" to "manual:international_home_feed",
            "为你推荐" to "manual:international_home_feed"
        )

        expectedTargets.forEach { (query, targetId) ->
            assertTrue(
                searchSettingsEntries(entries, query).any { it.targetId == targetId }
            )
        }
    }

    @Test
    fun dependentSettingsHighlightTheirPrimaryControls() {
        fun targetId(keyName: String): String {
            return AutoSettingsMetadata.settings.first { it.keyName == keyName }.searchTargetId()
        }

        assertEquals("setting:playback_fade_in", targetId("playback_fade_in_duration_ms"))
        assertEquals("setting:playback_fade_in", targetId("playback_fade_out_duration_ms"))
        assertEquals("setting:playback_crossfade_next", targetId("playback_crossfade_in_duration_ms"))
        assertEquals("setting:playback_crossfade_next", targetId("playback_crossfade_out_duration_ms"))
        assertEquals("setting:advanced_blur_enabled", targetId("enhanced_advanced_blur_radius_dp"))
        assertEquals("setting:advanced_blur_enabled", targetId("advanced_blur_quality"))
        assertEquals("setting:nowplaying_cover_blur_background_enabled", targetId("nowplaying_cover_blur_amount"))
        assertEquals("setting:lyric_blur_enabled", targetId("lyric_blur_amount"))
        assertEquals(
            "setting:download_metadata_post_processing_enabled",
            targetId("standardized_lyric_embedding_enabled")
        )
    }

    @Test
    fun motionSearchUsesTheMatchingCardAnchor() {
        assertEquals(
            1,
            settingsSearchScrollAnchor(
                page = SettingsPage.Motion,
                targetId = "setting:advanced_lyrics_enabled"
            ).itemIndex
        )
        assertEquals(
            2,
            settingsSearchScrollAnchor(
                page = SettingsPage.Motion,
                targetId = "setting:enhanced_advanced_blur_enabled"
            ).itemIndex
        )
        assertEquals(
            3,
            settingsSearchScrollAnchor(
                page = SettingsPage.Motion,
                targetId = "setting:nowplaying_dynamic_background_enabled"
            ).itemIndex
        )
        assertEquals(
            4,
            settingsSearchScrollAnchor(
                page = SettingsPage.Motion,
                targetId = "setting:lyric_blur_enabled"
            ).itemIndex
        )
    }

    @Test
    fun playbackLyricsAndStorageSearchUseMatchingCardAnchors() {
        assertEquals(
            2,
            settingsSearchScrollAnchor(
                page = SettingsPage.Playback,
                targetId = "setting:playback_volume_normalization_enabled"
            ).itemIndex
        )
        assertEquals(
            3,
            settingsSearchScrollAnchor(
                page = SettingsPage.Playback,
                targetId = "setting:playback_fade_in"
            ).itemIndex
        )
        assertEquals(
            4,
            settingsSearchScrollAnchor(
                page = SettingsPage.Playback,
                targetId = "setting:playback_crossfade_next"
            ).itemIndex
        )
        assertEquals(
            1,
            settingsSearchScrollAnchor(
                page = SettingsPage.ExternalLyrics,
                targetId = "setting:floating_lyrics_enabled"
            ).itemIndex
        )
        assertEquals(
            2,
            settingsSearchScrollAnchor(
                page = SettingsPage.ExternalLyrics,
                targetId = "setting:status_bar_lyrics_enabled"
            ).itemIndex
        )
        assertEquals(
            3,
            settingsSearchScrollAnchor(
                page = SettingsPage.Lyrics,
                targetId = "setting:cloud_music_lyric_default_offset_ms"
            ).itemIndex
        )
        assertEquals(
            3,
            settingsSearchScrollAnchor(
                page = SettingsPage.Lyrics,
                targetId = "setting:amll_ttml_lyric_default_offset_ms"
            ).itemIndex
        )
    }
    @Test
    fun independentSliderSettingsKeepTheirOwnHighlightTargets() {
        fun targetId(keyName: String): String {
            return AutoSettingsMetadata.settings.first { it.keyName == keyName }.searchTargetId()
        }

        assertEquals("setting:background_image_blur", targetId("background_image_blur"))
        assertEquals("setting:background_image_alpha", targetId("background_image_alpha"))
    }

    @Test
    fun storageOwnedDownloadSettingsOpenStoragePage() {
        fun settingOf(keyName: String) = AutoSettingsMetadata.settings.first { it.keyName == keyName }

        fun pageOf(keyName: String): SettingsPage {
            return settingOf(keyName).settingsPage()
                ?: error("missing page for $keyName")
        }

        assertEquals(AutoSettingsSections.storage, settingOf("download_directory_uri").section)
        assertEquals(AutoSettingsSections.storage, settingOf("download_file_name_template").section)
        assertEquals(AutoSettingsSections.download, settingOf("download_parallelism").section)
        assertEquals(SettingsPage.Storage, pageOf("download_directory_uri"))
        assertEquals(SettingsPage.Storage, pageOf("download_file_name_template"))
        assertEquals(SettingsPage.Downloads, pageOf("download_parallelism"))
        assertEquals(SettingsPage.Downloads, pageOf("download_metadata_post_processing_enabled"))
    }

    @Test
    fun githubSearchDoesNotReturnDownloadThreadSetting() {
        val entries = listOf(
            SettingsSearchEntry(
                id = "manual:github_auto_sync",
                page = SettingsPage.Backup,
                title = "自动同步",
                description = "修改后自动同步到 GitHub",
                tokens = listOf("自动同步", "github", "zidongtongbu"),
                targetId = "manual:github_auto_sync",
                order = 0
            ),
            SettingsSearchEntry(
                id = "setting:download_parallelism",
                page = SettingsPage.Downloads,
                title = "下载线程数量",
                description = "控制同时下载的歌曲任务数量",
                tokens = AutoSettingsMetadata.settings
                    .first { it.keyName == "download_parallelism" }
                    .searchTokens(
                        title = "下载线程数量",
                        description = "控制同时下载的歌曲任务数量"
                    ),
                targetId = "setting:download_parallelism",
                order = 1
            )
        )

        assertEquals(
            listOf("manual:github_auto_sync"),
            searchSettingsEntries(entries, "GitHub").map { it.id }
        )
    }

    @Test
    fun settingsSearchResultsDeduplicateSameVisibleEntry() {
        val entries = listOf(
            SettingsSearchEntry(
                id = "page:About",
                page = SettingsPage.About,
                title = "关于",
                description = "关于",
                tokens = listOf("github", "关于"),
                targetId = "page:About",
                order = 10
            ),
            SettingsSearchEntry(
                id = "manual:about_debug",
                page = SettingsPage.About,
                title = "关于",
                description = "关于",
                tokens = listOf("github", "debug"),
                targetId = "manual:about_debug",
                order = 20
            )
        )

        val results = searchSettingsEntries(entries, "github")

        assertEquals(listOf("page:About"), results.map { it.id })
    }

    private fun settingsStringResources(): Resources {
        return Mockito.mock(Resources::class.java, Answer { invocation ->
            val resourceId = invocation.arguments.firstOrNull() as? Int
            if (invocation.method.name == "getString" && resourceId != null) {
                TestSettingsStrings[resourceId] ?: "res:$resourceId"
            } else {
                Mockito.RETURNS_DEFAULTS.answer(invocation)
            }
        })
    }

    private companion object {
        val TestSettingsStrings = mapOf(
            CoreCommonR.string.playlist_export to "导出歌单",
            CoreCommonR.string.playlist_import to "导入歌单",
            CoreCommonR.string.playlist_export_desc to "将歌单导出为备份文件",
            CoreCommonR.string.playlist_import_desc to "从备份文件恢复歌单",
            CoreCommonR.string.settings_export_config to "导出配置文件",
            CoreCommonR.string.settings_import_config to "导入配置文件",
            CoreCommonR.string.settings_export_config_desc to "导出设置、登录信息和同步配置",
            CoreCommonR.string.settings_import_config_desc to "从配置文件恢复设置、登录信息和同步配置",
            CoreCommonR.string.settings_dynamic_island_lyrics_enabled to "灵动岛歌词",
            CoreCommonR.string.settings_dynamic_island_lyrics_enabled_desc to "即使没有连接蓝牙设备，也会上传蓝牙歌词元数据",
            CoreCommonR.string.settings_playback_loudness_max_boost to "最大提升",
            CoreCommonR.string.settings_playback_loudness_source_offsets to "分源基准偏移",
            CoreCommonR.string.settings_playback_loudness_offset_netease to "网易云音乐",
            CoreCommonR.string.settings_playback_loudness_offset_bilibili to "哔哩哔哩"
        )
    }
}
