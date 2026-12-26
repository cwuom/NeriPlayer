package moe.ouom.neriplayer.ui.bigscreen.home

import moe.ouom.neriplayer.ui.i18n.UiText
import moe.ouom.neriplayer.ui.viewmodel.podcast.HomePodcastSectionState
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
    private fun home(loading: Boolean = false, error: UiText? = null) = HomeUiState(
        homeSourceReady = true,
        podcastSections = listOf(HomePodcastSectionState(HomePodcastSource.HOT, HomeSectionState(loading = loading, error = error)))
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
}
