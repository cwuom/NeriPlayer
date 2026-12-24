package moe.ouom.neriplayer.ui.screen.lyrics

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class LyricsPageLayoutTest {
    @Test
    fun `short windows leave the height to the lyrics`() {
        val split = resolveLyricsPageLayout(360.dp, 380.dp, landscape = false, smallestScreenWidthDp = 360)
        val phone = resolveLyricsPageLayout(360.dp, 780.dp, landscape = false, smallestScreenWidthDp = 360)
        assertTrue(split.short)
        assertFalse(phone.short)
        assertEquals(LyricsPageLayout(tabletLandscape = false, tabletPortrait = false, short = false), phone)
        assertEquals(56.dp, phone.headerHeight)
        assertEquals(12.dp, phone.verticalPadding)
        assertEquals(10.dp, phone.controlPanelVerticalPadding)

        fun reserved(layout: LyricsPageLayout) = layout.verticalPadding * 2 + layout.headerHeight +
            layout.headerSpacing + layout.controlPanelVerticalPadding * 2 + layout.controlPanelBottomGap
        assertTrue(reserved(phone) - reserved(split) >= 60.dp)
    }

    @Test
    fun `tablet windows keep their own widths`() {
        val landscape = resolveLyricsPageLayout(1280.dp, 800.dp, landscape = true, smallestScreenWidthDp = 800)
        assertTrue(landscape.tabletLandscape)
        assertEquals(36.dp, landscape.horizontalPadding)
        assertEquals(0.58f, landscape.lyricsWidthFraction)
        val portrait = resolveLyricsPageLayout(800.dp, 1280.dp, landscape = false, smallestScreenWidthDp = 800)
        assertTrue(portrait.tabletPortrait)
        assertFalse(portrait.tabletLandscape)
    }

    @Test
    fun `tapping the capsule shows the next line at once and saves it`() = runTest {
        val saved = mutableStateOf(LyricsSecondaryLineMode.TRANSLATION)
        val writes = mutableListOf<LyricsSecondaryLineMode>()
        val gate = CompletableDeferred<Unit>()
        val state = LyricsSecondaryLineState(saved, hasTranslation = true, hasPhonetic = true, scope = this) {
            gate.await()
            writes += it
            saved.value = it
        }
        state.selectNext()
        assertEquals(LyricsSecondaryLineMode.PHONETIC, state.mode)
        runCurrent()
        state.selectNext()
        assertEquals(LyricsSecondaryLineMode.NONE, state.mode)
        gate.complete(Unit)
        testScheduler.advanceUntilIdle()
        assertEquals(LyricsSecondaryLineMode.NONE, saved.value)
        assertEquals(LyricsSecondaryLineMode.NONE, writes.last())
        assertEquals(LyricsSecondaryLineMode.NONE, state.mode)
    }

    @Test
    fun `a failed save returns to the stored line`() = runTest {
        val saved = mutableStateOf(LyricsSecondaryLineMode.TRANSLATION)
        val state = LyricsSecondaryLineState(saved, hasTranslation = true, hasPhonetic = false, scope = this) {
            throw IOException("disk full")
        }
        state.selectNext()
        assertEquals(LyricsSecondaryLineMode.NONE, state.mode)
        testScheduler.advanceUntilIdle()
        assertEquals(LyricsSecondaryLineMode.TRANSLATION, state.mode)
    }

    @Test
    fun `a line picked after the song changed is not overwritten by the slower save of the previous song`() = runTest {
        val saved = mutableStateOf(LyricsSecondaryLineMode.TRANSLATION)
        val gate = CompletableDeferred<Unit>()
        val writeMutex = Mutex()
        val previousSong = LyricsSecondaryLineState(saved, true, true, this, writeMutex) {
            gate.await()
            saved.value = it
        }
        previousSong.selectNext()
        runCurrent()
        val currentSong = LyricsSecondaryLineState(saved, true, hasPhonetic = false, scope = this, writeMutex = writeMutex) {
            saved.value = it
        }
        currentSong.selectNext()
        runCurrent()
        gate.complete(Unit)
        testScheduler.advanceUntilIdle()

        assertEquals(LyricsSecondaryLineMode.NONE, saved.value)
        assertEquals(LyricsSecondaryLineMode.NONE, currentSong.mode)
    }
}
