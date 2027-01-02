package moe.ouom.neriplayer.lyrics.parser

import moe.ouom.neriplayer.data.model.lyrics.LyricEntry

/**
 * 歌词里的制作信息与版权声明行
 *
 * 角色行 (作词/制作人/OP 等) 只在开头或结尾连续的制作信息区内删除, 正文中间的冒号行一律保留;
 * 翻唱/版权声明这类不可能是歌词的句子在任何位置都删除;
 * 平台宣传语同样任何位置都删除, 但它可能插在任意两句之间, 所以不能作为边缘制作信息区的锚点
 */
internal enum class LyricCreditLineKind {
    BLANK,

    /** 已知制作角色 + 分隔符 + 内容, 如"制作人 Producer：某某" */
    CREDIT,

    /** 词典里没有这个角色，但它含有已知的角色词，如"电吉他""人声监修"；挨着已知角色行时就是制作信息 */
    LIKELY_CREDIT,

    /** 形似"未知角色：内容"或首行标题, 只有被已知角色行包夹在边缘区内时才删除 */
    WEAK_CREDIT,

    /** 翻唱、版权、翻译来源等声明 */
    NOTICE,

    /** 酷狗/酷我等平台插入的授权声明和宣传语 */
    PROMOTION,
    LYRIC
}

fun List<LyricEntry>.withoutLyricCredits(): List<LyricEntry> = withoutLyricCredits { it.text }

fun <T> List<T>.withoutLyricCredits(textOf: (T) -> String): List<T> {
    val kinds = classifyLyricCreditLines(map(textOf))
    val removed = lyricCreditRemovalMask(kinds)
    if (removed.none { it } || !hasRemainingLyric(kinds, removed)) {
        return this
    }
    return filterIndexed { index, _ -> !removed[index] }
}

/**
 * 除了歌名、制作人员和“纯音乐，请欣赏”这类声明，还有没有能唱的
 *
 * 制作名单都写在开头。唱了一阵以后还有“某某：……”，多半是对唱的词，宁可当成有歌词
 */
fun List<LyricEntry>.hasSungLines(): Boolean {
    val kinds = classifyLyricCreditLines(map(LyricEntry::text))
    if (hasRemainingLyric(kinds, lyricCreditRemovalMask(kinds))) return true
    for (index in indices) {
        if (this[index].startTimeMs >= CREDITS_END_MS && kinds[index].isUnsureCredit()) {
            return true
        }
    }
    return false
}

private const val CREDITS_END_MS = 60_000L

private fun LyricCreditLineKind.isUnsureCredit(): Boolean = this == LyricCreditLineKind.WEAK_CREDIT || this == LyricCreditLineKind.LIKELY_CREDIT

/** 去掉制作信息和声明以后一句不剩，这时 [withoutLyricCredits] 会原样返回 */
fun List<String>.isOnlyLyricCredits(): Boolean {
    // 制作信息都在两头，中间有一句能唱的就不用再看其余几十行
    val middle = size / 2
    if (middle > 0 && classifyLyricCreditLine(this[middle]) == LyricCreditLineKind.LYRIC) return false
    val kinds = classifyLyricCreditLines(this)
    return !hasRemainingLyric(kinds, lyricCreditRemovalMask(kinds))
}

fun isLyricCreditOrNoticeLine(text: String): Boolean {
    val kind = classifyLyricCreditLine(text)
    return kind.isStrongCredit() || kind == LyricCreditLineKind.PROMOTION
}

internal fun classifyLyricCreditLines(texts: List<String>): List<LyricCreditLineKind> {
    val kinds = texts.map(::classifyLyricCreditLine)
    if (!isLeadingTitleLine(texts, kinds)) {
        return kinds
    }
    return listOf(LyricCreditLineKind.WEAK_CREDIT) + kinds.drop(1)
}

/** 首行"歌名 - 歌手", 或紧跟两行制作信息的短标题 */
private fun isLeadingTitleLine(texts: List<String>, kinds: List<LyricCreditLineKind>): Boolean {
    if (kinds.firstOrNull() != LyricCreditLineKind.LYRIC || texts[0].trim().length > MAX_TITLE_LINE_LENGTH) {
        return false
    }
    val followedByCredits = kinds.size > 2 && kinds[1].isStrongCredit() && kinds[2].isStrongCredit()
    return followedByCredits || TitleArtistSeparatorRegex.containsMatchIn(texts[0])
}

internal fun lyricCreditRemovalMask(kinds: List<LyricCreditLineKind>): BooleanArray {
    val removed = BooleanArray(kinds.size) { kinds[it].isRemovedAnywhere() }
    for (index in 0..leadingCreditBlockEnd(kinds)) {
        removed[index] = true
    }
    for (index in trailingCreditBlockStart(kinds) until kinds.size) {
        removed[index] = true
    }
    return removed
}

private fun hasRemainingLyric(kinds: List<LyricCreditLineKind>, removed: BooleanArray): Boolean {
    for (index in kinds.indices) {
        if (!removed[index] && kinds[index] != LyricCreditLineKind.BLANK) {
            return true
        }
    }
    return false
}

/** 开头制作信息区最后一个强制作信息行的下标, 没有时返回 -1 */
private fun leadingCreditBlockEnd(kinds: List<LyricCreditLineKind>): Int {
    var lastStrong = -1
    for (index in kinds.indices) {
        val kind = kinds[index]
        if (kind.isStrongCredit() || kind == LyricCreditLineKind.LIKELY_CREDIT && lastStrong >= 0) {
            lastStrong = index
        } else if (!kind.isCreditGap()) {
            break
        }
    }
    return lastStrong
}

/** 结尾制作信息区第一个强制作信息行的下标, 没有时返回 size */
private fun trailingCreditBlockStart(kinds: List<LyricCreditLineKind>): Int {
    var firstStrong = kinds.size
    for (index in kinds.lastIndex downTo 0) {
        val kind = kinds[index]
        if (kind.isStrongCredit() || kind == LyricCreditLineKind.LIKELY_CREDIT && firstStrong < kinds.size) {
            firstStrong = index
        } else if (!kind.isCreditGap()) {
            break
        }
    }
    return firstStrong
}

private fun LyricCreditLineKind.isStrongCredit(): Boolean {
    return this == LyricCreditLineKind.CREDIT || this == LyricCreditLineKind.NOTICE
}

private fun LyricCreditLineKind.isCreditGap(): Boolean {
    return this == LyricCreditLineKind.BLANK ||
        this == LyricCreditLineKind.LIKELY_CREDIT ||
        this == LyricCreditLineKind.WEAK_CREDIT ||
        this == LyricCreditLineKind.PROMOTION
}

private fun LyricCreditLineKind.isRemovedAnywhere(): Boolean {
    return this == LyricCreditLineKind.NOTICE || this == LyricCreditLineKind.PROMOTION
}

internal fun classifyLyricCreditLine(text: String): LyricCreditLineKind {
    val trimmed = text.trim()
    return when {
        trimmed.isEmpty() -> LyricCreditLineKind.BLANK
        isLyricNoticeText(trimmed) -> LyricCreditLineKind.NOTICE
        isLyricPromotionText(trimmed) -> LyricCreditLineKind.PROMOTION
        else -> classifyLyricRoleLine(stripEnclosingBrackets(trimmed))
    }
}

private fun classifyLyricRoleLine(line: String): LyricCreditLineKind {
    val prefix = creditPrefixOf(line) ?: return classifyEnglishByLine(line)
    return when {
        isCreditRolePrefix(prefix) -> LyricCreditLineKind.CREDIT
        isGenericCreditPrefix(prefix) -> if (hasRoleWordAtEdge(prefix)) LyricCreditLineKind.LIKELY_CREDIT else LyricCreditLineKind.WEAK_CREDIT
        else -> LyricCreditLineKind.LYRIC
    }
}

/** "角色：内容"里的角色; 没有分隔符、角色过长或内容为空时返回 null */
private fun creditPrefixOf(line: String): String? {
    val separatorIndex = line.indexOfAny(CreditSeparators)
    val hasRoleAndValue = separatorIndex in 1..MAX_CREDIT_PREFIX_LENGTH &&
        line.substring(separatorIndex + 1).isNotBlank()
    return if (hasRoleAndValue) line.substring(0, separatorIndex).trim() else null
}

/** "Produced by 某某" 这类没有冒号的英文署名 */
private fun classifyEnglishByLine(line: String): LyricCreditLineKind {
    val roles = EnglishByCreditRegex.matchEntire(line)?.groupValues?.get(1) ?: return LyricCreditLineKind.LYRIC
    val roleWords = EnglishWordRegex.findAll(roles.lowercase()).map { it.value }.toList()
    if (!roleWords.all(::isEnglishCreditWord)) {
        return LyricCreditLineKind.LYRIC
    }
    return if (roleWords.any(EnglishStrictByRoles::contains)) {
        LyricCreditLineKind.CREDIT
    } else {
        LyricCreditLineKind.WEAK_CREDIT
    }
}

private fun isEnglishCreditWord(word: String): Boolean {
    return word in EnglishCreditRoleWords || word in EnglishCreditStopWords
}

private fun isLyricNoticeText(line: String): Boolean {
    val lower = line.lowercase()
    return LyricNoticePhrases.any { lower.contains(it) } || LyricNoticePrefixRegex.containsMatchIn(lower)
}

private fun isLyricPromotionText(line: String): Boolean {
    return LyricPromotionNoticeRegex.containsMatchIn(line.lowercase())
}

private fun stripEnclosingBrackets(line: String): String {
    val bracketIndex = OpeningBrackets.indexOf(line.first())
    val enclosed = bracketIndex >= 0 && line.length > 2 && line.last() == ClosingBrackets[bracketIndex]
    return if (enclosed) line.substring(1, line.length - 1).trim() else line
}

internal fun isCreditRolePrefix(prefix: String): Boolean {
    val roleTokens = tokenizeCreditPrefix(prefix)?.filterNot(EnglishCreditStopWords::contains) ?: return false
    return roleTokens.isNotEmpty() && roleTokens.all(::isCreditRoleToken)
}

private fun isCreditRoleToken(token: String): Boolean {
    return token in EnglishCreditRoleWords || isSegmentableCjkRole(token)
}

private fun isGenericCreditPrefix(prefix: String): Boolean {
    return prefix.lowercase() !in LyricPartMarkers && GenericCreditPrefixRegex.matches(prefix)
}

/** 把前缀拆成连续的 CJK 段与英文单词; 出现数字或其它符号时返回 null */
private fun tokenizeCreditPrefix(prefix: String): List<String>? {
    val normalized = prefix.lowercase().replace("b站", " bilibili ")
    if (!CreditPrefixCharsRegex.matches(normalized)) {
        return null
    }
    return CreditPrefixTokenRegex.findAll(normalized).map { it.value }.toList()
        .takeIf { it.size <= MAX_CREDIT_PREFIX_TOKENS }
}

/** 按角色词典切分 CJK 段, 能完整切开才算角色, 例如"配唱制作人" = 配唱 + 制作人 */
private fun isSegmentableCjkRole(token: String): Boolean {
    val reachable = BooleanArray(token.length + 1)
    reachable[0] = true
    for (end in 1..token.length) {
        reachable[end] = hasRoleWordEndingAt(token, end, reachable)
    }
    return reachable[token.length]
}

private fun hasRoleWordEndingAt(token: String, end: Int, reachable: BooleanArray): Boolean {
    for (start in maxOf(0, end - MAX_CJK_ROLE_WORD_LENGTH) until end) {
        if (reachable[start] && token.substring(start, end) in CjkCreditRoleWords) {
            return true
        }
    }
    return false
}

/** 单字的"歌""词""群"太常见，不能作数 */
private fun hasRoleWordAtEdge(prefix: String): Boolean =
    CjkCreditRoleWords.any { it.length > 1 && (prefix.startsWith(it) || prefix.endsWith(it)) }

private const val MAX_TITLE_LINE_LENGTH = 40
private const val MAX_CREDIT_PREFIX_LENGTH = 40
private const val MAX_CREDIT_PREFIX_TOKENS = 8
private const val MAX_CJK_ROLE_WORD_LENGTH = 5

private val CreditSeparators = charArrayOf(':', '：')
private const val CjkRoleChars = """\u4e00-\u9fff\u3400-\u4dbf\uac00-\ud7a3"""
private val CreditPrefixCharsRegex = Regex("""[a-z$CjkRoleChars \u3000/／&＆·・.\-、,，|+_]+""")
private val CreditPrefixTokenRegex = Regex("""[a-z]+|[$CjkRoleChars]+""")
private val GenericCreditPrefixRegex = Regex("""\p{L}[\p{L} /]{0,11}""")
private val EnglishByCreditRegex = Regex("""^([A-Za-z][A-Za-z&/ ]{1,40}?)\s+by\s*[:：\-]?\s+\S.*$""", RegexOption.IGNORE_CASE)
private val EnglishWordRegex = Regex("""[a-z]+""")
private val TitleArtistSeparatorRegex = Regex("""\s[-–—]\s""")
private val LyricNoticePrefixRegex = Regex("""^(?:©|℗|copyright\s*(?:©|\(c\)))""")

/** 酷狗/酷我等平台插在歌词里的授权声明和宣传语, 输入已转小写 */
private val LyricPromotionNoticeRegex = Regex(
    listOf(
        // 只认"未经许可/授权/同意"开头的声明, 避免误伤"未经风雨 不得不"这类正文
        """未经.{0,12}(?:许可|授权|同意|允许).*?(?:不得|禁止|请勿|翻唱|盗版)""",
        """本作品声明.*?著作权权利保留.*?不得""",
        // 授权主体不跨空白和标点; "已获得"必须在行首, "我们已获得自由却不需要谁的授权"这类正文不算声明
        """本作品[^\s\p{P}]{0,20}授权""",
        """^[\p{P}\s]*(?:本(?:歌曲|单曲|专辑|录音))?已获得[^\s\p{P}]{0,20}授权""",
        """版权所有\s*未经\s*许可\s*请勿\s*使用""",
        """本字幕由\s*tme\s*ai\s*技术生成""",
        """部分素材源自网络""",
        """酷我音乐.*?特别出品""",
        """酷狗.*?星曜计划""",
        """星曜计划.*?企划""",
        """酷狗.*?国潮""",
        """听国潮.*?酷狗""",
        """酷狗音乐.*?就是歌多""",
        """万物皆可\s*dj.{0,2}企划""",
        """听\s*dj\s*[,，]\s*到中国酷狗""",
        """本歌曲来自.{0,2}飓风计划""",
        """10亿现金激励.{0,2}千亿流量扶持""",
        """此歌曲由\s*vemus\s*未音\s*app""",
        """^[\p{P}\s]*(?:酷狗(?:音乐)?\s*)?黑胶复刻(?:版|计划)?[\p{P}\s]*$""",
        """此歌曲为没有填词的纯音乐""",
        """纯音乐\s*[,，]?\s*请(?:您)?欣赏""",
        """想听的歌在评\s*论区"""
    ).joinToString("|")
)

private const val OpeningBrackets = "【[(（「『〖<《"
private const val ClosingBrackets = "】])）」』〗>》"

private val LyricPartMarkers = setOf(
    "男", "女", "合", "齐", "全", "男女", "女男", "合唱", "独白", "旁白", "rap", "all", "both", "a", "b"
)

private val LyricNoticePhrases = listOf(
    "未经著作权人", "未經著作權人", "不得翻唱", "不得翻录", "不得翻錄", "请勿翻唱", "請勿翻唱", "禁止翻唱",
    "严禁翻唱", "不得转载", "禁止转载", "不得商用", "禁止商用", "版权所有", "版權所有", "享有本翻译作品",
    "翻译作品的著作权", "歌词翻译由", "大模型提供", "歌词贡献者", "翻译贡献者", "all rights reserved",
    "unauthorized reproduction", "嚴禁翻唱", "不得轉載", "禁止轉載", "享有本翻譯作品", "翻譯作品的著作權",
    "歌詞翻譯由", "歌詞貢獻者", "翻譯貢獻者"
)

private val EnglishCreditStopWords = setOf("by", "and", "of", "the", "feat", "ft", "featuring", "co", "with", "for")

private val EnglishStrictByRoles = setOf(
    "lyrics", "produced", "composed", "arranged", "mixed", "mastered", "recorded", "engineered", "programmed"
)

private val EnglishCreditRoleWords = setOf(
    "lyrics", "lyric", "lyricist", "lyricists", "words", "written", "writer", "writers", "composed", "composer",
    "composers", "composition", "music", "arranged", "arranger", "arrangers", "arrangement", "produced",
    "producer", "producers", "production", "executive", "vocal", "vocals", "vocalist", "backing", "background",
    "chorus", "harmony", "harmonies", "recorded", "recording", "engineer", "engineers", "engineered",
    "engineering", "assistant", "studio", "studios", "mixed", "mixing", "mix", "mixer", "mastered", "mastering",
    "master", "guitar", "guitars", "guitarist", "acoustic", "electric", "bass", "bassist", "drum", "drums",
    "drummer", "percussion", "keyboard", "keyboards", "keys", "piano", "pianist", "synth", "synthesizer",
    "strings", "string", "violin", "viola", "cello", "orchestra", "conductor", "programming", "programmed",
    "programmer", "editing", "editor", "edited", "tuning", "cover", "art", "artwork", "design", "designer",
    "director", "visual", "photography", "photographer", "op", "sp", "publisher", "publishing", "published",
    "label", "distribution", "distributed", "copyright", "special", "thanks", "supervisor", "coordinator",
    "manager", "marketing", "promotion", "planning", "planner", "presented", "original", "singer", "artist",
    "performed", "sound", "project", "video", "mv", "bilibili", "weibo", "wechat", "email", "contact", "qq",
    "douyin", "tiktok", "instagram", "youtube", "twitter"
)

private val CjkCreditRoleWords = setOf(
    "作词", "作詞", "作曲", "词曲", "詞曲", "填词", "填詞", "词", "詞", "曲", "歌", "作词人", "作詞人", "作曲人", "编曲人", "編曲人",
    "词作者", "曲作者", "作者", "歌词", "歌詞", "翻译", "翻譯", "校对", "校對",
    "编曲", "編曲", "编配", "編配", "配器", "编写", "編寫", "制作", "製作", "制作人", "製作人", "制作方", "製作方",
    "出品", "出品人", "出品方", "联合", "聯合", "发行", "發行", "发行方", "發行方", "出版", "版权", "版權",
    "版权方", "版權方", "授权", "授權", "代理", "统筹", "統籌", "策划", "策劃", "企划", "企劃", "监制", "監製",
    "总监", "總監", "总", "總", "执行", "執行", "艺人", "藝人", "经纪", "經紀", "宣传", "宣傳", "推广", "推廣",
    "宣发", "宣發", "宣推", "营销", "營銷", "市场", "市場", "商务", "商務", "合作", "媒介", "媒体", "媒體",
    "运营", "運營", "项目", "項目", "负责人", "負責人", "助理", "制片", "製片", "制片人", "製片人", "全网", "全網",
    "数字", "數字", "音乐", "音樂", "人声", "人聲", "和声", "和聲", "和音", "伴唱", "配唱", "演唱", "演唱者",
    "原唱", "歌手", "主唱", "录音", "錄音", "录音师", "錄音師", "录音棚", "錄音棚", "录音室", "錄音室", "录制",
    "錄製", "混音", "混音师", "混音師", "缩混", "縮混", "混缩", "混縮", "母带", "母帶", "处理", "處理", "工程", "工程师",
    "工程師", "后期", "後期", "编辑", "編輯", "修音", "调音", "調音", "音频", "音頻", "音效", "采样", "採樣",
    "编程", "編程", "节奏", "節奏", "鼓", "鼓手", "吉他", "吉他手", "贝斯", "貝斯", "贝司", "貝司", "键盘", "鍵盤",
    "钢琴", "鋼琴", "合成器", "弦乐", "弦樂", "絃樂", "弦乐团", "弦樂團", "絃樂團", "乐团", "樂團", "乐队", "樂隊", "管乐", "管樂",
    "铜管", "銅管", "木管", "打击乐", "打擊樂", "提琴", "小提琴", "中提琴", "大提琴", "长笛", "長笛", "萨克斯",
    "薩克斯", "小号", "小號", "古筝", "古箏", "二胡", "琵琶", "笛子", "竹笛", "唢呐", "嗩吶", "扬琴", "揚琴",
    "口琴", "手风琴", "手風琴", "指挥", "指揮", "首席", "演奏", "乐手", "樂手", "器乐", "器樂", "封面", "设计",
    "設計", "视觉", "視覺", "美术", "美術", "摄影", "攝影", "插画", "插畫", "海报", "海報", "视频", "視頻",
    "影像", "导演", "導演", "文案", "鸣谢", "鳴謝", "特别", "特別", "感谢", "感謝", "工作室", "公司", "厂牌",
    "廠牌", "监听", "監聽", "微博", "公众号", "公眾號", "抖音", "快手", "微信", "邮箱", "郵箱", "联系", "聯繫",
    "群", "羣", "작사", "작곡", "편곡", "보컬"
)

private const val SECTION_NAMES = "verse|pre-?chorus|post-?chorus|chorus|bridge|intro|outro|hook|refrain|interlude|" +
    "instrumental|break|solo|主歌|副歌|前奏|间奏|間奏|尾奏|サビ|[ABC]メロ"

/** 方括号里可以带演唱者，圆括号里常常是和声歌词，只认单独的段落名 */
private val SectionTagRegex = Regex(
    """[\[【](?:$SECTION_NAMES)(?:[\s\d:：].*)?[]】]|[(（](?:$SECTION_NAMES)[\s\d]*[)）]""",
    RegexOption.IGNORE_CASE
)

/** 是否为 [Verse 1] 这样的段落名，不是唱出来的歌词 */
fun isLyricSectionTag(text: String): Boolean = SectionTagRegex.matches(text.trim())
