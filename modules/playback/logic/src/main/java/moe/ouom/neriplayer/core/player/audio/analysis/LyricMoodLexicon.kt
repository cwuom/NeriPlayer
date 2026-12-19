package moe.ouom.neriplayer.core.player.audio.analysis

import java.text.Normalizer
import kotlin.math.exp
import moe.ouom.neriplayer.data.model.insight.MusicMood

/**
 * 歌词词义证据。
 *
 * 中文、日文和韩文按短语匹配，英文按整词或固定搭配匹配，避免 glad 命中 gladiator
 */
internal object LyricMoodLexicon {
    private const val SATURATION = 3.2f
    private const val MAX_MODIFIERS = 3

    private val phrases: Map<MusicMood, List<String>> = mapOf(
        MusicMood.Happy to listOf(
            "开心", "開心", "快乐", "快樂", "欢笑", "歡笑", "微笑", "喜悦", "喜悅", "欢喜", "歡喜", "幸福",
            "欢快", "歡快", "笑容", "欢声笑语", "歡聲笑語", "笑开了花", "笑開了花", "心花怒放", "笑い声", "笑って",
            "嬉しい", "うれしい", "楽しい", "笑顔", "행복해", "기뻐"
        ),
        MusicMood.Energetic to listOf(
            "奔跑", "跳动", "跳動", "出发", "出發", "活力四射", "充满活力", "充滿活力", "动感十足", "動感十足",
            "跃动", "躍動", "尽情摇摆", "盡情搖擺", "跳起来", "跳起來", "全速前进", "全速前進", "駆け出す", "飛び跳ね",
            "走り出", "踊ろう", "飛び出", "元気いっぱい", "뛰어올라"
        ),
        MusicMood.Euphoric to listOf(
            "狂喜", "狂舞", "不醉不归", "不醉不歸", "踊り明かす", "go wild",
            "狂欢", "狂歡", "派对", "派對", "尖叫", "沸腾", "沸騰", "嗨起来", "嗨起來", "兴奋", "興奮", "亢奋", "亢奮",
            "パーティー", "ハイテンション", "신나게"
        ),
        MusicMood.Passionate to listOf(
            "奋不顾身", "奮不顧身", "乘风破浪", "乘風破浪", "一往无前", "一往無前", "永不言败", "永不言敗",
            "披荆斩棘", "披荊斬棘", "冲破", "衝破", "立ち向かう", "never give up", "never surrender",
            "燃烧", "燃燒", "热血", "熱血", "不放弃", "不放棄", "战斗", "戰鬥", "勇敢", "逆风", "逆風", "斗志", "鬥志",
            "激昂", "激情", "闘", "諦めない", "立ち上が", "負けない", "燃え上がる", "포기하지 않아"
        ),
        MusicMood.Confident to listOf(
            "我能做到", "我相信自己", "毫不畏惧", "毫不畏懼", "势不可挡", "勢不可擋", "无人能挡", "無人能擋", "believe in myself",
            "无所畏惧", "無所畏懼", "王者", "巅峰", "巔峰", "称霸", "稱霸", "不服", "自信", "无敌", "無敵",
            "最強", "負ける気がしない", "자신 있어"
        ),
        MusicMood.Sweet to listOf(
            "小甜心", "脸红", "臉紅", "宠爱", "寵愛", "小鹿乱撞", "小鹿亂撞", "心跳加速", "ときめき", "ときめく",
            "甜蜜", "甜甜", "甜美", "撒娇", "撒嬌", "宝贝", "寶貝", "亲亲", "親親", "可爱", "可愛",
            "大好き", "かわいい", "달콤해"
        ),
        MusicMood.Romantic to listOf(
            "爱上你", "愛上你", "相拥", "相擁", "依偎", "白头偕老", "白頭偕老", "心上人", "恋に落ち", "手をつな",
            "love you", "in love", "hold me close", "hold you close",
            "拥抱", "擁抱", "亲吻", "親吻", "我爱你", "我愛你", "牵手", "牽手", "浪漫", "心动", "心動", "一生一世",
            "相爱", "相愛", "愛してる", "愛している", "抱きしめ", "恋をし", "사랑해"
        ),
        MusicMood.Healing to listOf(
            "别担心", "別擔心", "别害怕", "別害怕", "守护你", "守護你", "雨过天晴", "雨過天晴",
            "寄り添う", "そばにいて", "here for you", "by your side",
            "温暖", "溫暖", "阳光", "陽光", "陪伴", "别怕", "別怕", "会好的", "會好的", "治愈", "治癒", "抚慰", "撫慰",
            "大丈夫", "そばにいる", "光が", "癒される", "괜찮아"
        ),
        MusicMood.Relaxed to listOf(
            "自由自在", "无忧无虑", "無憂無慮", "悠哉", "慵懒", "慵懶", "惬意", "愜意", "ひと休み", "take it easy",
            "微风", "微風", "午后", "午後", "悠闲", "悠閒", "散步", "慢慢走", "放松", "放鬆", "悠然",
            "のんびり", "ゆったり", "여유롭게"
        ),
        MusicMood.Calm to listOf(
            "心安", "安详", "安詳", "万籁俱寂", "萬籟俱寂", "风平浪静", "風平浪靜", "静寂", "静けさ", "やすらぎ",
            "宁静", "寧靜", "平静", "平靜", "安静", "安靜", "安宁", "安寧", "静谧", "靜謐",
            "静か", "穏やか", "고요해"
        ),
        MusicMood.Dreamy to listOf(
            "星河", "流星雨", "星辰", "如幻", "幻境", "月光", "月明かり", "星屑", "星降る", "夢のよう",
            "梦境", "夢境", "星空", "银河", "銀河", "云端", "雲端", "宇宙", "梦幻", "夢幻", "如梦", "如夢",
            "夢の中", "夢見る", "꿈속에"
        ),
        MusicMood.Longing to listOf(
            "惦记", "惦記", "挂念", "掛念", "眷恋", "眷戀", "乡愁", "鄉愁", "相思", "想家", "念念不忘",
            "好想再见", "好想再見", "忘れられない", "逢いたい", "wish you were here",
            "想念", "思念", "想你", "回忆", "回憶", "从前", "從前", "那年", "当年", "當年", "怀念", "懷念", "怀旧", "懷舊",
            "会いたい", "思い出", "あの日", "懐かし", "恋しい", "그리워", "보고 싶어"
        ),
        MusicMood.Lonely to listOf(
            "孤寂", "落寞", "形单影只", "形單影隻", "无人陪伴", "無人陪伴", "无人问津", "無人問津",
            "没人陪伴", "沒人陪伴", "没有人陪伴", "沒有人陪伴",
            "只剩下我", "一人ぼっち", "誰もいない", "nobody cares", "no one understands",
            "孤独", "孤獨", "孤单", "孤單", "寂寞", "孤身一人", "独自一人", "獨自一人", "只剩我一个人", "只剩我一個人",
            "没有人懂", "沒有人懂", "独り", "ひとりぼっち", "ひとりきり", "寂しい", "외로워"
        ),
        MusicMood.Sad to listOf(
            "流泪", "流淚", "泣不成声", "泣不成聲", "泪如雨下", "淚如雨下", "伤悲", "傷悲", "哽咽", "哀愁", "切ない",
            "眼泪", "眼淚", "哭泣", "难过", "難過", "悲伤", "悲傷", "泪水", "淚水", "泪流", "淚流", "遗憾", "遺憾",
            "伤心", "傷心", "伤感", "傷感", "悲痛", "涙", "悲しい", "悲しみ", "悲しかった", "泣いて", "泣き", "슬퍼"
        ),
        MusicMood.Heartbroken to listOf(
            "失去你", "再也不见", "再也不見", "撕心裂肺", "破镜难圆", "破鏡難圓", "心如刀割", "失去了你", "愛してくれない",
            "broke my heart", "break my heart", "left me behind", "lost you", "walked away",
            "分手", "心碎", "离开我", "離開我", "忘了我", "不爱我", "不愛我", "辜负", "辜負", "背叛", "心痛", "失恋", "失戀",
            "さよなら", "別れ", "振られた", "헤어졌어"
        ),
        MusicMood.Melancholy to listOf(
            "心灰意冷", "心如死灰", "消沉", "迷惘", "空虚", "空虛", "灰心", "无助", "無助", "虚しい", "falling apart",
            "绝望", "絕望", "崩溃", "崩潰", "黑暗中", "窒息", "麻木", "厌倦", "厭倦", "忧郁", "憂鬱", "惆怅", "惆悵",
            "死にたい", "消えたい", "絶望", "憂うつ", "우울해"
        ),
        MusicMood.Tense to listOf(
            "愤怒", "憤怒", "惊慌", "驚慌", "战栗", "戰慄", "不寒而栗", "惊恐", "驚恐", "怯えて", "震えてる",
            "危险", "危險", "逃离", "逃離", "深渊", "深淵", "恐惧", "恐懼", "杀戮", "殺戮", "紧张", "緊張", "恐慌", "焦虑", "焦慮",
            "狂気", "地獄", "呪い", "怖い", "무서워"
        )
    )

    private val words: Map<MusicMood, Set<String>> = mapOf(
        MusicMood.Happy to setOf("happy", "smile", "smiling", "sunshine", "glad", "joy", "joyful", "cheerful", "happiness", "laughter"),
        MusicMood.Energetic to setOf("run", "running", "jump", "move", "alive", "energetic", "upbeat", "lively", "jumping"),
        MusicMood.Euphoric to setOf("party", "dance", "dancing", "clubbing", "euphoric", "euphoria", "ecstatic", "rave"),
        MusicMood.Passionate to setOf(
            "fight", "fighting", "rise", "fire", "burning", "warrior", "brave", "passion", "passionate", "courage"
        ),
        MusicMood.Confident to setOf("boss", "king", "queen", "flex", "legend", "confidence", "confident", "fearless", "invincible"),
        MusicMood.Sweet to setOf("honey", "sweet", "sugar", "darling", "cute", "sweetheart", "adorable", "sweetness"),
        MusicMood.Romantic to setOf("kiss", "romance", "lover", "valentine", "romantic", "kisses", "kissing", "beloved", "adore"),
        MusicMood.Healing to setOf("heal", "healing", "hope", "warm", "shelter", "comfort", "comforting", "soothing", "hopeful"),
        MusicMood.Relaxed to setOf("breeze", "chill", "lazy", "relax", "relaxed", "relaxing", "unwind", "carefree"),
        MusicMood.Calm to setOf("calm", "peace", "quiet", "silence", "peaceful", "stillness", "tranquil", "serene", "serenity"),
        MusicMood.Dreamy to setOf("dream", "dreams", "dreaming", "stars", "galaxy", "moonlight", "dreamy", "starlight", "daydream"),
        MusicMood.Longing to setOf(
            "miss", "missing", "remember", "memories", "yesterday", "longing", "yearning", "nostalgia", "nostalgic", "homesick"
        ),
        MusicMood.Lonely to setOf("lonely", "alone", "lonesome", "loneliness", "solitude", "isolated"),
        MusicMood.Sad to setOf("cry", "crying", "tears", "sad", "sorrow", "sorrowful", "weep", "weeping", "grief", "sadness", "unhappy"),
        MusicMood.Heartbroken to setOf("goodbye", "heartbreak", "heartbroken", "broken", "breakup", "heartache", "betrayed", "betrayal"),
        MusicMood.Melancholy to setOf(
            "numb", "hopeless", "drowning", "depressed", "empty", "melancholy", "despair", "hopelessness", "gloomy"
        ),
        MusicMood.Tense to setOf(
            "danger", "kill", "demon", "hell", "scream", "nightmare", "afraid", "scared", "panic", "anxious",
            "fear", "anger", "rage", "terrified"
        )
    )

    private val wordPattern = Regex("[a-z0-9_']+")
    private val spaces = Regex("[ \\t]+")
    private val koreanNegators = setOf('안', '못')
    private val negatives = setOf("not", "no", "never", "neither", "nor", "without", "cannot")
    private val modifiers = setOf(
        "at", "all", "so", "very", "quite", "too", "really", "even", "more", "longer", "ever", "that", "as",
        "feel", "feeling", "be", "been", "seem"
    )
    private val negators = listOf(
        "不是", "不得", "没有", "沒有", "未曾", "无法", "無法", "并非", "並非", "不要", "不曾", "不准",
        "没有人", "沒有人", "没人", "沒人", "无人", "無人", "不", "没", "沒", "未", "非", "别", "別"
    )
    private val particles = listOf(
        "那么", "那麼", "这么", "這麼", "怎么", "怎麼", "真的", "觉得", "覺得", "感到", "感觉", "感覺",
        "特别", "特別", "很", "太", "再", "够", "夠", "会", "會", "能", "想"
    )
    private val negativeEndings = listOf(
        "じゃない", "ではない", "じゃなかった", "ではなかった", "じゃありません", "ではありません",
        "ない", "なかった", "ません", "くない", "くなかった", "たくない", "たくなかった", "いない", "いなかった",
        "がない", "はない", "わけじゃない", "わけではない"
    )

    /** 返回每种情绪 0..1 的证据强度；同一句反复唱只算两次，避免副歌一句话定调。 */
    fun evidence(lyrics: List<TimedLyric>): Map<MusicMood, Float> {
        val lines = lyrics.groupingBy {
            Normalizer.normalize(it.text, Normalizer.Form.NFKC).trim().lowercase().replace('’', '\'').replace(spaces, " ")
        }.eachCount()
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

    // 混排歌词中，英文词和中文短语都可能被另一种语言否定
    private fun affirmedWords(line: String): Set<String> = buildSet {
        for (match in wordPattern.findAll(line)) {
            if (!negatedBefore(line, match.range.first)) add(match.value.trim('\''))
        }
    }

    private fun Char.isInlineSpace() = isWhitespace() && this != '\n' && this != '\r'

    private fun affirmedPhrase(line: String, phrase: String): Boolean {
        var start = line.indexOf(phrase)
        while (start >= 0) {
            val end = start + phrase.length
            if (line.hasPhraseBounds(phrase, start, end) && !negatedBefore(line, start) &&
                negativeEndings.none { line.startsWith(it, end) }
            ) return true
            start = line.indexOf(phrase, end)
        }
        return false
    }

    // 英文搭配也要检查两端，避免把 begin love 或 love yourself 当成独立的表白
    private fun String.hasPhraseBounds(phrase: String, start: Int, end: Int): Boolean =
        !phrase.first().isWordLetter() || (!isWordLetterAt(start - 1) && !isWordLetterAt(end))

    private fun String.isWordLetterAt(index: Int): Boolean = index in indices && this[index].isWordLetter()

    // 只检查词组之外的修饰语，保留“不放弃”和“没有人懂”等固定表达
    private fun negatedBefore(line: String, start: Int): Boolean {
        var end = start
        var negated = false
        repeat(MAX_MODIFIERS + 1) {
            while (end > 0 && line[end - 1].isInlineSpace()) end--
            val part = line.modifierBefore(end) ?: return negated
            if (part !in particles && part !in modifiers) negated = !negated
            end -= part.length
        }
        return negated
    }

    private fun String.modifierBefore(end: Int): String? = when {
        end == 0 -> null
        this[end - 1] in '가'..'힣' -> koreanNegatorBefore(end)
        this[end - 1].isWordLetter() -> englishModifierBefore(end)
        else -> chineseModifierBefore(end)
    }

    // 先识别完整的“特别”，其中的“别”没有否定含义
    private fun String.chineseModifierBefore(end: Int): String? =
        particles.firstOrNull { startsWith(it, end - it.length) }
            ?: negators.firstOrNull { startsWith(it, end - it.length) }

    private fun String.koreanNegatorBefore(end: Int): String? {
        val word = this[end - 1]
        if (word !in koreanNegators || getOrElse(end - 2) { ' ' } in '가'..'힣') return null
        return word.toString()
    }

    private fun String.englishModifierBefore(end: Int): String? {
        var start = end - 1
        while (start > 0 && this[start - 1].isWordLetter()) start--
        return substring(start, end).takeIf { it in modifiers || it in negatives || it.endsWith("n't") }
    }

    private fun Char.isWordLetter() = code < 128 && (isLetterOrDigit() || this == '_' || this == '\'')
}
