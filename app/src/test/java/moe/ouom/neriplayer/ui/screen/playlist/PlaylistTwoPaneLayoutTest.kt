package moe.ouom.neriplayer.ui.screen.playlist

import android.content.res.Configuration
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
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
        assertEquals(DpSize((1280 - 96).dp, 800.dp), playlistPageSize(window(smallest = 800, width = 1280, height = 800), SYSTEM_DENSITY))
        // 展开的折叠屏横放时扣掉侧栏只剩 745dp，拆两栏会把歌曲列表挤到比手机还窄
        val foldable = window(smallest = 701, width = 841, height = 701)
        assertFalse(splits(foldable))
        // 手机横屏没有侧栏
        assertEquals(DpSize(891.dp, 411.dp), playlistPageSize(window(smallest = 411, width = 891, height = 411), SYSTEM_DENSITY))
    }

    @Test
    fun `a larger interface scale leaves less room for two panes`() {
        val tablet = window(smallest = 640, width = 1000, height = 640)
        assertTrue(splits(tablet))
        // 放大到 1.2 倍后窗口只相当于 833dp 宽，再扣掉侧栏放不下两栏
        assertFalse(splits(tablet, uiScale = 1.2f))
        assertEquals(DpSize(1250.dp - 96.dp, 800.dp), playlistPageSize(tablet, SYSTEM_DENSITY * 0.8f))
    }

    private fun splits(window: Configuration, uiScale: Float = 1f): Boolean =
        isPlaylistTwoPaneWindow(playlistPageSize(window, SYSTEM_DENSITY * uiScale))

    private fun window(smallest: Int, width: Int, height: Int) = Configuration().apply {
        smallestScreenWidthDp = smallest
        screenWidthDp = width
        screenHeightDp = height
        uiMode = Configuration.UI_MODE_TYPE_NORMAL
        densityDpi = 320
    }

    private companion object {
        const val SYSTEM_DENSITY = 2f
    }
}
