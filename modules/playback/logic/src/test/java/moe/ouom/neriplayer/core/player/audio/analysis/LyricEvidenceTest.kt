package moe.ouom.neriplayer.core.player.audio.analysis

import moe.ouom.neriplayer.data.model.insight.MusicMood
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricEvidenceTest {
    private fun lines(vararg text: String) = text.mapIndexed { index, value -> TimedLyric(index * 4_000L, value) }

    private val calm = MoodCues(arousal = 0.4f, valence = 0.4f, bpm = 80)

    @Test
    fun englishWordsMatchWholeWordsOnly() {
        assertTrue(LyricMoodLexicon.evidence(lines("a gladiator in the arena")).isEmpty())
        assertTrue(MusicMood.Happy in LyricMoodLexicon.evidence(lines("so glad you came")))
    }

    @Test
    fun negationSuppressesTheMatchWithoutInventingAnOppositeMood() {
        val negated = listOf(
            "不微笑", "不得微笑", "不开心", "不開心", "並不太快樂", "并不太开心", "不是很快乐", "一点也不开心", "我不再孤独", "没有希望也没有眼泪",
            "not happy", "not at all happy", "I’m NOT so happy", "isn't very happy", "never sad",
            "I can't smile", "no more tears", "without hope", "大丈夫じゃない"
        )
        for (line in negated) {
            assertTrue(line, LyricMoodLexicon.evidence(lines(line)).isEmpty())
        }
    }

    @Test
    fun negationStaysLocalAndKeepsLaterAssertions() {
        val happy = LyricMoodLexicon.evidence(lines("happy"))
        for (line in listOf(
            "不开心，但今天很开心", "不是不开心", "不得不微笑", "不能不微笑", "特别开心", "not unhappy, happy", "not not happy",
            "快樂", "not\nhappy", "不\n开心", "not only happy", "not sad but happy", "never sad. happy", "not happy, happy", "no! happy"
        )) {
            assertEquals(line, happy, LyricMoodLexicon.evidence(lines(line)))
        }
        assertEquals(happy, LyricMoodLexicon.evidence(lines("not", "happy")))
    }

    @Test
    fun modifiersKeepNegationLocalToTheNextFewWords() {
        val happy = LyricMoodLexicon.evidence(lines("happy"))
        assertTrue(LyricMoodLexicon.evidence(lines("not\tat all very happy")).isEmpty())
        assertEquals(happy, LyricMoodLexicon.evidence(lines("not at all very very happy")))
        assertEquals(happy, LyricMoodLexicon.evidence(lines("not at all\rhappy")))
        assertEquals(happy, LyricMoodLexicon.evidence(lines("isn't ever not happy")))
    }

    @Test
    fun fixedPhrasesRetainTheirOwnMeaningAndCountOnce() {
        for ((line, mood) in listOf(
            "不放弃" to MusicMood.Passionate, "别怕" to MusicMood.Healing, "不爱我" to MusicMood.Heartbroken,
            "没有人懂" to MusicMood.Lonely, "星空" to MusicMood.Dreamy
        )) {
            assertEquals(
                line,
                LyricMoodLexicon.evidence(lines("happy")).getValue(MusicMood.Happy),
                LyricMoodLexicon.evidence(lines(line)).getValue(mood)
            )
        }
    }

    @Test
    fun repeatingOneLineDoesNotKeepAddingEvidence() {
        val twice = LyricMoodLexicon.evidence(lines("我很想念你", "我很想念你"))
        val often = LyricMoodLexicon.evidence(lines(*Array(12) { "我很想念你" }))
        assertEquals(twice, often)
    }

    @Test
    fun lyricsPromoteAPlausibleMood() {
        val plain = MoodClassifier.classify(calm, emptyMap())
        val longing = MoodClassifier.classify(calm, mapOf(MusicMood.Longing to 0.9f))
        assertEquals(MusicMood.Longing, longing.first().mood)
        val before = plain.firstOrNull { it.mood == MusicMood.Longing }?.weight ?: 0f
        assertTrue(longing.first().weight > before)
    }

    @Test
    fun lyricsCannotTurnALoudFastSongSad() {
        val club = MoodCues(arousal = 0.92f, valence = 0.7f, bpm = 128)
        val moods = MoodClassifier.classify(club, mapOf(MusicMood.Sad to 1f, MusicMood.Melancholy to 1f))
        assertTrue("$moods", moods.none { it.mood == MusicMood.Sad || it.mood == MusicMood.Melancholy })
    }

    @Test
    fun severalKindsOfSadLyricsCannotInventTensionInDanceMusic() {
        val dance = MoodCues(arousal = 0.92f, valence = 0.70f, bpm = 128)
        val evidence = listOf(
            MusicMood.Sad, MusicMood.Melancholy, MusicMood.Heartbroken, MusicMood.Lonely, MusicMood.Longing
        ).associateWith { 0.8f }
        val moods = MoodClassifier.classify(dance, evidence)
        assertTrue("$moods", moods.none { it.mood == MusicMood.Tense })
        assertTrue("$moods", moods.first().mood in setOf(MusicMood.Energetic, MusicMood.Euphoric))
    }

    @Test
    fun lyricsAboutFearCanDistinguishTensionFromExcitement() {
        val fast = MoodCues(arousal = 0.79f, valence = 0.51f, bpm = 132)
        val evidence = LyricMoodLexicon.evidence(lines("恐惧", "逃离深渊", "危险"))
        assertEquals(MusicMood.Tense, MoodClassifier.classify(fast, evidence).first().mood)
    }

    @Test
    fun strongTensionCanOutweighBrightTimbreButOneWordCannot() {
        val fast = MoodCues(arousal = 0.80f, valence = 0.72f, bpm = 130)
        val weak = mapOf(MusicMood.Energetic to 0.27f, MusicMood.Passionate to 0.4f, MusicMood.Tense to 0.27f)
        assertTrue(MoodClassifier.classify(fast, weak).first().mood != MusicMood.Tense)
        val strong = weak + (MusicMood.Tense to 0.8f)
        assertEquals(MusicMood.Tense, MoodClassifier.classify(fast, strong).first().mood)
        val quiet = MoodCues(arousal = 0.24f, valence = 0.40f, bpm = 66)
        assertTrue(MoodClassifier.classify(quiet, strong).none { it.mood == MusicMood.Tense })
    }

    @Test
    fun heartbreakWordsPullAGentleSongTowardsSadness() {
        val gentle = MoodCues(arousal = 0.36f, valence = 0.48f, bpm = 72)
        val plain = MoodClassifier.classify(gentle, emptyMap())
        val sad = MoodClassifier.classify(gentle, mapOf(MusicMood.Sad to 0.8f, MusicMood.Heartbroken to 0.6f))
        assertTrue("$plain", plain.none { it.mood == MusicMood.Sad })
        assertEquals(MusicMood.Sad, sad.first().mood)
    }
}
