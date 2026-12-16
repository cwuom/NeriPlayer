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
    fun heartbreakWordsPullAGentleSongTowardsSadness() {
        val gentle = MoodCues(arousal = 0.36f, valence = 0.48f, bpm = 72)
        val plain = MoodClassifier.classify(gentle, emptyMap())
        val sad = MoodClassifier.classify(gentle, mapOf(MusicMood.Sad to 0.8f, MusicMood.Heartbroken to 0.6f))
        assertTrue("$plain", plain.none { it.mood == MusicMood.Sad })
        assertEquals(MusicMood.Sad, sad.first().mood)
    }
}
