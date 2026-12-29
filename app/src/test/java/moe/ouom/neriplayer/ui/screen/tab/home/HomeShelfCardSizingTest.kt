package moe.ouom.neriplayer.ui.screen.tab.home

import android.app.Application
import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.Density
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
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.stats.UsageEntry
import moe.ouom.neriplayer.data.playlist.usage.PlaylistUsageRepository
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicHomeItem
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicHomeShelf
import moe.ouom.neriplayer.ui.theme.CleanDesignTokens
import moe.ouom.neriplayer.ui.theme.LocalNeriDesign
import moe.ouom.neriplayer.ui.theme.MaterialDesignTokens
import moe.ouom.neriplayer.ui.theme.NeriDesignTokens
import moe.ouom.neriplayer.ui.viewmodel.tab.PlaylistSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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
    @Config(qualifiers = "w382dp-h834dp-532dpi")
    fun cleanContinueFitsFourShortcutsAndRestoresTheScrolledColumn() {
        val entries = (1..HomeContinueEntryLimit).map { continueEntry("Recent $it") }
        val selected = mutableListOf<UsageEntry>()
        val state = LazyListState()
        var visible by mutableStateOf(true)
        composeRule.setContent {
            if (visible) {
                CompositionLocalProvider(LocalNeriDesign provides CleanDesignTokens) {
                    Box(Modifier.width(334.dp)) {
                        ContinueSection(entries, emptyMap(), emptyList(), selected::add, state, true)
                    }
                }
            }
        }

        val first = cardBounds("Recent 1")
        val second = cardBounds("Recent 2")
        val third = cardBounds("Recent 3")
        val fourth = cardBounds("Recent 4")
        assertEquals(first.left, second.left, 0.5f)
        assertEquals(first.top, third.top, 0.5f)
        assertTrue(first.bottom < second.top && first.right < third.left)
        assertEquals(first.width, fourth.width, 1f)
        assertEquals(334f * 3.325f, fourth.right - first.left, 2f)
        assertTrue(fourth.bottom - first.top <= 140f * 3.325f)
        composeRule.onNodeWithText("Recent 4").performClick()
        composeRule.runOnIdle { assertEquals(listOf(entries[3]), selected) }
        composeRule.onNode(hasScrollToIndexAction()).performScrollToIndex(4)
        composeRule.runOnIdle { visible = false }
        composeRule.runOnIdle { visible = true }
        composeRule.onNodeWithText("Recent 12").assertIsDisplayed().performClick()
        composeRule.runOnIdle { assertEquals(entries.last(), selected.last()) }
    }

    @Test
    @Config(qualifiers = "w382dp-h834dp-532dpi")
    fun cleanContinueSnapsAtMostOneColumnPerGesture() = assertColumnGestures(clean = true)

    @Test
    @Config(qualifiers = "w382dp-h834dp-532dpi")
    fun materialContinueSnapsAtMostOneColumnPerGesture() = assertColumnGestures(clean = false)

    @Test
    @Config(qualifiers = "w382dp-h834dp-mdpi")
    fun releasingImmediatelyAfterOneLargeMoveStillStopsAtTheNextColumn() {
        val entries = (1..HomeContinueEntryLimit).map { continueEntry("Recent $it") }
        val state = LazyListState()
        composeRule.setContent {
            Box(Modifier.width(334.dp)) {
                ContinueSection(entries, emptyMap(), emptyList(), {}, state, true)
            }
        }
        val shelf = composeRule.onNode(hasScrollToIndexAction())
        fun flick(forward: Boolean, expectedColumn: Int) {
            shelf.performTouchInput {
                val left = Offset(16f, centerY)
                val right = Offset(width - 16f, centerY)
                down(if (forward) right else left)
                moveTo(if (forward) left else right, delayMillis = 1)
                up()
            }
            composeRule.waitForIdle()
            assertEquals(expectedColumn, state.firstVisibleItemIndex)
            assertEquals(0, state.firstVisibleItemScrollOffset)
        }
        flick(forward = true, expectedColumn = 1)
        flick(forward = true, expectedColumn = 2)
        flick(forward = false, expectedColumn = 1)
    }

    @Test
    @Config(qualifiers = "w382dp-h834dp-mdpi")
    fun repeatedAccessibilityScrollsCanReachBothEndsOfContinueShelf() {
        val entries = (1..HomeContinueEntryLimit).map { continueEntry("Recent $it") }
        val state = LazyListState()
        composeRule.setContent {
            Box(Modifier.width(334.dp)) {
                ContinueSection(entries, emptyMap(), emptyList(), {}, state, true)
            }
        }
        val shelf = composeRule.onNode(hasScrollToIndexAction())
        val stride = cardBounds("Recent 3").left - cardBounds("Recent 1").left
        fun scrollByColumn(direction: Int, expectedColumn: Int) {
            shelf.performSemanticsAction(SemanticsActions.ScrollBy) { it(direction * stride, 0f) }
            composeRule.waitForIdle()
            assertEquals(expectedColumn, state.firstVisibleItemIndex)
        }

        shelf.performTouchInput {
            down(center)
            moveTo(center - Offset(48f, 0f))
            cancel()
        }
        composeRule.waitForIdle()
        assertEquals(0, state.firstVisibleItemIndex)
        assertEquals(0, state.firstVisibleItemScrollOffset)
        for (column in 1..4) scrollByColumn(1, column)
        composeRule.onNodeWithText("Recent 12").assertIsDisplayed()
        shelf.performTouchInput {
            swipe(Offset(16f, centerY), Offset(width - 16f, centerY), durationMillis = 100)
        }
        composeRule.waitForIdle()
        assertEquals(3, state.firstVisibleItemIndex)
        for (column in 2 downTo 0) scrollByColumn(-1, column)
        composeRule.onNodeWithText("Recent 1").assertIsDisplayed()
    }

    private fun assertColumnGestures(clean: Boolean) {
        val tokens = if (clean) CleanDesignTokens else MaterialDesignTokens
        val entries = (1..HomeContinueEntryLimit).map { continueEntry("Recent $it") }
        val state = LazyListState()
        composeRule.setContent {
            CompositionLocalProvider(LocalNeriDesign provides tokens) {
                Box(Modifier.width(334.44.dp)) {
                    ContinueSection(entries, emptyMap(), emptyList(), {}, state, true)
                }
            }
        }
        val shelf = composeRule.onNode(hasScrollToIndexAction())
        val viewport = shelf.fetchSemanticsNode().boundsInRoot
        fun drag(distance: Float, duration: Long = 100L) {
            shelf.performTouchInput {
                val start = Offset(centerX + distance / 2, centerY)
                swipe(start, start - Offset(distance, 0f), durationMillis = duration)
            }
            composeRule.waitForIdle()
        }
        drag(180f)
        assertEquals(0, state.firstVisibleItemIndex)
        assertEquals(0, state.firstVisibleItemScrollOffset)
        drag(950f)
        val third = cardBounds("Recent 3")
        val fifth = cardBounds("Recent 5")
        assertEquals(viewport.left, third.left, 1f)
        assertEquals(viewport.right, fifth.right, 1f)
        drag(-160f)
        assertEquals(viewport.left, cardBounds("Recent 3").left, 1f)
        drag(500f, duration = 600L)
        assertEquals(viewport.left, cardBounds("Recent 5").left, 1f)
        drag(950f)
        drag(950f)
        assertEquals(viewport.right, cardBounds("Recent 12").right, 1f)
        repeat(4) { drag(-950f) }
        assertEquals(viewport.left, cardBounds("Recent 1").left, 1f)
        assertEquals(viewport.right, cardBounds("Recent 3").right, 1f)
    }

    @Test
    @Config(qualifiers = "w382dp-h834dp-mdpi")
    fun continueTabsDefaultToMusicAndSwitchToPodcasts() = switchBetweenTabs(CleanDesignTokens)

    @Test
    fun materialPillsSwitchTheSameWay() = switchBetweenTabs(MaterialDesignTokens)

    private fun switchBetweenTabs(design: NeriDesignTokens) {
        showContinueTabs(design = design) { listOf(podcastEntry("Podcast Recent"), continueEntry("Music Recent")) }

        composeRule.onNodeWithText("Music Recent").assertIsDisplayed()
        composeRule.onNodeWithText("Podcast Recent").assertDoesNotExist()
        composeRule.onNodeWithText(podcastTab).performClick()
        composeRule.onNodeWithText("Podcast Recent").assertIsDisplayed()
        composeRule.onNodeWithText("Music Recent").assertDoesNotExist()
        composeRule.onNodeWithText(musicTab).performClick()
        composeRule.onNodeWithText("Music Recent").assertIsDisplayed()
    }

    @Test
    fun oneKindAloneIsListedWithoutTabs() {
        var entries by mutableStateOf(listOf(podcastEntry("Podcast Recent")))
        showContinueTabs { entries }
        composeRule.onNodeWithText("Podcast Recent").assertIsDisplayed()
        composeRule.onNodeWithText(podcastTab).assertDoesNotExist()

        composeRule.runOnIdle { entries = listOf(continueEntry("Music Recent")) }
        composeRule.onNodeWithText("Music Recent").assertIsDisplayed()
        composeRule.onNodeWithText(musicTab).assertDoesNotExist()
    }

    @Test
    fun comingBackHomeKeepsTheTabAndThePlaceOfBothLists() {
        val shelf = HomeContinueShelfState()
        val entries = List(10) { podcastEntry("Podcast $it") } + List(10) { continueEntry("Music $it") }
        var home by mutableStateOf(true)
        showContinueTabs(shelf) { entries.takeIf { home }.orEmpty() }
        composeRule.onNode(hasScrollToIndexAction()).performScrollToIndex(2)
        composeRule.onNodeWithText(podcastTab).performClick()
        composeRule.onNode(hasScrollToIndexAction()).performScrollToIndex(3)
        val places = { HomeContinueTab.entries.map { shelf.listState(it).firstVisibleItemIndex } }
        val before = composeRule.runOnIdle { places() }
        assertTrue("both lists were moved: $before", before.all { it > 0 })

        composeRule.runOnIdle { home = false }
        composeRule.onNodeWithText(podcastTab).assertDoesNotExist()
        composeRule.runOnIdle { home = true }
        composeRule.onNodeWithText("Podcast 0").assertDoesNotExist()
        composeRule.runOnIdle { assertEquals(before, places()) }
        composeRule.onNodeWithText(musicTab).performClick()
        composeRule.onNodeWithText("Music 0").assertDoesNotExist()
    }

    @Test
    fun theTabThatIsGoneGivesWayToTheOtherOne() {
        val music = HomeContinueTabEntries(listOf(continueEntry("A")))
        assertEquals(HomeContinueTab.MUSIC, music.shown(HomeContinueTab.PODCAST))
        val podcasts = HomeContinueTabEntries(listOf(podcastEntry("B")))
        assertEquals(HomeContinueTab.PODCAST, podcasts.shown(HomeContinueTab.MUSIC))
        assertEquals(HomeContinueTab.PODCAST, podcasts.shown(HomeContinueTab.PODCAST))
        assertEquals("nothing to choose from", HomeContinueTab.PODCAST, HomeContinueTabEntries(emptyList()).shown(HomeContinueTab.PODCAST))
        assertTrue(podcasts[HomeContinueTab.MUSIC].isEmpty())
    }

    private val musicTab get() = context.getString(CoreCommonR.string.home_continue_tab_music)
    private val podcastTab get() = context.getString(CoreCommonR.string.home_continue_tab_podcast)

    private fun podcastEntry(name: String) =
        continueEntry(name).copy(source = PlaylistUsageRepository.SOURCE_NETEASE_PODCAST, trackCount = 5)

    private fun showContinueTabs(
        shelf: HomeContinueShelfState = HomeContinueShelfState(), design: NeriDesignTokens = CleanDesignTokens, entries: () -> List<UsageEntry>
    ) =
        composeRule.setContent {
            CompositionLocalProvider(LocalNeriDesign provides design) {
                val shown = entries()
                if (shown.isNotEmpty()) ContinueTabbedSection(shown, emptyMap(), emptyList(), {}, shelf, offlineMode = true)
            }
        }

    @Test
    @Config(qualifiers = "w382dp-h834dp-mdpi")
    fun cleanContinueKeepsTheRemoveMenuBoundToThePressedEntry() {
        val original = continueEntry("A")
        val replacement = continueEntry("B")
        var entry by mutableStateOf(original)
        composeRule.setContent {
            CompositionLocalProvider(LocalNeriDesign provides CleanDesignTokens) {
                ContinueSection(listOf(entry), emptyMap(), emptyList(), {}, rememberLazyListState(), true)
            }
        }
        val remove = context.getString(CoreCommonR.string.continue_playing_remove)
        composeRule.onNodeWithText("A").performSemanticsAction(SemanticsActions.OnLongClick)
        composeRule.onNodeWithText(remove).assertIsDisplayed().assertHasClickAction()
        composeRule.runOnIdle { entry = replacement }
        composeRule.onNodeWithText("B").assertIsDisplayed()
        composeRule.onNodeWithText(remove).assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "w320dp-h720dp-mdpi")
    fun cleanContinueUsesFullWidthOnANarrowPhoneWithLargeText() {
        val entries = listOf(continueEntry("A long playlist name"), continueEntry("B"))
        composeRule.setContent {
            CompositionLocalProvider(
                LocalNeriDesign provides CleanDesignTokens,
                LocalDensity provides Density(1f, fontScale = 1.6f)
            ) {
                Box(Modifier.width(272.dp)) {
                    ContinueSection(entries, emptyMap(), emptyList(), {}, rememberLazyListState(), true)
                }
            }
        }
        val first = cardBounds(entries.first().name)
        val second = cardBounds(entries.last().name)
        assertEquals(272f, first.width, 0.5f)
        assertTrue(first.bottom < second.top)
    }

    @Test
    @Config(qualifiers = "w411dp-h914dp-420dpi")
    fun materialContinueUsesTwoColumnsOnADefaultDisplaySizePhone() {
        assertShelfGeometry(411, 2, 148f, 2.625f)
    }

    @Test
    @Config(qualifiers = "w308dp-h685dp-560dpi")
    fun materialContinueKeepsItsGutterWhenTheDisplaySizeIsEnlarged() {
        assertShelfGeometry(308, 1, 148f, 3.5f)
    }

    @Test
    @Config(qualifiers = "w690dp-h900dp-420dpi")
    fun foldableInnerScreenFitsFourColumnsAndUsesPhoneRadarCards() {
        assertShelfGeometry(690, 4, 148f, 2.625f)
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-land-xhdpi")
    fun tabletFitsSixColumnsAndUsesTabletRadarCards() {
        assertShelfGeometry(1280, 6, 172f, 2f)
    }

    @Test
    @Config(qualifiers = "w411dp-h914dp-420dpi")
    fun materialContinueKeepsItsHoistedColumnAfterLeavingComposition() {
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

        composeRule.onNode(hasScrollToIndexAction()).performScrollToIndex(3)
        composeRule.runOnIdle {
            assertEquals("横向列表要能按列对齐", 3, listState.firstVisibleItemIndex)
            visible = false
        }
        composeRule.runOnIdle { visible = true }
        composeRule.onNodeWithText("Continue 7").assertIsDisplayed()
        composeRule.runOnIdle {
            assertEquals("滚动位置由宿主持有，重新进入首页后不能回到开头", 3, listState.firstVisibleItemIndex)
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
            // 3.5x 下继续播放的 40dp 唱片封套只需要 140px
            assertEquals(140, recorder.widths[ContinueCover])
            assertEquals(518, recorder.widths[RadarCover])
            assertEquals(618, recorder.widths[GridCover])
            assertEquals(525, recorder.widths[YouTubeCover])
        } finally {
            Coil.setImageLoader(savedLoader)
            loader.shutdown()
        }
    }

    private fun assertShelfGeometry(screenWidth: Int, columns: Int, radarWidth: Float, expectedDensity: Float) {
        val contentWidth = screenWidth - if (screenWidth >= 720) 84 else 48
        var density = 0f
        composeRule.setContent {
            val localDensity = LocalDensity.current
            SideEffect { density = localDensity.density }
            MaterialTheme {
                Column(Modifier.width(contentWidth.dp)) {
                    ContinueSection(
                        items = (1..HomeContinueEntryLimit).map { continueEntry("Continue $it") },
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
        val first = cardBounds("Continue 1")
        val last = cardBounds("Continue ${columns * 2}")
        val expectedWidth = (contentWidth - 10f * (columns - 1)) / columns
        assertEquals(expectedWidth * density, first.width, 1f)
        assertEquals(contentWidth * density, last.right - first.left, columns.toFloat())
        assertEquals(10f * density, last.top - first.bottom, 1f)
        val radarCard = cardBounds("Radar A")
        assertEquals(radarWidth * density, radarCard.width, 1f)
        assertEquals(first.left, radarCard.left, 0.5f)
        assertEquals(12f * density, cardBounds("Radar B").left - radarCard.right, 1f)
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
