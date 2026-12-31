package moe.ouom.neriplayer.ui.screen.tab

import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.ui.screen.tab.explore.exploreSearchResultsBottomPadding
import moe.ouom.neriplayer.ui.screen.tab.explore.exploreSearchScrollContextKey
import moe.ouom.neriplayer.ui.screen.tab.explore.exploreSearchSourceFallback
import moe.ouom.neriplayer.ui.screen.tab.explore.exploreSearchSourceDisplayOrder
import moe.ouom.neriplayer.ui.screen.tab.explore.shouldClearExploreSearchQuery
import moe.ouom.neriplayer.ui.screen.tab.explore.shouldRenderExploreSearchResults
import moe.ouom.neriplayer.ui.screen.tab.explore.shouldResetExploreSearchScroll
import moe.ouom.neriplayer.ui.viewmodel.tab.BilibiliExploreSearchType
import moe.ouom.neriplayer.ui.viewmodel.tab.NeteaseExploreSearchType
import moe.ouom.neriplayer.ui.viewmodel.tab.SearchSource
import moe.ouom.neriplayer.ui.viewmodel.tab.YouTubeExploreSearchType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExploreScreenYouTubeGateTest {

    @Test
    fun `search sources exclude YouTube when disabled`() {
        val sources = exploreSearchSourceDisplayOrder(
            isInternational = true,
            youtubeEnabled = false
        )

        assertFalse(sources.contains(SearchSource.YOUTUBE_MUSIC))
        assertEquals(
            listOf(
                SearchSource.NETEASE,
                SearchSource.BILIBILI,
                SearchSource.NETEASE_PODCAST,
                SearchSource.LINK_RECOGNITION
            ),
            sources
        )
    }

    @Test
    fun `international search keeps YouTube first when enabled`() {
        val sources = exploreSearchSourceDisplayOrder(
            isInternational = true,
            youtubeEnabled = true
        )

        assertEquals(SearchSource.YOUTUBE_MUSIC, sources.first())
        assertEquals(SearchSource.LINK_RECOGNITION, sources.last())
    }

    @Test
    fun `search sources include music server before link recognition only when enabled`() {
        val domestic = exploreSearchSourceDisplayOrder(
            isInternational = false,
            youtubeEnabled = false,
            musicServerEnabled = true
        )
        assertEquals(
            listOf(
                SearchSource.NETEASE,
                SearchSource.BILIBILI,
                SearchSource.NETEASE_PODCAST,
                SearchSource.MUSIC_SERVER,
                SearchSource.LINK_RECOGNITION
            ),
            domestic
        )

        val international = exploreSearchSourceDisplayOrder(
            isInternational = true,
            youtubeEnabled = true,
            musicServerEnabled = true
        )
        assertEquals(
            listOf(
                SearchSource.YOUTUBE_MUSIC,
                SearchSource.MUSIC_SERVER,
                SearchSource.NETEASE,
                SearchSource.BILIBILI,
                SearchSource.NETEASE_PODCAST,
                SearchSource.LINK_RECOGNITION
            ),
            international
        )
    }

    @Test
    fun `entering or leaving link recognition clears incompatible query`() {
        assertTrue(
            shouldClearExploreSearchQuery(
                previous = SearchSource.NETEASE,
                current = SearchSource.LINK_RECOGNITION
            )
        )
        assertTrue(
            shouldClearExploreSearchQuery(
                previous = SearchSource.LINK_RECOGNITION,
                current = SearchSource.BILIBILI
            )
        )
        assertFalse(
            shouldClearExploreSearchQuery(
                previous = SearchSource.NETEASE,
                current = SearchSource.BILIBILI
            )
        )
    }

    @Test
    fun `same search context does not reset result scroll`() {
        val contextKey = exploreSearchScrollContextKey(
            keyword = "  hanezeve  ",
            source = SearchSource.NETEASE,
            neteaseSearchType = NeteaseExploreSearchType.PLAYLIST
        )

        assertEquals(
            "netease|PLAYLIST|hanezeve",
            contextKey
        )
        assertFalse(shouldResetExploreSearchScroll(contextKey, contextKey))
    }

    @Test
    fun `changed search context resets result scroll`() {
        val previousContextKey = exploreSearchScrollContextKey(
            keyword = "hanezeve",
            source = SearchSource.NETEASE,
            neteaseSearchType = NeteaseExploreSearchType.PLAYLIST
        )
        val changedTypeKey = exploreSearchScrollContextKey(
            keyword = "hanezeve",
            source = SearchSource.NETEASE,
            neteaseSearchType = NeteaseExploreSearchType.ARTIST
        )
        val changedSourceKey = exploreSearchScrollContextKey(
            keyword = "hanezeve",
            source = SearchSource.BILIBILI,
            neteaseSearchType = NeteaseExploreSearchType.PLAYLIST
        )

        assertTrue(shouldResetExploreSearchScroll(previousContextKey, changedTypeKey))
        assertTrue(shouldResetExploreSearchScroll(previousContextKey, changedSourceKey))
        assertFalse(shouldResetExploreSearchScroll(previousContextKey, null))
    }

    @Test
    fun `youtube search type contributes to scroll context`() {
        val songs = exploreSearchScrollContextKey(
            keyword = "demo",
            source = SearchSource.YOUTUBE_MUSIC,
            neteaseSearchType = NeteaseExploreSearchType.SONG,
            youtubeSearchType = YouTubeExploreSearchType.SONG
        )
        val creators = exploreSearchScrollContextKey(
            keyword = "demo",
            source = SearchSource.YOUTUBE_MUSIC,
            neteaseSearchType = NeteaseExploreSearchType.SONG,
            youtubeSearchType = YouTubeExploreSearchType.CREATOR
        )

        assertEquals("youtube_music|SONG|demo", songs)
        assertEquals("youtube_music|CREATOR|demo", creators)
        assertTrue(shouldResetExploreSearchScroll(songs, creators))
    }

    @Test
    fun `switching Bilibili category resets the result list for the same keyword`() {
        val contexts = BilibiliExploreSearchType.entries.map { type ->
            exploreSearchScrollContextKey(
                keyword = "demo",
                source = SearchSource.BILIBILI,
                neteaseSearchType = NeteaseExploreSearchType.SONG,
                bilibiliSearchType = type
            )
        }

        assertEquals(listOf("bilibili|SONG|demo", "bilibili|VIDEO|demo", "bilibili|CREATOR|demo"), contexts)
        assertTrue(contexts.zipWithNext().all { (from, to) -> shouldResetExploreSearchScroll(from, to) })
    }

    @Test
    fun `only the active pager page owns the search list`() {
        assertTrue(shouldRenderExploreSearchResults(page = 1, currentPage = 1))
        assertFalse(shouldRenderExploreSearchResults(page = 0, currentPage = 1))
        assertFalse(shouldRenderExploreSearchResults(page = 2, currentPage = 1))
    }

    @Test
    fun `search results reserve the visible mini player height`() {
        assertEquals(16.dp, exploreSearchResultsBottomPadding(0.dp))
        assertEquals(80.dp, exploreSearchResultsBottomPadding(64.dp))
    }

    @Test
    fun `removing every server falls back only after the browse default is known`() {
        val withServer = exploreSearchSourceDisplayOrder(isInternational = true, youtubeEnabled = true, musicServerEnabled = true)
        val loadingOrder = exploreSearchSourceDisplayOrder(isInternational = false, youtubeEnabled = true)
        val international = exploreSearchSourceDisplayOrder(isInternational = true, youtubeEnabled = true)

        assertNull(exploreSearchSourceFallback(SearchSource.MUSIC_SERVER, withServer, browseReady = true))
        // 设置未读出时是国内顺序，此时回退会把国际化用户带到网易云
        assertNull(exploreSearchSourceFallback(SearchSource.MUSIC_SERVER, loadingOrder, browseReady = false))
        assertEquals(
            SearchSource.YOUTUBE_MUSIC,
            exploreSearchSourceFallback(SearchSource.MUSIC_SERVER, international, browseReady = true)
        )
        assertNull(exploreSearchSourceFallback(SearchSource.BILIBILI, international, browseReady = true))
    }
}
