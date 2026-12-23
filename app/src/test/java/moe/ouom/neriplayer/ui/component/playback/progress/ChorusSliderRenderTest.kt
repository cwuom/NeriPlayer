package moe.ouom.neriplayer.ui.component.playback.progress

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.data.model.insight.ChorusSpan
import moe.ouom.neriplayer.data.model.insight.InsightSource
import moe.ouom.neriplayer.data.model.insight.MoodShare
import moe.ouom.neriplayer.data.model.insight.MusicMood
import moe.ouom.neriplayer.data.model.insight.TrackChorus
import moe.ouom.neriplayer.data.model.insight.TrackInsight
import moe.ouom.neriplayer.data.model.insight.TrackMood
import moe.ouom.neriplayer.ui.component.insight.LocalTrackInsight
import moe.ouom.neriplayer.ui.component.playback.WaveformSlider
import moe.ouom.neriplayer.ui.theme.CleanDesignTokens
import moe.ouom.neriplayer.ui.theme.LocalNeriDesign
import moe.ouom.neriplayer.ui.theme.MaterialDesignTokens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w400dp-h300dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ChorusSliderRenderTest {
    @get:Rule val rule = createComposeRule()

    private lateinit var view: View
    private var insight by mutableStateOf<TrackInsight?>(null)
    private var progress by mutableFloatStateOf(0.05f)
    private var playing by mutableStateOf(false)

    private fun chorus(mood: MusicMood?) = TrackInsight(
        TrackChorus(ChorusSpan(80_000, 120_000, 100_000), source = InsightSource.Local),
        mood?.let { TrackMood(listOf(MoodShare(it, 1f)), source = InsightSource.Local) }
    )

    private fun show(material: Boolean = false) {
        rule.setContent {
            view = LocalView.current
            MaterialTheme(lightColorScheme()) {
                CompositionLocalProvider(
                    LocalDensity provides Density(2f),
                    LocalNeriDesign provides if (material) MaterialDesignTokens else CleanDesignTokens,
                    LocalTrackInsight provides insight
                ) {
                    Box(Modifier.background(Color.White).width(200.dp)) {
                        WaveformSlider(
                            progress, {}, {}, isPlaying = playing, onValueChangeStarted = { progress = it },
                            durationMs = 200_000L, playbackSessionKey = "a"
                        )
                    }
                }
            }
        }
        rule.waitForIdle()
    }

    private fun snapshot(): Bitmap = rule.runOnIdle {
        Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
    }

    /** 某一列上被画过的像素数，也就是轨道在那里的厚度。 */
    private fun Bitmap.thicknessAt(fraction: Float): Int {
        val x = (TRACK_WIDTH * fraction).toInt()
        return (0 until height).count { getPixel(x, it) != android.graphics.Color.WHITE && getPixel(x, it) != 0 }
    }

    @Test
    fun `track itself swells at the chorus and stays put elsewhere`() {
        show()
        val plain = snapshot()
        insight = chorus(MusicMood.Energetic)
        rule.waitForIdle()
        val swollen = snapshot()
        assertEquals(plain.thicknessAt(0.2f), swollen.thicknessAt(0.2f))
        assertEquals(plain.thicknessAt(0.8f), swollen.thicknessAt(0.8f))
        assertTrue(swollen.thicknessAt(0.5f) >= plain.thicknessAt(0.5f) * 3 / 2)
    }

    @Test
    fun `different moods paint different colours`() {
        insight = chorus(MusicMood.Energetic)
        show()
        val x = TRACK_WIDTH / 2
        val energetic = snapshot().let { it.getPixel(x, it.firstInkRow(x) + 4) }
        insight = chorus(MusicMood.Sad)
        rule.waitForIdle()
        val sad = snapshot().let { it.getPixel(x, it.firstInkRow(x) + 4) }
        assertTrue(energetic != sad)
        assertTrue("动感应偏暖", android.graphics.Color.red(energetic) > android.graphics.Color.blue(energetic))
        assertTrue("伤感应偏冷", android.graphics.Color.blue(sad) > android.graphics.Color.red(sad))
    }

    private fun Bitmap.firstInkRow(x: Int) =
        (0 until height).first { getPixel(x, it) != android.graphics.Color.WHITE && getPixel(x, it) != 0 }

    @Test
    fun materialWaveKeepsMovingUntilFlatAndReturnsOnPlay() {
        rule.mainClock.autoAdvance = false
        insight = chorus(MusicMood.Energetic)
        progress = 0.8f
        playing = true
        show(material = true)
        rule.mainClock.advanceTimeBy(64)
        val before = snapshot()
        playing = false
        rule.mainClock.advanceTimeBy(224)
        val settling = snapshot()
        // 在高潮前的一个波长内跟踪波峰，区分相位继续移动和原地收平
        val span = 5..75
        val initialPeak = span.minBy { before.firstInkRow(it) }
        val settlingPeak = span.minBy { settling.firstInkRow(it) }
        assertTrue("peak moved from $initialPeak to $settlingPeak", settlingPeak < initialPeak - 3)
        rule.mainClock.advanceTimeBy(400)
        val paused = snapshot()
        assertEquals(1, span.map { paused.firstInkRow(it) }.distinct().size)
        assertTrue(paused.thicknessAt(0.5f) > paused.thicknessAt(0.2f))
        playing = true
        rule.mainClock.advanceTimeBy(600)
        val resumed = snapshot()
        assertTrue(span.map { resumed.firstInkRow(it) }.distinct().size > 1)
    }

    @Test
    fun materialChorusStaysOnOneWaveAsItFlattensAndRises() {
        val paths = SeekTrackPaths()
        val ink = SeekTrackInk(Color.Blue, Color.Gray, Color.Blue)
        val swell = requireNotNull(ChorusSwell.from(chorus(MusicMood.Energetic), 200_000L))
        val accent = ChorusInk(swell, ink, listOf(Color.Red), TRACK_WIDTH.toFloat(), 18f, 1f)
        val bitmap = Bitmap.createBitmap(TRACK_WIDTH, 96, Bitmap.Config.ARGB_8888)
        val canvas = androidx.compose.ui.graphics.Canvas(bitmap.asImageBitmap())
        val scope = CanvasDrawScope()
        fun draw(position: Float, amplitude: Float) {
            bitmap.eraseColor(android.graphics.Color.TRANSPARENT)
            // 让波峰恰好经过高潮中心，能看出中心线上有没有多画一条直轨
            val frame = SeekTrackFrame(position, Math.PI.toFloat() / 2f, amplitude, 0f, false)
            scope.draw(Density(2f), LayoutDirection.Ltr, canvas, Size(TRACK_WIDTH.toFloat(), 96f)) {
                drawSeekTrack(false, frame, ink, accent, paths)
            }
        }

        val amplitudes = listOf(1f, 0.999f, 0.9f, 0.75f, 0.5f, 0.25f, 0f)
        for (amplitude in amplitudes + amplitudes.asReversed()) {
            draw(0.8f, amplitude)
            val x = TRACK_WIDTH / 2
            val rows = (0 until bitmap.height).filter { android.graphics.Color.alpha(bitmap.getPixel(x, it)) > 127 }
            assertTrue("missing wave at $amplitude", rows.isNotEmpty())
            assertEquals("split wave at $amplitude", rows.last() - rows.first() + 1, rows.size)
            if (amplitude >= 0.75f) assertTrue("straight line at $amplitude", rows.last() < bitmap.height / 2)
            if (amplitude == 0f) assertTrue("missing resting swell", rows.size > bitmap.thicknessAt(0.2f))

            // 滑块落在高潮中间，变粗的圆头也要留出间隙
            draw(0.53f, amplitude)
            val thumbLeft = (0.53f * TRACK_WIDTH).toInt() - 4
            for (column in thumbLeft - 3 until thumbLeft) {
                assertTrue("thumb gap at $amplitude", (0 until bitmap.height).all { bitmap.getPixel(column, it) == 0 })
            }
        }
    }

    @Test
    fun `tapping the swell starts at the chorus and tapping inside it stays exact`() {
        insight = chorus(null)
        show()
        tapAt(0.52f)
        assertEquals(0.4f, progress, 0.005f)
        tapAt(0.52f)
        assertEquals(0.52f, progress, 0.02f)
        tapAt(0.8f)
        assertEquals(0.8f, progress, 0.02f)
    }

    private fun tapAt(fraction: Float) {
        rule.onNode(hasProgressBarRangeInfo(ProgressBarRangeInfo(progress, 0f..1f)))
            .performTouchInput { click(percentOffset(fraction, 0.5f)) }
        rule.waitForIdle()
    }

    private companion object { const val TRACK_WIDTH = 400 }
}
