package moe.ouom.neriplayer.ui.viewmodel.podcast

import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastCategory
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastPage
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastRadio
import moe.ouom.neriplayer.data.model.settings.home.HomePodcastSubSectionIds
import moe.ouom.neriplayer.platform.netease.podcast.NeteasePodcastRepository

/** 能单独开一页的播客列表 */
sealed interface PodcastListSource {
    /** 每个列表一个，页面和滚动位置靠它区分 */
    val key: String

    /** 从 [offset] 开始的一页 */
    suspend fun page(repository: NeteasePodcastRepository, offset: Int = 0): NeteasePodcastPage<NeteasePodcastRadio>
}

/** 首页的一排播客，[sectionId] 是设置里排序和隐藏用的标识 */
enum class HomePodcastSource(val sectionId: String, val titleRes: Int) : PodcastListSource {
    RECOMMENDED(HomePodcastSubSectionIds.RECOMMENDED, CoreCommonR.string.podcast_recommended),
    HOT(HomePodcastSubSectionIds.HOT, CoreCommonR.string.podcast_hot);

    override val key: String get() = sectionId

    /** 推荐只有一页 */
    override suspend fun page(repository: NeteasePodcastRepository, offset: Int): NeteasePodcastPage<NeteasePodcastRadio> = when (this) {
        RECOMMENDED -> NeteasePodcastPage(repository.recommended())
        HOT -> repository.hot(offset = offset)
    }
}

internal fun homePodcastSourceOf(sectionId: String): HomePodcastSource? =
    HomePodcastSource.entries.firstOrNull { it.sectionId == sectionId }

/** 一个播客分区里的播客 */
data class PodcastCategorySource(val category: NeteasePodcastCategory) : PodcastListSource {
    override val key: String get() = "podcast_category:${category.id}"

    override suspend fun page(repository: NeteasePodcastRepository, offset: Int): NeteasePodcastPage<NeteasePodcastRadio> =
        repository.hot(category.id, offset)
}
