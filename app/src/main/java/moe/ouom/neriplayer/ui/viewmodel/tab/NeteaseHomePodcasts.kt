package moe.ouom.neriplayer.ui.viewmodel.tab

import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastRadio
import moe.ouom.neriplayer.data.model.settings.home.HomePodcastSubSectionIds

/** 首页播客栏目来源。高分榜为口碑精选，不冒充网易云实时评分榜。 */
enum class NeteaseHomePodcastSource(val titleRes: Int, val sectionId: String) {
    RECOMMENDED(CoreCommonR.string.podcast_home_recommended, HomePodcastSubSectionIds.RECOMMENDED),
    HOT(CoreCommonR.string.podcast_home_hot, HomePodcastSubSectionIds.HOT),
    HIGH_SCORE(CoreCommonR.string.podcast_home_high_score, HomePodcastSubSectionIds.HIGH_SCORE),
    HOT_RANK(CoreCommonR.string.podcast_home_hot_rank, HomePodcastSubSectionIds.HOT_RANK)
}

data class HomeNeteasePodcastSectionState(
    val source: NeteaseHomePodcastSource,
    val section: HomeSectionState<NeteasePodcastRadio> = HomeSectionState()
)

/** 网易云官方历年有声榜/年度播客榜中多次入选的口碑节目，用作编辑精选。 */
internal val NeteaseHomeHighScoreRadioIds = listOf(
    333_282_051L, // 凹凸电波
    340_909_068L, // 日谈公园
    350_038_649L, // 故事FM
    129_1002L     // 优斯迪吧USDB
)

internal val NeteaseHomePodcastSources = NeteaseHomePodcastSource.entries
