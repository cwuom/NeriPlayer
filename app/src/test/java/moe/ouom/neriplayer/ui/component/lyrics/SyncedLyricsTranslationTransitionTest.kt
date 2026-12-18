package moe.ouom.neriplayer.ui.component.lyrics

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LookaheadScope
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 播放页把歌词放在 SharedTransitionLayout 里，这里用 LookaheadScope 复现同样的双重测量 */
@RunWith(AndroidJUnit4::class)
class SyncedLyricsTranslationTransitionTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val positionMs = mutableLongStateOf(0L)
    private val lyrics = List(LINE_COUNT) { index ->
        LyricEntry(
            text = "Line $index",
            startTimeMs = index * 1_000L,
            endTimeMs = (index + 1) * 1_000L,
            translation = "Trans $index"
        )
    }

    @Test
    fun `collapsing translation never covers the next embedded line`() {
        setLyrics(startMs = 2_500L)

        positionMs.longValue = 3_400L

        assertNoOverlapWhileTranslationResizes(index = 2)
    }

    @Test
    fun `collapsing translation never covers the next line on the lyrics page`() {
        setLyrics(startMs = 2_500L, visualEffectsEnabled = true)

        positionMs.longValue = 3_400L

        assertNoOverlapWhileTranslationResizes(index = 2)
    }

    @Test
    fun `seeking back keeps the old translation clear of the following line`() {
        setLyrics(startMs = 3_400L)

        positionMs.longValue = 2_500L

        assertNoOverlapWhileTranslationResizes(index = 3)
    }

    @Test
    fun `leaving manual scroll collapses every translation without overlap`() {
        setLyrics(startMs = 2_500L)
        composeRule.onNodeWithTag(LYRICS_TAG).performTouchInput {
            down(center)
            moveBy(Offset(0f, -30f))
        }
        assertNoOverlapWhileTranslationResizes(index = 3)
        composeRule.onNodeWithTag(LYRICS_TAG).performTouchInput { up() }

        positionMs.longValue = 3_400L

        assertNoOverlapWhileTranslationResizes(index = 4)
    }

    private fun setLyrics(startMs: Long, visualEffectsEnabled: Boolean = false) {
        positionMs.longValue = startMs
        composeRule.setContent {
            LookaheadScope {
                Box(Modifier.size(360.dp, 400.dp).testTag(LYRICS_TAG)) {
                    SyncedLyricsView(
                        lyrics = lyrics,
                        currentTimeMs = positionMs.longValue,
                        lyricBlurEnabled = false,
                        visualEffectsEnabled = visualEffectsEnabled,
                        smoothActiveLineProgress = false,
                        stableEmbeddedViewport = true
                    )
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.mainClock.autoAdvance = false
    }

    /** 逐帧检查，并确认 [index] 行的译文确实经历了中间高度，避免动画没跑时误判通过 */
    private fun assertNoOverlapWhileTranslationResizes(index: Int) {
        val heights = mutableSetOf<Float>()
        repeat(TRANSITION_FRAMES) { frame ->
            composeRule.mainClock.advanceTimeByFrame()
            heights += visibleBounds("Trans $index")?.height ?: 0f
            for (line in 0 until LINE_COUNT - 1) {
                val translation = visibleBounds("Trans $line") ?: continue
                val nextLine = visibleBounds("Line ${line + 1}") ?: continue
                assertTrue(
                    "frame $frame: translation $line ends at ${translation.bottom}, " +
                        "line ${line + 1} starts at ${nextLine.top}",
                    translation.bottom <= nextLine.top
                )
            }
        }
        assertTrue("translation $index did not animate: $heights", heights.size > 2)
    }

    private fun visibleBounds(text: String): Rect? =
        composeRule.onAllNodes(hasText(text), useUnmergedTree = true)
            .fetchSemanticsNodes(atLeastOneRootRequired = false)
            .firstOrNull()
            ?.boundsInRoot
            ?.takeIf { it.height > 0f }

    private companion object {
        const val LYRICS_TAG = "lyrics"
        const val LINE_COUNT = 8
        const val TRANSITION_FRAMES = 45
    }
}
