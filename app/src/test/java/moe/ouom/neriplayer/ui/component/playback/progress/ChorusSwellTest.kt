package moe.ouom.neriplayer.ui.component.playback.progress

import moe.ouom.neriplayer.data.model.insight.ChorusSpan
import moe.ouom.neriplayer.data.model.insight.InsightSource
import moe.ouom.neriplayer.data.model.insight.MoodShare
import moe.ouom.neriplayer.data.model.insight.MusicMood
import moe.ouom.neriplayer.data.model.insight.TrackChorus
import moe.ouom.neriplayer.data.model.insight.TrackInsight
import moe.ouom.neriplayer.data.model.insight.TrackMood
import moe.ouom.neriplayer.data.stats.insight.MoodListening
import moe.ouom.neriplayer.ui.component.insight.SwellCharacter
import moe.ouom.neriplayer.ui.screen.history.stats.mood.listedMoodCount
import moe.ouom.neriplayer.ui.screen.history.stats.mood.spectrumBands
import moe.ouom.neriplayer.ui.screen.history.stats.mood.spectrumHeightAt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChorusSwellTest {
    private fun insight(start: Long, end: Long, peak: Long? = null, vararg moods: MusicMood) = TrackInsight(
        TrackChorus(ChorusSpan(start, end, peak), source = InsightSource.Local),
        TrackMood(moods.map { MoodShare(it, 1f / moods.size) }, source = InsightSource.Local)
    )

    private fun swell(vararg moods: MusicMood) =
        requireNotNull(ChorusSwell.from(insight(60_000, 90_000, 70_000, *moods), 200_000L))

    @Test
    fun trackRisesSmoothlyAndReturnsToItsOwnThickness() {
        val swell = swell(MusicMood.Energetic)
        val shoulder = 0.03f
        assertEquals(0f, swell.liftAt(0.3f - shoulder, shoulder), 0f)
        assertEquals(0f, swell.liftAt(0.45f + shoulder, shoulder), 0f)
        val samples = (0..2_000).map { swell.liftAt(it / 2_000f, shoulder) }
        assertTrue("轮廓出现跳变", samples.zipWithNext().all { (a, b) -> kotlin.math.abs(a - b) < 0.05f })
        val top = samples.indices.maxBy { samples[it] } / 2_000f
        assertEquals(swell.main.peak, top, 0.02f)
    }

    @Test
    fun barEndsStayRoundWhenTheChorusTouchesThem() {
        val swell = requireNotNull(ChorusSwell.from(insight(0, 40_000), 200_000L))
        assertEquals(0f, swell.liftAt(0f, 0.03f), 1e-4f)
    }

    @Test
    fun moodsChangeTheSilhouette() {
        assertEquals(SwellCharacter.Surge, swell(MusicMood.Passionate, MusicMood.Sad).character)
        assertEquals(SwellCharacter.Ebb, swell(MusicMood.Sad).character)
        assertTrue(swell(MusicMood.Calm).liftAt(0.35f, 0.02f) < swell(MusicMood.Euphoric).liftAt(0.35f, 0.02f))
        assertEquals(SwellCharacter.Bloom, SwellCharacter.of(null))
    }

    @Test
    fun rippleLoopsWithoutAJump() {
        MusicMood.entries.forEach { mood ->
            val swell = swell(mood)
            val turn = 2f * Math.PI.toFloat()
            assertEquals(swell.main.rippleAt(0.35f, 0f, swell.character), swell.main.rippleAt(0.35f, turn, swell.character), 1e-3f)
        }
    }

    @Test
    fun meaninglessSpansAreNotDrawn() {
        assertNull(ChorusSwell.from(null, 200_000L))
        assertNull(ChorusSwell.from(insight(10_000, 20_000), 0L))
        assertNull("占去大半首歌", ChorusSwell.from(insight(0, 160_000), 200_000L))
        assertNull("起点超出曲长", ChorusSwell.from(insight(210_000, 230_000), 200_000L))
        assertNotNull(ChorusSwell.from(insight(180_000, 230_000), 200_000L))
    }

    @Test
    fun tapOnTheSwellStartsAtTheFirstBeatUnlessAlreadyInside() {
        val accent = ChorusAccent(swell(MusicMood.Happy), emptyList()) { 1f }
        assertEquals(0.3f, accent.resolveTap(0.41f, progress = 0.1f), 1e-6f)
        assertEquals(0.41f, accent.resolveTap(0.41f, progress = 0.35f), 0f)
        assertEquals(0.6f, accent.resolveTap(0.6f, progress = 0.1f), 0f)
    }

    private val several = requireNotNull(ChorusSwell.from(
        TrackInsight(TrackChorus(
            ChorusSpan(80_000, 110_000), listOf(ChorusSpan(20_000, 40_000), ChorusSpan(112_000, 130_000)), InsightSource.Local
        )), 200_000L
    ))

    @Test
    fun everyMarkRisesButTheMainOneStandsHighest() {
        fun top(mark: ChorusMark) = (0..100).maxOf { several.liftAt(mark.start + mark.span * it / 100f, 0.03f) }
        several.others.forEach { assertTrue(top(it) in 0.2f..top(several.main) * 0.7f) }
        val samples = (0..2_000).map { several.liftAt(it / 2_000f, 0.03f) }
        assertTrue("相邻两处之间出现跳变", samples.zipWithNext().all { (a, b) -> kotlin.math.abs(a - b) < 0.05f })
    }

    @Test
    fun tentativeMarkIsNoHigherThanASecondaryOne() {
        val sure = insight(60_000, 90_000, 70_000)
        val unsure = sure.copy(chorus = sure.chorus?.copy(tentative = true))
        fun top(insight: TrackInsight) = requireNotNull(ChorusSwell.from(insight, 200_000L)).let { swell ->
            (0..200).maxOf { swell.liftAt(it / 200f, 0.03f) }
        }
        assertEquals(top(sure) * several.others.first().prominence, top(unsure), 1e-4f)
    }

    @Test
    fun slightlyOverlappingMarksAreSplit() {
        val swell = requireNotNull(ChorusSwell.from(
            TrackInsight(TrackChorus(
                ChorusSpan(60_000, 89_000),
                listOf(ChorusSpan(86_000, 110_000), ChorusSpan(132_600, 165_400), ChorusSpan(161_800, 190_500)),
                InsightSource.Local
            )), 200_000L
        ))
        val ordered = swell.marks.sortedBy { it.start }
        assertEquals(4, ordered.size)
        assertTrue(ordered.zipWithNext().all { (a, b) -> a.end <= b.start })
        assertTrue(ordered.all { it.peak in it })
    }

    @Test
    fun tappingAnyMarkStartsFromItsOwnBeginning() {
        val accent = ChorusAccent(several, emptyList()) { 1f }
        assertEquals(0.1f, accent.resolveTap(0.15f, progress = 0.45f), 1e-6f)
        assertEquals(0.56f, accent.resolveTap(0.6f, progress = 0.45f), 1e-6f)
        assertEquals(0.15f, accent.resolveTap(0.15f, progress = 0.12f), 0f)
    }

    @Test
    fun spectrumCoversTheWholeWidthAndKeepsTheRemainder() {
        val moods = listOf(MusicMood.Sad to 0.5f, MusicMood.Happy to 0.3f, MusicMood.Calm to 0.2f)
            .map { (mood, share) -> MoodListening(mood, 0L, share, emptyList()) }
        val full = spectrumBands(moods, limit = 6)
        assertEquals(1f, full.last().end, 0f)
        assertEquals(0.5f, full.first().end, 1e-5f)
        val cut = spectrumBands(moods, limit = 2)
        assertNull(cut.last().mood)
        assertEquals(0.8f, cut.last().start, 1e-5f)
        assertTrue(spectrumBands(emptyList(), 6).isEmpty())
        (0..100).forEach { assertTrue(spectrumHeightAt(full, it / 100f) in 0.2f..1f) }
    }

    @Test
    fun onlyTinyMoodsAreMergedAndNeverASingleOne() {
        fun count(vararg shares: Float) = listedMoodCount(
            shares.mapIndexed { index, share -> MoodListening(MusicMood.entries[index], 0L, share, emptyList()) }
        )
        assertEquals(0, count())
        assertEquals(9, count(0.3f, 0.2f, 0.2f, 0.1f, 0.08f, 0.05f, 0.04f, 0.015f, 0.015f))
        assertEquals(2, count(0.6f, 0.39f, 0.005f, 0.005f))
        assertEquals(3, count(0.6f, 0.395f, 0.005f))
    }
}
