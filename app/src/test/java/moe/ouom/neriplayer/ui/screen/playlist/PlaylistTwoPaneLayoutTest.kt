package moe.ouom.neriplayer.ui.screen.playlist

import android.content.res.Configuration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaylistTwoPaneLayoutTest {

    @Test
    fun `only landscape tablets split the playlist into two panes`() {
        assertTrue(isPlaylistTwoPaneWindow(widthDp = 1280, heightDp = 800))
        assertTrue(isPlaylistTwoPaneWindow(widthDp = 840, heightDp = 600))
        assertFalse(isPlaylistTwoPaneWindow(widthDp = 800, heightDp = 1280))
        // 横屏手机同样左右分栏, 比 411dp 高的单列能多露出歌曲
        assertTrue(isPlaylistTwoPaneWindow(widthDp = 891, heightDp = 411))
        assertFalse(isPlaylistTwoPaneWindow(widthDp = 411, heightDp = 891))
        assertFalse(isPlaylistTwoPaneWindow(widthDp = 839, heightDp = 600))
    }

    @Test
    fun `the navigation rail is left out of the playlist width`() {
        assertEquals(1280 - 96, playlistPageWidthDp(window(smallest = 800, width = 1280, height = 800)))
        // 展开的折叠屏横放时扣掉侧栏只剩 745dp，拆两栏会把歌曲列表挤到比手机还窄
        val foldable = window(smallest = 701, width = 841, height = 701)
        assertFalse(isPlaylistTwoPaneWindow(playlistPageWidthDp(foldable), foldable.screenHeightDp))
        // 手机横屏没有侧栏
        assertEquals(891, playlistPageWidthDp(window(smallest = 411, width = 891, height = 411)))
    }

    private fun window(smallest: Int, width: Int, height: Int) = Configuration().apply {
        smallestScreenWidthDp = smallest
        screenWidthDp = width
        screenHeightDp = height
        uiMode = Configuration.UI_MODE_TYPE_NORMAL
    }
}
