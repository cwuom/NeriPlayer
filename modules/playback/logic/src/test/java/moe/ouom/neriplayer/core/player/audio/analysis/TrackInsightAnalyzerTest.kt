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

    /** 采样率 [rate] 的 [seconds] 秒音频，从 [soundFrom] 秒起才有声音。 */
    private fun tone(rate: Int, seconds: Int, soundFrom: Int, varyPitch: Boolean = false): TrackFeatures {
        val extractor = TrackFeatureExtractor(rate)
        val block = rate / 10
        repeat(seconds * 10) { part ->
            val level = if (part >= soundFrom * 10) 0.4f else 0f
            val step = if (varyPitch && part / 160 % 2 == 0) 0.72f else 0.12f
            val samples = FloatArray(block) { level * kotlin.math.sin((part * block + it) * step) }
            extractor.push(samples, FloatArray(block), block)
        }
        return extractor.finish()
    }

    @Test
    fun steadyPcmTonesAndStationaryNoiseDoNotAcquireMoodOrTempo() {
        for (rate in listOf(44_100, 48_000)) {
            for (hz in listOf(0, 220, 440, 880)) {
                val random = java.util.Random(440L)
                val extractor = TrackFeatureExtractor(rate)
                val block = rate / 20
                val side = FloatArray(block)
                repeat(32 * 20) { part ->
                    val samples = FloatArray(block) {
                        val phase = 2.0 * kotlin.math.PI * hz * (part * block + it) / rate
                        val value = if (hz == 0) random.nextDouble() - 0.5 else 0.6 * kotlin.math.sin(phase)
                        Math.round(32768.0 * value) / 32768f
                    }
                    extractor.push(samples, side, block)
                }
                val analysis = requireNotNull(
                    TrackInsightAnalyzer.analyze(
                        extractor.finish(), listOf(TimedLyric(0L, "happy")), "", InsightParts(chorus = false, mood = true)
                    )
                )
                assertNull("rate=$rate hz=$hz", analysis.mood)
            }
        }
    }

    @Test
    fun aShortSoundInsideASilentFileCannotSupplyEnoughMusicalEvidence() {
        val features = tone(22_050, seconds = 60, soundFrom = 58)
        assertNull(requireNotNull(TrackInsightAnalyzer.analyze(features, emptyList(), "")).mood)
    }

    @Test
    fun missingOrInvalidAcousticMeasurementsCannotBeScoredFromLyricsAlone() {
        val features = pop(verse(), chorus()).features()
        val lyrics = listOf(TimedLyric(0L, "happy"))
        val wanted = InsightParts(chorus = false, mood = true)
        fun mood() = requireNotNull(TrackInsightAnalyzer.analyze(features, lyrics, "", wanted)).mood

        assertNotNull(mood())
        val index = features.cellCount / 2
        for (values in listOf(features.centroid, features.loudness)) {
            val saved = values[index]
            values[index] = Float.NaN
            assertNull(mood())
            values[index] = Float.NEGATIVE_INFINITY
            assertNull(mood())
            values[index] = saved
        }
        features.centroid.fill(0f)
        assertNull(mood())
    }

    @Test
    fun quietInstrumentalWithChangingNotesStillHasAMood() {
        val quiet = SongSection(16, verseChords, verseTune, 0.001f, drums = false)
        assertNotNull(analyze(pop(quiet)).mood)
    }

    @Test
    fun silenceHasNeitherChorusNorMood() {
        val found = requireNotNull(TrackInsightAnalyzer.analyze(tone(22_050, seconds = 60, soundFrom = 60), emptyList(), ""))
        assertNull(found.chorus)
        assertNull(found.mood)
    }

    /** 大半是空白的文件，中位响度落在静音上，曾把静音也算作有声。 */
    @Test
    fun digitalSilenceIsNeverAudible() {
        val features = tone(22_050, seconds = 60, soundFrom = 45)
        val audible = IntensityAnalyzer.audibleRange(features)
        assertEquals(45f, audible.first * features.cellSeconds, 1f)
        assertEquals(features.cellCount - 1, audible.last)
    }

    /** 6 kHz 的录音频谱只到 3 kHz，够不着人声频带的上沿，曾经数组越界。 */
    @Test
    fun lowSampleRatesStayWithinTheSpectrum() {
        listOf(4_000, 6_000, 8_000).forEach { rate ->
            assertNotNull("$rate", TrackInsightAnalyzer.analyze(tone(rate, seconds = 120, soundFrom = 0), emptyList(), ""))
        }
    }

    /** 2 kHz 时一格长达 4 秒，测速和找段落边界都只剩一两格可用，曾经越界或除以零。 */
    @Test
    fun oneCellMayLastSeveralSeconds() {
        listOf(1_000, 2_000).forEach { rate ->
            val steady = tone(rate, seconds = 480_000 / rate, soundFrom = 30)
            assertNull("$rate", requireNotNull(TrackInsightAnalyzer.analyze(steady, emptyList(), "")).mood)
            val notes = tone(rate, seconds = 480_000 / rate, soundFrom = 30, varyPitch = true)
            val sounding = requireNotNull(TrackInsightAnalyzer.analyze(notes, emptyList(), ""))
            assertNotNull("$rate", sounding.mood)
            val spans = sounding.chorus?.let { it.others + it.main }.orEmpty()
            assertTrue("$rate $spans", spans.all { it.confidence in 0f..1f })
            val silent = requireNotNull(TrackInsightAnalyzer.analyze(tone(rate, seconds = 480_000 / rate, soundFrom = 480), emptyList(), ""))
            assertNull("$rate", silent.chorus)
            assertNull("$rate", silent.mood)
        }
    }

    /** 歌词给不出窗口时由声音接手，不能因此没有结论。 */
    @Test
    fun crammedLyricsDoNotHideTheChorus() {
        val song = pop(intro(), verse(), chorus(), verse(), chorus())
        val lyrics = List(12) { line(it * 0.11f + it % 3 * 0.05f, "第${it}句各不相同") }
        assertEquals(analyze(song).chorus, analyze(song, lyrics).chorus)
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
        fun checkpoints(parts: InsightParts): Int {
            var count = 0
            TrackInsightAnalyzer.analyze(features, emptyList(), "", parts) { count++ }
            return count
        }
        var remaining = 20
        assertThrows(IllegalStateException::class.java) {
            TrackInsightAnalyzer.analyze(features, emptyList(), "") { check(remaining-- > 0) }
        }
        assertTrue("测速途中也要能停下", checkpoints(InsightParts(chorus = false, mood = true)) > 100)
        assertTrue("给候选打分途中也要能停下", checkpoints(InsightParts(chorus = true, mood = false)) > features.cellCount)
    }

    @Test
    fun theTitleIsAWeakFallbackOnlyWhenLyricsAreMissing() {
        // 小调主歌接大调副歌：只凭声音时快乐不会占满，才看得出题目和歌词各推了多少
        val minor = SongSection(8, listOf(0, 8, 5, 7), listOf(0, 3, 2, 0), 0.5f, drums = true, minor = true)
        val track = SyntheticSong(108f, listOf(minor, chorus(0.7f))).features()
        val wanted = InsightParts(chorus = false, mood = true)
        fun read(title: String, vararg lyrics: String) = requireNotNull(
            TrackInsightAnalyzer.analyze(track, lyrics.map { line(0f, it) }, title, wanted)?.mood
        )
        fun happy(mood: TrackMood) = mood.moods.firstOrNull { it.mood == MusicMood.Happy }?.weight ?: 0f
        val plain = read("")
        val title = read("【MV】喜悅 (Sad Remix)")
        val sung = read("", "喜悅")
        assertTrue("$plain $title $sung", happy(plain) < happy(title) && happy(title) < happy(sung))
        assertEquals(title, read("喜悅", "  "))
        assertEquals(plain, read("Song [Happy Mix]"))
        assertEquals(plain, read("Song (Live (Acoustic) 喜悅)"))
        assertEquals(plain, read("Song【Live（[Acoustic] 喜悅）傷心】"))
        assertEquals(title, read("Song (Live [Sad Remix] 喜悅"))
        assertEquals(title, read("【傷心】喜悅 (Live (Sad))"))
        assertEquals(plain, read("不開心"))
        assertEquals(plain, read("喜悅", "並不開心"))
        assertEquals(sung, read("喜悅", "喜悅"))
        assertNull(TrackInsightAnalyzer.analyze(tone(22_050, 32, 0), emptyList(), "喜悅", wanted)?.mood)
    }

    @Test
    fun brightDenseUnaccentedOnsetsRaiseArousalWithoutImplyingJoy() {
        val track = pop(verse(), chorus()).features()
        track.fineChroma.fill(0f)
        track.moodOnset.fill(0f)
        val gaps = intArrayOf(5, 7, 4, 8, 6, 9, 5, 4, 7, 8, 5, 6, 4)
        var index = 0
        var pulse = 0
        while (index < track.moodOnset.size) {
            track.moodOnset[index] = 0.25f
            index += gaps[pulse++ % gaps.size]
        }
        fun withCentroid(hz: Float): MoodCues {
            track.centroid.fill(hz)
            return requireNotNull(MoodCueReader.read(track))
        }
        val neutral = withCentroid(1_800f)
        val bright = withCentroid(3_000f)
        assertTrue(bright.arousal > neutral.arousal)
        assertTrue(bright.valence < neutral.valence)
        track.moodOnset.fill(0f)
        for (i in track.moodOnset.indices step 6) track.moodOnset[i] = 0.25f
        assertTrue(withCentroid(3_000f).valence > withCentroid(1_800f).valence)
    }

    @Test
    fun fasterEvenPulsesRaiseArousalWithoutMakingTheSameHarmonyHappier() {
        val track = pop(verse(), chorus()).features()
        fun withPulse(period: Int): MoodCues {
            track.moodOnset.fill(0f)
            for (index in track.moodOnset.indices step period) track.moodOnset[index] = 1f
            return requireNotNull(MoodCueReader.read(track))
        }
        val slow = withPulse(16)
        val fast = withPulse(12)
        assertTrue("$slow $fast", requireNotNull(fast.bpm) > requireNotNull(slow.bpm))
        assertTrue("$slow $fast", fast.arousal > slow.arousal)
        assertEquals(slow.valence, fast.valence, 1e-4f)
    }

    @Test
    fun inputGainKeepsTheMoodRankingWeightsAndBeat() {
        val song = pop(verse(), chorus())
        val wanted = InsightParts(chorus = false, mood = true)
        fun at(gain: Float) = requireNotNull(
            TrackInsightAnalyzer.analyze(song.features(gain = gain), emptyList(), "", wanted)?.mood
        )
        val original = at(1f)
        for (gain in listOf(0.5011872f, 0.2511886f, 0.0630957f)) {
            val quieter = at(gain)
            assertEquals(original.bpm, quieter.bpm)
            assertEquals(original.moods.map { it.mood }, quieter.moods.map { it.mood })
            original.moods.zip(quieter.moods).forEach { (expected, actual) ->
                assertEquals(expected.weight, actual.weight, 0.001f)
            }
        }
    }

    @Test
    fun invalidHarmonicityOrChromaCannotEmitNonFiniteMoodCoordinates() {
        val track = pop(verse(), chorus()).features()
        assertNotNull(MoodCueReader.read(track))
        val saved = track.harmonicity.copyOf()
        track.harmonicity.fill(Float.NaN)
        assertNull(MoodCueReader.read(track))
        saved.copyInto(track.harmonicity)
        track.fineChroma.fill(Float.NaN)
        assertNull(MoodCueReader.read(track))
    }

    @Test
    fun triadSupportIsNeutralWithoutNotesAndChangesSignWithTheThird() {
        val track = pop(verse()).features()
        track.fineChroma.fill(0f)
        assertEquals(0f, Tonality.triadBalance(track, intArrayOf()), 0f)
        assertEquals(0f, Tonality.triadBalance(track, intArrayOf(0)), 0f)
        for (pitch in listOf(0, 4, 7)) track.fineChroma[pitch * 3] = 1f
        assertTrue(Tonality.triadBalance(track, intArrayOf(0)) > 0f)
        track.fineChroma[4 * 3] = 0f
        track.fineChroma[3 * 3] = 1f
        assertTrue(Tonality.triadBalance(track, intArrayOf(0)) < 0f)
    }

    @Test
    fun aSlowMinorProgressionLeadsWithLonelinessWithoutLyrics() {
        val roots = listOf(0, 8, 5, 7)
        val song = SyntheticSong(
            62f,
            listOf(
                SongSection(8, roots, listOf(0, 3, 2, 0), 0.08f, drums = false, minor = true),
                SongSection(8, roots, listOf(7, 5, 3, 2), 0.40f, drums = false, minor = true)
            )
        )
        val mood = moodOf(song)
        assertEquals("$mood", MusicMood.Lonely, mood.moods.first().mood)
        assertTrue(mood.moods.all { it.weight.isFinite() && it.weight > 0f })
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
