package moe.ouom.neriplayer.ui.screen.tab.home

import androidx.annotation.StringRes
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.rememberScrollState
import moe.ouom.neriplayer.ui.component.control.FilterChip
import moe.ouom.neriplayer.ui.component.status.ContentStatePanel
import moe.ouom.neriplayer.ui.component.status.PanelAction
import moe.ouom.neriplayer.ui.component.status.YouTubeFeedFailurePanel
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.common.R as CommonR
import moe.ouom.neriplayer.data.model.settings.home.InternationalHomeSectionIds
import moe.ouom.neriplayer.ui.haptic.HapticTextButton
import moe.ouom.neriplayer.ui.i18n.asString

internal class InternationalHomeActions(
    val onRetry: () -> Unit,
    val onRetryContinuation: () -> Unit,
    val onEnableYouTube: () -> Unit,
    val onSignIn: () -> Unit
)

internal fun LazyGridScope.addInternationalHome(
    env: HomeMajorSectionEnv,
    shelves: List<InternationalHomeShelf>,
    recommendations: InternationalHomeFeed,
    onSelectKind: (InternationalHomeKind?) -> Unit,
    actions: InternationalHomeActions
) {
    val ui = env.ui
    val shown = ui.internationalHomeLayout.visibleSections
    val sections = env.arrangement.order(env.mods.order(ui.internationalHomeLayout.order, shown::contains))
    val feed = ui.ytMusicHomeShelves
    val accessible = env.showOnlineFeeds && ui.youtubeHomeEnabled
    val firstOnlineSection = sections.firstOrNull { it != InternationalHomeSectionIds.CONTINUE && it in shown }
    for (section in sections) {
        if (env.mods.add(this, section, env)) continue
        if (section == InternationalHomeSectionIds.CONTINUE) {
            addHomeContinueBlock(env)
            continue
        }
        if (!accessible || shelves.isEmpty()) {
            if (section != firstOnlineSection) continue
            fullRow(env.registerKey("international:status")) { InternationalHomeStatus(env, actions) }
            continue
        }
        if (section == firstOnlineSection && feed.error != null) fullRow(env.registerKey("international:refresh-error")) {
            HomeFeedMessage(feed.error.asString(), actions.onRetry)
        }
        when (section) {
            InternationalHomeSectionIds.SPOTLIGHT -> {
                val shelf = shelves.first()
                val featured = shelf.entries.first()
                fullRow(env.registerKey("international:spotlight")) {
                    InternationalHomeSpotlight(featured) {
                        when (featured) {
                            is InternationalHomeEntry.Track -> env.onSongClick(shelf.songs, featured.queueIndex)
                            is InternationalHomeEntry.Collection -> env.onYouTubeMusicPlaylistClick(featured.playlist)
                            is InternationalHomeEntry.Artist -> env.onYouTubeCreatorClick(featured.creator)
                        }
                    }
                }
            }
            InternationalHomeSectionIds.FEED -> {
                fullRow(env.registerKey("international:filters")) {
                    InternationalHomeFilters(recommendations, onSelectKind)
                }
                recommendations.shelves.forEach { shelf ->
                    addInternationalHomeShelf(shelf, env.registerKey, env.onSongClick, env.onYouTubeMusicPlaylistClick,
                        env.onYouTubeCreatorClick, env.favoriteKeys, env.favoriteSongLookup, env.downloadPresenceVersion,
                        env.onFavoriteToggle, env.onShowSnackbar, env.offlineMode)
                }
                if (recommendations.shelves.isEmpty() && feed.error == null && ui.youTubeHomeLoadMoreError == null) {
                    fullRow(env.registerKey("international:category-status")) {
                        if (feed.loading || ui.loadingMoreYouTubeHome) {
                            SectionLoadingState(env.loadingText)
                        } else {
                            Text(stringResource(R.string.international_home_no_category), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
    if (accessible && firstOnlineSection != null && shelves.isNotEmpty() && ui.youTubeHomeLoadMoreError != null) {
        fullRow(env.registerKey("international:continuation-error")) {
            HomeFeedMessage(ui.youTubeHomeLoadMoreError.asString(), actions.onRetryContinuation)
        }
    }
    if (!env.showContinue && firstOnlineSection == null && env.mods.isEmpty) fullRow(env.registerKey("international:no-history")) {
        Text(stringResource(R.string.international_home_no_history), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private fun LazyGridScope.fullRow(key: String, content: @Composable () -> Unit) {
    homeItem(key = key, span = { GridItemSpan(maxLineSpan) }) { content() }
}

/** 整个推荐区都没有内容时：说明原因，并给出能走下去的一步 */
@Composable
private fun InternationalHomeStatus(env: HomeMajorSectionEnv, actions: InternationalHomeActions) {
    val ui = env.ui
    val feed = ui.ytMusicHomeShelves
    val failure = ui.youTubeHomeLoadMoreError ?: feed.error
    when {
        !env.showOnlineFeeds -> ContentStatePanel(
            icon = Icons.Outlined.CloudOff,
            title = stringResource(R.string.international_home_offline),
            message = stringResource(R.string.home_feed_offline_hint)
        )
        !ui.youtubeHomeEnabled -> ContentStatePanel(
            icon = Icons.Outlined.VisibilityOff,
            title = stringResource(R.string.international_home_disabled),
            message = stringResource(R.string.home_feed_disabled_hint),
            primary = PanelAction(stringResource(R.string.international_home_open_general), actions.onEnableYouTube)
        )
        feed.loading || ui.loadingMoreYouTubeHome -> SectionLoadingState(env.loadingText)
        failure != null -> YouTubeFeedFailurePanel(
            reason = failure.asString(),
            signInHelps = ui.youTubeSignInHelps,
            onSignIn = actions.onSignIn,
            onRetry = if (ui.youTubeHomeLoadMoreError != null) actions.onRetryContinuation else actions.onRetry
        )
        else -> ContentStatePanel(
            icon = Icons.Outlined.LibraryMusic,
            title = stringResource(R.string.home_feed_empty_title),
            message = stringResource(R.string.youtube_home_no_items),
            secondary = PanelAction(stringResource(R.string.home_feed_retry), actions.onRetry)
        )
    }
}

@Composable
private fun HomeFeedMessage(message: String, onRetry: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(message, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        HapticTextButton(onClick = onRetry) { Text(stringResource(R.string.home_feed_retry)) }
    }
}

@Composable
private fun InternationalHomeFilters(feed: InternationalHomeFeed, onSelect: (InternationalHomeKind?) -> Unit) {
    Column(Modifier.fillMaxWidth().testTag("internationalHomeFeed"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(stringResource(CommonR.string.international_home_feed), style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold)
        if (feed.kinds.size > 1) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(feed.selected == null, onClick = { onSelect(null) }, label = { Text(stringResource(R.string.international_home_all)) })
                feed.kinds.forEach { kind ->
                    FilterChip(feed.selected == kind, onClick = { onSelect(kind) }, label = { Text(stringResource(kind.labelRes)) })
                }
            }
        }
    }
}

@get:StringRes
internal val InternationalHomeKind.labelRes: Int get() = when (this) {
    InternationalHomeKind.TRACK -> CommonR.string.artist_tab_songs
    InternationalHomeKind.PLAYLIST -> CommonR.string.library_netease_tab_playlists
    InternationalHomeKind.ALBUM -> CommonR.string.library_netease_tab_albums
    InternationalHomeKind.ARTIST -> CommonR.string.explore_search_type_artist
}
