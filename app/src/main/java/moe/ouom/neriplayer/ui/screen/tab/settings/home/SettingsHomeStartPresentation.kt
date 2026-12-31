package moe.ouom.neriplayer.ui.screen.tab.settings.home

import android.content.res.Resources
import androidx.compose.runtime.Composable
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.settings.home.InternationalHomeLayout
import moe.ouom.neriplayer.data.model.settings.home.InternationalHomeSectionIds
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.ui.region.rememberLocalOnlySetting
import moe.ouom.neriplayer.ui.screen.tab.home.InternationalHomeKind
import moe.ouom.neriplayer.ui.screen.tab.home.labelRes
import moe.ouom.neriplayer.ui.screen.tab.home.rememberHomeHeldByMods
import moe.ouom.neriplayer.ui.settings.route.AppHomeCardsSettingsState

internal val internationalHomeSectionTitles = mapOf(
    InternationalHomeSectionIds.SPOTLIGHT to CoreCommonR.string.international_home_spotlight,
    InternationalHomeSectionIds.CONTINUE to CoreCommonR.string.player_continue,
    InternationalHomeSectionIds.FEED to CoreCommonR.string.international_home_feed
)

internal val internationalHomeFeedKindTitles = InternationalHomeKind.entries.associate { it.id to it.labelRes }

internal fun internationalHomeFeedKindSearchId(kind: String) = "international_home_feed_$kind"

internal val internationalHomeFeedKindTargets = internationalHomeFeedKindTitles.keys.associateWith { kind ->
    "manual:${internationalHomeFeedKindSearchId(kind)}"
}

internal fun isSettingsHomeStartAvailable(
    showTrending: Boolean,
    showRadar: Boolean,
    showRecommended: Boolean,
    showContinue: Boolean,
    hasRecentUsage: Boolean,
    showBilibili: Boolean = false,
    internationalLayout: InternationalHomeLayout? = null,
    showPodcast: Boolean = false
): Boolean = internationalLayout?.isHomeAvailable(hasRecentUsage)
    ?: (true in listOf(showTrending, showRadar, showRecommended, showPodcast, showBilibili, showContinue && hasRecentUsage))

internal fun effectiveSettingsStartDestination(
    configured: String,
    homeAvailable: Boolean,
    exploreAvailable: Boolean = true
): String {
    val fallback = if (exploreAvailable) "explore" else "library"
    return when (configured) {
        "home" -> if (homeAvailable) configured else fallback
        "explore" -> fallback
        else -> configured
    }
}

private val settingsStartDestinationLabels = mapOf(
    "explore" to AppR.string.nav_explore,
    "library" to AppR.string.nav_library,
    "settings" to AppR.string.nav_settings
)

internal fun settingsStartDestinationLabelRes(destination: String): Int =
    settingsStartDestinationLabels[destination] ?: AppR.string.nav_home

internal data class SettingsHomeStartPresentation(
    val available: Boolean,
    val destination: String,
    val destinationLabel: String,
    val exploreAvailable: Boolean = true
)

/** 首页还有没有自带的内容可看；全关了时返回 null，要再问模组。收起首页以后不必问，那一问可能会联网 */
internal fun AppHomeCardsSettingsState.homeStartAvailability(
    localOnly: Boolean,
    international: Boolean,
    hasRecentUsage: Boolean
): Boolean? {
    if (localOnly) return false
    val available = isSettingsHomeStartAvailable(
        showHomeTrendingCard,
        showHomeRadarCard,
        showHomeRecommendedCard,
        showHomeContinueCard,
        hasRecentUsage,
        showHomeBilibiliCard,
        showPodcast = showHomePodcastCard && podcastEnabled,
        internationalLayout = internationalLayout.takeIf { international }
    )
    return if (available) true else null
}

internal fun settingsHomeStartPresentation(
    resources: Resources,
    configuredDestination: String,
    homeAvailable: Boolean,
    localOnly: Boolean
): SettingsHomeStartPresentation {
    val exploreAvailable = !localOnly
    val destination = effectiveSettingsStartDestination(configuredDestination, homeAvailable, exploreAvailable)
    return SettingsHomeStartPresentation(
        available = homeAvailable,
        destination = destination,
        destinationLabel = resources.getString(settingsStartDestinationLabelRes(destination)),
        exploreAvailable = exploreAvailable
    )
}

@Composable
internal fun rememberSettingsHomeStartPresentation(
    resources: Resources,
    configuredDestination: String,
    cards: AppHomeCardsSettingsState,
    international: Boolean,
    hasRecentUsage: Boolean
): SettingsHomeStartPresentation {
    val localOnly = rememberLocalOnlySetting()
    val available = cards.homeStartAvailability(localOnly, international, hasRecentUsage)
        ?: (rememberHomeHeldByMods() == true)
    return settingsHomeStartPresentation(resources, configuredDestination, available, localOnly)
}
