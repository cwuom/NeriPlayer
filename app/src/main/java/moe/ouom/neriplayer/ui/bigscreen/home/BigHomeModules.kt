package moe.ouom.neriplayer.ui.bigscreen.home

import androidx.compose.runtime.Immutable
import moe.ouom.neriplayer.data.model.settings.home.HomeMajorSectionIds
import moe.ouom.neriplayer.data.model.settings.home.InternationalHomeSectionIds
import moe.ouom.neriplayer.ui.NeriAppPreferences

/** 用户在首页设置里留着的大模块；国际版首页另有一套开关 */
@Immutable
internal data class BigHomeModules(
    val showContinue: Boolean = true,
    val visible: Set<String> = HomeMajorSectionIds.DEFAULT_ORDER.toSet(),
    val showInternationalFeed: Boolean = true
) {
    /** 在线推荐全关掉时不去提示加载失败 */
    fun wantsOnline(international: Boolean): Boolean = if (international) showInternationalFeed else visible.isNotEmpty()
}

internal fun NeriAppPreferences.bigHomeModules(podcastEnabled: Boolean = true): BigHomeModules {
    val international = internationalHomeLayout.takeIf { internationalizationEnabled == true }
    if (international != null) {
        val visible = international.visibleSections
        return BigHomeModules(
            showContinue = InternationalHomeSectionIds.CONTINUE in visible,
            showInternationalFeed = InternationalHomeSectionIds.FEED in visible || InternationalHomeSectionIds.SPOTLIGHT in visible
        )
    }
    return BigHomeModules(
        showContinue = showHomeContinueCard,
        visible = buildSet {
            if (showHomeTrendingCard) add(HomeMajorSectionIds.TRENDING)
            if (showHomeRadarCard) add(HomeMajorSectionIds.RADAR)
            if (showHomeRecommendedCard) add(HomeMajorSectionIds.RECOMMENDED)
            if (showHomePodcastCard && podcastEnabled) add(HomeMajorSectionIds.PODCAST)
            if (showHomeBilibiliCard) add(HomeMajorSectionIds.BILIBILI)
        }
    )
}
