package moe.ouom.neriplayer.core.player.audio.analysis

import moe.ouom.neriplayer.data.model.insight.MusicMood
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricVocabularyTest {
    private fun evidence(vararg lines: String) =
        LyricMoodLexicon.evidence(lines.mapIndexed { index, line -> TimedLyric(index * 4_000L, line) })

    @Test
    fun specificWordsInDifferentLanguagesGiveOneVoteForTheSameMood() {
        val samples = mapOf(
            MusicMood.Happy to listOf("喜悦", "喜悅", "うれしい", "joyful"),
            MusicMood.Energetic to listOf("活力四射", "充滿活力", "元気いっぱい", "energetic"),
            MusicMood.Euphoric to listOf("兴奋", "興奮", "大興奮", "euphoric"),
            MusicMood.Passionate to listOf("斗志", "鬥志", "燃え上がる", "passionate"),
            MusicMood.Confident to listOf("自信满满", "自信滿滿", "無敵", "confident"),
            MusicMood.Sweet to listOf("甜美", "寶貝", "かわいい", "sweetheart"),
            MusicMood.Romantic to listOf("相爱", "我愛你", "愛している", "romantic"),
            MusicMood.Healing to listOf("抚慰", "撫慰", "癒される", "comforting"),
            MusicMood.Relaxed to listOf("放松", "放鬆", "ゆったり", "relaxing"),
            MusicMood.Calm to listOf("安宁", "安寧", "穏やか", "peaceful"),
            MusicMood.Dreamy to listOf("梦幻", "夢幻", "夢見る", "dreamy"),
            MusicMood.Longing to listOf("怀念", "懷念", "恋しい", "yearning"),
            MusicMood.Lonely to listOf("孤身一人", "孤獨", "ひとりきり", "loneliness"),
            MusicMood.Sad to listOf("伤心", "眼淚", "悲しかった", "sorrowful"),
            MusicMood.Heartbroken to listOf("失恋", "失戀", "失恋した", "heartache"),
            MusicMood.Melancholy to listOf("忧郁", "憂鬱", "憂うつ", "melancholy"),
            MusicMood.Tense to listOf("紧张", "緊張", "怖い", "anxious")
        )
        assertEquals(MusicMood.entries.toSet(), samples.keys)
        val single = evidence("happy").getValue(MusicMood.Happy)
        for ((mood, words) in samples) {
            for (word in words) assertEquals(word, mapOf(mood to single), evidence(word))
        }
    }

    @Test
    fun mixedScriptsRespectNegationAndWordBoundaries() {
        for (line in listOf(
            "我並不ＨＡＰＰＹ", "我不是很joyful", "not 開心", "I’m ｎｏｔ ｒｅａｌｌｙ ｈａｐｐｙ",
            "別再難過", "不要再傷心", "沒有感到孤獨", "我不會再想念一個人", "ｈａｐｐｙｌａｎｄ"
        )) assertTrue(line, evidence(line).isEmpty())
        assertEquals(evidence("happy"), evidence("不開心，但此刻很ＨＡＰＰＹ"))
        assertEquals(evidence("happy"), evidence("not sad，開心"))
        assertEquals(evidence("happy", "happy"), evidence("Happy", "ＨＡＰＰＹ", "happy"))
    }

    @Test
    fun negativeEndingsDoNotReverseFixedExpressionsOrLaterAffirmations() {
        for (line in listOf(
            "嬉しくない", "愛してない", "寂しくない", "静かじゃない", "大好きではありません", "自信がない",
            "抱きしめない", "懐かしくない", "泣きたくない", "泣いていない", "愛してるわけじゃない",
            "안 행복해", "못 뛰어올라", "사랑하지 않아", "슬프지 않아"
        )) assertTrue(line, evidence(line).isEmpty())
        assertEquals(evidence("不放弃"), evidence("諦めない"))
        assertEquals(evidence("我爱你"), evidence("愛してる"))
        assertEquals(evidence("孤独"), evidence("寂しくない、でも寂しい"))
        assertEquals(evidence("happy"), evidence("안 행복해, 이제 행복해"))
        assertEquals(evidence("happy"), evidence("그동안 행복해"))
        assertEquals(evidence("happy"), evidence("난 행복해"))
        assertTrue(evidence("난 안 행복해", "난 못 뛰어올라").isEmpty())
        assertEquals(evidence("happy"), evidence("特別開心"))
        assertEquals(evidence("我爱你"), evidence("사랑해"))
        assertEquals(evidence("想念"), evidence("보고 싶어"))
    }

    @Test
    fun englishPhrasesRespectBothWordBoundariesAndLocalNegation() {
        assertEquals(evidence("我爱你"), evidence("I love   you!"))
        assertEquals(evidence("我爱你"), evidence("I'm in love"))
        assertEquals(evidence("不放弃"), evidence("never give up"))
        assertEquals(evidence("心碎"), evidence("you broke my heart"))
        assertEquals(evidence("放松"), evidence("take it easy"))
        for (line in listOf(
            "love yourself", "begin love", "I don't love you", "I am not in love", "don't break my heart",
            "not really in love", "ＬＯＶＥ ＹＯＵ２", "my_happy_place", "happy123", "I love, you", "in love_again"
        )) assertTrue(line, evidence(line).isEmpty())
        assertEquals(evidence("我爱你"), evidence("not in love, but I love you"))
    }

    @Test
    fun commonExpressionsKeepTheirMeaningInContext() {
        for (line in listOf("无人陪伴", "沒人陪伴", "没有人陪伴", "沒有人陪伴")) {
            assertEquals(line, evidence("孤独"), evidence(line))
        }
        assertEquals(evidence("放松"), evidence("自由自在"))
        assertTrue(evidence("我独自在街上", "獨自在夜裡").isEmpty())
        assertEquals(evidence("心碎"), evidence("失去了你"))
        assertEquals(evidence("想念"), evidence("念念不忘"))
        assertEquals(evidence("思念"), evidence("忘れられない"))
        assertEquals(evidence("勇敢"), evidence("乘風破浪"))
        assertEquals(evidence("悲伤"), evidence("泣不成声"))
        assertTrue(evidence("主动感受", "並不心安", "不再想家").isEmpty())
    }

    @Test
    fun neutralWordsDoNotAddUnrelatedMoods() {
        assertTrue(evidence("tonight", "money", "forever", "一个人", "一個人", "book club", "DJ edit").isEmpty())
        assertEquals(evidence("狂欢"), evidence("we went clubbing"))
        assertEquals(evidence("狂欢"), evidence("let's go wild"))
        assertEquals(evidence("想念"), evidence("想念一个人"))
        assertEquals(evidence("想念"), evidence("想念一個人"))
        assertEquals(evidence("lonely"), evidence("lonely tonight"))
        assertEquals(evidence("dance"), evidence("dance tonight"))
        assertEquals(evidence("goodbye"), evidence("goodbye forever"))
    }
}
