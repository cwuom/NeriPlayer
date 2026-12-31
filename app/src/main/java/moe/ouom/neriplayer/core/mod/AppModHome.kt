package moe.ouom.neriplayer.core.mod

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.settings.home.HomeMajorSectionIds
import moe.ouom.neriplayer.data.model.settings.home.InternationalHomeLayout
import moe.ouom.neriplayer.data.model.settings.home.InternationalHomeSectionIds
import moe.ouom.neriplayer.data.model.settings.home.homeOrderWithMods
import moe.ouom.neriplayer.data.model.settings.home.modHomeKey
import moe.ouom.neriplayer.data.settings.SettingsRepository
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.audio.ModHome
import moe.ouom.neriplayer.mod.page.ModHomeSection

/** 首页各部分的名字，和设置里写的一样 */
private val SectionTitles = mapOf(
    HomeMajorSectionIds.CONTINUE to CoreCommonR.string.player_continue,
    HomeMajorSectionIds.RADAR to CoreCommonR.string.settings_home_card_netease_radar,
    HomeMajorSectionIds.TRENDING to CoreCommonR.string.settings_home_card_netease_trending,
    HomeMajorSectionIds.RECOMMENDED to CoreCommonR.string.settings_home_card_netease_recommended,
    HomeMajorSectionIds.BILIBILI to CoreCommonR.string.settings_home_card_bilibili,
    HomeMajorSectionIds.PODCAST to CoreCommonR.string.podcast_tab,
    InternationalHomeSectionIds.SPOTLIGHT to CoreCommonR.string.international_home_spotlight,
    InternationalHomeSectionIds.FEED to CoreCommonR.string.international_home_feed
)

/**
 * 告诉脚本首页现在有哪些部分。两个地区的首页不一样，只说正用着的那一套
 *
 * [added] 是音源模组放进首页的部分和它们的名字
 */
internal class AppModHome(private val settings: SettingsRepository, private val added: suspend () -> Map<String, String> = { emptyMap() }) {
    suspend fun sections(string: (Int) -> String): List<ModHomeSection> {
        val (order, visible) =
            if (settings.internationalizationEnabledFlow.first()) settings.internationalHomeLayoutFlow.first().let { it.whole() to it.visibleSections.toSet() }
            else settings.homeMajorOrderFlow.first() to domesticVisible()
        val added = added()
        val hidden = if (added.isEmpty()) emptySet() else settings.sourceOrders.hiddenModHomeFlow.first()
        return homeOrderWithMods(order, added.keys.toList()).mapNotNull { id ->
            added[id]?.let { ModHomeSection(id, it, id !in hidden) } ?: SectionTitles[id]?.let { ModHomeSection(id, string(it), id in visible) }
        }
    }

    private suspend fun domesticVisible(): Set<String> = mapOf(
        HomeMajorSectionIds.CONTINUE to settings.homeCardContinueFlow,
        HomeMajorSectionIds.TRENDING to settings.homeCardTrendingFlow,
        HomeMajorSectionIds.RADAR to settings.homeCardRadarFlow,
        HomeMajorSectionIds.RECOMMENDED to settings.homeCardRecommendedFlow,
        HomeMajorSectionIds.BILIBILI to settings.homeCardBilibiliFlow,
        HomeMajorSectionIds.PODCAST to settings.homePodcastShownFlow
    ).filterOn()

    private suspend fun Map<String, Flow<Boolean>>.filterOn(): Set<String> = filter { (_, on) -> on.first() }.keys
}

/** 关掉的也在里面 */
private fun InternationalHomeLayout.whole(): List<String> = order + (InternationalHomeSectionIds.DEFAULT_ORDER - order.toSet())

/** 上次取到的那些，不为了列出来再去问脚本 */
internal suspend fun homeSectionsOfMods(manager: ModManager): Map<String, String> {
    val sources = manager.mods.value.filter(ModHome::hasHome).ifEmpty { return emptyMap() }
    manager.home.open()
    val answers = manager.home.sections.value
    return sources.flatMap { mod ->
        val owner = mod.contributions.source?.name ?: mod.manifest.name
        answers[mod.id]?.of(mod).orEmpty().map { modHomeKey(mod.id, it.id) to it.title.ifBlank { owner } }
    }.toMap()
}
