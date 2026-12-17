package moe.ouom.neriplayer.core.player.audio.analysis

import kotlin.math.exp
import moe.ouom.neriplayer.data.model.insight.MusicMood

/**
 * 歌词词义证据。
 *
 * 只收歧义小的词；中文和日文按子串匹配，英文按整词匹配，避免 “glad” 命中 “gladiator”。
 */
internal object LyricMoodLexicon {
    private const val SATURATION = 3.2f
    private const val MAX_MODIFIERS = 3

    private val phrases: Map<MusicMood, List<String>> = mapOf(
        MusicMood.Happy to listOf("开心", "開心", "快乐", "快樂", "欢笑", "微笑", "嬉しい", "楽しい", "笑顔"),
        MusicMood.Energetic to listOf("奔跑", "跳动", "出发", "走り出", "踊ろう", "飛び出"),
        MusicMood.Euphoric to listOf("狂欢", "派对", "尖叫", "沸腾", "嗨起来", "パーティー"),
        MusicMood.Passionate to listOf("燃烧", "热血", "不放弃", "战斗", "勇敢", "逆风", "闘", "諦めない", "立ち上が", "負けない"),
        MusicMood.Confident to listOf("无所畏惧", "王者", "巅峰", "称霸", "不服", "最強"),
        MusicMood.Sweet to listOf("甜蜜", "甜甜", "撒娇", "宝贝", "亲亲", "可爱", "大好き", "可愛い"),
        MusicMood.Romantic to listOf("拥抱", "亲吻", "我爱你", "牵手", "浪漫", "心动", "一生一世", "愛してる", "抱きしめ", "恋をし"),
        MusicMood.Healing to listOf("温暖", "阳光", "陪伴", "别怕", "会好的", "治愈", "大丈夫", "そばにいる", "光が"),
        MusicMood.Relaxed to listOf("微风", "午后", "悠闲", "散步", "慢慢走", "のんびり"),
        MusicMood.Calm to listOf("宁静", "平静", "安静地", "静か"),
        MusicMood.Dreamy to listOf("梦境", "星空", "银河", "云端", "宇宙", "夢の中", "銀河"),
        MusicMood.Longing to listOf("想念", "思念", "想你", "回忆", "从前", "那年", "当年", "会いたい", "思い出", "あの日", "懐かし"),
        MusicMood.Lonely to listOf("孤独", "孤单", "寂寞", "一个人", "没有人懂", "独り", "ひとりぼっち", "寂しい"),
        MusicMood.Sad to listOf("眼泪", "哭泣", "难过", "悲伤", "泪水", "泪流", "遗憾", "涙", "悲しい", "悲しみ", "泣いて", "泣き"),
        MusicMood.Heartbroken to listOf("分手", "心碎", "离开我", "忘了我", "不爱我", "辜负", "背叛", "心痛", "さよなら", "別れ"),
        MusicMood.Melancholy to listOf("绝望", "崩溃", "黑暗中", "窒息", "麻木", "厌倦", "死にたい", "消えたい", "絶望"),
        MusicMood.Tense to listOf("危险", "逃离", "深渊", "恐惧", "杀戮", "狂気", "地獄", "呪い")
    )

    private val words: Map<MusicMood, Set<String>> = mapOf(
        MusicMood.Happy to setOf("happy", "smile", "smiling", "sunshine", "glad"),
        MusicMood.Energetic to setOf("run", "running", "jump", "move", "alive"),
        MusicMood.Euphoric to setOf("party", "tonight", "dance", "dancing", "club", "dj"),
        MusicMood.Passionate to setOf("fight", "fighting", "rise", "fire", "burning", "warrior", "brave"),
        MusicMood.Confident to setOf("boss", "money", "king", "queen", "flex", "legend"),
        MusicMood.Sweet to setOf("honey", "sweet", "sugar", "darling", "cute"),
        MusicMood.Romantic to setOf("kiss", "romance", "lover", "valentine", "forever"),
        MusicMood.Healing to setOf("heal", "healing", "hope", "warm", "shelter"),
        MusicMood.Relaxed to setOf("breeze", "chill", "easy", "lazy"),
        MusicMood.Calm to setOf("calm", "peace", "quiet", "silence"),
        MusicMood.Dreamy to setOf("dream", "dreams", "dreaming", "stars", "galaxy", "moonlight"),
        MusicMood.Longing to setOf("miss", "missing", "remember", "memories", "yesterday"),
        MusicMood.Lonely to setOf("lonely", "alone", "lonesome"),
        MusicMood.Sad to setOf("cry", "crying", "tears", "sad", "sorrow"),
        MusicMood.Heartbroken to setOf("goodbye", "heartbreak", "heartbroken", "broken", "ex"),
        MusicMood.Melancholy to setOf("numb", "hopeless", "drowning", "depressed", "empty"),
        MusicMood.Tense to setOf("danger", "kill", "demon", "hell", "scream", "nightmare")
    )

    private val wordPattern = Regex("[a-z']+")
    private val negatives = setOf("not", "no", "never", "neither", "nor", "without", "cannot")
    private val modifiers = setOf(
        "at", "all", "so", "very", "quite", "too", "really", "even", "more", "longer", "ever", "that", "as",
        "feel", "feeling", "be", "been", "seem"
    )
    private val negators = listOf(
        "不是", "不得", "没有", "沒有", "未曾", "无法", "無法", "并非", "並非", "不", "没", "沒", "未", "非"
    )
    private val particles = listOf(
        "那么", "那麼", "这么", "這麼", "怎么", "怎麼", "真的", "觉得", "覺得",
        "很", "太", "再", "够", "夠", "会", "會", "能", "想"
    )
    private val negativeEndings = listOf("じゃない", "ではない", "じゃなかった", "ではなかった")

    /** 返回每种情绪 0..1 的证据强度；同一句反复唱只算两次，避免副歌一句话定调。 */
    fun evidence(lyrics: List<TimedLyric>): Map<MusicMood, Float> {
        val lines = lyrics.groupingBy { it.text.trim().lowercase() }.eachCount()
        if (lines.isEmpty()) return emptyMap()
        val hits = HashMap<MusicMood, Float>()
        for ((line, count) in lines) {
            val weight = count.coerceAtMost(2).toFloat()
            val tokens = affirmedWords(line)
            for (mood in MusicMood.entries) {
                val found = phrases[mood].orEmpty().count { affirmedPhrase(line, it) } +
                    words[mood].orEmpty().count { it in tokens }
                if (found > 0) hits.merge(mood, weight * found.coerceAtMost(2), Float::plus)
            }
        }
        return hits.mapValues { 1f - exp(-it.value / SATURATION) }
    }

    // 否定只撤销附近的证据，不猜反义词，也不跨标点或分句
    private fun affirmedWords(line: String): Set<String> = buildSet {
        var end = 0
        var remaining = 0
        for (match in wordPattern.findAll(line.replace('’', '\''))) {
            if (remaining > 0 && line.hasBreak(end, match.range.first)) remaining = 0
            val word = match.value.trim('\'')
            remaining = when {
                word.isNegator() -> if (remaining == 0) MAX_MODIFIERS + 1 else 0
                remaining == 0 -> {
                    add(word)
                    0
                }
                word in modifiers -> remaining - 1
                else -> 0
            }
            end = match.range.last + 1
        }
    }

    private fun String.isNegator() = this in negatives || endsWith("n't")

    private fun String.hasBreak(from: Int, to: Int) = (from until to).any { !this[it].isInlineSpace() }

    private fun Char.isInlineSpace() = isWhitespace() && this != '\n' && this != '\r'

    private fun affirmedPhrase(line: String, phrase: String): Boolean {
        var start = line.indexOf(phrase)
        while (start >= 0) {
            val end = start + phrase.length
            if (!negatedBefore(line, start) && negativeEndings.none { line.startsWith(it, end) }) return true
            start = line.indexOf(phrase, end)
        }
        return false
    }

    // 只检查词组之外的修饰语，保留“不放弃”和“没有人懂”等固定表达
    private fun negatedBefore(line: String, start: Int): Boolean {
        var end = start
        var negated = false
        repeat(MAX_MODIFIERS + 1) {
            while (end > 0 && line[end - 1].isInlineSpace()) end--
            val negative = negators.firstOrNull { line.startsWith(it, end - it.length) }
            val part = negative ?: particles.firstOrNull { line.startsWith(it, end - it.length) } ?: return negated
            if (negative != null) negated = !negated
            end -= part.length
        }
        return negated
    }
}
