package moe.ouom.neriplayer.ui.screen.podcast

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Podcasts
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastCategory
import moe.ouom.neriplayer.data.model.settings.home.HomePodcastSubSectionIds
import moe.ouom.neriplayer.ui.component.control.AssistChip
import moe.ouom.neriplayer.ui.screen.tab.home.HomeContentTypeHeader
import moe.ouom.neriplayer.ui.screen.tab.home.HomeMajorSectionEnv
import moe.ouom.neriplayer.ui.screen.tab.home.SectionHeader
import moe.ouom.neriplayer.ui.screen.tab.home.homeItem
import moe.ouom.neriplayer.ui.screen.tab.home.sectionContent
import moe.ouom.neriplayer.ui.viewmodel.podcast.HomePodcastCategoriesState
import moe.ouom.neriplayer.ui.viewmodel.podcast.HomePodcastShelfState
import moe.ouom.neriplayer.ui.viewmodel.podcast.PodcastCategorySource

private const val HomeContentTypePodcasts = "home:podcasts"
private const val HomeContentTypePodcastCategories = "home:podcastCategories"

/** 渲染「播客」大模块。要不要显示、有哪些小模块和它们的顺序，在取内容时就按设置定好了 */
internal fun LazyGridScope.addHomePodcastBlock(env: HomeMajorSectionEnv) {
    if (!env.showOnlineFeeds) return
    env.ui.podcastSections.forEach { section ->
        when (section) {
            is HomePodcastShelfState -> podcastShelf(env, section)
            is HomePodcastCategoriesState -> podcastCategories(env, section.categories)
        }
    }
}

private fun LazyGridScope.podcastShelf(env: HomeMajorSectionEnv, shelf: HomePodcastShelfState) {
    val (source, section) = shelf
    val key = "home:${source.sectionId}"
    homeItem(env.registerKey("$key:header"), { GridItemSpan(maxLineSpan) }, HomeContentTypeHeader) {
        val opener = LocalPodcastOpener.current
        SectionHeader(Icons.Outlined.Podcasts, stringResource(source.titleRes), onClick = { opener?.openList?.invoke(source) })
    }
    sectionContent(section, env.loadingText, section.error, key, env.registerKey) {
        homeItem(env.registerKey("$key:content"), { GridItemSpan(maxLineSpan) }, HomeContentTypePodcasts) {
            val opener = LocalPodcastOpener.current
            PodcastStrip(section.items, env.offlineMode, PaddingValues(0.dp)) { opener?.open?.invoke(it) }
        }
    }
}

private fun LazyGridScope.podcastCategories(env: HomeMajorSectionEnv, categories: List<NeteasePodcastCategory>) {
    val key = "home:${HomePodcastSubSectionIds.CATEGORIES}"
    homeItem(env.registerKey("$key:header"), { GridItemSpan(maxLineSpan) }, HomeContentTypeHeader) {
        SectionHeader(Icons.Outlined.Podcasts, stringResource(CoreCommonR.string.podcast_categories))
    }
    homeItem(env.registerKey("$key:content"), { GridItemSpan(maxLineSpan) }, HomeContentTypePodcastCategories) {
        HomePodcastCategoryRow(categories)
    }
}

/** 点一个分区就打开它的播客列表 */
@Composable
private fun HomePodcastCategoryRow(categories: List<NeteasePodcastCategory>) {
    val opener = LocalPodcastOpener.current
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        items(categories, key = { it.id }) { category ->
            AssistChip({ opener?.openList?.invoke(PodcastCategorySource(category)) }, { Text(category.name, maxLines = 1) })
        }
    }
}
