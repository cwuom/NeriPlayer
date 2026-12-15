package moe.ouom.neriplayer.ui.screen.tab.library

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
class LibraryLocalArtistColumnsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val application = ApplicationProvider.getApplicationContext<Application>()

    @Before
    fun initializeContainer() {
        if (!AppContainer.isInitialized()) AppContainer.initialize(application)
    }

    @Test
    fun `column count follows the list width`() {
        // 手机上列表宽等于窗口宽，结果与旧的按窗口计算一致
        assertEquals(3, resolveLocalArtistColumnCount(411.dp))
        assertEquals(2, resolveLocalArtistColumnCount(344.dp))
        // 1280dp 平板窗口扣掉导航栏和页边距后列表只剩 1112dp，旧算法会排 9 列
        assertEquals(8, resolveLocalArtistColumnCount(1112.dp))
        assertEquals(1, resolveLocalArtistColumnCount(60.dp))
        assertEquals(1, resolveLocalArtistColumnCount(Dp.Infinity))
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-land")
    fun `tablet artist cards are sized from the list width instead of the window`() {
        val artists = listOf("Alpha", "Beta", "Gamma")
        val library = LocalPlaylist(
            id = 1L,
            name = "Library",
            songs = artists.mapIndexed { index, artist -> song(index + 1L, artist) }.toMutableList()
        )
        composeRule.setContent {
            MaterialTheme {
                Box(Modifier.width(1112.dp)) {
                    LocalPlaylistList(
                        playlists = listOf(library),
                        listState = rememberLazyListState(),
                        onCreate = {},
                        onClick = {},
                        onArtistClick = {},
                        offlineMode = true
                    )
                }
            }
        }
        composeRule.onNodeWithText(application.getString(CoreCommonR.string.library_favorite_tab_artists))
            .performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            artists.all { composeRule.onAllNodes(hasText(it)).fetchSemanticsNodes().isNotEmpty() }
        }

        artists.forEach { artist ->
            val card = composeRule.onNodeWithText(artist).getUnclippedBoundsInRoot()
            // 按 1280dp 窗口算会排 9 列，每张只有约 113dp
            assertTrue("$artist card width ${card.width}", card.width >= 120.dp)
        }
    }

    private fun song(id: Long, artist: String) = SongItem(
        id = id,
        name = "Track $id",
        artist = artist,
        album = "",
        albumId = 0L,
        durationMs = 0L,
        coverUrl = null
    )
}
