package moe.ouom.neriplayer.ui.screen.tab.home

import moe.ouom.neriplayer.data.model.settings.home.HomeRadarSubSectionIds
import org.junit.Assert.assertEquals
import org.junit.Test

class HomeRadarRenderGroupsTest {

    private val daily = HomeRadarSubSectionIds.DAILY_RECOMMEND
    private val roaming = HomeRadarSubSectionIds.PRIVATE_FM
    private val radar = HomeRadarSubSectionIds.PERSONAL_RADAR
    private val playlists = HomeRadarSubSectionIds.RADAR_PLAYLISTS

    @Test
    fun `adjacent card sections share one row in the configured order`() {
        assertEquals(
            listOf(listOf(daily, roaming), listOf(radar), listOf(playlists)),
            homeRadarRenderGroups(HomeRadarSubSectionIds.DEFAULT_ORDER)
        )
        assertEquals(
            listOf(listOf(radar), listOf(roaming, daily)),
            homeRadarRenderGroups(listOf(radar, roaming, daily))
        )
    }

    @Test
    fun `card sections separated by another section stay apart`() {
        assertEquals(
            listOf(listOf(daily), listOf(radar), listOf(roaming), listOf(playlists)),
            homeRadarRenderGroups(listOf(daily, radar, roaming, playlists))
        )
    }

    @Test
    fun `hiding one card leaves the other on its own`() {
        assertEquals(
            listOf(listOf(roaming), listOf(radar)),
            homeRadarRenderGroups(listOf(roaming, radar))
        )
        assertEquals(emptyList<List<String>>(), homeRadarRenderGroups(emptyList()))
    }

    @Test
    fun `history dates are shown as month and day`() {
        assertEquals("12/5", neteaseDailyDateLabel("2026-12-05"))
        assertEquals("1/31", neteaseDailyDateLabel("2027-01-31"))
        assertEquals("yesterday", neteaseDailyDateLabel("yesterday"))
    }
}
