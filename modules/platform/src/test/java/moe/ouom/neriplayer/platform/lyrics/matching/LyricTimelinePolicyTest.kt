package moe.ouom.neriplayer.platform.lyrics.matching

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricTimelinePolicyTest {

    @Test
    fun collapsedJapaneseLyricsAreConvertedToPlainText() {
        val rawLyrics = """
            [00:00.00]凍えてる 心の中を
            [00:00.00]覗くたびに突き放して
            [00:00.00]遠い空の向こう側で
            [00:00.00]誰でも 同じ
        """.trimIndent()

        assertTrue(hasCollapsedTimedLyricTimeline(rawLyrics))
        assertFalse(isUsableTimedLyricTimeline(rawLyrics))
        assertEquals(
            """
                凍えてる 心の中を
                覗くたびに突き放して
                遠い空の向こう側で
                誰でも 同じ
            """.trimIndent(),
            extractPlainLyricsFromCollapsedTimedLyrics(rawLyrics)
        )
    }

    @Test
    fun timedLyricsWithProgressRemainUsable() {
        val rawLyrics = """
            [00:00.00]First line
            [00:12.50]Second line
            [00:25.00]Third line
        """.trimIndent()

        assertFalse(hasCollapsedTimedLyricTimeline(rawLyrics))
        assertTrue(isUsableTimedLyricTimeline(rawLyrics))
    }

    @Test
    fun shortZeroTimestampLyricRemainsCompatible() {
        assertTrue(isUsableTimedLyricTimeline("[00:00.00]Instrumental"))
    }

    @Test
    fun onlyNonBlankLinesWithValidTimesCountTowardsCollapse() {
        val ignored = "[00:59.900] [00:09]\n[00:60]overflow\n[10,20](10,20,0)word\nuntimed"
        val two = "$ignored\n[00:00.5][00:00.50]one\n[00:00.500]two"
        assertFalse(isUsableTimedLyricTimeline(ignored))
        assertFalse(hasCollapsedTimedLyricTimeline(ignored))
        assertTrue(isUsableTimedLyricTimeline(two))
        assertFalse(hasCollapsedTimedLyricTimeline(two))
        assertTrue(hasCollapsedTimedLyricTimeline("$two\n[00:99][00:00:5]three"))
    }

    @Test
    fun progressWithinOneLineOrAtTheEndOfALongTrackKeepsItsTimeline() {
        val repeated = List(300) { "[00:10]line $it" }.joinToString("\n")
        assertTrue(hasCollapsedTimedLyricTimeline(repeated))
        for (lyrics in listOf("[00:11][00:10]start\n$repeated", "$repeated\n[00:10][00:10.001]end")) {
            assertTrue(isUsableTimedLyricTimeline(lyrics))
            assertFalse(hasCollapsedTimedLyricTimeline(lyrics))
        }
    }
}
