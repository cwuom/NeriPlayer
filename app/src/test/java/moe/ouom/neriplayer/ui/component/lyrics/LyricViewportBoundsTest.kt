package moe.ouom.neriplayer.ui.component.lyrics

import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricViewportBoundsTest {

    @Test
    fun `fitting the current lyric keeps the original anchor when the line already fits`() {
        assertEquals(58.dp, fitFocusedLyricOffset(58.dp, 128.dp, 22.dp, 12.dp))
        assertEquals(48.dp, fitFocusedLyricOffset(48.dp, 120.dp, 22.dp, 8.dp))
    }

    @Test
    fun `short panes keep the focused text centered when even its padding would overflow`() {
        assertEquals((-3).dp, fitFocusedLyricOffset(41.dp, 40.dp, 22.dp, 12.dp))
        assertEquals(0.dp, fitFocusedLyricOffset(16.dp, 40.dp, 24.dp, 8.dp))
        assertEquals((-12).dp, fitFocusedLyricOffset(40.dp, 0.dp, 24.dp, 12.dp))
    }

    @Test
    fun `wide spacing gives way in a short pane but never drops below the usual spacing`() {
        fun padding(height: Dp, scale: Float) = with(Density(3f)) {
            spacedLyricCenterPadding(height, 24.dp, scale, 18.sp).value
        }
        assertEquals(48f, padding(640.dp, 2f), 0.01f)
        assertEquals(12f, padding(640.dp, 0.5f), 0.01f)
        assertEquals(24f, padding(40.dp, 2f), 0.01f)
        assertEquals(12f, padding(40.dp, 0.5f), 0.01f)
        assertEquals(28.76f, padding(50.dp, 2f), 0.05f)
    }

    @Test
    fun `auto scroll ignores line indexes outside the lyric list`() {
        assertFalse(
            shouldAutoScrollLyricViewport(
                currentIndex = -1,
                lyricsSize = 5,
                firstVisibleItemIndex = 2,
                firstVisibleItemScrollOffset = 0,
                isUserInteracting = false
            )
        )
        assertFalse(
            shouldAutoScrollLyricViewport(
                currentIndex = 5,
                lyricsSize = 5,
                firstVisibleItemIndex = 2,
                firstVisibleItemScrollOffset = 0,
                isUserInteracting = false
            )
        )
        assertFalse(
            shouldAutoScrollLyricViewport(
                currentIndex = 0,
                lyricsSize = 0,
                firstVisibleItemIndex = 3,
                firstVisibleItemScrollOffset = 0,
                isUserInteracting = false
            )
        )
    }

    @Test
    fun `auto scroll moves a viewport anchored elsewhere or partially scrolled`() {
        assertTrue(
            shouldAutoScrollLyricViewport(
                currentIndex = 4,
                lyricsSize = 5,
                firstVisibleItemIndex = 1,
                firstVisibleItemScrollOffset = 0,
                isUserInteracting = false
            )
        )
        assertTrue(
            shouldAutoScrollLyricViewport(
                currentIndex = 0,
                lyricsSize = 5,
                firstVisibleItemIndex = 0,
                firstVisibleItemScrollOffset = 24,
                isUserInteracting = false
            )
        )
        assertFalse(
            shouldAutoScrollLyricViewport(
                currentIndex = 0,
                lyricsSize = 5,
                firstVisibleItemIndex = 0,
                firstVisibleItemScrollOffset = 0,
                isUserInteracting = false
            )
        )
        assertFalse(
            shouldAutoScrollLyricViewport(
                currentIndex = 4,
                lyricsSize = 5,
                firstVisibleItemIndex = 1,
                firstVisibleItemScrollOffset = 0,
                isUserInteracting = true
            )
        )
    }

    @Test
    fun `overflow padding is zero for unusable widths`() {
        listOf(Float.NaN, Float.POSITIVE_INFINITY, 0f, -20f).forEach { width ->
            assertEquals(
                0f,
                resolveEmbeddedLyricHorizontalOverflowPadding(
                    maxTextWidth = width.dp,
                    maxLineScale = 1.2f
                ).value,
                0f
            )
        }
    }

    @Test
    fun `overflow padding is zero when lines never grow beyond their width`() {
        listOf(Float.NaN, Float.POSITIVE_INFINITY, 1f, 0.9f).forEach { scale ->
            assertEquals(
                0f,
                resolveEmbeddedLyricHorizontalOverflowPadding(
                    maxTextWidth = 300.dp,
                    maxLineScale = scale
                ).value,
                0f
            )
        }
    }

    @Test
    fun `overflow padding splits the scaled growth across both sides`() {
        assertEquals(
            30f,
            resolveEmbeddedLyricHorizontalOverflowPadding(
                maxTextWidth = 300.dp,
                maxLineScale = 1.2f
            ).value,
            0.001f
        )
    }

    @Test
    fun `blank matched translation falls back to the embedded translation`() {
        val line = LyricEntry(
            text = "Lyric",
            startTimeMs = 0L,
            endTimeMs = 1_000L,
            translation = "Embedded"
        )
        val blankMatch = LyricEntry(text = "  ", startTimeMs = 0L, endTimeMs = 1_000L)

        assertEquals("Embedded", resolveLyricTranslationText(line, blankMatch, true))
        assertNull(resolveLyricTranslationText(line, blankMatch, false))
    }

    @Test
    fun `matched translation is shown even when embedded translations are hidden`() {
        val line = LyricEntry(text = "Lyric", startTimeMs = 0L, endTimeMs = 1_000L)
        val match = LyricEntry(text = "Matched", startTimeMs = 0L, endTimeMs = 1_000L)

        assertEquals("Matched", resolveLyricTranslationText(line, match, false))
        assertNull(resolveLyricTranslationText(line, null, true))
    }
}
