package moe.ouom.neriplayer.platform.completion

import java.text.Normalizer
import kotlin.math.abs

/** 汉字、假名、谚文之外的字母和数字都算西文；名字常常靠文字种类的变化和旁边的词分开 */
internal enum class Script { HAN, KANA, HANGUL, LATIN, OTHER }

private val scriptRanges = listOf(
    '\u4e00'..'\u9fff' to Script.HAN,
    '\u3400'..'\u4dbf' to Script.HAN,
    '々'..'々' to Script.HAN,
    '\u3040'..'\u30ff' to Script.KANA,
    '\u31f0'..'\u31ff' to Script.KANA,
    '\uac00'..'\ud7a3' to Script.HANGUL,
    '\u1100'..'\u11ff' to Script.HANGUL
)

internal fun Char.script(): Script =
    scriptRanges.firstOrNull { this in it.first }?.second ?: if (isLetterOrDigit()) Script.LATIN else Script.OTHER

internal fun String.hanCount(): Int = count { it.script() == Script.HAN }

private const val HAN = "\\u4e00-\\u9fff"

/** 「程 艾 影」这种一个字一个空格的写法 */
private val spacedOutWord = Regex("""(?<![\p{L}\p{N}])[$HAN](?: [$HAN]){2,}(?![\p{L}\p{N}])""")
private val leadingNumber = Regex(
    """^\s*(?:(?:p|track|no\.?)\s*\d{1,3}|第\s*\d{1,4}\s*[首期集]|0\d{1,2}|\d{1,3}(?=\s*[.、_)]))[\s\-_.、:)]*(?=[^\d\s])""",
    RegexOption.IGNORE_CASE
)

/** 「01 - 女王蜂」：没有点号、顿号时，开头的数字也可能就是歌名 */
private val unmarkedNumber = Regex("""^\s*(0\d{1,2})(?=[\s\-])""")

/** [plainVideoTitle] 当成曲目编号去掉了，但拿不准的数字 */
internal fun uncertainNumber(title: String): String? = unmarkedNumber.find(Normalizer.normalize(title, Normalizer.Form.NFKC))?.groupValues?.get(1)

private val fileExtension = Regex("""\.(?:flac|mp3|wav|ape|m4a|mp4|aac|ogg)(?![a-z0-9])""", RegexOption.IGNORE_CASE)

/** 花体字母、全角符号、逐字空开、曲目编号和文件后缀都先统一成平常的写法 */
internal fun plainVideoTitle(title: String): String = Normalizer.normalize(title, Normalizer.Form.NFKC)
    .replace(spacedOutWord) { it.value.replace(" ", "") }
    .replace(leadingNumber, "")
    .replace(fileExtension, " ")
    .trim()

/** 说明画质、音质和视频形式的词，和歌曲是哪一首无关；放进搜索词里反而搜不到 */
private val westernNoise = listOf(
    """(?:official|lyrics?|music|full|live)\s*(?:music\s*)?(?:video|audio|mv)""",
    """official|audio|lyrics?|karaoke|ktv|pv|ost|m\s*/?\s*v|sky\s*studio|dolby(?:\s*(?:atmos|vision))?|hi\s*-?\s*res""",
    """(?:4k|8k|2k)(?:\s*\d{2,3}\s*(?:fps|帧)?)?|\d{3,4}p(?:\d{2})?|\d{2,3}\s*fps|hdr|uhd|fhd|hd|hq|sq|h\.?26[45]|flac|wav|dsd|24\s*bit|8d"""
)
private val chineseNoise = listOf(
    """在?(?:百万|千万)(?:豪装|级)?的?(?:录音棚|装备|设备|音响)?[里中]?(?:大声|沉浸)?(?:试|聆)?听?|黑胶(?:试听|唱片|版)?|试听""",
    """官方|正式版|完整版|超?高清|超清|蓝光|(?:极致)?修复版?|重制版?|(?:纯享)?收藏[级版]?|珍藏版?|私藏馆?|无损|高音质|高质量|高品质|[画音]质|母带""",
    """\d{2,3}帧|杜比(?:全景声|视界|音效)?|全景声|立体声|环绕|无卡顿版?|原生|全网|(?:sky\s*)?光遇""",
    """(?:动态|滚动|中文|英文|双语|罗马音|中英|中日|中韩)?歌词(?:排版|精读|详解|纯享版|版)?|(?:中英|中日|中韩|双语|卡拉ok|[中英日韩带])?字幕版?|卡拉ok|双语|中字""",
    """可视化|音源|音轨|纯享版?|首发|首唱|单曲循环|循环播放?|无限循环""",
    """翻唱|翻自|原唱|原版|自制|投稿|推荐|耳机|主题曲|片尾曲|片头曲|插曲|好听到?爆?|神曲|热歌|热门|爆火|封神之作|神级|超神|抖音|音乐现场|现场版?|经典"""
)

/** 不用 `\b`：安卓把汉字也算作单词，「晴天MV」中间没有边界 */
private val videoNoise = Regex(
    """(?<![a-z0-9])(?:${westernNoise.joinToString("|")})(?![a-z0-9])|${chineseNoise.joinToString("|")}""",
    RegexOption.IGNORE_CASE
)
private val notInNames = Regex("""[^\p{L}\p{N}\p{M}'&×.!?+\-]+""")
private val looseMark = Regex("""(?<![\p{L}\p{N}.!?])['&×.!?+\-]+|(?<=\s)['&×+\-]+(?=\s)|['&×+\-]+$""")

internal fun String.withoutNoise(): String = replace(videoNoise, " ").replace(notInNames, " ").replace(looseMark, " ").replace(Regex("""\s+"""), " ").trim()

/** 整个词都在说视频是什么形式：鼓谱、教学、编舞…… */
private val descriptiveWord = Regex(
    """[$HAN]*(?:[鼓琴简曲吉他扒态]谱|谱子|教学|教程|录音棚|编舞|舞蹈|手势舞|翻跳|背景|素材|伴奏|指弹|弹唱|翻弹|架子鼓|尤克里里|拇指琴|卡林巴|萨克斯|""" +
        """歌单|下载|原创|搬运|字幕组|预告|合集|盘点|频道|演示|讲解|录制|歌会|纪念|音乐会|音乐节|演唱会|跨年|晚会|春晚|盛典|舞台|日推|和声|粤语|国语|完整|网友|热搜|填词|改编|车载)[$HAN]*"""
)
private val fillerWord = Regex("""[的了是在有就都真最超太这那首我你他她吧啊呀吗呢版曲歌唱听谱mM]""")

/** 按空格分成词；连着的西文词算一个，「Shape of You」不能拆 */
internal fun String.titleWords(): List<String> {
    val words = ArrayList<String>()
    replace(descriptiveWord, " ").split(' ').filter { it.isNotBlank() }.forEach { word ->
        val joined = words.isNotEmpty() && word.isWestern() && words.last().isWestern()
        if (joined) words[words.lastIndex] = "${words.last()} $word" else words += word
    }
    return words.filterNot { fillerWord.matches(it) }
}

internal fun String.isWestern(): Boolean = all { it.script() == Script.LATIN || it.script() == Script.OTHER }

private const val LONGEST_HAN_NAME = 11
private const val LYRIC_LINE_LENGTH = 8
private val sentenceMark = Regex("""[,。;…~!?](?=.)""")

/** 引号里常常是一句歌词或者一句感想，不是歌名 */
internal fun String.looksLikeLyric(): Boolean {
    val han = hanCount()
    if (han > LONGEST_HAN_NAME) return true
    return han >= LYRIC_LINE_LENGTH && (sentenceMark.containsMatchIn(this) || trim().contains(' '))
}

/** [name] 两头都断得开：标点、空格，或者文字种类变了 */
internal fun String.standsAlone(name: String): Boolean {
    if (name.isBlank()) return false
    return Regex(Regex.escape(name)).findAll(this).any { found ->
        breaksBetween(found.range.first - 1, found.range.first) && breaksBetween(found.range.last, found.range.last + 1)
    }
}

private fun String.breaksBetween(left: Int, right: Int): Boolean =
    left < 0 || right > lastIndex || this[left].script() != this[right].script()

private const val SHORTEST_MISSPELT = 4

/** 差一个字以内：标题里打错字、多字少字很常见 */
internal fun String.almost(other: String): Boolean {
    if (minOf(length, other.length) < SHORTEST_MISSPELT || abs(length - other.length) > 1) return false
    val head = commonPrefixWith(other).length
    val left = drop(head)
    val right = other.drop(head)
    return left.drop(1) == right.drop(1) || left.drop(1) == right || left == right.drop(1)
}
