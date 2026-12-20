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
    fun angerAndTranquilityRespectNegationAndWordBoundaries() {
        for (word in listOf("仇恨", "槍聲", "憎しみ", "분노", "hatred", "under attack")) {
            assertEquals(word, evidence("恐惧"), evidence(word))
        }
        assertEquals(evidence("平静"), evidence("心如止水"))
        assertEquals(evidence("平静"), evidence("peacefully"))
        assertTrue(evidence("没有仇恨", "no violence", "not under attack", "whatever", "shotgun").isEmpty())
    }

    @Test
    fun repeatedInitialsKeepDistinctCuesAndThePerLineLimit() {
        assertEquals(evidence("微笑"), evidence("不开心，但开心又开心"))
        assertEquals(evidence("开心", "开心"), evidence("笑声和笑脸，又笑开了花"))
        assertEquals(evidence("开心", "开心"), evidence("happy happy 笑声"))
        assertEquals(evidence("开心"), evidence("not happy, happy happy"))
        assertEquals(evidence("开心", "快乐"), evidence("笑脸", "笑声"))
        assertTrue(evidence("不甜甜甜", "并不开心，不开心").isEmpty())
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

    @Test
    fun recurringExpressionsInEachLanguageAddTheIntendedMood() {
        for ((cue, examples) in mapOf(
            "喜悦" to listOf("露出笑臉", "みんなの喜び", "작은 기쁨", "we smiled"),
            "思念" to listOf("心里依然牵挂", "あの頃のこと", "오래된 그리움", "come back to me"),
            "孤单" to listOf("只剩自己", "今夜は一人きり", "이 외로움", "no one cares"),
            "悲伤" to listOf("一阵心酸", "ひと晩泣いた", "눈물이 나", "I cried"),
            "治愈" to listOf("给你安慰", "ぬくもりを感じる", "따뜻한 손", "better days ahead")
        )) {
            for (line in examples) assertEquals(line, evidence(cue), evidence(line))
        }
    }

    @Test
    fun partingIsNotACommandToStopFeelingSad() {
        for (line in listOf("我为离别难过", "我為離別難過", "告别难过", "分別難過", "特别难过", "離別很難過")) {
            assertEquals(line, evidence("难过"), evidence(line))
        }
        for (line in listOf("别难过", "別難過", "你别难过", "告別後別難過")) {
            assertEquals(line, evidence("温暖"), evidence(line))
        }
    }

    @Test
    fun comfortingPhrasesDoNotAlsoVoteForFearSadnessOrLoneliness() {
        val comfort = evidence("温暖")
        for (line in listOf("别害怕", "別難過", "不要伤心", "别哭了", "don't be afraid", "you’re not alone")) {
            assertEquals(line, comfort, evidence(line))
        }
        assertEquals(evidence("勇敢"), evidence("don't give up"))
        assertEquals(evidence("狂欢"), evidence("we were excited"))
        assertEquals(evidence("害怕"), evidence("不再开心，仍然害怕"))
    }

    @Test
    fun expandedVocabularyStillRespectsNearbyNegationAndPhraseBoundaries() {
        for (line in listOf(
            "我并不害怕", "沒有勇氣", "不再牵挂", "并没有失望", "幸せじゃない", "勇気がない", "안 행복한",
            "I am not excited", "never really smiled", "unknown winner99", "think of yourself", "hopeful123"
        )) assertTrue(line, evidence(line).isEmpty())
    }

    @Test
    fun quotesCanWrapWordsAndPhrasesWithoutBreakingNegationOrContractions() {
        assertEquals(evidence("浪漫"), evidence("'in love'"))
        assertEquals(evidence("治愈"), evidence("‘don’t worry’"))
        assertEquals(evidence("孤独"), evidence("'no one cares'"))
        for (line in listOf(
            "'not happy'", "not 'very' happy", "not 'in love'", "I don't 'love you'", "isn't ‘happy’", "in love's shadow",
            "不必害怕", "无需担心", "無需害怕", "无烦恼", "無煩惱"
        )) assertTrue(line, evidence(line).isEmpty())
    }
}
