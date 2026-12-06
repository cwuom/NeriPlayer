package moe.ouom.neriplayer.ui.screen.tab.home

import android.app.Application
import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import coil.Coil
import coil.ImageLoader
import coil.intercept.Interceptor
import coil.request.ErrorResult
import coil.request.ImageResult
import coil.size.Dimension
import java.util.concurrent.ConcurrentHashMap
import moe.ouom.neriplayer.data.model.stats.UsageEntry
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicHomeItem
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicHomeShelf
import moe.ouom.neriplayer.ui.viewmodel.tab.PlaylistSummary
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class HomeShelfCardSizingTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    @Config(qualifiers = "w411dp-h914dp-420dpi")
    fun continueCardsMatchRadarCardsOnADefaultDisplaySizePhone() {
        assertShelvesShareCardWidth(expectedWidthDp = 148f, expectedDensity = 2.625f)
    }

    @Test
    @Config(qualifiers = "w308dp-h685dp-560dpi")
    fun continueCardsGrowWithRadarCardsWhenTheDisplaySizeIsEnlarged() {
        // 旧的槽位算法在这里只有约 116dp，比默认显示大小下的雷达卡还小
        assertShelvesShareCardWidth(expectedWidthDp = 148f, expectedDensity = 3.5f)
    }

    @Test
    @Config(qualifiers = "w690dp-h900dp-420dpi")
    fun foldableInnerScreenKeepsPhoneShelfCardsNextToThePhoneGrid() {
        assertShelvesShareCardWidth(expectedWidthDp = 148f, expectedDensity = 2.625f)
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-land-xhdpi")
    fun tabletWindowsUseTabletShelfCardsInBothSections() {
        assertShelvesShareCardWidth(expectedWidthDp = 172f, expectedDensity = 2f)
    }

    @Test
    @Config(qualifiers = "w411dp-h914dp-420dpi")
    fun continueRowScrollsFreelyAndKeepsItsHoistedPositionAfterLeavingComposition() {
        val listState = LazyListState()
        var visible by mutableStateOf(true)
        composeRule.setContent {
            MaterialTheme {
                if (visible) {
                    ContinueSection(
                        items = (1..HomeContinueEntryLimit).map { continueEntry("Continue $it") },
                        localPlaylistLookup = emptyMap(),
                        localFilesCoverCandidates = emptyList(),
                        onClick = {},
                        listState = listState,
                        offlineMode = true
                    )
                }
            }
        }

        composeRule.onNode(hasScrollToIndexAction()).performScrollToIndex(5)
        composeRule.runOnIdle {
            assertEquals("横向列表要能停在任意一张卡片上，而不是按整页对齐", 5, listState.firstVisibleItemIndex)
            visible = false
        }
        composeRule.runOnIdle { visible = true }
        composeRule.onNodeWithText("Continue 6").assertIsDisplayed()
        composeRule.runOnIdle {
            assertEquals("滚动位置由宿主持有，重新进入首页后不能回到开头", 5, listState.firstVisibleItemIndex)
        }
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp-560dpi")
    fun homeCoversRequestTheirLaidOutPixelSizeOnAQhdPhone() {
        val recorder = RequestSizeRecorder()
        val savedLoader = Coil.imageLoader(context)
        val loader = ImageLoader.Builder(context)
            .components { add(recorder) }
            .memoryCache(null)
            .diskCache(null)
            .build()
        val youTubeEntry = buildInternationalHomeShelves(
            listOf(
                YouTubeMusicHomeShelf(
                    "Albums",
                    listOf(YouTubeMusicHomeItem("YouTube album", "", YouTubeCover, browseId = "MPREalbum"))
                )
            )
        ).single().entries.single()
        try {
            Coil.setImageLoader(loader)
            composeRule.setContent {
                MaterialTheme {
                    Column {
                        ContinueSection(
                            items = listOf(continueEntry("Continue A", ContinueCover)),
                            localPlaylistLookup = emptyMap(),
                            localFilesCoverCandidates = emptyList(),
                            onClick = {},
                            listState = rememberLazyListState(),
                            offlineMode = true
                        )
                        RadarPlaylistStrip(
                            playlists = listOf(playlist("Radar A", RadarCover)),
                            favoriteKeys = emptySet(),
                            listState = rememberLazyListState(),
                            onClick = {},
                            onShowSnackbar = {},
                            offlineMode = true
                        )
                        // 411dp 手机上推荐歌单网格是两列 176.5dp
                        Box(Modifier.width(176.5.dp)) {
                            PlaylistCard(
                                playlist = playlist("Grid A", GridCover),
                                isFavorite = false,
                                onClick = {},
                                offlineMode = true
                            )
                        }
                        InternationalHomeArtworkCard(
                            entry = youTubeEntry,
                            modifier = Modifier.width(150.dp),
                            isFavorite = false,
                            onClick = {},
                            downloadPresenceVersion = 0,
                            onFavoriteToggle = { _, _ -> },
                            onShowSnackbar = {},
                            offlineMode = true
                        )
                    }
                }
            }

            val covers = listOf(ContinueCover, RadarCover, GridCover, YouTubeCover)
            composeRule.waitUntil(timeoutMillis = 5_000) { recorder.widths.keys.containsAll(covers) }
            // 3.5x 下 148dp 是 518px、176.5dp 是 618px、150dp 是 525px，旧实现全部固定请求 384px
            assertEquals(518, recorder.widths[ContinueCover])
            assertEquals(518, recorder.widths[RadarCover])
            assertEquals(618, recorder.widths[GridCover])
            assertEquals(525, recorder.widths[YouTubeCover])
        } finally {
            Coil.setImageLoader(savedLoader)
            loader.shutdown()
        }
    }

    private fun assertShelvesShareCardWidth(expectedWidthDp: Float, expectedDensity: Float) {
        var density = 0f
        composeRule.setContent {
            val localDensity = LocalDensity.current
            SideEffect { density = localDensity.density }
            MaterialTheme {
                Column {
                    ContinueSection(
                        items = listOf(continueEntry("Continue A"), continueEntry("Continue B")),
                        localPlaylistLookup = emptyMap(),
                        localFilesCoverCandidates = emptyList(),
                        onClick = {},
                        listState = rememberLazyListState(),
                        offlineMode = true
                    )
                    RadarPlaylistStrip(
                        playlists = listOf(playlist("Radar A", ""), playlist("Radar B", "")),
                        favoriteKeys = emptySet(),
                        listState = rememberLazyListState(),
                        onClick = {},
                        onShowSnackbar = {},
                        offlineMode = true
                    )
                }
            }
        }

        composeRule.runOnIdle { assertEquals("夹具必须使用指定的像素密度", expectedDensity, density, 0.001f) }
        val continueCard = cardBounds("Continue A")
        val radarCard = cardBounds("Radar A")
        assertEquals("继续播放和雷达歌单必须是同一张卡宽", radarCard.width, continueCard.width, 0.5f)
        assertEquals("卡宽要随像素密度等比变化", expectedWidthDp * density, continueCard.width, 1f)
        assertEquals("两个分区的卡片间距一致", radarCard.left, continueCard.left, 0.5f)
        assertEquals(cardBounds("Radar B").left, cardBounds("Continue B").left, 0.5f)
    }

    private fun cardBounds(text: String): Rect = composeRule.onNodeWithText(text)
        .assertHasClickAction()
        .fetchSemanticsNode()
        .boundsInRoot

    private fun continueEntry(name: String, cover: String? = null) = UsageEntry(
        id = name.hashCode().toLong(),
        name = name,
        picUrl = cover,
        trackCount = 3,
        source = "netease",
        lastOpened = 1L,
        openCount = 1
    )

    private fun playlist(name: String, cover: String) = PlaylistSummary(
        id = name.hashCode().toLong(),
        name = name,
        picUrl = cover,
        playCount = 0L,
        trackCount = 1
    )

    /** 只记录 Coil 解析出的请求尺寸，不走网络 */
    private class RequestSizeRecorder : Interceptor {
        val widths = ConcurrentHashMap<String, Int>()

        override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
            val width = (chain.size.width as? Dimension.Pixels)?.px ?: -1
            widths[chain.request.data.toString()] = width
            return ErrorResult(null, chain.request, IllegalStateException("recorded"))
        }
    }

    private companion object {
        const val ContinueCover = "https://covers.test/continue.jpg"
        const val RadarCover = "https://covers.test/radar.jpg"
        const val GridCover = "https://covers.test/grid.jpg"
        const val YouTubeCover = "https://covers.test/youtube.jpg"
    }
}
