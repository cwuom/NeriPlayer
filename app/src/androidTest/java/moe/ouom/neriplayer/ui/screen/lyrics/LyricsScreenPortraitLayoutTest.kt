package moe.ouom.neriplayer.ui.screen.lyrics

import android.content.res.Configuration
import android.graphics.Bitmap
import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.MutableStateFlow
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.model.playback.queue.PlayerQueueDisplayState
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricFontScales
import moe.ouom.neriplayer.testutil.assumeComposeHostAvailable
import moe.ouom.neriplayer.ui.component.lyrics.LocalLyricLineSpacingScale
import moe.ouom.neriplayer.ui.onboarding.StartupPreviewPlaybackSource
import moe.ouom.neriplayer.ui.screen.nowplaying.LocalNowPlayingPlaybackSource
import moe.ouom.neriplayer.ui.screen.nowplaying.NowPlayingPlaybackSource
import moe.ouom.neriplayer.ui.screen.nowplaying.PlayerManagerNowPlayingPlaybackSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class LyricsScreenPortraitLayoutTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var logicalWidth = 0f
    private var navigatedBack = 0
    private var seekPosition: Long? = null
    private var lineSpacingScale by mutableStateOf(1f)
    private var advancedLyrics by mutableStateOf(false)

    @Before
    fun assumeDeviceUnlocked() {
        assumeComposeHostAvailable()
    }

    @Test
    fun tabletPortraitUsesCenteredReadingAndCompactPlaybackWidths() {
        render(800.dp, 1280.dp, smallestScreenWidth = 800)

        assertCenteredWidth("lyricsScreenHeader", 560.dp)
        assertCenteredWidth("lyricsScreenReadingPane", 560.dp)
        assertCenteredWidth("lyricsScreenControlPanel", 440.dp)
        assertCenteredWidth("lyricsScreenActionToolbar", 400.dp)
        assertTrue(bounds("lyricsScreenReadingPane").height >= logicalPixels(480.dp))
        assertTrue(bounds("lyricsScreenProgress").width <= logicalPixels(440.dp))
        assertTrue(bounds("lyricsScreenPlaybackControls").width <= logicalPixels(440.dp))
        assertOrderedPanels()
        capture("lyrics-tablet-portrait")

        composeRule.onNode(hasText("Verse 1") and hasClickAction()).assertIsDisplayed().performClick()
        composeRule.runOnIdle { assertEquals(1_000L, seekPosition) }
        composeRule.onNodeWithTag("lyricsScreen").performTouchInput { swipeRight(durationMillis = 60) }
        composeRule.runOnIdle { assertTrue(navigatedBack > 0) }
    }

    @Test
    fun smallerPortraitTabletKeepsLargeTextAndEveryPlaybackPanelInsideTheScreen() {
        render(600.dp, 960.dp, smallestScreenWidth = 600, fontScale = 1.5f)

        assertCenteredWidth("lyricsScreenHeader", 560.dp)
        assertCenteredWidth("lyricsScreenReadingPane", 560.dp)
        assertCenteredWidth("lyricsScreenControlPanel", 440.dp)
        assertCenteredWidth("lyricsScreenActionToolbar", 400.dp)
        assertTrue(bounds("lyricsScreenReadingPane").height >= logicalPixels(320.dp))
        assertOrderedPanels()
        assertHeaderSharesOneCenterLine()
        capture("lyrics-tablet-compact-portrait")
    }

    @Test
    fun phonePortraitRetainsItsFullWidthSections() {
        render(360.dp, 800.dp, smallestScreenWidth = 360)

        listOf(
            "lyricsScreenHeader", "lyricsScreenReadingPane",
            "lyricsScreenControlPanel", "lyricsScreenActionToolbar"
        ).forEach { assertCenteredWidth(it, 320.dp) }
        assertOrderedPanels()
    }

    @Test
    fun phonePortraitLineSpacingKeepsLyricAndPlaybackPanelsVisible() {
        verifyLineSpacing(360.dp, 800.dp, 360, "phone-portrait")
    }

    @Test
    fun tabletPortraitLineSpacingKeepsLyricAndPlaybackPanelsVisible() {
        verifyLineSpacing(800.dp, 1280.dp, 800, "tablet-portrait")
    }

    @Test
    fun tabletLandscapeLineSpacingKeepsLyricAndPlaybackPanelsVisible() {
        verifyLineSpacing(1280.dp, 800.dp, 800, "tablet-landscape")
    }

    private fun verifyLineSpacing(width: Dp, height: Dp, smallestScreenWidth: Int, stage: String) {
        val texts = listOf(
            "Morning light", "A quiet melody", "Drifts across the sky", "Follow the rhythm",
            "Let every note ring", "Until the night"
        )
        val lyrics = texts.mapIndexed { index, text ->
            LyricEntry(text, (index + 1) * 4_000L, (index + 2) * 4_000L)
        }
        val song = SongItem(-792L, "Lyric spacing preview", "Sample lyrics", "", 0L, 222_000L, null)
        val playback = StartupPreviewPlaybackSource(song, lyrics).apply { seekTo(4_500L) }
        render(width, height, smallestScreenWidth, playback = playback, lyrics = lyrics)
        for (advanced in listOf(false, true)) {
            composeRule.runOnIdle { advancedLyrics = advanced }
            var previousGap = 0f
            for (scale in listOf(0.5f, 1f, 2f)) {
                composeRule.runOnIdle { lineSpacingScale = scale }
                composeRule.waitUntil(timeoutMillis = 10_000L) {
                    texts.take(2).all { text ->
                        composeRule.onAllNodes(hasText(text) and hasClickAction()).fetchSemanticsNodes().isNotEmpty()
                    }
                }
                composeRule.waitForIdle()
                val rows = texts.take(2).map { text ->
                    composeRule.onNode(hasText(text) and hasClickAction()).assertIsDisplayed()
                        .fetchSemanticsNode().boundsInRoot
                }
                val gap = rows[1].center.y - rows[0].center.y
                assertTrue("$stage, advanced=$advanced, scale=$scale: gap=$gap", gap > previousGap)
                previousGap = gap
                assertOrderedPanels()
                val viewport = bounds("viewport")
                assertTrue(bounds("lyricsScreenActionToolbar").bottom <= viewport.bottom + 1f)
                val renderer = if (advanced) "advanced" else "standard"
                capture("$stage-$renderer-${(scale * 100).toInt()}")
            }
        }
    }

    @Test
    fun queueSnapshotIsOnlyBuiltWhileTheQueueIsOpen() {
        var snapshots = 0
        val playback = object : NowPlayingPlaybackSource by PlayerManagerNowPlayingPlaybackSource {
            override val currentQueueDisplayRevisionFlow = MutableStateFlow(0L)
            override fun currentQueueDisplaySnapshot(): PlayerQueueDisplayState {
                snapshots++
                return PlayerQueueDisplayState.EMPTY
            }
        }
        render(360.dp, 800.dp, smallestScreenWidth = 360, playback = playback)
        composeRule.runOnIdle { playback.currentQueueDisplayRevisionFlow.value++ }
        composeRule.runOnIdle { assertEquals(0, snapshots) }

        val context = InstrumentationRegistry.getInstrumentation().targetContext
        composeRule.onNodeWithContentDescription(context.getString(CoreCommonR.string.playlist_queue)).performClick()
        val opened = composeRule.runOnIdle { snapshots }
        assertTrue(opened > 0)
        composeRule.runOnIdle { playback.currentQueueDisplayRevisionFlow.value++ }
        composeRule.runOnIdle { assertTrue(snapshots > opened) }
    }

    @Test
    fun phoneHeaderCoverSharesTheTitleBlockCenterLine() {
        render(360.dp, 800.dp, smallestScreenWidth = 360)

        assertHeaderSharesOneCenterLine()
        capture("lyrics-phone-header")
    }

    @Test
    fun cancellingLargeRightDragKeepsTheLyricsPage() {
        render(360.dp, 800.dp, smallestScreenWidth = 360)
        val readingPane = composeRule.onNodeWithTag("lyricsScreenReadingPane")
        readingPane.performTouchInput {
            down(Offset(width * 0.2f, height * 0.8f))
            moveBy(Offset(40f, 0f))
            moveBy(Offset(100f, 0f))
        }
        val beforeCancel = composeRule.runOnIdle { navigatedBack }

        readingPane.performTouchInput { cancel() }

        composeRule.runOnIdle {
            assertEquals("手指未抬起时不能提前返回", 0, beforeCancel)
            assertEquals("取消拖动必须保留歌词页", 0, navigatedBack)
        }
    }

    @Test
    fun smallRightDragStepsNavigateOnceOnlyAfterRelease() {
        render(360.dp, 800.dp, smallestScreenWidth = 360)
        val readingPane = composeRule.onNodeWithTag("lyricsScreenReadingPane")
        readingPane.performTouchInput {
            down(Offset(width * 0.2f, height * 0.8f))
            repeat(10) { moveBy(Offset(12.dp.toPx(), 0f)) }
        }
        composeRule.runOnIdle { assertEquals("累计右滑仍需等待抬起", 0, navigatedBack) }

        readingPane.performTouchInput { up() }

        composeRule.runOnIdle { assertEquals("完成右滑只返回一次", 1, navigatedBack) }
    }

    @Test
    fun returningTheDragToItsOriginDoesNotNavigateOnRelease() {
        render(360.dp, 800.dp, smallestScreenWidth = 360)

        composeRule.onNodeWithTag("lyricsScreenReadingPane").performTouchInput {
            down(Offset(width * 0.2f, height * 0.8f))
            repeat(10) { moveBy(Offset(12.dp.toPx(), 0f)) }
            repeat(10) { moveBy(Offset(-12.dp.toPx(), 0f)) }
            up()
        }

        composeRule.runOnIdle { assertEquals("回拖原点后抬起必须保留歌词页", 0, navigatedBack) }
    }

    @Test
    fun shortRightDragKeepsTheLyricsPage() {
        render(360.dp, 800.dp, smallestScreenWidth = 360)

        // 64dp 超过旧的 50px 阈值, 模拟拖进度条时手指滑出触摸区
        composeRule.onNodeWithTag("lyricsScreenReadingPane").performTouchInput {
            down(Offset(width * 0.2f, height * 0.8f))
            repeat(8) { moveBy(Offset(8.dp.toPx(), 0f)) }
            up()
        }

        composeRule.runOnIdle { assertEquals("短距离右滑不能返回", 0, navigatedBack) }
    }

    @Test
    fun leftDragDoesNotNavigateBack() {
        render(360.dp, 800.dp, smallestScreenWidth = 360)

        composeRule.onNodeWithTag("lyricsScreenReadingPane").performTouchInput {
            down(Offset(width * 0.8f, height * 0.8f))
            repeat(10) { moveBy(Offset(-16f, 0f)) }
            up()
        }

        composeRule.runOnIdle { assertEquals("左滑不能触发返回", 0, navigatedBack) }
    }

    private fun render(
        width: Dp, height: Dp, smallestScreenWidth: Int, fontScale: Float = 1f,
        playback: NowPlayingPlaybackSource = PlayerManagerNowPlayingPlaybackSource,
        lyrics: List<LyricEntry> = (1..6).map { index ->
            LyricEntry("Verse $index", index * 1_000L, (index + 1) * 1_000L)
        }
    ) {
        logicalWidth = width.value
        composeRule.setContent {
            MaterialTheme {
                BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    val density = LocalDensity.current
                    val scale = minOf(maxWidth.value / width.value, maxHeight.value / height.value)
                    val configuration = Configuration(LocalConfiguration.current).apply {
                        smallestScreenWidthDp = smallestScreenWidth
                        orientation = if (width > height) Configuration.ORIENTATION_LANDSCAPE
                            else Configuration.ORIENTATION_PORTRAIT
                        screenWidthDp = width.value.toInt()
                        screenHeightDp = height.value.toInt()
                    }
                    CompositionLocalProvider(
                        LocalNowPlayingPlaybackSource provides playback,
                        LocalDensity provides Density(density.density * scale, fontScale),
                        LocalConfiguration provides configuration,
                        LocalLyricLineSpacingScale provides lineSpacingScale
                    ) {
                        Box(
                            Modifier.requiredSize(width, height)
                                .background(MaterialTheme.colorScheme.background)
                                .testTag("viewport")
                        ) {
                            LyricsScreen(
                                lyrics = lyrics,
                                lyricBlurEnabled = false,
                                lyricBlurAmount = 0f,
                                lyricFontScales = LyricFontScales(1f, 1f, 1.3f, 1.2f),
                                onLyricFontScaleChange = { _, _ -> },
                                onEnterAlbum = {},
                                onExitNowPlaying = {},
                                onNavigateBack = { navigatedBack++ },
                                onSeekTo = { seekPosition = it },
                                advancedLyricsEnabled = advancedLyrics,
                                lyricSourceKey = null,
                                secondaryLyricsResolved = false,
                                lyricOffsetMs = 0L,
                                offlineMode = true
                            )
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()
    }

    private fun assertCenteredWidth(tag: String, expectedWidth: Dp) {
        val section = bounds(tag)
        val viewport = bounds("viewport")
        assertEquals(logicalPixels(expectedWidth), section.width, 1f)
        assertEquals(viewport.center.x, section.center.x, 1f)
        assertTrue(section.left >= viewport.left - 1f && section.right <= viewport.right + 1f)
        assertTrue(section.top >= viewport.top - 1f && section.bottom <= viewport.bottom + 1f)
    }

    private fun assertOrderedPanels() {
        assertTrue(bounds("lyricsScreenHeader").bottom <= bounds("lyricsScreenReadingPane").top)
        assertTrue(bounds("lyricsScreenReadingPane").bottom <= bounds("lyricsScreenControlPanel").top)
        assertTrue(bounds("lyricsScreenControlPanel").bottom <= bounds("lyricsScreenActionToolbar").top)
    }

    private fun assertHeaderSharesOneCenterLine() {
        val header = bounds("lyricsScreenHeader")
        val cover = bounds("lyricsScreenHeaderCover")
        val text = bounds("lyricsScreenHeaderText")
        assertEquals("顶栏封面不能偏离标题栏中线", header.center.y, cover.center.y, 1f)
        assertEquals("歌名与作者整体须落在封面中线上", cover.center.y, text.center.y, 1f)
    }

    private fun bounds(tag: String): Rect = composeRule.onNodeWithTag(tag, useUnmergedTree = true)
        .fetchSemanticsNode().boundsInRoot

    private fun logicalPixels(dp: Dp): Float = bounds("viewport").width / logicalWidth * dp.value

    private fun capture(stage: String) {
        val prefix = InstrumentationRegistry.getArguments().getString("capturePrefix")
            ?.replace(Regex("[^a-zA-Z0-9_-]"), "-")?.take(60)?.takeIf(String::isNotBlank) ?: return
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(checkNotNull(context.getExternalFilesDir(null)), "$prefix-$stage.png")
        val bitmap = composeRule.onNodeWithTag("viewport").captureToImage().asAndroidBitmap()
        file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        Log.i("LyricsPortraitLayoutTest", "screenshot=${file.absolutePath}")
    }
}
