package moe.ouom.neriplayer.core.player.audio.analysis

import moe.ouom.neriplayer.data.model.insight.InsightParts
import moe.ouom.neriplayer.data.model.insight.InsightSource
import moe.ouom.neriplayer.data.model.insight.MusicMood
import moe.ouom.neriplayer.data.model.insight.TrackMood
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackInsightAnalyzerTest {
    private val verseChords = listOf(0, 9, 5, 7)
    private val verseTune = listOf(0, 2, 4, 2, 5, 4, 2, 0)
    private val chorusChords = listOf(5, 7, 4, 9)
    private val chorusTune = listOf(12, 11, 9, 7, 9, 11, 12, 14)

    private fun intro() = SongSection(4, verseChords, listOf(0), 0.25f, drums = false)
    private fun verse() = SongSection(8, verseChords, verseTune, 0.45f, drums = true)
    private fun chorus(energy: Float = 0.95f) = SongSection(8, chorusChords, chorusTune, energy, drums = true)

    private fun pop(vararg sections: SongSection) = SyntheticSong(120f, sections.toList())

    private fun analyze(song: SyntheticSong, lyrics: List<TimedLyric> = emptyList()): TrackAnalysis =
        requireNotNull(TrackInsightAnalyzer.analyze(song.features(), lyrics, ""))

    private fun moodOf(song: SyntheticSong): TrackMood = requireNotNull(analyze(song).mood)

    private fun assertStart(expectedSeconds: Float, actualMs: Long, tolerance: Float = 2.5f) =
        assertEquals(expectedSeconds, actualMs / 1000f, tolerance)

    @Test
    fun repeatedLoudSectionIsTheMainChorusAndItsRepeatIsReported() {
        val song = pop(intro(), verse(), chorus(), verse(), chorus())
        val found = requireNotNull(analyze(song).chorus)
        assertEquals(InsightSource.Local, found.source)
        val starts = (found.others + found.main).map { it.startMs }.sorted()
        val expected = listOf(song.startOf(2), song.startOf(4))
        expected.forEach { start ->
            assertTrue("$start 秒处的副歌未识别: $starts", starts.any { kotlin.math.abs(it / 1000f - start) <= 2.5f })
        }
        assertTrue("主高潮应是副歌之一", expected.any { kotlin.math.abs(found.main.startMs / 1000f - it) <= 2.5f })
        assertTrue(found.main.peakMs!! in found.main.startMs..found.main.endMs)
    }

    /** 前奏进主歌同样会突然变满，曾被当成高潮。 */
    @Test
    fun entryFromQuietIntroIntoVerseIsNotTheClimax() {
        val song = pop(
            SongSection(4, verseChords, listOf(0), 0.12f, drums = false),
            SongSection(8, verseChords, verseTune, 0.62f, drums = true),
            chorus(0.95f),
            SongSection(4, verseChords, listOf(0), 0.2f, drums = false),
            SongSection(8, verseChords, verseTune, 0.62f, drums = true),
            chorus(0.95f)
        )
        val main = requireNotNull(analyze(song).chorus).main
        assertTrue(
            "主高潮落在了主歌: ${main.startMs}",
            listOf(song.startOf(2), song.startOf(5)).any { kotlin.math.abs(main.startMs / 1000f - it) <= 3f }
        )
    }

    @Test
    fun loudSoloThatNeverReturnsLosesToTheRepeatedChorus() {
        val solo = SongSection(8, listOf(2, 10, 3, 8), listOf(15, 17, 20, 18, 13, 22, 16, 19), 1f, drums = true)
        val song = pop(intro(), verse(), chorus(), solo, verse(), chorus())
        val main = requireNotNull(analyze(song).chorus).main
        assertTrue("独奏被当成了高潮", main.startMs / 1000f !in song.startOf(3) - 1f..song.startOf(3) + 9f)
    }

    @Test
    fun refrainLineSnapsTheStartToItsLyric() {
        val song = pop(intro(), verse(), chorus(), verse(), chorus())
        val bar = song.barSeconds
        val lyrics = buildList {
            listOf(1, 3).forEachIndexed { pass, section ->
                repeat(4) { add(line(song.startOf(section) + it * 2 * bar, "第${pass}段主歌第${it}句各不相同$pass$it")) }
            }
            listOf(2, 4).forEach { section ->
                repeat(4) { add(line(song.startOf(section) + 0.6f + it * 2 * bar, "每一次都唱同样的副歌第${it}句")) }
            }
        }.sortedBy(TimedLyric::startMs)
        val main = requireNotNull(analyze(song, lyrics).chorus).main
        val starts = listOf(song.startOf(2) + 0.6f, song.startOf(4) + 0.6f)
        assertStart(starts.minBy { kotlin.math.abs(it - main.startMs / 1000f) }, main.startMs, 0.05f)
    }

    @Test
    fun tooShortClipHasNoConclusion() {
        assertNull(TrackInsightAnalyzer.analyze(pop(SongSection(4, verseChords, verseTune, 0.5f, true)).features(), emptyList(), ""))
    }

    @Test
    fun silenceDoesNotInventAChorus() {
        val extractor = TrackFeatureExtractor(22_050)
        val silence = FloatArray(22_050 / 10)
        repeat(600) { extractor.push(silence, silence, silence.size) }
        assertNull(requireNotNull(TrackInsightAnalyzer.analyze(extractor.finish(), emptyList(), "")).chorus)
    }

    /** 播客与串烧没有副歌可言，自相似矩阵的内存还会随时长平方增长。 */
    @Test
    fun hourLongAudioIsNotAnalysed() {
        val cells = 10_000
        val features = TrackFeatures(
            0.37f, FloatArray(cells), FloatArray(cells * TrackFeatures.BAND_COUNT), FloatArray(cells * TrackFeatures.FINE_CHROMA),
            FloatArray(cells), FloatArray(cells), FloatArray(cells), FloatArray(cells * 16), 43f
        )
        assertNull(TrackInsightAnalyzer.analyze(features, emptyList(), ""))
    }

    @Test
    fun onlyRequestedPartsAreComputed() {
        val features = pop(intro(), verse(), chorus(), verse(), chorus()).features()
        val onlyMood = TrackInsightAnalyzer.analyze(features, emptyList(), "", InsightParts(chorus = false, mood = true))
        assertNull(onlyMood?.chorus)
        assertNotNull(onlyMood?.mood)
        val onlyChorus = TrackInsightAnalyzer.analyze(features, emptyList(), "", InsightParts(chorus = true, mood = false))
        assertNotNull(onlyChorus?.chorus)
        assertNull(onlyChorus?.mood)
    }

    @Test
    fun analysisCanBeAbandonedMidway() {
        val features = pop(intro(), verse(), chorus(), verse(), chorus()).features()
        var remaining = 20
        assertThrows(IllegalStateException::class.java) {
            TrackInsightAnalyzer.analyze(features, emptyList(), "") { check(remaining-- > 0) }
        }
    }

    @Test
    fun moodsSeparateFastBrightFromSlowDark() {
        val bright = moodOf(SyntheticSong(128f, listOf(verse(), chorus(), verse(), chorus())))
        val dark = moodOf(
            SyntheticSong(62f, listOf(
                SongSection(8, listOf(0, 8, 5, 7), listOf(0, 3, 2, 0), 0.16f, drums = false, minor = true),
                SongSection(8, listOf(0, 8, 5, 7), listOf(7, 5, 3, 2), 0.22f, drums = false, minor = true)
            ))
        )
        val lively = setOf(
            MusicMood.Happy, MusicMood.Energetic, MusicMood.Euphoric, MusicMood.Confident, MusicMood.Passionate
        )
        assertTrue("$bright", bright.moods.first().mood in lively)
        assertTrue("$dark", dark.moods.none { it.mood in lively })
        listOf(bright, dark).forEach { mood -> assertEquals(1f, mood.moods.sumOf { it.weight.toDouble() }.toFloat(), 1e-3f) }
    }

    @Test
    fun tempoDoesNotDoubleOrHalve() {
        listOf(76f, 100f, 128f).forEach { bpm ->
            val found = moodOf(SyntheticSong(bpm, listOf(verse(), chorus(), verse(), chorus()))).bpm
            assertNotNull("$bpm", found)
            assertEquals(bpm, found!!.toFloat(), 2.5f)
        }
    }

    private fun line(seconds: Float, text: String) = TimedLyric((seconds * 1000).toLong(), text)
}
