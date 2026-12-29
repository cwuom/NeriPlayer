package moe.ouom.neriplayer.ui.bigscreen.home

import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastCategory
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastRadio
import moe.ouom.neriplayer.data.model.settings.home.HomeMajorSectionIds
import moe.ouom.neriplayer.ui.i18n.UiText
import moe.ouom.neriplayer.ui.viewmodel.podcast.HomePodcastCategoriesState
import moe.ouom.neriplayer.ui.viewmodel.podcast.HomePodcastShelfState
import moe.ouom.neriplayer.ui.viewmodel.podcast.HomePodcastSource
import moe.ouom.neriplayer.ui.viewmodel.tab.HomeSectionState
import moe.ouom.neriplayer.ui.viewmodel.tab.HomeUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 只留着播客这一块时，首页也要知道它还在取、或者没取到 */
class BigHomeFeedStateTest {
    private fun home(
        loading: Boolean = false,
        error: UiText? = null,
        shows: List<NeteasePodcastRadio> = emptyList()
    ) = HomeUiState(
        homeSourceReady = true,
        podcastSections = listOf(
            HomePodcastCategoriesState(listOf(NeteasePodcastCategory(id = 3L, name = "Stories"))),
            HomePodcastShelfState(HomePodcastSource.HOT, HomeSectionState(items = shows, loading = loading, error = error))
        )
    )

    @Test
    fun podcastsOnTheirWayCountAsLoading() {
        assertTrue(home(loading = true).isLoadingFeed())
        assertFalse(home().isLoadingFeed())
    }

    @Test
    fun podcastsThatFailedGiveTheReason() {
        val reason = UiText.Literal("no network")
        assertEquals(reason, home(error = reason).firstFeedError())
        assertNull(home().firstFeedError())
    }

    @Test
    fun podcastCategoriesGetNoShelfBecauseTheyCannotBeOpenedHere() {
        val shown = bigOnlineShelves(
            home(shows = listOf(NeteasePodcastRadio(id = 11L, name = "Night Harbour"))),
            BigHomeModules(showContinue = false, visible = setOf(HomeMajorSectionIds.PODCAST))
        )
        assertEquals(listOf("podcast:HOT"), shown.map { it.key })
    }

    @Test
    fun disabledPodcastHidesItsBigHomeShelves() {
        val ui = home(shows = listOf(NeteasePodcastRadio(id = 11L, name = "Night Harbour")))
        val modules = BigHomeModules(showContinue = false, visible = setOf(HomeMajorSectionIds.PODCAST))
        assertEquals(listOf("podcast:HOT"), bigOnlineShelves(ui, modules).map { it.key })
        assertTrue(bigOnlineShelves(ui, modules, podcastEnabled = false).isEmpty())
    }
}
