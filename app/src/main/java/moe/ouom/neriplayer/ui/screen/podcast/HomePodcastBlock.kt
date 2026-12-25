package moe.ouom.neriplayer.ui.screen.podcast

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Podcasts
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.ui.screen.tab.home.HomeContentTypeHeader
import moe.ouom.neriplayer.ui.screen.tab.home.HomeMajorSectionEnv
import moe.ouom.neriplayer.ui.screen.tab.home.SectionHeader
import moe.ouom.neriplayer.ui.screen.tab.home.homeItem
import moe.ouom.neriplayer.ui.screen.tab.home.sectionContent

private const val HomeContentTypePodcasts = "home:podcasts"

/** 渲染「播客」大模块。要不要显示、有哪些小模块和它们的顺序，在取内容时就按设置定好了 */
internal fun LazyGridScope.addHomePodcastBlock(env: HomeMajorSectionEnv) {
    if (!env.showOnlineFeeds) return
    env.ui.podcastSections.forEach { (source, section) ->
        val key = "home:${source.sectionId}"
        homeItem(env.registerKey("$key:header"), { GridItemSpan(maxLineSpan) }, HomeContentTypeHeader) {
            val opener = LocalPodcastOpener.current
            SectionHeader(Icons.Outlined.Podcasts, stringResource(source.titleRes), onClick = { opener?.openSection?.invoke(source) })
        }
        sectionContent(section, env.loadingText, section.error, key, env.registerKey) {
            homeItem(env.registerKey("$key:content"), { GridItemSpan(maxLineSpan) }, HomeContentTypePodcasts) {
                val opener = LocalPodcastOpener.current
                PodcastStrip(section.items, env.offlineMode, PaddingValues(0.dp)) { opener?.open?.invoke(it) }
            }
        }
    }
}
