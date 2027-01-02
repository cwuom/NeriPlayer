package moe.ouom.neriplayer.data.roaming

import kotlin.random.Random
import moe.ouom.neriplayer.data.model.insight.InsightSource
import moe.ouom.neriplayer.data.model.insight.MoodShare
import moe.ouom.neriplayer.data.model.insight.MusicMood
import moe.ouom.neriplayer.data.model.insight.TrackMood
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RoamingTrackTest {
    private fun track(name: String, lyric: String? = null, tags: List<String> = emptyList(), artist: String = "artist") =
        RoamingTrack.of(name, name, TrackMood(emptyList(), tags, source = InsightSource.Netease), RoamingWords(listOf(name), artist, lyric))

    private fun language(text: String) = languageOf(text)

    @Test
    fun `tags titles and notices all mark instrumental music`() {
        assertTrue(track("River", tags = listOf("轻音乐-钢琴")).instrumental)
        assertTrue(track("My Song (Instrumental)").instrumental)
        assertTrue(track("花束 (Off Vocal)").instrumental)
        assertTrue(track("晴天 伴奏").instrumental)
        assertTrue(track("River", "[00:00.00]作曲 : Someone\n[00:05.00]纯音乐，请欣赏").instrumental)
    }

    @Test
    fun `instrumental music is a kind of its own and not a genre as well`() {
        assertEquals(setOf("古典"), track("River", tags = listOf("纯音乐", "轻音乐-钢琴", "古典")).genres)
    }

    @Test
    fun `songs with words are not instrumental`() {
        assertFalse(track("Instant Crush").instrumental)
        assertFalse("nothing is known about the lyrics", track("River").instrumental)
        assertFalse(track("晴天", "[00:00.00]作曲 : 周某\n[00:29.00]故事的小黄花\n[00:32.00]从出生那年就飘着").instrumental)
    }

    @Test
    fun `instrumental music belongs to no language`() {
        val piano = track("雨の日", tags = listOf("纯音乐"))
        assertTrue(piano.isOf(RoamingKind.Instrumental))
        assertFalse(piano.isOf(RoamingKind.Language(RoamingLanguage.JAPANESE)))
        assertTrue(track("雨の日").isOf(RoamingKind.Language(RoamingLanguage.JAPANESE)))
    }

    @Test
    fun `the lyrics decide the language before the title does`() {
        assertEquals(RoamingLanguage.CHINESE, track("Hello", "[00:10.00]今天的风很轻\n[00:14.00]我们走到海边").language)
        assertEquals(RoamingLanguage.WESTERN, track("晴天", "[00:10.00]Walking along the river tonight").language)
        assertEquals("the title is all there is", RoamingLanguage.CHINESE, track("今天的风", artist = "某人").language)
    }

    @Test
    fun `times are taken out of a line and nothing else is`() {
        val timing = Regex("""\[[^]]*]|<[^>]*>|\(\d+,\d+(?:,\d+)?\)""")
        val lines = listOf(
            "", "plain", "[00:10.00]今天的风", "[00:10.00][00:20.00] twice", "<00:10.00>word <00:10.50>by word", "(0,200)今(200,180,0)天",
            "(live) version", "(1)", "(1,2", "(1,2,3,4)", "(1,)", "(,2)", "[never closed", "<3 you", "a]b>c)", "[a<b]c>", "((1,2)", "(1,2)(3,4,5)"
        )
        for (line in lines) assertEquals(line, timing.replace(line, ""), withoutTiming(line))

        // 各种凑不成对的括号，结果都要和按格式写的规则一样
        val random = Random(20270103)
        repeat(20_000) {
            val line = String(CharArray(random.nextInt(24)) { "[]<>(),,0129ab 风".random(random) })
            assertEquals(line, timing.replace(line, ""), withoutTiming(line))
        }
    }

    @Test
    fun `languages are told apart by their script`() {
        assertEquals(RoamingLanguage.JAPANESE, language("夜空に咲く花が散る前に"))
        assertEquals(RoamingLanguage.KOREAN, language("오늘 밤 바다 위로 Shine"))
        assertEquals(RoamingLanguage.CHINESE, language("风吹过山谷 oh yeah"))
        assertEquals("a few credits do not make it Chinese", RoamingLanguage.WESTERN, language("作曲 : Alex\nI was walking home in the pouring rain and singing"))
        assertNull(language("1234 !!"))
    }

    @Test
    fun `only the family of a genre is kept`() {
        assertEquals(setOf("流行", "爵士"), track("a", tags = listOf("流行-华语流行", "流行-欧美流行", " 爵士 ", "-")).genres)
    }

    @Test
    fun `a scene named by the platform counts at once and is not listed as a genre`() {
        val track = track("Night Rain", tags = listOf("安静读书", "助眠", "民谣"))
        assertEquals(setOf("民谣"), track.genres)
        assertEquals(1f, RoamingScene.STUDY.fit(track, moodChosen = false))
        assertEquals(1f, RoamingScene.SLEEP.fit(track, moodChosen = false))
        assertEquals("nothing else is known about it", 0f, RoamingScene.WORKOUT.fit(track, moodChosen = false))
    }

    @Test
    fun `each scene takes the moods that suit it`() {
        fun suited(scene: RoamingScene) = MusicMood.entries.filterTo(HashSet()) { mood ->
            val track = RoamingTrack.of(
                "key", "song", TrackMood(listOf(MoodShare(mood, 1f)), source = InsightSource.Local), RoamingWords(listOf("Instrumental"), "artist")
            )
            scene.fit(track, moodChosen = false) >= 0.9f
        }
        val quiet = setOf(MusicMood.Calm, MusicMood.Relaxed, MusicMood.Healing, MusicMood.Dreamy)
        assertEquals(quiet, suited(RoamingScene.SLEEP))
        assertEquals(quiet + setOf(MusicMood.Romantic, MusicMood.Sweet), suited(RoamingScene.STUDY))
        assertEquals(setOf(MusicMood.Sweet, MusicMood.Romantic, MusicMood.Healing, MusicMood.Relaxed), suited(RoamingScene.CAFE))
        assertEquals(
            setOf(MusicMood.Happy, MusicMood.Energetic, MusicMood.Euphoric, MusicMood.Passionate, MusicMood.Confident),
            suited(RoamingScene.WORKOUT)
        )
        assertEquals(
            setOf(MusicMood.Happy, MusicMood.Energetic, MusicMood.Passionate, MusicMood.Confident, MusicMood.Sweet, MusicMood.Romantic),
            suited(RoamingScene.COMMUTE)
        )
    }
}
