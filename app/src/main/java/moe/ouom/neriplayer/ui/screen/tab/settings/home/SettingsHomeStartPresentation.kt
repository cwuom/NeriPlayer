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

@Composable
internal fun rememberSettingsHomeStartPresentation(
    resources: Resources,
    configuredDestination: String,
    cards: AppHomeCardsSettingsState,
    international: Boolean,
    hasRecentUsage: Boolean
): SettingsHomeStartPresentation {
    val localOnly = rememberLocalOnlySetting() == true
    val available = !localOnly && (isSettingsHomeStartAvailable(
        cards.showHomeTrendingCard,
        cards.showHomeRadarCard,
        cards.showHomeRecommendedCard,
        cards.showHomeContinueCard,
        hasRecentUsage,
        cards.showHomeBilibiliCard,
        showPodcast = cards.showHomePodcastCard,
        internationalLayout = cards.internationalLayout.takeIf { international }
    ) || rememberHomeHeldByMods() == true)
    val destination = effectiveSettingsStartDestination(configuredDestination, available, exploreAvailable = !localOnly)
    return SettingsHomeStartPresentation(
        available = available,
        destination = destination,
        destinationLabel = resources.getString(settingsStartDestinationLabelRes(destination)),
        exploreAvailable = !localOnly
    )
}
