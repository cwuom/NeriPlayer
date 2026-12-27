package moe.ouom.neriplayer.ui.screen.tab.settings.page

import android.content.res.Resources
import moe.ouom.neriplayer.common.search.SearchTextMatcher
import moe.ouom.neriplayer.data.settings.generated.AutoSettingInfo
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsMetadata
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsSections
import moe.ouom.neriplayer.ksp.annotations.SettingUiType
import moe.ouom.neriplayer.ui.settings.unavailableSettingKeysForDevice

internal data class SettingsSearchEntry(
    val id: String,
    val page: SettingsPage,
    val title: String,
    val description: String,
    val tokens: List<String>,
    val targetId: String,
    val order: Int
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

/** A setting lives where its card is; one without a row of its own falls back to its section's page. */
internal fun AutoSettingInfo.settingsPage(): SettingsPage? {
    if (keyName in AudioEffectsSettingKeys) return SettingsPage.AudioEffects
    return settingsCardOf(searchTargetId())?.page ?: settingsPageForSection(section)
}

internal fun settingsPageForSection(section: String): SettingsPage? = SectionPages[section]

private val SectionPages = mapOf(
    AutoSettingsSections.general to SettingsPage.General,
    AutoSettingsSections.theme to SettingsPage.Theme,
    AutoSettingsSections.audioQuality to SettingsPage.AudioQuality,
    AutoSettingsSections.personalization to SettingsPage.Personalization,
    AutoSettingsSections.display to SettingsPage.Personalization,
    AutoSettingsSections.motion to SettingsPage.Motion,
    AutoSettingsSections.lyrics to SettingsPage.ExternalLyrics,
    AutoSettingsSections.lyricSource to SettingsPage.Lyrics,
    AutoSettingsSections.network to SettingsPage.Network,
    AutoSettingsSections.download to SettingsPage.Downloads,
    AutoSettingsSections.trafficManagement to SettingsPage.Network,
    AutoSettingsSections.storage to SettingsPage.Storage,
    AutoSettingsSections.backup to SettingsPage.Backup,
    AutoSettingsSections.playback to SettingsPage.Playback,
    AutoSettingsSections.appUpdate to SettingsPage.AppUpdate
)

// 音效页是一整块自己的界面，搜到它的任何一项都直接打开那一页
private val AudioEffectsSettingKeys = setOf(
    "playback_speed", "playback_pitch", "playback_equalizer_enabled", "playback_equalizer_preset",
    "playback_equalizer_custom_band_levels", "playback_loudness_gain_mb"
)

// 局域网房间里才能调的项，设置页只有房间入口
private val LanRoomSettingKeys = setOf("lan_listen_nudge_ms", "lan_listen_host_permissions")

internal fun AutoSettingInfo.searchTargetId(): String {
    if (keyName in LanRoomSettingKeys) return "manual:lan_listen_together"
    if (keyName in AudioEffectsSettingKeys) return "page:${SettingsPage.AudioEffects.name}"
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
        "mobile_data_downgrade_quality" -> "mobile_data_follow_default_audio_quality"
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
        "home_podcast_order", "home_podcast_hidden" -> "home_card_podcast"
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

private fun SettingsSearchEntry.visibleDedupeKey(): String {
    return listOf(page.name, title.normalizedDedupeText(), description.normalizedDedupeText())
        .joinToString("|")
}

private fun String.normalizedDedupeText(): String {
    return trim().lowercase()
}

internal fun Resources.safeString(resId: Int): String {
    if (resId == 0) return ""
    return runCatching { getString(resId) }.getOrDefault("")
}
