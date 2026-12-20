package moe.ouom.neriplayer.core.player.audio.analysis

import java.text.Normalizer
import java.util.regex.Pattern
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
        MusicMood.Happy to listOf(            "欢乐", "歡樂", "愉快", "欢欣", "歡欣", "笑脸", "笑臉", "笑声", "笑聲", "大笑", "欢呼", "歡呼", "欢畅", "歡暢",
            "欢天喜地", "歡天喜地", "乐开怀", "樂開懷", "笑开怀", "笑開懷", "欣喜", "高兴", "高興", "欢聚", "歡聚", "欢歌",
            "歡歌", "幸せ", "しあわせ", "喜び", "笑おう", "행복한", "기쁨", "즐거운", "즐겁게", "기분이 좋아",
            "开心", "開心", "快乐", "快樂", "欢笑", "歡笑", "微笑", "喜悦", "喜悅", "欢喜", "歡喜", "幸福",
            "欢快", "歡快", "笑容", "欢声笑语", "歡聲笑語", "笑开了花", "笑開了花", "心花怒放", "笑い声", "笑って",
            "嬉しい", "うれしい", "楽しい", "笑顔", "행복해", "기뻐"
        ),
        MusicMood.Energetic to listOf(            "跳舞", "起舞", "飞奔", "飛奔", "奔向前", "舞动", "舞動", "向前冲", "向前衝", "跑起来", "跑起來", "蹦蹦跳跳",
            "跳跃", "跳躍", "駆け抜け", "走ろう", "달려가", "춤을 춰", "힘차게", "뛰어가", "춤춰", "shake it", "hands up",
            "turn it up", "hands in the air",
            "奔跑", "跳动", "跳動", "出发", "出發", "活力四射", "充满活力", "充滿活力", "动感十足", "動感十足",
            "跃动", "躍動", "尽情摇摆", "盡情搖擺", "跳起来", "跳起來", "全速前进", "全速前進", "駆け出す", "飛び跳ね",
            "走り出", "踊ろう", "飛び出", "元気いっぱい", "뛰어올라"
        ),
        MusicMood.Euphoric to listOf(            "放声高歌", "放聲高歌", "狂热", "狂熱", "舞池", "狂野", "狂放", "热闹", "熱鬧", "一起嗨", "騒ごう", "フィーバー",
            "소리 질러", "파티", "흥분", "having fun",
            "狂喜", "狂舞", "不醉不归", "不醉不歸", "踊り明かす", "go wild",
            "狂欢", "狂歡", "派对", "派對", "尖叫", "沸腾", "沸騰", "嗨起来", "嗨起來", "兴奋", "興奮", "亢奋", "亢奮",
            "パーティー", "ハイテンション", "신나게"
        ),
        MusicMood.Passionate to listOf(            "勇气", "勇氣", "热情", "熱情", "奋斗", "奮鬥", "拼搏", "坚持到底", "堅持到底", "不认输", "不認輸", "不后退",
            "不後退", "不低头", "不低頭", "不怕输", "不怕輸", "追逐梦想", "追逐夢想", "不投降", "不退缩", "不退縮", "不屈服",
            "勇往直前", "奋勇", "奮勇", "勇気", "情熱", "あきらめない", "戦う", "열정", "용기를", "불타는", "don't give up",
            "never give in",
            "奋不顾身", "奮不顧身", "乘风破浪", "乘風破浪", "一往无前", "一往無前", "永不言败", "永不言敗",
            "披荆斩棘", "披荊斬棘", "冲破", "衝破", "立ち向かう", "never give up", "never surrender",
            "燃烧", "燃燒", "热血", "熱血", "不放弃", "不放棄", "战斗", "戰鬥", "勇敢", "逆风", "逆風", "斗志", "鬥志",
            "激昂", "激情", "闘", "諦めない", "立ち上が", "負けない", "燃え上がる", "포기하지 않아"
        ),
        MusicMood.Confident to listOf(            "骄傲", "驕傲", "自豪", "信心满满", "信心滿滿", "天不怕", "谁怕谁", "誰怕誰", "昂首挺胸", "我做得到", "战胜自己",
            "戰勝自己", "誇り", "勝利", "당당하게", "두렵지 않아", "자신감", "당당한", "i know i can", "i'm the best", "胜利",
            "我能做到", "我相信自己", "毫不畏惧", "毫不畏懼", "势不可挡", "勢不可擋", "无人能挡", "無人能擋", "believe in myself",
            "无所畏惧", "無所畏懼", "王者", "巅峰", "巔峰", "称霸", "稱霸", "不服", "自信", "无敌", "無敵",
            "最強", "負ける気がしない", "자신 있어"
        ),
        MusicMood.Sweet to listOf(            "初恋", "初戀", "甜言蜜语", "甜言蜜語", "羞红", "羞紅", "害羞", "羞涩", "羞澀", "疼爱", "疼愛", "心里甜",
            "心裡甜", "愛しい", "いとしい", "달콤한", "귀여운", "두근두근", "愛おしい",
            "小甜心", "脸红", "臉紅", "宠爱", "寵愛", "小鹿乱撞", "小鹿亂撞", "心跳加速", "ときめき", "ときめく",
            "甜蜜", "甜甜", "甜美", "撒娇", "撒嬌", "宝贝", "寶貝", "亲亲", "親親", "可爱", "可愛",
            "大好き", "かわいい", "달콤해"
        ),
        MusicMood.Romantic to listOf(            "深爱", "深愛", "真爱", "真愛", "热吻", "熱吻", "吻你", "情话", "情話", "恋爱", "戀愛", "相恋", "相戀", "爱恋",
            "愛戀", "依恋", "依戀", "爱慕", "愛慕", "情深", "深情", "柔情", "相依相偎", "永远爱你", "永遠愛你", "喜欢你",
            "喜歡你", "爱着你", "愛著你", "キス", "くちづけ", "口づけ", "愛し合", "사랑한다", "사랑하는", "키스", "안아줘",
            "입맞춤", "사랑합니다", "true love", "loving you", "be mine", "抱き合",
            "爱上你", "愛上你", "相拥", "相擁", "依偎", "白头偕老", "白頭偕老", "心上人", "恋に落ち", "手をつな",
            "love you", "in love", "hold me close", "hold you close",
            "拥抱", "擁抱", "亲吻", "親吻", "我爱你", "我愛你", "牵手", "牽手", "浪漫", "心动", "心動", "一生一世",
            "相爱", "相愛", "愛してる", "愛している", "抱きしめ", "恋をし", "사랑해"
        ),
        MusicMood.Healing to listOf(            "安慰", "祝福", "暖暖", "暖心", "安抚", "安撫", "安心", "陪着你", "陪著你", "陪你走", "在你身边", "在你身邊",
            "别哭", "別哭", "不要哭", "抚平", "撫平", "别难过", "別難過", "不要伤心", "不要傷心", "優しさ", "ぬくもり",
            "やさしさ", "温もり", "고마워", "따뜻한", "따스한", "힘이 돼", "don't worry", "don't be afraid", "there for you",
            "better days", "you're not alone",
            "别担心", "別擔心", "别害怕", "別害怕", "守护你", "守護你", "雨过天晴", "雨過天晴",
            "寄り添う", "そばにいて", "here for you", "by your side",
            "温暖", "溫暖", "阳光", "陽光", "陪伴", "别怕", "別怕", "会好的", "會好的", "治愈", "治癒", "抚慰", "撫慰",
            "大丈夫", "そばにいる", "光が", "癒される", "괜찮아",
            "温柔以待", "溫柔以待", "心が休まる", "心が和む", "위로해", "safe and sound", "everything will be alright"
        ),
        MusicMood.Relaxed to listOf(            "轻松", "輕鬆", "轻快", "輕快", "闲暇", "閒暇", "懒洋洋", "懶洋洋", "慢悠悠", "慢慢来", "慢慢來", "逍遥", "逍遙",
            "无拘无束", "無拘無束", "舒服", "清风", "清風", "轻风", "輕風", "そよ風", "気ままに", "気楽に", "쉬어가",
            "살랑살랑", "여유를", "sit back", "take your time", "take it slow", "free and easy",
            "自由自在", "无忧无虑", "無憂無慮", "悠哉", "慵懒", "慵懶", "惬意", "愜意", "ひと休み", "take it easy",
            "微风", "微風", "午后", "午後", "悠闲", "悠閒", "散步", "慢慢走", "放松", "放鬆", "悠然",
            "のんびり", "ゆったり", "여유롭게",
            "悠々", "くつろぐ", "느긋한", "laid back"
        ),
        MusicMood.Calm to listOf(            "安然", "恬静", "恬靜", "平和", "静悄悄", "靜悄悄", "寂静", "寂靜", "静默", "靜默", "静下来", "靜下來", "安らぎ",
            "조용히", "편안한", "고요한", "잔잔한",
            "心安", "安详", "安詳", "万籁俱寂", "萬籟俱寂", "风平浪静", "風平浪靜", "静寂", "静けさ", "やすらぎ",
            "宁静", "寧靜", "平静", "平靜", "安静", "安靜", "安宁", "安寧", "静谧", "靜謐",
            "静か", "穏やか", "고요해",
            "心如止水", "平心静气", "平心靜氣", "安らか"
        ),
        MusicMood.Dreamy to listOf(            "幻想", "美梦", "美夢", "夜空", "星光", "月色", "繁星", "星海", "星夜", "迷离", "迷離", "朦胧", "朦朧", "入梦",
            "入夢", "梦游", "夢遊", "好梦", "好夢", "梦乡", "夢鄉", "仙境", "流れ星", "달빛", "별빛", "꿈처럼", "꿈같은",
            "星河", "流星雨", "星辰", "如幻", "幻境", "月光", "月明かり", "星屑", "星降る", "夢のよう",
            "梦境", "夢境", "星空", "银河", "銀河", "云端", "雲端", "宇宙", "梦幻", "夢幻", "如梦", "如夢",
            "夢の中", "夢見る", "꿈속에"
        ),
        MusicMood.Longing to listOf(            "难忘", "難忘", "忘不了", "牵挂", "牽掛", "眷念", "追忆", "追憶", "留恋", "留戀", "想起你", "旧时", "舊時",
            "旧日", "舊日", "旧梦", "舊夢", "旧情", "舊情", "回想", "回首", "舍不得", "捨不得", "难舍", "難捨", "念旧",
            "念舊", "魂牵梦萦", "魂牽夢縈", "盼你", "想见你", "想見你", "思乡", "思鄉", "あの頃", "面影", "추억", "그리움",
            "그리운", "보고싶어", "보고 싶다", "think of you", "come back to me", "그립다", "thinking of you",
            "惦记", "惦記", "挂念", "掛念", "眷恋", "眷戀", "乡愁", "鄉愁", "相思", "想家", "念念不忘",
            "好想再见", "好想再見", "忘れられない", "逢いたい", "wish you were here",
            "想念", "思念", "想你", "回忆", "回憶", "从前", "從前", "那年", "当年", "當年", "怀念", "懷念", "怀旧", "懷舊",
            "会いたい", "思い出", "あの日", "懐かし", "恋しい", "그리워", "보고 싶어"
        ),
        MusicMood.Lonely to listOf(            "孤零零", "孤影", "孤灯", "孤燈", "孤枕", "寂寥", "冷清", "无人懂", "無人懂", "无人能懂", "無人能懂", "没人懂",
            "沒人懂", "无人相伴", "無人相伴", "没人爱我", "沒人愛我", "只剩自己", "只剩下自己", "淋しい", "寂しさ",
            "さみしい", "一人きり", "さびしい", "외로움", "외로운", "쓸쓸한", "no one there", "all by myself", "no friends",
            "no one cares",
            "孤寂", "落寞", "形单影只", "形單影隻", "无人陪伴", "無人陪伴", "无人问津", "無人問津",
            "没人陪伴", "沒人陪伴", "没有人陪伴", "沒有人陪伴",
            "只剩下我", "一人ぼっち", "誰もいない", "nobody cares", "no one understands",
            "孤独", "孤獨", "孤单", "孤單", "寂寞", "孤身一人", "独自一人", "獨自一人", "只剩我一个人", "只剩我一個人",
            "没有人懂", "沒有人懂", "独り", "ひとりぼっち", "ひとりきり", "寂しい", "외로워"
        ),
        MusicMood.Sad to listOf(            "痛苦", "后悔", "後悔", "悲哀", "心酸", "痛哭", "苦涩", "苦澀", "伤痛", "傷痛", "泪光", "淚光", "泪痕", "淚痕",
            "泪珠", "淚珠", "泪滴", "淚滴", "含泪", "含淚", "流下泪", "流下淚", "落泪", "落淚", "哭了", "哭着", "哭著",
            "哭声", "哭聲", "心疼", "受伤", "受傷", "难受", "難受", "辛酸", "悲凉", "悲涼", "离愁", "離愁", "哭红", "哭紅",
            "泪眼", "淚眼", "痛楚", "苦痛", "泣いた", "せつない", "哀しい", "かなしい", "슬픈", "슬픔", "울었어", "눈물이 나",
            "悲しさ", "泣ける",
            "流泪", "流淚", "泣不成声", "泣不成聲", "泪如雨下", "淚如雨下", "伤悲", "傷悲", "哽咽", "哀愁", "切ない",
            "眼泪", "眼淚", "哭泣", "难过", "難過", "悲伤", "悲傷", "泪水", "淚水", "泪流", "淚流", "遗憾", "遺憾",
            "伤心", "傷心", "伤感", "傷感", "悲痛", "涙", "悲しい", "悲しみ", "悲しかった", "泣いて", "泣き", "슬퍼",
            "悲恸", "悲慟", "悲しんで", "눈물나"
        ),
        MusicMood.Heartbroken to listOf(            "伤痕", "傷痕", "分开以后", "分開以後", "各奔东西", "各奔東西", "失去的爱", "失去的愛", "心伤", "心傷", "情伤",
            "情傷", "绝情", "絕情", "不再爱", "不再愛", "离我而去", "離我而去", "伤透", "傷透", "心已碎", "心都碎",
            "心在滴血", "心如刀绞", "心如刀絞", "你走以后", "你走以後", "一刀两断", "一刀兩斷", "变心", "變心", "サヨナラ",
            "さようなら", "이별", "헤어진", "you're gone", "break up", "we're through", "love is gone",
            "失去你", "再也不见", "再也不見", "撕心裂肺", "破镜难圆", "破鏡難圓", "心如刀割", "失去了你", "愛してくれない",
            "broke my heart", "break my heart", "left me behind", "lost you", "walked away",
            "分手", "心碎", "离开我", "離開我", "忘了我", "不爱我", "不愛我", "辜负", "辜負", "背叛", "心痛", "失恋", "失戀",
            "さよなら", "別れ", "振られた", "헤어졌어"
        ),
        MusicMood.Melancholy to listOf(            "忧伤", "憂傷", "失落", "失意", "失望", "忧愁", "憂愁", "迷茫", "烦恼", "煩惱", "苦恼", "苦惱", "凄凉", "淒涼",
            "迷失", "沮丧", "沮喪", "失眠", "无奈", "無奈", "低落", "心累", "压抑", "壓抑", "悲观", "悲觀", "痛不欲生",
            "やるせない", "むなしい", "空っぽ", "절망", "괴로워", "우울한", "공허한",
            "心灰意冷", "心如死灰", "消沉", "迷惘", "空虚", "空虛", "灰心", "无助", "無助", "虚しい", "falling apart",
            "绝望", "絕望", "崩溃", "崩潰", "黑暗中", "窒息", "麻木", "厌倦", "厭倦", "忧郁", "憂鬱", "惆怅", "惆悵",
            "死にたい", "消えたい", "絶望", "憂うつ", "우울해"
        ),
        MusicMood.Tense to listOf(            "害怕", "生气", "生氣", "恨你", "我恨", "颤抖", "顫抖", "心慌", "慌张", "慌張", "惊吓", "驚嚇", "惊醒", "驚醒",
            "恐怖", "怒火", "愤恨", "憤恨", "煎熬", "忐忑", "心神不宁", "心神不寧", "噩梦", "噩夢", "惊惶", "驚惶", "慌乱",
            "慌亂", "恐い", "怒り", "두려워", "두려운", "불안해", "불안한",
            "愤怒", "憤怒", "惊慌", "驚慌", "战栗", "戰慄", "不寒而栗", "惊恐", "驚恐", "怯えて", "震えてる",
            "危险", "危險", "逃离", "逃離", "深渊", "深淵", "恐惧", "恐懼", "杀戮", "殺戮", "紧张", "緊張", "恐慌", "焦虑", "焦慮",
            "狂気", "地獄", "呪い", "怖い", "무서워",
            "暴怒", "暴躁", "仇恨", "怨恨", "憎恨", "恼怒", "惱怒", "怒吼",
            "暴力", "屠杀", "屠殺", "谋杀", "謀殺", "血腥", "鲜血", "鮮血",
            "仇敌", "仇敵", "枪声", "槍聲", "战火", "戰火", "嘶吼", "惊悚",
            "驚悚", "惶恐", "心惊胆战", "心驚膽戰", "惊魂未定", "驚魂未定", "惴惴不安", "惊惧",
            "驚懼", "焦躁", "憎しみ", "怯える", "憎い", "叫び声", "怒鳴", "憤り",
            "분노", "증오", "공포", "무서운", "두렵다", "소름", "under attack"
        )
    )

    private val words: Map<MusicMood, Set<String>> = mapOf(
        MusicMood.Happy to setOf(
            "happy", "smile", "smiling", "sunshine", "glad", "joy", "joyful", "cheerful", "happiness", "laughter", "smiles",
            "smiled", "celebrate", "delight", "bliss", "rejoice",
            "wonderful", "merry", "cheering"
        ),
        MusicMood.Energetic to setOf(
            "run", "running", "jump", "move", "alive", "energetic", "upbeat", "lively", "jumping", "bounce"
        ),
        MusicMood.Euphoric to setOf(
            "party", "dance", "dancing", "clubbing", "euphoric", "euphoria", "ecstatic", "rave", "ecstasy", "excited",
            "celebration"
        ),
        MusicMood.Passionate to setOf(
            "fight", "fighting", "rise", "fire", "burning", "warrior", "brave", "passion", "passionate", "courage", "victory",
            "overcome", "fighter"
        ),
        MusicMood.Confident to setOf(
            "boss", "king", "queen", "flex", "legend", "confidence", "confident", "fearless", "invincible", "proud",
            "winning", "winner", "champion"
        ),
        MusicMood.Sweet to setOf(
            "honey", "sweet", "sugar", "darling", "cute", "sweetheart", "adorable", "sweetness", "darlin", "sweetest",
            "sweeter", "tenderness", "dearest"
        ),
        MusicMood.Romantic to setOf(
            "kiss", "romance", "lover", "valentine", "romantic", "kisses", "kissing", "beloved", "adore", "lovers", "kissed"
        ),
        MusicMood.Healing to setOf(
            "heal", "healing", "hope", "warm", "shelter", "comfort", "comforting", "soothing", "hopeful", "warmth",
            "softly", "gentle", "gently", "soothe", "soothes", "reassuring", "comforted"
        ),
        MusicMood.Relaxed to setOf(
            "breeze", "chill", "lazy", "relax", "relaxed", "relaxing", "unwind", "carefree", "chillin",
            "leisurely", "laidback"
        ),
        MusicMood.Calm to setOf(
            "calm", "peace", "quiet", "silence", "peaceful", "stillness", "tranquil", "serene", "serenity", "lullaby",
            "quietly", "silently",
            "tranquility", "tranquillity", "serenely", "peacefully", "hush"
        ),
        MusicMood.Dreamy to setOf(
            "dream", "dreams", "dreaming", "stars", "galaxy", "moonlight", "dreamy", "starlight", "daydream", "dreamed",
            "fantasy", "dreamer", "twilight", "wonderland", "dreamt"
        ),
        MusicMood.Longing to setOf(
            "miss", "missing", "remember", "memories", "yesterday", "longing", "yearning", "nostalgia", "nostalgic",
            "homesick", "memory"
        ),
        MusicMood.Lonely to setOf(
            "lonely", "alone", "lonesome", "loneliness", "solitude", "isolated", "abandoned", "isolation"
        ),
        MusicMood.Sad to setOf(
            "cry", "crying", "tears", "sad", "sorrow", "sorrowful", "weep", "weeping", "grief", "sadness", "unhappy", "cried",
            "cryin", "cries", "misery", "teardrops", "sorrows",
            "hurting", "tearful", "wailing", "wept", "grieving", "mourn", "mourning"
        ),
        MusicMood.Heartbroken to setOf(
            "goodbye", "heartbreak", "heartbroken", "broken", "breakup", "heartache", "betrayed", "betrayal", "farewell",
            "heartaches"
        ),
        MusicMood.Melancholy to setOf(
            "numb", "hopeless", "drowning", "depressed", "empty", "melancholy", "despair", "hopelessness", "gloomy",
            "emptiness", "helpless", "desperate", "gloom", "depression", "desperation"
        ),
        MusicMood.Tense to setOf(
            "danger", "kill", "demon", "hell", "scream", "nightmare", "afraid", "scared", "panic", "anxious", "fear", "anger",
            "rage", "terrified", "fears", "screaming", "angry", "frightened", "terror", "nightmares",
            "hate", "hatred", "murder", "murderer", "murders", "murdered", "violence", "fury",
            "furious", "horror", "horrors", "horrified", "terrorized", "terrifying", "attacked", "chaos",
            "panicked", "raging", "wrath", "enraged", "screams", "screamed", "wars", "warfare",
            "weapon", "weapons", "gunfire", "gunshots", "gun", "guns", "enemies", "enemy",
            "evil", "demons", "slaughter", "massacre", "killing", "killed", "killer", "homicide",
            "destruction", "deadly", "bloodshed", "dread", "torment", "tormented", "agony", "threat",
            "threatened", "fright", "vengeance", "revenge", "brutality", "violent"
        )
    )

    private val phrasesByInitial = phrases.flatMap { (mood, entries) ->
        entries.map { mood to it }
    }.groupBy { it.second.first() }
    private val wordMoods = buildMap {
        for ((mood, entries) in words) for (word in entries) put(word, mood)
    }
    private val wordPattern = Pattern.compile("[a-z0-9_']+")
    // 只保留英文单词内部的撇号，包围引号不能截断否定词或固定搭配
    private val surroundingQuotes = Regex("(?<![a-z])'|'(?![a-z])")
    private val spaces = Regex("[ \\t]+")
    private val koreanNegators = setOf('안', '못')
    private val negatives = setOf("not", "no", "never", "neither", "nor", "without", "cannot")
    private val modifiers = setOf(
        "at", "all", "so", "very", "quite", "too", "really", "even", "more", "longer", "ever", "that", "as",
        "feel", "feeling", "be", "been", "seem"
    )
    private val negators = listOf(
        "不是", "不得", "没有", "沒有", "未曾", "无法", "無法", "并非", "並非", "不要", "不曾", "不准",
        "没有人", "沒有人", "没人", "沒人", "无人", "無人", "不必", "不用", "无需", "無需",
        "不", "没", "沒", "未", "非", "别", "別", "无", "無"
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
        val lines = lyrics.groupingBy { normalizedLine(it.text) }.eachCount()
        if (lines.isEmpty()) return emptyMap()
        val hits = HashMap<MusicMood, Float>()
        val counts = IntArray(MusicMood.entries.size)
        val initials = HashSet<Char>()
        for ((line, count) in lines) {
            val weight = count.coerceAtMost(2).toFloat()
            counts.fill(0)
            initials.clear()
            countPhrases(line, counts, initials)
            countWords(line, counts)
            for (mood in MusicMood.entries) {
                val found = counts[mood.ordinal]
                if (found > 0) hits.merge(mood, weight * found.coerceAtMost(2), Float::plus)
            }
        }
        return hits.mapValues { 1f - exp(-it.value / SATURATION) }
    }

    private fun normalizedLine(text: String): String {
        var line = Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase()
            .replace('’', '\'').replace('‘', '\'')
        if ('\'' in line) line = line.replace(surroundingQuotes, " ")
        if (' ' in line || '\t' in line) line = line.replace(spaces, " ")
        return line.trim()
    }

    // 同一首字只查一次，短语第一次被否定时仍要检查后面肯定的唱法
    private fun countPhrases(line: String, counts: IntArray, initials: MutableSet<Char>) {
        for (initial in line) {
            val candidates = phrasesByInitial[initial] ?: continue
            if (!initials.add(initial)) continue
            for ((mood, phrase) in candidates) {
                if (counts[mood.ordinal] < 2 && affirmedPhrase(line, phrase)) counts[mood.ordinal]++
            }
        }
    }

    // 混排歌词中，英文词和中文短语都可能被另一种语言否定
    private fun countWords(line: String, counts: IntArray) {
        if (line.none { it in 'a'..'z' }) return
        val found = HashSet<String>()
        val match = wordPattern.matcher(line)
        while (match.find()) {
            val word = match.group()
            val mood = wordMoods[word] ?: continue
            if (!negatedBefore(line, match.start()) && found.add(word)) counts[mood.ordinal]++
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

    // 保留英文词界，也不能从“离别难过”中截出安慰语“别难过”
    private fun String.hasPhraseBounds(phrase: String, start: Int, end: Int): Boolean =
        if (phrase.first().isWordLetter()) !isWordLetterAt(start - 1) && !isWordLetterAt(end)
        else !isCompoundBie(start)

    private fun String.isCompoundBie(index: Int): Boolean =
        index > 0 && (this[index] == '别' || this[index] == '別') && this[index - 1] in "离離告分道送惜永久诀訣辞辭临臨作特"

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
    private fun String.chineseModifierBefore(end: Int): String? {
        particles.firstOrNull { startsWith(it, end - it.length) }?.let { return it }
        if (isCompoundBie(end - 1)) return null
        return negators.firstOrNull { startsWith(it, end - it.length) }
    }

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
