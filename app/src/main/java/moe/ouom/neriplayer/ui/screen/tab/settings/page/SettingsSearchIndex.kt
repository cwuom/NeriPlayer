package moe.ouom.neriplayer.ui.screen.tab.settings.page

import android.content.res.Resources
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.settings.generated.AutoSettingInfo
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsMetadata
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsSections
import moe.ouom.neriplayer.ksp.annotations.SettingUiType
import moe.ouom.neriplayer.common.search.SearchTextMatcher
import moe.ouom.neriplayer.ui.settings.unavailableSettingKeysForDevice
import moe.ouom.neriplayer.data.model.settings.home.InternationalHomeFeedKindIds
import moe.ouom.neriplayer.data.model.settings.home.InternationalHomeSectionIds
import moe.ouom.neriplayer.ui.screen.tab.settings.home.internationalHomeSectionTitles
import moe.ouom.neriplayer.ui.screen.tab.settings.home.internationalHomeFeedKindSearchId
import moe.ouom.neriplayer.ui.screen.tab.settings.home.internationalHomeFeedKindTargets
import moe.ouom.neriplayer.ui.screen.tab.settings.home.internationalHomeFeedKindTitles
import moe.ouom.neriplayer.R as AppR

internal data class SettingsSearchEntry(
    val id: String,
    val page: SettingsPage,
    val title: String,
    val description: String,
    val tokens: List<String>,
    val targetId: String,
    val order: Int
)

internal data class SettingsSearchScrollAnchor(
    val itemIndex: Int,
    val scrollOffset: Dp = 0.dp
)

internal fun buildSettingsSearchEntries(
    resources: Resources,
    internationalEnabled: Boolean = false,
    unavailableKeys: Set<String> = unavailableSettingKeysForDevice(tabletNavigationBarHidingSupported = false)
): List<SettingsSearchEntry> {
    val pageEntries = SettingsPage.entries.filter { it == it.destination && it != SettingsPage.ModDetail }.map { page ->
        val title = resources.safeString(page.titleRes)
        val description = resources.safeString(page.descriptionRes)
        SettingsSearchEntry(
            id = "page:${page.name}",
            page = page,
            title = title,
            description = description,
            tokens = listOf(title, page.name) + page.searchAliases(),
            targetId = "page:${page.name}",
            order = page.ordinal * 100
        )
    }

    val settingEntries = AutoSettingsMetadata.settings
        .filter {
            it.ui != SettingUiType.None &&
                it.titleRes != 0 &&
                it.keyName !in unavailableKeys &&
                !(internationalEnabled && it.section == AutoSettingsSections.personalization && it.keyName.startsWith("home_"))
        }
        .mapNotNull { setting ->
            val page = setting.settingsPage() ?: return@mapNotNull null
            val title = resources.safeString(setting.titleRes)
            val description = resources.safeString(setting.descriptionRes)
            val pageTitle = resources.safeString(page.titleRes)
            SettingsSearchEntry(
                id = "setting:${setting.keyName}",
                page = page,
                title = title.ifBlank { setting.keyName },
                description = description.ifBlank { pageTitle },
                tokens = setting.searchTokens(title = title, description = description) +
                    listOf(pageTitle, page.name, setting.section) +
                    page.searchAliases(),
                targetId = setting.searchTargetId(),
                order = page.ordinal * 100 + setting.order
            )
        }

    return pageEntries + settingEntries + manualSettingsSearchEntries(resources, internationalEnabled)
}

internal fun searchSettingsEntries(
    entries: List<SettingsSearchEntry>,
    query: String,
    limit: Int = 40
): List<SettingsSearchEntry> {
    val normalizedQuery = query.trim()
    if (normalizedQuery.isBlank()) return emptyList()

    return entries
        .mapNotNull { entry ->
            val score = SearchTextMatcher.score(normalizedQuery, entry.tokens)
                ?: return@mapNotNull null
            entry to score
        }
        .sortedWith(
            compareBy<Pair<SettingsSearchEntry, Int>> { it.second }
                .thenBy { it.first.order }
                .thenBy { it.first.title }
        )
        .map { it.first }
        .distinctBy { it.visibleDedupeKey() }
        .take(limit)
}

internal fun AutoSettingInfo.settingsPage(): SettingsPage? {
    if (keyName == "lan_listen_nudge_ms") return SettingsPage.ListenTogether
    if (keyName in PlatformSyncSettingKeys) return SettingsPage.Accounts
    if (keyName in LyricAppearanceSettingKeys) {
        return SettingsPage.Lyrics
    }
    val target = "setting:$keyName"
    if (target in PersonalizationBackgroundTargets) {
        return SettingsPage.Background
    }
    if (target in PersonalizationPlaybackInfoTargets || target in PersonalizationPlaybackControlTargets) {
        return SettingsPage.NowPlaying
    }
    if (section == AutoSettingsSections.lyrics && !keyName.endsWith("_lyric_default_offset_ms")) {
        return SettingsPage.ExternalLyrics
    }
    if (
        keyName == "netease_auto_source_switch" ||
        keyName == "netease_local_source_fallback"
    ) {
        return SettingsPage.PlaybackSource
    }
    if (section == AutoSettingsSections.playback && keyName.startsWith("usb_exclusive")) {
        return SettingsPage.UsbExclusive
    }
    return settingsPageForSection(section)
}

internal fun settingsPageForSection(section: String): SettingsPage? {
    return when (section) {
        AutoSettingsSections.general -> SettingsPage.General
        AutoSettingsSections.theme -> SettingsPage.Theme
        AutoSettingsSections.audioQuality -> SettingsPage.AudioQuality
        AutoSettingsSections.personalization -> SettingsPage.Personalization
        AutoSettingsSections.display -> SettingsPage.Personalization
        AutoSettingsSections.motion -> SettingsPage.Motion
        AutoSettingsSections.lyrics -> SettingsPage.Lyrics
        AutoSettingsSections.lyricSource -> SettingsPage.Lyrics
        AutoSettingsSections.network -> SettingsPage.Network
        AutoSettingsSections.download -> SettingsPage.Downloads
        AutoSettingsSections.trafficManagement -> SettingsPage.TrafficManagement
        AutoSettingsSections.storage -> SettingsPage.Storage
        AutoSettingsSections.backup -> SettingsPage.Backup
        AutoSettingsSections.playback -> SettingsPage.Playback
        AutoSettingsSections.appUpdate -> SettingsPage.AppUpdate
        else -> null
    }
}

internal fun AutoSettingInfo.searchTargetId(): String {
    if (keyName == "lan_listen_nudge_ms") return "manual:lan_listen_together"
    val targetKey = when (keyName) {
        "playback_fade_in_duration_ms",
        "playback_fade_out_duration_ms" -> "playback_fade_in"
        "playback_crossfade_in_duration_ms",
        "playback_crossfade_out_duration_ms" -> "playback_crossfade_next"
        "enhanced_advanced_blur_radius_dp" -> "advanced_blur_enabled"
        "advanced_blur_quality" -> "advanced_blur_enabled"
        "liquid_glass_enabled" -> "advanced_blur_enabled"
        "nowplaying_cover_blur_amount",
        "nowplaying_cover_blur_darken" -> "nowplaying_cover_blur_background_enabled"
        "lyric_blur_amount" -> "lyric_blur_enabled"
        "standardized_lyric_embedding_enabled" -> "download_metadata_post_processing_enabled"
        "download_netease_audio_quality",
        "download_youtube_audio_quality",
        "download_bili_audio_quality" -> "download_follow_playback_audio_quality"
        "lyric_font_scale" -> "nowplaying_cover_lyric_font_scale"
        // 顺序与隐藏集合没有独立的可高亮控件，落到所属的大模块上
        "home_major_order" -> "home_card_continue"
        "home_trending_order", "home_trending_hidden" -> "home_card_trending"
        "home_radar_order", "home_radar_hidden" -> "home_card_radar"
        "home_recommended_order", "home_recommended_hidden" -> "home_card_recommended"
        else -> keyName
    }
    return "setting:$targetKey"
}

internal fun resolveSettingsSearchHighlightTarget(
    entry: SettingsSearchEntry,
    dynamicColor: Boolean,
    mobileDataFollowDefaultAudioQuality: Boolean = false,
    hasCustomBackground: Boolean = true
): String {
    return when {
        dynamicColor &&
            entry.page == SettingsPage.Theme &&
            entry.targetId in DynamicColorHiddenSearchTargets -> "setting:dynamic_color"
        mobileDataFollowDefaultAudioQuality &&
            entry.targetId in MobileDataQualityHiddenSearchTargets -> {
            "setting:mobile_data_follow_default_audio_quality"
        }
        !hasCustomBackground && entry.targetId in BackgroundImageHiddenSearchTargets -> {
            "setting:background_image_uri"
        }
        else -> entry.targetId
    }
}

internal fun settingsSearchScrollAnchor(
    page: SettingsPage,
    targetId: String
): SettingsSearchScrollAnchor {
    if (targetId.startsWith("page:")) {
        return SettingsSearchScrollAnchor(itemIndex = 0)
    }

    return when (page) {
        SettingsPage.Accounts -> SettingsSearchScrollAnchor(itemIndex = 0)
        // 第 1 项是状态卡片，开关和通道都在其后的设置卡片里
        SettingsPage.AppUpdate -> SettingsSearchScrollAnchor(itemIndex = 2)
        // 关于页没有通用页头：0 品牌区、1 更新入口、2 标题、3 构建信息
        SettingsPage.About -> SettingsSearchScrollAnchor(itemIndex = 3)
        SettingsPage.Language -> when (targetId) {
            "manual:youtube_content_hide_explicit", "manual:youtube_content_hide_videos" -> SettingsSearchScrollAnchor(itemIndex = 2)
            else -> SettingsSearchScrollAnchor(itemIndex = 1)
        }
        SettingsPage.Theme -> when (targetId) {
            "setting:ui_style" -> SettingsSearchScrollAnchor(itemIndex = 1)
            "manual:theme_mode" -> SettingsSearchScrollAnchor(itemIndex = 2)
            "manual:theme_palette_style" -> SettingsSearchScrollAnchor(itemIndex = 4)
            "manual:theme_color_spec" -> SettingsSearchScrollAnchor(itemIndex = 5)
            else -> SettingsSearchScrollAnchor(itemIndex = 3)
        }
        SettingsPage.Motion -> SettingsSearchScrollAnchor(
            itemIndex = 1 + motionCardIndex(targetId)
        )
        SettingsPage.Lyrics -> SettingsSearchScrollAnchor(
            itemIndex = 1 + LyricsPageCards.indexOf(lyricsCardIndex(targetId)).coerceAtLeast(0)
        )
        SettingsPage.ExternalLyrics -> SettingsSearchScrollAnchor(
            itemIndex = 1 + ExternalLyricsPageCards.indexOf(lyricsCardIndex(targetId)).coerceAtLeast(0)
        )
        SettingsPage.NowPlaying -> SettingsSearchScrollAnchor(
            itemIndex = 1 + (personalizationCardIndex(targetId) - 2).coerceIn(0, 1)
        )
        SettingsPage.Background -> SettingsSearchScrollAnchor(itemIndex = 1)
        SettingsPage.Playback -> SettingsSearchScrollAnchor(
            itemIndex = 1 + playbackCardIndex(targetId)
        )
        SettingsPage.Storage -> SettingsSearchScrollAnchor(
            itemIndex = 1 + storageCardIndex(targetId)
        )
        SettingsPage.Backup -> SettingsSearchScrollAnchor(
            itemIndex = 1 + backupCardIndex(targetId)
        )
        SettingsPage.Personalization -> SettingsSearchScrollAnchor(
            itemIndex = 1 + when (targetId) {
                PersonalizationLibraryTabOrderTarget -> 2
                PersonalizationExploreSourceOrderTarget -> 3
                else -> personalizationCardIndex(targetId).coerceIn(0, 1)
            }
        )
        else -> SettingsSearchScrollAnchor(itemIndex = 1)
    }
}

private fun lyricsCardIndex(targetId: String): Int {
    return when (targetId) {
        "setting:floating_lyrics_enabled" -> 0
        "setting:prefer_word_timed_lyrics",
        "setting:lyric_word_alignment_enabled",
        "setting:default_lyric_source" -> 1
        "setting:cloud_music_lyric_default_offset_ms",
        "setting:qq_music_lyric_default_offset_ms",
        "setting:kugou_lyric_default_offset_ms",
        "setting:lrclib_lyric_default_offset_ms",
        "setting:amll_ttml_lyric_default_offset_ms" -> 3
        in LyricAppearanceSearchTargets -> 4
        else -> 2
    }
}

private fun playbackCardIndex(targetId: String): Int {
    return when (targetId) {
        "setting:playback_high_resolution_output_enabled",
        "setting:playback_volume_normalization_enabled",
        "setting:playback_loudness_max_boost_db",
        "manual:playback_loudness_source_offsets",
        "setting:playback_volume_balance",
        "setting:usb_exclusive_playback",
        "setting:allow_mixed_playback",
        "setting:preempt_audio_focus" -> 1
        "setting:playback_fade_in" -> 2
        "setting:playback_crossfade_next" -> 3
        else -> 0
    }
}

private fun storageCardIndex(targetId: String): Int {
    return when (targetId) {
        "setting:download_file_name_template" -> 1
        "setting:max_cache_size_bytes" -> 2
        "manual:clear_cache" -> 3
        else -> 0
    }
}

private fun backupCardIndex(targetId: String): Int {
    return when (targetId) {
        "manual:playlist_export",
        "manual:playlist_import",
        "manual:config_export",
        "manual:config_import" -> 0
        "manual:backup_history" -> 1
        "manual:github_sync",
        "manual:github_auto_sync",
        "setting:silent_github_sync_failure" -> 2
        "manual:webdav_sync",
        "manual:webdav_auto_sync" -> 3
        "manual:backup_messages" -> 4
        else -> 0
    }
}

private fun motionCardIndex(targetId: String): Int {
    return when (targetId) {
        "setting:advanced_blur_enabled",
        "setting:liquid_glass_enabled",
        "setting:enhanced_advanced_blur_enabled",
        "setting:enhanced_advanced_blur_radius_dp",
        "setting:advanced_blur_quality" -> 1
        "setting:nowplaying_cover_blur_background_enabled",
        "setting:nowplaying_cover_blur_amount",
        "setting:nowplaying_cover_blur_darken",
        "setting:nowplaying_audio_reactive_enabled",
        "setting:nowplaying_dynamic_background_enabled" -> 2
        "setting:lyric_blur_enabled",
        "setting:lyric_blur_amount" -> 3
        else -> 0
    }
}

// 开关渲染在账号页的平台卡片下，不在播放设置页
private val PlatformSyncSettingKeys = setOf(
    "favorite_target",
    "netease_playlist_sync_enabled",
    "netease_play_history_sync_enabled",
    "bili_play_history_sync_enabled",
    "server_play_history_sync_enabled"
)

private val DynamicColorHiddenSearchTargets = setOf(
    "manual:theme_seed_color"
)

private val MobileDataQualityHiddenSearchTargets = setOf(
    "setting:mobile_data_netease_audio_quality",
    "setting:mobile_data_youtube_audio_quality",
    "setting:mobile_data_bili_audio_quality"
)

private val BackgroundImageHiddenSearchTargets = setOf(
    "setting:background_image_blur",
    "setting:background_image_alpha"
)

private const val PersonalizationLibraryTabOrderTarget = "setting:library_tab_order"
private const val PersonalizationExploreSourceOrderTarget = "setting:explore_source_order"

private fun personalizationCardIndex(targetId: String): Int {
    return when (targetId) {
        in PersonalizationStartTargets -> 0
        in PersonalizationHomeTargets -> 1
        in PersonalizationPlaybackInfoTargets -> 2
        in PersonalizationPlaybackControlTargets -> 3
        in PersonalizationBackgroundTargets -> 4
        else -> 0
    }
}

private val PersonalizationStartTargets = setOf(
    "setting:default_start_destination",
    "setting:auto_show_keyboard"
)

private val PersonalizationHomeTargets = setOf(
    "setting:home_card_continue",
    "setting:home_card_trending",
    "setting:home_card_radar",
    "setting:home_card_recommended",
    "setting:home_card_bilibili"
) + internationalHomeSectionTitles.keys.map { "manual:international_home_$it" } + internationalHomeFeedKindTargets.values

private val PersonalizationPlaybackInfoTargets = setOf(
    "setting:show_cover_source_badge",
    "setting:nowplaying_song_title_marquee_enabled",
    "setting:nowplaying_immersive_mode",
    "setting:nowplaying_cover_lyrics_enabled",
    "setting:nowplaying_progress_show_quality_switch",
    "setting:nowplaying_progress_show_audio_codec",
    "setting:nowplaying_progress_show_audio_spec"
)

private val PersonalizationPlaybackControlTargets = setOf(
    "setting:nowplaying_keep_screen_on",
    "setting:nowplaying_toolbar_dock_enabled",
    "setting:nowplaying_toolbar_items",
    "setting:nowplaying_control_placement",
    "setting:nowplaying_control_size",
    "setting:lyrics_control_size"
)

private val LyricAppearanceSettingKeys = setOf(
    "show_lyric_translation",
    "lyric_translation_use_phonetic",
    "lyric_font_scale",
    "nowplaying_cover_lyric_font_scale",
    "nowplaying_cover_translation_font_scale",
    "lyrics_page_lyric_font_scale",
    "lyrics_page_translation_font_scale"
)

private val LyricAppearanceSearchTargets = setOf(
    "setting:lyric_font_scale",
    "setting:nowplaying_cover_lyric_font_scale",
    "setting:nowplaying_cover_translation_font_scale",
    "setting:lyrics_page_lyric_font_scale",
    "setting:lyrics_page_translation_font_scale",
    "setting:show_lyric_translation",
    "setting:lyric_translation_use_phonetic"
)

private val PersonalizationBackgroundTargets = setOf(
    "setting:background_image_uri",
    "setting:background_image_blur",
    "setting:background_image_alpha"
)

private fun SettingsSearchEntry.visibleDedupeKey(): String {
    return listOf(page.name, title.normalizedDedupeText(), description.normalizedDedupeText())
        .joinToString("|")
}

private fun String.normalizedDedupeText(): String {
    return trim().lowercase()
}

internal fun manualSettingsSearchEntries(resources: Resources, internationalEnabled: Boolean = false): List<SettingsSearchEntry> {
    fun entry(
        page: SettingsPage,
        titleRes: Int,
        descriptionRes: Int,
        id: String,
        aliases: List<String>,
        targetId: String = "manual:$id",
        order: Int = page.ordinal * 100 + 80
    ): SettingsSearchEntry {
        val title = resources.safeString(titleRes)
        val description = resources.safeString(descriptionRes)
        return SettingsSearchEntry(
            id = "manual:$id",
            page = page,
            title = title,
            description = description,
            tokens = listOf(
                title,
                description,
                id
            ) + aliases,
            targetId = targetId,
            order = order
        )
    }

    val discoveryEntries = if (internationalEnabled) {
        val section = resources.safeString(AppR.string.youtube_content_page)
        listOf(
            entry(SettingsPage.Language, AppR.string.youtube_content_hide_explicit, CoreCommonR.string.settings_page_language,
                "youtube_content_hide_explicit", listOf(section, "explicit", "露骨")),
            entry(SettingsPage.Language, AppR.string.youtube_content_hide_videos, CoreCommonR.string.settings_page_language,
                "youtube_content_hide_videos", listOf(section, "music videos", "MV", "音乐视频"))
        )
    } else emptyList()
    val internationalHomeEntries = if (internationalEnabled) {
        internationalHomeSectionTitles.map { (id, title) ->
            val aliases = when (id) {
                InternationalHomeSectionIds.SPOTLIGHT -> listOf("spotlight", "今日精选")
                InternationalHomeSectionIds.CONTINUE -> listOf("continue", "recent", "继续播放", "最近")
                else -> listOf("recommendations", "feed", "为你推荐", "推荐流")
            }
            entry(SettingsPage.Personalization, title, CoreCommonR.string.settings_personalization_home_section,
                "international_home_$id", aliases)
        } + entry(
            SettingsPage.Personalization, CoreCommonR.string.settings_home_major_order,
            CoreCommonR.string.settings_home_major_order_desc, "international_home_order",
            listOf("home order", "reorder", "sort", "首页顺序", "排序", "拖拽"),
            targetId = "manual:international_home_${InternationalHomeSectionIds.SPOTLIGHT}"
        ) + internationalHomeFeedKindTitles.map { (kind, title) ->
            val aliases = listOf("YouTube Music", kind, "recommendations", "首页推荐")
            entry(SettingsPage.Personalization, title, CoreCommonR.string.international_home_feed,
                internationalHomeFeedKindSearchId(kind), if (kind == InternationalHomeFeedKindIds.ARTIST) aliases + "艺人" else aliases)
        }
    } else emptyList()
    return listOf(
        entry(
            page = SettingsPage.Language,
            titleRes = CoreCommonR.string.language_setting_title,
            descriptionRes = CoreCommonR.string.language_select_title,
            id = "language",
            aliases = listOf(
                "语言设置",
                "设置语言",
                "选择语言",
                "language",
                "language setting",
                "app language",
                "locale",
                "lang",
                "yuyan",
                "yy",
                "zhongwen",
                "yingyu",
                "english",
                "chinese"
            ),
            order = 4
        ),
        entry(SettingsPage.Language, AppR.string.youtube_content_language, CoreCommonR.string.settings_page_language,
            "youtube_content_language", listOf("content language", "语言", "hl")),
        entry(SettingsPage.Language, AppR.string.youtube_content_country, CoreCommonR.string.settings_page_language,
            "youtube_content_country", listOf("region", "国家", "地区", "gl")),
        entry(
            page = SettingsPage.Language,
            titleRes = CoreCommonR.string.settings_internationalization,
            descriptionRes = CoreCommonR.string.settings_internationalization_desc,
            id = "internationalization",
            aliases = listOf(
                "国际化",
                "国际版",
                "youtube music",
                "ytm",
                "home youtube",
                "explore youtube",
                "guojihua",
                "gjh",
                "qiehuanpingtai"
            ),
            order = 90
        ),
        entry(
            page = SettingsPage.Accounts,
            titleRes = CoreCommonR.string.settings_netease,
            descriptionRes = CoreCommonR.string.settings_netease_status_missing,
            id = "netease_login",
            aliases = listOf(
                "netease",
                "cloud music",
                "wy",
                "wyy",
                "wangyiyun",
                "cookie",
                "login",
                "qr",
                "denglu",
                "zhanghao",
                "sanfang",
                "third party",
                "platform"
            )
        ),
        entry(
            page = SettingsPage.Accounts,
            titleRes = CoreCommonR.string.settings_bilibili,
            descriptionRes = CoreCommonR.string.settings_bili_status_missing,
            id = "bili_login",
            aliases = listOf(
                "bili",
                "bilibili",
                "哔哩哔哩",
                "bzhan",
                "blbl",
                "cookie",
                "login",
                "qr",
                "denglu",
                "zhanghao",
                "sanfang",
                "third party",
                "platform"
            )
        ),
        entry(
            page = SettingsPage.Accounts,
            titleRes = CoreCommonR.string.common_youtube,
            descriptionRes = CoreCommonR.string.settings_youtube_status_missing,
            id = "youtube_login",
            aliases = listOf(
                "youtube",
                "yt",
                "ytm",
                "music",
                "cookie",
                "google",
                "login",
                "denglu",
                "zhanghao",
                "sanfang",
                "third party",
                "platform"
            )
        ),
        entry(
            page = SettingsPage.Theme,
            titleRes = CoreCommonR.string.settings_theme_mode,
            descriptionRes = CoreCommonR.string.settings_theme_mode_desc,
            id = "theme_mode",
            aliases = listOf("dark", "light", "system", "auto", "shense", "qianse", "zidong")
        ),
        entry(
            page = SettingsPage.Theme,
            titleRes = CoreCommonR.string.settings_theme_palette_style,
            descriptionRes = CoreCommonR.string.settings_theme_palette_style_desc,
            id = "theme_palette_style",
            aliases = listOf("palette", "color", "kolor", "monet", "seban", "quse")
        ),
        entry(
            page = SettingsPage.Theme,
            titleRes = CoreCommonR.string.settings_theme_color_spec,
            descriptionRes = CoreCommonR.string.settings_theme_color_spec_desc,
            id = "theme_color_spec",
            aliases = listOf("color spec", "material", "2021", "2025", "secai", "guifan")
        ),
        entry(
            page = SettingsPage.Theme,
            titleRes = CoreCommonR.string.settings_theme_color,
            descriptionRes = CoreCommonR.string.settings_theme_color_desc,
            id = "theme_seed_color",
            aliases = listOf("accent", "seed", "custom color", "zhutise", "yanse")
        ),
        entry(
            page = SettingsPage.NowPlaying,
            titleRes = CoreCommonR.string.settings_nowplaying_control_placement,
            descriptionRes = CoreCommonR.string.settings_nowplaying_control_placement_desc,
            id = "nowplaying_control_placement",
            aliases = listOf(
                "播放按钮位置",
                "循环随机位置",
                "底部播放控件",
                "进度条移到底部",
                "playback controls position",
                "shuffle repeat position",
                "progress at bottom",
                "bofangweizhi"
            ),
            targetId = "setting:nowplaying_control_placement",
            order = SettingsPage.NowPlaying.ordinal * 100 + 32
        ),
        entry(
            page = SettingsPage.NowPlaying,
            titleRes = CoreCommonR.string.settings_nowplaying_control_size,
            descriptionRes = CoreCommonR.string.settings_nowplaying_control_size_desc,
            id = "nowplaying_control_size",
            aliases = listOf(
                "播放按钮大小",
                "播放页控件大小",
                "playback controls size",
                "now playing button size",
                "bofanganniu"
            ),
            targetId = "setting:nowplaying_control_size",
            order = SettingsPage.NowPlaying.ordinal * 100 + 34
        ),
        entry(
            page = SettingsPage.NowPlaying,
            titleRes = CoreCommonR.string.settings_lyrics_control_size,
            descriptionRes = CoreCommonR.string.settings_lyrics_control_size_desc,
            id = "lyrics_control_size",
            aliases = listOf(
                "歌词页控件大小",
                "歌词按钮大小",
                "lyrics controls size",
                "lyrics button size",
                "gecikongjian"
            ),
            targetId = "setting:lyrics_control_size",
            order = SettingsPage.NowPlaying.ordinal * 100 + 36
        ),
        entry(
            page = SettingsPage.Backup,
            titleRes = CoreCommonR.string.playlist_export,
            descriptionRes = CoreCommonR.string.playlist_export_desc,
            id = "playlist_export",
            aliases = listOf(
                "导出歌单",
                "歌单导出",
                "备份歌单",
                "导出播放列表",
                "playlist export",
                "export playlist",
                "daochugedan",
                "dcgd",
                "beifengedan",
                "bfgd"
            ),
            targetId = "manual:playlist_export",
            order = SettingsPage.Backup.ordinal * 100 + 10
        ),
        entry(
            page = SettingsPage.Backup,
            titleRes = CoreCommonR.string.playlist_import,
            descriptionRes = CoreCommonR.string.playlist_import_desc,
            id = "playlist_import",
            aliases = listOf(
                "导入歌单",
                "歌单导入",
                "恢复歌单",
                "导入播放列表",
                "playlist import",
                "import playlist",
                "daorugedan",
                "drgd",
                "huifugedan",
                "hfgd"
            ),
            targetId = "manual:playlist_import",
            order = SettingsPage.Backup.ordinal * 100 + 12
        ),
        entry(
            page = SettingsPage.Backup,
            titleRes = CoreCommonR.string.settings_export_config,
            descriptionRes = CoreCommonR.string.settings_export_config_desc,
            id = "config_export",
            aliases = listOf(
                "导出配置",
                "配置导出",
                "备份配置",
                "导出设置",
                "config export",
                "export config",
                "settings backup",
                "daochupeizhi",
                "dcpz",
                "beifenpeizhi",
                "bfpz"
            ),
            targetId = "manual:config_export",
            order = SettingsPage.Backup.ordinal * 100 + 14
        ),
        entry(
            page = SettingsPage.Backup,
            titleRes = CoreCommonR.string.settings_import_config,
            descriptionRes = CoreCommonR.string.settings_import_config_desc,
            id = "config_import",
            aliases = listOf(
                "导入配置",
                "配置导入",
                "恢复配置",
                "导入设置",
                "config import",
                "import config",
                "settings restore",
                "daorupeizhi",
                "drpz",
                "huifupeizhi",
                "hfpz"
            ),
            targetId = "manual:config_import",
            order = SettingsPage.Backup.ordinal * 100 + 16
        ),
        entry(
            page = SettingsPage.Backup,
            titleRes = CoreCommonR.string.github_auto_sync,
            descriptionRes = CoreCommonR.string.sync_config_desc,
            id = "github_sync",
            aliases = listOf("github", "git", "token", "sync", "tongbu", "beifen"),
            targetId = "manual:github_sync",
            order = SettingsPage.Backup.ordinal * 100 + 70
        ),
        entry(
            page = SettingsPage.Backup,
            titleRes = CoreCommonR.string.webdav_sync_title,
            descriptionRes = CoreCommonR.string.webdav_sync_desc,
            id = "webdav_sync",
            aliases = listOf("webdav", "dav", "sync", "tongbu", "beifen", "server", "url"),
            targetId = "manual:webdav_sync",
            order = SettingsPage.Backup.ordinal * 100 + 72
        ),
        entry(
            page = SettingsPage.Backup,
            titleRes = CoreCommonR.string.sync_auto,
            descriptionRes = CoreCommonR.string.sync_auto_desc,
            id = "github_auto_sync",
            aliases = listOf(
                "github",
                "git",
                "token",
                "sync",
                "automatic sync",
                "auto sync",
                "zidongtongbu",
                "tongbu"
            ),
            targetId = "manual:github_auto_sync",
            order = SettingsPage.Backup.ordinal * 100 + 74
        ),
        entry(
            page = SettingsPage.Backup,
            titleRes = CoreCommonR.string.webdav_sync_title,
            descriptionRes = CoreCommonR.string.webdav_auto_sync_desc,
            id = "webdav_auto_sync",
            aliases = listOf("webdav", "dav", "sync", "auto sync", "zidongtongbu", "tongbu"),
            targetId = "manual:webdav_auto_sync",
            order = SettingsPage.Backup.ordinal * 100 + 76
        ),
        entry(
            page = SettingsPage.ListenTogether,
            titleRes = CoreCommonR.string.lan_title,
            descriptionRes = CoreCommonR.string.lan_description,
            id = "lan_listen_together",
            aliases = listOf("LAN", "Wi-Fi", "局域网", "nudge", "偏移"),
            targetId = "manual:lan_listen_together"
        ),
        entry(
            page = SettingsPage.ListenTogether,
            titleRes = CoreCommonR.string.listen_together_join_room,
            descriptionRes = CoreCommonR.string.settings_listen_together_join_room_desc,
            id = "listen_together_join_room",
            aliases = listOf(
                "listen together",
                "lt",
                "join",
                "invite",
                "room",
                "link",
                "jiaru",
                "yaoqing",
                "yiqiting"
            )
        ),
        entry(
            page = SettingsPage.ListenTogether,
            titleRes = CoreCommonR.string.settings_listen_together_server_title,
            descriptionRes = CoreCommonR.string.settings_listen_together_expand,
            id = "listen_together_server",
            aliases = listOf("listen together", "lt", "worker", "room", "server", "url", "yiqiting")
        ),
        entry(
            page = SettingsPage.ListenTogether,
            titleRes = CoreCommonR.string.settings_listen_together_default_nickname_title,
            descriptionRes = CoreCommonR.string.listen_together_nickname,
            id = "listen_together_nickname",
            aliases = listOf("nickname", "name", "uuid", "shenfen", "nicheng", "yiqiting")
        ),
        entry(
            page = SettingsPage.Playback,
            titleRes = CoreCommonR.string.settings_playback_loudness_source_offsets,
            descriptionRes = CoreCommonR.string.settings_playback_loudness_source_offsets_desc,
            id = "playback_loudness_source_offsets",
            aliases = listOf("loudness", "offset", "bilibili", "netease", "youtube", "fenyuan", "响度")
        ),
        entry(
            page = SettingsPage.Storage,
            titleRes = CoreCommonR.string.settings_clear_cache,
            descriptionRes = CoreCommonR.string.settings_clear_cache_desc,
            id = "clear_cache",
            aliases = listOf("cache", "clean", "qingli", "huancun", "storage", "space"),
            targetId = "manual:clear_cache"
        ),
        entry(
            page = SettingsPage.About,
            titleRes = CoreCommonR.string.settings_about,
            descriptionRes = CoreCommonR.string.settings_about_desc,
            id = "about_debug",
            aliases = listOf("about", "version", "debug", "banben", "tiaoshi")
        ),
        entry(
            page = SettingsPage.About,
            titleRes = AppR.string.app_icon_title,
            descriptionRes = AppR.string.app_icon_search_desc,
            id = "about_app_icon",
            aliases = listOf("icon", "launcher", "logo", "tubiao", "zhuomian", "图标", "桌面", "换肤")
        )
    ) + audioEffectsSearchEntries(::entry) + internationalHomeEntries + discoveryEntries
}

private typealias ManualSearchEntryFactory =
    (SettingsPage, Int, Int, String, List<String>, String, Int) -> SettingsSearchEntry

private fun audioEffectsSearchEntries(entry: ManualSearchEntryFactory): List<SettingsSearchEntry> {
    val page = SettingsPage.AudioEffects
    val target = "page:${page.name}"
    fun audio(titleRes: Int, descriptionRes: Int, id: String, aliases: List<String>, offset: Int) =
        entry(page, titleRes, descriptionRes, id, aliases, target, page.ordinal * 100 + offset)
    return listOf(
        audio(
            AppR.string.audio_effects_eq_title, AppR.string.audio_effects_eq_desc, "audio_effects_eq",
            listOf("equalizer", "eq", "10 band", "junhengqi", "均衡", "频段"), 10
        ),
        audio(
            AppR.string.audio_effects_presets_title, AppR.string.audio_effects_presets_desc,
            "audio_effects_presets", listOf("preset", "rock", "pop", "jazz", "yuzhi", "风格", "摇滚", "流行"), 12
        ),
        audio(
            AppR.string.audio_effects_peq_title, AppR.string.audio_effects_peq_desc, "audio_effects_peq",
            listOf("autoeq", "parametric", "peq", "headphone", "erji", "jiaozheng", "耳机", "校正"), 14
        ),
        audio(
            AppR.string.audio_effects_tone_title, AppR.string.audio_effects_tone_desc, "audio_effects_tone",
            listOf("bass", "treble", "virtual bass", "diyin", "gaoyin", "低音", "高音", "重低音"), 16
        ),
        audio(
            AppR.string.audio_effects_space_title, AppR.string.audio_effects_space_desc,
            "audio_effects_space", listOf("reverb", "surround", "3d", "crossfeed", "width", "hunxiang", "环绕", "混响"), 18
        ),
        audio(
            AppR.string.audio_effects_dynamics_title, AppR.string.audio_effects_dynamics_desc,
            "audio_effects_dynamics", listOf("compressor", "limiter", "loudness", "yasuo", "压缩", "破音", "响度"), 20
        ),
        audio(
            AppR.string.audio_effects_speaker_title, AppR.string.audio_effects_speaker_desc,
            "audio_effects_speaker", listOf("speaker", "waifang", "yangshengqi", "外放", "扬声器", "喇叭"), 22
        ),
        audio(
            AppR.string.audio_effects_speed_title, AppR.string.audio_effects_speed_desc,
            "audio_effects_speed", listOf("speed", "pitch", "nightcore", "beisu", "yindiao", "倍速", "变调"), 24
        ),
        audio(
            AppR.string.audio_effects_power_mode, AppR.string.audio_effects_power_note,
            "audio_effects_power", listOf("battery", "power", "gonghao", "shengdian", "功耗", "省电"), 26
        )
    )
}

private fun Resources.safeString(resId: Int): String {
    if (resId == 0) return ""
    return runCatching { getString(resId) }.getOrDefault("")
}
