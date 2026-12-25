package moe.ouom.neriplayer.ui.tv.search

import moe.ouom.neriplayer.ui.viewmodel.tab.YouTubeExploreSearchType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TvSearchKindsTest {
    @Test
    fun `hiding music videos hides their search as well`() {
        assertTrue(YouTubeExploreSearchType.VIDEO in tvYouTubeKinds(hideVideos = false))
        assertEquals(tvYouTubeKinds(hideVideos = false) - YouTubeExploreSearchType.VIDEO, tvYouTubeKinds(hideVideos = true))
    }

    @Test
    fun `creators have no page on the television`() =
        assertFalse(listOf(true, false).any { YouTubeExploreSearchType.CREATOR in tvYouTubeKinds(it) })
}
