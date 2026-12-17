package moe.ouom.neriplayer.ui.screen.nowplaying.karaoke

import moe.ouom.neriplayer.data.model.playback.karaoke.KARAOKE_LEVEL_MAX
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeBlocker
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeEngineStatus
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeFallback
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallFailure
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallState
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeModelTier
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeRuntimeStats
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeSettings
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeUiState
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import moe.ouom.neriplayer.common.R as CoreCommonR

class KaraokePresentationTest {
    @Test
    fun `choosing a wrong file does not turn the download button into retry`() {
        assertTrue(karaokeCanRetryDownload(KaraokeInstallState.Failed(KaraokeInstallFailure.NETWORK)))
        assertFalse(karaokeCanRetryDownload(KaraokeInstallState.Failed(KaraokeInstallFailure.UNRECOGNIZED_FILE)))
        assertFalse(karaokeCanRetryDownload(KaraokeInstallState.NotInstalled))
    }

    @Test
    fun `dragging snaps to the original level and to whole percents`() {
        assertEquals(1f, snapKaraokeLevel(0.98f), 0f)
        assertEquals(1f, snapKaraokeLevel(1.02f), 0f)
        assertEquals("33%", formatKaraokeLevel(snapKaraokeLevel(0.3333f)))
        assertEquals(0f, snapKaraokeLevel(-0.4f), 0f)
        assertEquals(KARAOKE_LEVEL_MAX, snapKaraokeLevel(9f), 1e-6f)
        assertTrue(isKaraokeLevelDetent(snapKaraokeLevel(0f)))
        assertTrue(isKaraokeLevelDetent(snapKaraokeLevel(9f)))
        assertFalse(isKaraokeLevelDetent(0.5f))
    }

    @Test
    fun `the status line follows the engine`() {
        val ready = KaraokeUiState(enabled = true, activeModelId = "m")

        assertEquals(CoreCommonR.string.karaoke_blocked_not_installed, karaokeStatusText(KaraokeUiState()))
        assertEquals(CoreCommonR.string.karaoke_status_off, karaokeStatusText(ready.copy(enabled = false)))
        assertEquals(CoreCommonR.string.karaoke_status_mix, karaokeStatusText(ready.with(KaraokeEngineStatus.ACTIVE)))
        assertEquals(
            CoreCommonR.string.karaoke_status_original,
            karaokeStatusText(ready.with(KaraokeEngineStatus.ACTIVE).copy(settings = KaraokeSettings(vocalLevel = 1f)))
        )
        assertEquals(
            CoreCommonR.string.karaoke_blocked_thermal,
            karaokeStatusText(ready.with(KaraokeEngineStatus.BLOCKED, KaraokeBlocker.THERMAL))
        )
    }

    @Test
    fun `the button distinguishes working waiting and blocked`() {
        val ready = KaraokeUiState(enabled = true, activeModelId = "m")

        assertEquals(KaraokeButtonTone.OFF, karaokeButtonTone(ready.copy(enabled = false)))
        assertEquals(KaraokeButtonTone.ON, karaokeButtonTone(ready.with(KaraokeEngineStatus.ACTIVE)))
        assertEquals(KaraokeButtonTone.BUSY, karaokeButtonTone(ready.with(KaraokeEngineStatus.CATCHING_UP)))
        assertEquals(KaraokeButtonTone.BLOCKED, karaokeButtonTone(ready.with(KaraokeEngineStatus.BLOCKED)))
    }

    @Test
    fun `the hint sits above the button and stays on screen`() {
        val position = AboveAnchor(gap = 10, margin = 12)
        fun place(anchor: IntRect) =
            position.calculatePosition(anchor, IntSize(400, 800), LayoutDirection.Ltr, IntSize(160, 40))

        assertEquals(IntOffset(120, 650), place(IntRect(180, 700, 220, 740)))
        assertEquals(IntOffset(12, 650), place(IntRect(0, 700, 40, 740)))
        assertEquals(IntOffset(228, 650), place(IntRect(360, 700, 400, 740)))
    }

    @Test
    fun `every failure has its own explanation`() {
        val texts = KaraokeInstallFailure.entries.map(::karaokeInstallFailureText)

        assertEquals(texts.size, texts.toSet().size)
    }

    @Test
    fun `every model tier fallback and blocker has its own text`() {
        val texts = KaraokeModelTier.entries.map(::karaokeTierLabel) +
            KaraokeModelTier.entries.map(::karaokeTierDescription) +
            KaraokeFallback.entries.map(::karaokeFallbackText) +
            KaraokeBlocker.entries.map(::karaokeBlockerText)

        assertEquals(texts.size, texts.toSet().size)
    }

    private fun KaraokeUiState.with(status: KaraokeEngineStatus, blocker: KaraokeBlocker? = null) =
        copy(runtime = KaraokeRuntimeStats(status = status, blocker = blocker))
}
