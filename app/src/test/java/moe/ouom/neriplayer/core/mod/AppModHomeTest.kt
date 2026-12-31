package moe.ouom.neriplayer.core.mod

import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.settings.home.InternationalHomeFeedKindIds
import moe.ouom.neriplayer.data.model.settings.home.InternationalHomeLayout
import moe.ouom.neriplayer.data.model.settings.home.modHomeKey
import moe.ouom.neriplayer.data.settings.SettingsRepository
import moe.ouom.neriplayer.data.settings.SourceOrderSettings
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock

class AppModHomeTest {
    private val settings = mock(SettingsRepository::class.java)
    private fun sections() = runBlocking { AppModHome(settings).sections { "#$it" } }

    @Test
    fun theOrderAndWhatIsOnAreTheOnesOfTheUser() {
        `when`(settings.internationalizationEnabledFlow).thenReturn(flowOf(false))
        `when`(settings.homeMajorOrderFlow).thenReturn(flowOf(listOf("bilibili", "continue", "trending", "radar", "recommended", "podcast", "gone")))
        `when`(settings.homeCardContinueFlow).thenReturn(flowOf(true))
        `when`(settings.homeCardTrendingFlow).thenReturn(flowOf(false))
        `when`(settings.homeCardRadarFlow).thenReturn(flowOf(true))
        `when`(settings.homeCardRecommendedFlow).thenReturn(flowOf(false))
        `when`(settings.homeCardBilibiliFlow).thenReturn(flowOf(true))
        `when`(settings.homePodcastShownFlow).thenReturn(flowOf(true))
        val sections = sections()
        assertEquals(listOf("bilibili", "continue", "trending", "radar", "recommended", "podcast"), sections.map { it.id })
        assertEquals(listOf("bilibili", "continue", "radar", "podcast"), sections.filter { it.visible }.map { it.id })
        assertEquals("#${CoreCommonR.string.player_continue}", sections[1].title)
    }

    @Test
    fun sectionsOfSourceModsStandWhereTheUserPutThem() = runBlocking {
        val daily = modHomeKey("a.b", "daily")
        val new = modHomeKey("a.b", "new, 1")
        `when`(settings.internationalizationEnabledFlow).thenReturn(flowOf(true))
        `when`(settings.internationalHomeLayoutFlow).thenReturn(
            flowOf(InternationalHomeLayout(listOf("feed", new, "spotlight", "continue"), emptySet(), emptySet()))
        )
        val orders = mock(SourceOrderSettings::class.java)
        `when`(settings.sourceOrders).thenReturn(orders)
        `when`(orders.hiddenModHomeFlow).thenReturn(flowOf(setOf(daily)))
        val sections = AppModHome(settings) { mapOf(daily to "Daily", new to "New albums") }.sections { "#$it" }
        assertEquals(listOf("feed", new, "spotlight", "continue", daily), sections.map { it.id })
        assertEquals("New albums" to true, sections[1].let { it.title to it.visible })
        assertEquals("Daily" to false, sections.last().let { it.title to it.visible })
    }

    @Test
    fun theHomeOfOtherRegionsHasOtherSections() {
        `when`(settings.internationalizationEnabledFlow).thenReturn(flowOf(true))
        `when`(settings.internationalHomeLayoutFlow).thenReturn(
            flowOf(InternationalHomeLayout(listOf("feed", "spotlight", "continue"), setOf("spotlight"), InternationalHomeFeedKindIds.DEFAULT_ORDER.toSet()))
        )
        val sections = sections()
        assertEquals(listOf("feed", "spotlight", "continue"), sections.map { it.id })
        assertEquals("a feed without any kind has nothing to show", listOf("continue"), sections.filter { it.visible }.map { it.id })
    }
}
