package moe.ouom.neriplayer.ui.screen.tab.explore

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import moe.ouom.neriplayer.ui.viewmodel.tab.SearchSource
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class ExploreListStatesTest {
    private val playlists = LazyGridState()
    private val youtube = LazyGridState()
    private val server = LazyListState()
    private val podcasts = LazyListState()
    private val results = LazyListState()

    private fun lists(mod: LazyListState? = null) = ExploreListStates(playlists, youtube, server, podcasts, results, mod)

    @Test
    fun `the header follows the podcasts while browsing and the results while searching`() {
        assertSame(podcasts, lists().shown(SearchSource.NETEASE_PODCAST, ""))
        assertSame("spaces search for nothing", podcasts, lists().shown(SearchSource.NETEASE_PODCAST, "  "))
        assertSame(results, lists().shown(SearchSource.NETEASE_PODCAST, "night"))
    }

    @Test
    fun `other sources keep their own lists`() {
        assertSame(playlists, lists().shown(SearchSource.NETEASE, ""))
        assertSame(youtube, lists().shown(SearchSource.YOUTUBE_MUSIC, ""))
        assertSame(results, lists().shown(SearchSource.NETEASE, "night"))
        assertSame(server, lists().shown(SearchSource.MUSIC_SERVER, "night"))
        assertNull(lists().shown(SearchSource.BILIBILI, ""))
        val mod = LazyListState()
        assertSame(mod, lists(mod).shown(SearchSource.Mod("test.a"), "night"))
    }
}
