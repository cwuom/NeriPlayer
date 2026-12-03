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
import moe.ouom.neriplayer.ui.settings.unavailableSettingKeys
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
    internationalEnabled: Boolean = false
): List<SettingsSearchEntry> {
    val pageEntries = SettingsPage.entries.filter { it == it.destination }.map { page ->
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
                it.keyName !in unavailableSettingKeys &&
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
    if (keyName in PlayHistorySyncSettingKeys) return SettingsPage.Accounts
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

private fun AutoSettingInfo.searchAliases(): List<String> {
    val keyTokens = keyName.split('_')
    val propertyTokens = propertyName.split(Regex("(?=[A-Z])"))
    return keyTokens + propertyTokens + SettingSearchAliases[keyName].orEmpty()
}

internal fun AutoSettingInfo.searchTokens(
    title: String,
    description: String
): List<String> {
    return listOf(
        title,
        description,
        keyName,
        propertyName
    ) + searchAliases()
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
            itemIndex = 1 + personalizationCardIndex(targetId).coerceIn(0, 1)
        )
        else -> SettingsSearchScrollAnchor(itemIndex = 1)
    }
}

private fun lyricsCardIndex(targetId: String): Int {
    return when (targetId) {
        "setting:floating_lyrics_enabled" -> 0
        "setting:prefer_word_timed_lyrics",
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
private val PlayHistorySyncSettingKeys = setOf(
    "netease_play_history_sync_enabled",
    "bili_play_history_sync_enabled"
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

private fun SettingsPage.searchAliases(): List<String> {
    return PageSearchAliases[this].orEmpty()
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

private val PageSearchAliases = mapOf(
    SettingsPage.General to listOf("general", "basic", "tongyong", "jichu"),
    SettingsPage.AudioEffects to listOf(
        "audio effects", "sound effects", "dsp", "eq", "equalizer", "preset", "speed", "pitch",
        "yinxiao", "junhengqi", "beisu", "yindiao", "音效", "均衡器", "倍速", "变速", "音调"
    ),
    SettingsPage.Theme to listOf("theme", "dark", "light", "color", "palette", "zhuti", "yanse"),
    SettingsPage.Accounts to listOf(
        "account",
        "login",
        "cookie",
        "netease",
        "bili",
        "youtube",
        "zhanghao",
        "denglu",
        "pingtai",
        "sanfang",
        "third party",
        "platform"
    ),
    SettingsPage.Personalization to listOf("home", "start", "startup", "keyboard", "shouye", "qidong"),
    SettingsPage.NowPlaying to listOf("now playing", "player", "cover", "badge", "controls", "immersive", "bofangye", "fengmian"),
    SettingsPage.Background to listOf("background", "wallpaper", "image", "beijing", "bizhi"),
    SettingsPage.Language to listOf(
        "language", "locale", "language and region", "region", "country", "yuyan",
        "界面语言", "内容语言", "语言与地区", "国家", "地区"
    ),
    SettingsPage.ExternalLyrics to listOf(
        "floating", "desktop lyrics", "status bar", "island", "bluetooth", "lyricon", "amll",
        "live update", "xuanfu", "zhuangtailan", "lingdongdao", "chaojidao"
    ),
    SettingsPage.FloatingLyricsStyle to listOf(
        "floating", "desktop lyrics", "font size", "color", "outline", "shadow", "opacity", "translation",
        "xuanfu", "zihao", "yanse", "miaobian", "yinying", "toumingdu", "字号", "颜色", "描边", "阴影", "不透明度"
    ),
    SettingsPage.FloatingLyricsPosition to listOf(
        "floating", "desktop lyrics", "position", "width", "alignment", "landscape", "portrait",
        "xuanfu", "weizhi", "kuandu", "duiqi", "位置", "宽度", "对齐", "横屏", "竖屏"
    ),
    SettingsPage.Motion to listOf("motion", "animation", "glass", "blur", "dynamic", "dongxiao", "mohu"),
    SettingsPage.Lyrics to listOf(
        "lyrics", "lrc", "geci", "translation", "font size",
        "lyric source", "lyrics source", "lyric provider", "word timed", "word by word",
        "kugou", "netease", "qq music", "lrclib", "ttml", "geciyuan", "zhuci"
    ),
    SettingsPage.Network to listOf("network", "proxy", "bypass", "DoH", "DNS", "HTTP", "SOCKS5", "daili", "wangluo"),
    SettingsPage.Playback to listOf("playback", "audio", "queue", "volume", "fade", "crossfade", "bofang"),
    SettingsPage.UsbExclusive to listOf("usb", "dac", "pcm", "uac", "exclusive", "bit perfect", "dizhan"),
    SettingsPage.PlaybackSource to listOf("source", "fallback", "bili", "netease", "yinyuan", "huanyuan"),
    SettingsPage.AudioQuality to listOf("quality", "lossless", "hires", "dolby", "bitrate", "yinzhi"),
    SettingsPage.Storage to listOf(
        "storage",
        "cache",
        "clean",
        "space",
        "folder",
        "filename",
        "cunchu",
        "huancun"
    ),
    SettingsPage.StorageCacheDetails to listOf(
        "storage",
        "cache",
        "details",
        "space",
        "huancun",
        "xiangqing"
    ),
    SettingsPage.TrafficManagement to listOf("traffic", "mobile", "roaming", "data", "liuliang"),
    SettingsPage.Downloads to listOf("download", "downloads", "threads", "parallel", "concurrency", "xiazai"),
    SettingsPage.Backup to listOf("backup", "sync", "github", "webdav", "import", "export", "beifen"),
    SettingsPage.ListenTogether to listOf("listen together", "room", "worker", "server", "yiqiting", "LAN", "Wi-Fi", "局域网", "一起听"),
    SettingsPage.AppUpdate to listOf("update", "upgrade", "release", "nightly", "ci", "delta", "gengxin", "shengji", "增量"),
    SettingsPage.About to listOf("about", "version", "debug", "guanyu")
)

private val SettingSearchAliases = mapOf(
    "coloros_lockscreen_lyrics_enabled" to listOf("ColorOS", "OPlus", "OxygenOS", "root", "shizuku", "锁屏岛", "锁屏歌词"),
    "live_update_lyric_enabled" to listOf("Live Update", "Live Activity", "Now Bar", "实时活动", "灵动岛", "胶囊", "状态栏歌词"),
    "dynamic_color" to listOf("material you", "monet", "auto color", "quse", "xitongquse"),
    "haptic_feedback_enabled" to listOf("vibration", "touch", "zhendong", "chugan"),
    "playback_service_idle_shutdown_minutes" to listOf("notification", "foreground", "idle", "tuichu"),
    "always_record_logs_enabled" to listOf("log", "crash", "diagnostic", "rizhi"),
    "youtube_enabled" to listOf("yt", "ytm", "hide youtube", "disable youtube"),
    "audio_quality" to listOf("netease", "wy", "wyy", "lossless", "hires", "wusun"),
    "youtube_audio_quality" to listOf("yt", "ytm", "very high", "bitrate"),
    "bili_audio_quality" to listOf("哔哩哔哩", "bzhan", "dolby", "hires"),
    "mobile_data_follow_default_audio_quality" to listOf("cellular", "4g", "5g", "liuliang"),
    "mobile_data_netease_audio_quality" to listOf("cellular netease", "wy liuliang"),
    "mobile_data_youtube_audio_quality" to listOf("cellular youtube", "yt liuliang"),
    "mobile_data_bili_audio_quality" to listOf("cellular bili", "哔哩哔哩流量", "bzhan liuliang"),
    "default_start_destination" to listOf("start page", "home", "tab", "qidongye"),
    "auto_show_keyboard" to listOf("keyboard", "input", "shurufa", "jianpan"),
    "home_card_continue" to listOf("continue", "recent", "jixu"),
    "home_card_bilibili" to listOf("bilibili", "bili", "哔哩哔哩", "B站", "音乐榜", "热门视频"),
    "home_card_trending" to listOf(
        "trending",
        "charts",
        "hot",
        "biao sheng",
        "xin ge",
        "new song"
    ),
    "home_card_radar" to listOf(
        "radar",
        "discover",
        "siren leidar",
        "fm",
        "leida gedan",
        "private"
    ),
    "home_card_recommended" to listOf(
        "recommend",
        "tuijian",
        "daily playlist",
        "high quality",
        "acg"
    ),
    "home_major_order" to listOf(
        "home order",
        "section order",
        "sort",
        "reorder",
        "drag",
        "首页顺序",
        "模块顺序",
        "排序",
        "拖拽"
    ),
    "home_trending_order" to listOf(
        "trending order",
        "sub section",
        "reorder",
        "热力顺序",
        "子栏目"
    ),
    "home_trending_hidden" to listOf(
        "trending visible",
        "hidden",
        "热力显示",
        "隐藏"
    ),
    "home_radar_order" to listOf(
        "radar order",
        "sub section",
        "reorder",
        "雷达顺序",
        "子栏目"
    ),
    "home_radar_hidden" to listOf(
        "radar visible",
        "hidden",
        "雷达显示",
        "隐藏"
    ),
    "home_recommended_order" to listOf(
        "playlist order",
        "sub section",
        "reorder",
        "歌单顺序",
        "子栏目"
    ),
    "home_recommended_hidden" to listOf(
        "playlist visible",
        "hidden",
        "歌单显示",
        "隐藏"
    ),
    "show_cover_source_badge" to listOf("badge", "source", "cover", "biaoshi"),
    "always_use_new_tab_style" to listOf("tab", "bottom bar", "new ui"),
    "ui_style" to listOf("style", "theme", "clean", "apple", "ios", "material", "fengge", "jianjie", "风格", "简洁"),
    "liquid_glass_enabled" to listOf("liquid glass", "glass", "refraction", "yetai boli", "液态玻璃"),
    "enhanced_visual_effects_enabled" to listOf(
        "visual effects",
        "ios",
        "menu",
        "popup",
        "dialog blur",
        "zengqiang shijue",
        "视觉效果",
        "弹窗",
        "菜单"
    ),
    "predictive_back_preview_enabled" to listOf("predictive back", "back gesture", "preview", "yuce fanhui", "预测性返回"),
    "nowplaying_immersive_mode" to listOf("immersive", "fullscreen", "status bar", "chenjin", "沉浸"),
    "nowplaying_song_title_marquee_enabled" to listOf(
        "marquee",
        "scrolling title",
        "long song title",
        "song name",
        "chang geming"
    ),
    "nowplaying_keep_screen_on" to listOf("screen on", "wakelock", "changliang"),
    "nowplaying_toolbar_dock_enabled" to listOf("toolbar", "dock", "controls"),
    "nowplaying_cover_lyrics_enabled" to listOf("cover lyrics", "fengmian geci", "lrc"),
    "nowplaying_progress_show_quality_switch" to listOf("quality switch", "progress", "jindutiao"),
    "nowplaying_progress_show_audio_codec" to listOf("codec", "aac", "flac", "bianma"),
    "nowplaying_progress_show_audio_spec" to listOf("sample rate", "bit depth", "guige"),
    "lyric_font_scale" to listOf("font", "size", "geci daxiao", "ziti"),
    "nowplaying_cover_lyric_font_scale" to listOf("cover lyric font", "font", "size", "fengmian geci"),
    "nowplaying_cover_translation_font_scale" to listOf("cover translation font", "translation", "fanyi"),
    "lyrics_page_lyric_font_scale" to listOf("lyrics page font", "full screen lyric", "geciye"),
    "lyrics_page_translation_font_scale" to listOf("lyrics page translation", "translation", "fanyi"),
    "ui_density_scale" to listOf("dpi", "scale", "zoom", "suofang"),
    "background_image_uri" to listOf("wallpaper", "custom background", "beijingtu"),
    "background_image_blur" to listOf("wallpaper blur", "mohu", "gaosi"),
    "background_image_alpha" to listOf("opacity", "transparent", "touming"),
    "show_lyric_translation" to listOf("translation", "fanyi", "yiyu"),
    "lyric_translation_use_phonetic" to listOf("phonetic", "romaji", "kana", "zhuyin"),
    "advanced_lyrics_enabled" to listOf("lyrics animation", "amll", "dongci"),
    "coherent_feedback_enabled" to listOf("transition", "handoff", "drawer", "fankui"),
    "advanced_blur_enabled" to listOf("glass", "haze", "blur", "gaoji mohu"),
    "enhanced_advanced_blur_enabled" to listOf("glass", "background sampling", "jinjie mohu"),
    "enhanced_advanced_blur_radius_dp" to listOf("radius", "mohuqiangdu"),
    "advanced_blur_quality" to listOf("blur quality", "sampling", "mohu zhiliang"),
    "nowplaying_audio_reactive_enabled" to listOf("audio reactive", "visualizer", "yinpin fanying"),
    "nowplaying_dynamic_background_enabled" to listOf("dynamic background", "album color", "dongtai beijing"),
    "nowplaying_cover_blur_background_enabled" to listOf("cover blur", "fengmian mohu"),
    "nowplaying_cover_blur_amount" to listOf("cover blur radius", "mohu qiangdu"),
    "nowplaying_cover_blur_darken" to listOf("darken", "dim", "bianan"),
    "lyric_blur_enabled" to listOf("lyrics blur", "geci mohu", "gaosi"),
    "lyric_blur_amount" to listOf("lyrics blur amount", "geci qiangdu"),
    "lyricon_enabled" to listOf("lyricon", "external lyrics", "cimu"),
    "amll_lyrics_enabled" to listOf("amll", "ttml", "word timed"),
    "status_bar_lyrics_enabled" to listOf("status bar", "zhuangtailan", "lyric"),
    "floating_lyrics_enabled" to listOf("floating", "desktop lyrics", "xuanfu"),
    "external_bluetooth_lyrics_enabled" to listOf("bluetooth", "car", "lyric", "lanyageci", "bt"),
    "dynamic_island_lyrics_enabled" to listOf(
        "灵动岛",
        "dynamic island",
        "live activity",
        "always send",
        "bluetooth lyrics"
    ),
    "cloud_music_lyric_default_offset_ms" to listOf("netease lyrics offset", "wy geci pianyi"),
    "qq_music_lyric_default_offset_ms" to listOf("qq lyrics offset", "qq geci pianyi"),
    "kugou_lyric_default_offset_ms" to listOf("kugou lyrics offset", "kugou geci pianyi"),
    "lrclib_lyric_default_offset_ms" to listOf("lrclib lyrics offset"),
    "amll_ttml_lyric_default_offset_ms" to listOf("amll ttml lyrics offset"),
    "bypass_proxy" to listOf("proxy", "vpn", "direct", "daili"),
    "download_directory_uri" to listOf("folder", "path", "saf", "xiazai mulu"),
    "download_file_name_template" to listOf("filename", "template", "mingming"),
    "download_metadata_post_processing_enabled" to listOf("taglib", "metadata", "lyrics embed"),
    "standardized_lyric_embedding_enabled" to listOf("lyrics embed", "lrc", "tag"),
    "download_follow_playback_audio_quality" to listOf("download quality", "audio quality", "yin zhi"),
    "download_netease_audio_quality" to listOf("netease download quality", "wangyi yin zhi"),
    "download_youtube_audio_quality" to listOf("youtube download quality", "youtube yin zhi"),
    "download_bili_audio_quality" to listOf("bili download quality", "bilibili yin zhi"),
    "download_parallelism" to listOf("threads", "parallel", "concurrency", "bingfa"),
    "mobile_data_high_risk_prompt_enabled" to listOf("traffic warning", "roaming", "liuliang tishi"),
    "max_cache_size_bytes" to listOf("cache limit", "space", "huancun daxiao"),
    "silent_github_sync_failure" to listOf(
        "github",
        "sync notification",
        "sync failure",
        "failure notification",
        "zidongtongbu",
        "tongbushibai",
        "butishi",
        "jingmo"
    ),
    "playback_fade_in" to listOf("fade", "fade in", "fade out", "danru", "danchu", "drdc"),
    "playback_crossfade_next" to listOf("crossfade", "next fade", "qiege", "xiayishou", "drdc"),
    "playback_sleep_timer_finish_current_on_expiry" to listOf("sleep timer", "timer", "dingshi"),
    "playback_fade_in_duration_ms" to listOf("fade duration", "danru shichang"),
    "playback_fade_out_duration_ms" to listOf("fade duration", "danchu shichang"),
    "playback_crossfade_in_duration_ms" to listOf("crossfade duration", "xiayishou danru"),
    "playback_crossfade_out_duration_ms" to listOf("crossfade duration", "dangqianqu danchu"),
    "playback_volume_normalization_enabled" to listOf("normalization", "loudness", "yinliang yizhi"),
    "playback_loudness_max_boost_db" to listOf("replaygain", "loudness", "boost", "zuida tisheng"),
    "playback_high_resolution_output_enabled" to listOf("32 bit", "float", "hires", "gao jiexi"),
    "playback_volume_balance" to listOf("balance", "left right", "shengdao"),
    "keep_last_playback_progress" to listOf("resume", "progress", "jindu"),
    "remember_long_form_playback_progress" to listOf("podcast", "audiobook", "long form", "changyinpin"),
    "netease_auto_source_switch" to listOf(
        "auto source",
        "bili fallback",
        "网易云自动换源",
        "自动还原",
        "自动换源",
        "还原",
        "huanyuan"
    ),
    "netease_local_source_fallback" to listOf(
        "local fallback",
        "本地音源",
        "本地还原",
        "bendi yinyuan"
    ),
    "netease_play_history_sync_enabled" to listOf(
        "网易云", "听歌记录", "听歌排行", "scrobble", "history", "tingge jilu"
    ),
    "bili_play_history_sync_enabled" to listOf(
        "哔哩哔哩", "观看历史", "历史记录", "watch history", "heartbeat", "lishi jilu"
    ),
    "bili_sponsor_block_enabled" to listOf(
        "哔哩哔哩",
        "sponsorblock",
        "skip intro",
        "自动跳过",
        "tiaoguo"
    ),
    "keep_playback_mode_state" to listOf("repeat", "shuffle", "mode", "suiji", "xunhuan"),
    "stop_on_bluetooth_disconnect" to listOf("bluetooth", "headset", "car", "lanyadukai"),
    "usb_exclusive_playback" to listOf("usb", "dac", "exclusive", "pcm", "bit perfect", "uac"),
    "allow_mixed_playback" to listOf("mix", "focus", "background audio", "hunbo"),
    "preempt_audio_focus" to listOf("audio focus", "qiangzhan", "ducking")
)
