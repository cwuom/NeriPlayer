package moe.ouom.neriplayer.ui.screen.tab.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Radio
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastRadio
import moe.ouom.neriplayer.data.model.settings.home.HomePodcastSubSectionIds
import moe.ouom.neriplayer.ui.theme.neriRoundedShape
import moe.ouom.neriplayer.ui.viewmodel.tab.HomeNeteasePodcastSectionState
import moe.ouom.neriplayer.ui.viewmodel.tab.NeteaseHomePodcastSource
import moe.ouom.neriplayer.ui.viewmodel.tab.resolveVisibleHomeSubSectionIds

internal fun LazyGridScope.addHomePodcastBlock(env: HomeMajorSectionEnv) {
    if (!env.showOnlineFeeds || !env.showPodcast) return
    val visibleIds = resolveVisibleHomeSubSectionIds(
        defaults = HomePodcastSubSectionIds.DEFAULT_ORDER,
        order = env.ui.layout.podcastOrder,
        hidden = env.ui.layout.podcastHidden
    )
    visibleIds.forEach { id ->
        val source = NeteaseHomePodcastSource.entries.firstOrNull { it.sectionId == id } ?: return@forEach
        val state = env.ui.podcastSections.firstOrNull { it.source == source }
            ?.takeUnless { it.section.hidden } ?: return@forEach
        val key = "home_podcast_${source.name.lowercase()}"
        item(
            key = env.registerKey("$key:header"),
            span = { GridItemSpan(maxLineSpan) },
            contentType = HomeContentTypeHeader
        ) {
            SectionHeader(
                icon = Icons.Outlined.Radio,
                title = stringResource(source.titleRes),
                onClick = { env.onPodcastSectionMore(source) }
            )
        }
        sectionContent(
            section = state.section,
            loadingText = env.loadingText,
            errorDetail = state.section.error,
            keyPrefix = key,
            registerKey = env.registerKey
        ) {
            item(
                key = env.registerKey("$key:content"),
                span = { GridItemSpan(maxLineSpan) },
                contentType = HomeContentTypeRadarPlaylists
            ) {
                HomePodcastRow(
                    radios = state.section.items,
                    onClick = env.onPodcastClick
                )
            }
        }
    }
}

@Composable
private fun HomePodcastRow(
    radios: List<NeteasePodcastRadio>,
    onClick: (NeteasePodcastRadio) -> Unit
) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        items(items = radios, key = { it.id }) { radio ->
            Column(
                modifier = Modifier
                    .width(116.dp)
                    .clip(neriRoundedShape(12.dp))
                    .clickable { onClick(radio) }
                    .padding(4.dp)
            ) {
                AsyncImage(
                    model = radio.coverUrl,
                    contentDescription = radio.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f)
                        .clip(neriRoundedShape(12.dp))
                )
                Text(
                    text = radio.name,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 6.dp)
                )
                Text(
                    text = radio.creatorName,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp)
                )
            }
        }
    }
}
