package moe.ouom.neriplayer.ui.bigscreen.search

import moe.ouom.neriplayer.ui.viewmodel.tab.YouTubeExploreSearchType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BigSearchKindsTest {
    @Test
    fun `hiding music videos hides their search as well`() {
        assertTrue(YouTubeExploreSearchType.VIDEO in bigYouTubeKinds(hideVideos = false))
        assertEquals(bigYouTubeKinds(hideVideos = false) - YouTubeExploreSearchType.VIDEO, bigYouTubeKinds(hideVideos = true))
    }

    @Test
    fun `creators have no page on the television`() =
        assertFalse(listOf(true, false).any { YouTubeExploreSearchType.CREATOR in bigYouTubeKinds(it) })
}
