package moe.ouom.neriplayer.ui.screen.tab.library.roaming

import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.insight.InsightSource
import moe.ouom.neriplayer.data.model.insight.MoodShare
import moe.ouom.neriplayer.data.model.insight.MusicMood
import moe.ouom.neriplayer.data.model.insight.TrackMood
import moe.ouom.neriplayer.data.roaming.RoamingCatalog
import moe.ouom.neriplayer.data.roaming.RoamingFeeling
import moe.ouom.neriplayer.data.roaming.RoamingScene
import moe.ouom.neriplayer.data.roaming.of
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 音柱的高度，转盘上字的排法，选项行什么时候滚 */
class MoodBarsTest {
    private val bars = 0 until STAGE_BARS

    private fun heights(feeling: RoamingFeeling?, phase: Float = 0f, flow: Float = 0f) =
        MoodBars.of(feeling).let { mood -> bars.map { mood.heightAt(it, phase, flow) } }

    @Test
    fun `every mood fills the picture and ends in a point on both sides`() {
        for (feeling in StageMoods) {
            val heights = heights(feeling)
            assertTrue("$feeling reaches ${heights.max()}", heights.max() in 0.6f..1f)
            assertTrue("$feeling starts at ${heights.first()}", heights.first() < 0.4f && heights.last() < 0.4f)
            assertTrue("no gap in between", heights.subList(1, heights.size - 1).all { it > 0.02f })
        }
    }

    @Test
    fun `moods that feel different look different`() {
        assertNotEquals(heights(RoamingFeeling.ENERGETIC), heights(RoamingFeeling.SAD))
        assertNotEquals(heights(RoamingFeeling.SAD), heights(RoamingFeeling.CALM))
        assertTrue("a calm song stays lower", heights(RoamingFeeling.CALM).max() < heights(RoamingFeeling.ENERGETIC).max())
    }

    @Test
    fun `the flow never leaves the picture and repeats without a jump`() {
        for (feeling in StageMoods) {
            val still = heights(feeling)
            for (step in 0..40) heights(feeling, step / 40f, flow = 1f).zip(still).forEach { (moving, rest) -> assertTrue(moving in 0f..rest + 0.001f) }
            heights(feeling, 0f, 1f).zip(heights(feeling, 1f, 1f)).forEach { (start, end) -> assertEquals(start, end, 0.001f) }
            assertNotEquals(heights(feeling), heights(feeling, 0.3f, 1f))
            assertEquals("nothing moves while it rests", heights(feeling), heights(feeling, 0.3f, 0f))
        }
    }

    @Test
    fun `quieter scenes have lower bars`() {
        val scenes = listOf(RoamingScene.WORKOUT, RoamingScene.COMMUTE, RoamingScene.CAFE, RoamingScene.STUDY, RoamingScene.SLEEP)
        assertEquals(scenes.map(::energyOf).sortedDescending(), scenes.map(::energyOf))
        assertEquals("all of them are covered", RoamingScene.entries.toSet(), scenes.toSet())
    }

    @Test
    fun `rising and the starting wave end where they should`() {
        for (bar in bars) {
            assertEquals(0f, risenAt(bar, STAGE_BARS, 0f), 0f)
            assertEquals(1f, risenAt(bar, STAGE_BARS, 1f), 0.0001f)
            assertEquals(0f, surgeAt(bar, STAGE_BARS, 0f), 0.0001f)
            assertEquals(0f, surgeAt(bar, STAGE_BARS, 1f), 0.0001f)
        }
        assertTrue("from left to right", risenAt(0, STAGE_BARS, 0.3f) > risenAt(STAGE_BARS - 1, STAGE_BARS, 0.3f))
        assertTrue(surgeAt(0, STAGE_BARS, 0.1f) > 0f && surgeAt(STAGE_BARS - 1, STAGE_BARS, 0.1f) == 0f)
    }

    @Test
    fun `it speeds up and comes to rest`() {
        val motion = BarsMotion()
        assertTrue(motion.resting)
        repeat(60) { motion.advance(1 / 60f, flowing = true) }
        assertTrue(!motion.resting && motion.phase > 0.2f && motion.flow > 0.7f)
        repeat(300) { motion.advance(1 / 60f, flowing = false) }
        assertTrue(motion.resting)
    }

    @Test
    fun `one analyzed song lights one bar`() {
        fun catalog(analyzed: Int, missing: Int): RoamingCatalog<SongItem> {
            val songs = List(analyzed + missing) { SongItem(it.toLong(), "song $it", "artist", "album", 1L, 200_000L, null) }
            val calm = TrackMood(listOf(MoodShare(MusicMood.Calm, 1f)), emptyList(), source = InsightSource.Local)
            return RoamingCatalog.of(songs, songs.take(analyzed).associate { it.stableKey() to calm })
        }
        assertEquals(0f, litBarsOf(null), 0f)
        assertEquals(12f, litBarsOf(catalog(12, 300)), 0f)
        assertEquals("a small range needs fewer songs", 15f, litBarsOf(catalog(8, 12)), 0f)
        assertEquals(30f, litBarsOf(catalog(200, 0)), 0f)
    }

    @Test
    fun `only the word right before the big one stays visible`() {
        assertEquals(1f, strengthOf(3, 3f), 0f)
        assertTrue(strengthOf(2, 3f) > 0.5f && strengthOf(7, 3f) > 0.5f)
        assertEquals(0f, strengthOf(1, 3f), 0f)
        assertEquals("nothing jumps while swiping", strengthOf(1, 2f), strengthOf(1, 2.001f), 0.01f)
    }

    @Test
    fun `a row only scrolls when the chosen chip is cut off`() {
        assertEquals(null, revealing(100f, 160f, scrolled = 0, viewport = 300, lead = 20f))
        assertEquals("cut on the right", 60, revealing(260f, 320f, scrolled = 0, viewport = 300, lead = 20f))
        assertEquals("cut on the left", 80, revealing(100f, 160f, scrolled = 130, viewport = 300, lead = 20f))
        assertEquals("never before the start", 0, revealing(10f, 60f, scrolled = 30, viewport = 300, lead = 20f))
    }

    @Test
    fun `the big word moves smoothly and leaves room for the one before it`() {
        val widths = listOf(300, 200, 200, 900)
        val spots = WordSpots(widths.size)
        fun at(position: Float) = spots.arrange(position, widths, limit = 600f, start = 40f, gap = 30f)
        at(0f)
        assertEquals(40f, spots.left(0), 0.01f)
        assertEquals(1f, spots.scale(0), 0.01f)
        assertEquals(SMALL_WORD, spots.scale(1), 0.01f)
        at(1f)
        assertEquals("the word before it is small and still in view", 40f, spots.left(0), 0.01f)
        assertEquals(40f + 300 * SMALL_WORD + 30f, spots.left(1), 0.01f)
        assertEquals(1, spots.at(spots.left(1) + 5f))
        assertEquals(0, spots.at(-10f))
        at(3f)
        assertEquals("a very long word shrinks to fit", 600f, 900 * spots.scale(3), 0.01f)
        assertEquals(40f, spots.left(3), 0.01f)
        var before: Float? = null
        for (step in 0..300) {
            at(step / 100f)
            val left = spots.left(1)
            before?.let { assertTrue("jumped ${left - it}", kotlin.math.abs(left - it) < 8f) }
            before = left
        }
    }
}
