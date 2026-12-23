package moe.ouom.neriplayer.core.mod

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.settings.home.HomeMajorSectionIds
import moe.ouom.neriplayer.data.model.settings.home.InternationalHomeLayout
import moe.ouom.neriplayer.data.model.settings.home.InternationalHomeSectionIds
import moe.ouom.neriplayer.data.model.settings.home.applyHomeSectionOrder
import moe.ouom.neriplayer.data.settings.SettingsRepository
import moe.ouom.neriplayer.mod.page.ModHomeSection

/** 首页各部分的名字，和设置里写的一样 */
private val SectionTitles = mapOf(
    HomeMajorSectionIds.CONTINUE to CoreCommonR.string.player_continue,
    HomeMajorSectionIds.RADAR to CoreCommonR.string.settings_home_card_netease_radar,
    HomeMajorSectionIds.TRENDING to CoreCommonR.string.settings_home_card_netease_trending,
    HomeMajorSectionIds.RECOMMENDED to CoreCommonR.string.settings_home_card_netease_recommended,
    HomeMajorSectionIds.BILIBILI to CoreCommonR.string.settings_home_card_bilibili,
    InternationalHomeSectionIds.SPOTLIGHT to CoreCommonR.string.international_home_spotlight,
    InternationalHomeSectionIds.FEED to CoreCommonR.string.international_home_feed
)

/** 告诉脚本首页现在有哪些部分。两个地区的首页不一样，只说正用着的那一套 */
internal class AppModHome(private val settings: SettingsRepository) {
    suspend fun sections(string: (Int) -> String): List<ModHomeSection> {
        val (order, visible) =
            if (settings.internationalizationEnabledFlow.first()) settings.internationalHomeLayoutFlow.first().let { it.whole() to it.visibleSections.toSet() }
            else settings.homeMajorOrderFlow.first() to domesticVisible()
        return order.mapNotNull { id -> SectionTitles[id]?.let { ModHomeSection(id, string(it), id in visible) } }
    }

    private suspend fun domesticVisible(): Set<String> = mapOf(
        HomeMajorSectionIds.CONTINUE to settings.homeCardContinueFlow,
        HomeMajorSectionIds.TRENDING to settings.homeCardTrendingFlow,
        HomeMajorSectionIds.RADAR to settings.homeCardRadarFlow,
        HomeMajorSectionIds.RECOMMENDED to settings.homeCardRecommendedFlow,
        HomeMajorSectionIds.BILIBILI to settings.homeCardBilibiliFlow
    ).filterOn()

    private suspend fun Map<String, Flow<Boolean>>.filterOn(): Set<String> = filter { (_, on) -> on.first() }.keys
}

/** 关掉的也在里面 */
private fun InternationalHomeLayout.whole(): List<String> = applyHomeSectionOrder(InternationalHomeSectionIds.DEFAULT_ORDER, order, emptySet())
