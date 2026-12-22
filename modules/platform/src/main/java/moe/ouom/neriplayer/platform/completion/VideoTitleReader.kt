package moe.ouom.neriplayer.platform.completion

import moe.ouom.neriplayer.platform.playlistimport.match.compact
import moe.ouom.neriplayer.platform.playlistimport.match.importTitleCore
import moe.ouom.neriplayer.platform.playlistimport.match.normalizeImportText

/** 从视频标题里读出来的线索：拿什么去曲库搜，以及标题里哪几段可能就是歌名 */
internal class VideoTitleReading(val queries: List<String>, private val segments: Set<String>) {
    /** 歌名正好是标题里单独的一段，而不是碰巧包含在更长的词里 */
    fun names(songTitle: String): Boolean = importTitleCore(songTitle).compact() in segments
}

private const val MAX_QUERIES = 3
private const val MAX_QUERY_LENGTH = 60

private val quotedTitle = Regex("""[《「『“"]([^》」』”"]{1,60})[》」』”"]""")
private val squareNote = Regex("""[\[【〔]([^\]】〕]*)[\]】〕]""")
private val roundNote = Regex("""[(（]([^)）]*)[)）]""")
private val separator = Regex("""\s+[-–—]+\s+|[|｜丨/／·•:：~～]+|\s*——+\s*|(?<=[^\x00-\x7F])[-–—]+|[-–—]+(?=[^\x00-\x7F])""")

/** 说明画质、音质和视频形式的词，和歌曲是哪一首无关；放进搜索词里反而搜不到 */
private val videoNoise = Regex(
    """(?:official|lyrics?|music|full|live)\s*(?:music\s*)?(?:video|audio|mv)|\bofficial\b|\bm\s*/?\s*v\b|\bpv\b|\bost\b|\baudio\b|""" +
        """\b(?:4k|8k|2k|1080p?|2160p?|1440p?|720p?|\d{2,3}\s*fps|hdr|uhd|fhd|hd|hq|sq|flac|wav|dsd|24\s*bit|8d)\b|hi\s*-?\s*res|""" +
        """\d{2,3}帧|官方|正式版|完整版|高清|超清|蓝光|修复版?|重制版?|收藏级?|无损|高音质|音质|母带|杜比(?:全景声|视界)?|全景声|立体声|环绕|""" +
        """动态歌词|歌词版?|滚动字幕|(?:中|英|日|韩|双语?|中英|中日|中韩)?字幕?版|双语|中字|字幕|音源|纯享版?|首发|单曲循环|循环播放?|无限循环|""" +
        """翻唱|翻自|原唱|自制|投稿|推荐|耳机|主题曲|片尾曲|片头曲|插曲|好听|神曲|热歌|抖音|音乐现场|现场版?""",
    RegexOption.IGNORE_CASE
)

private val coverMarker = Regex("""翻唱|翻自|(?<![a-z])cover(?![a-z])|(?<![a-z])covered\s+by""", RegexOption.IGNORE_CASE)

/** 视频是别人翻唱的：歌还是那首歌，唱的人是 UP 主 */
internal fun isCoverVideo(title: String): Boolean = coverMarker.containsMatchIn(title)

internal fun readVideoTitle(title: String, uploader: String): VideoTitleReading {
    val quoted = quotedTitle.findAll(title).map { it.groupValues[1].trim() }.filter { it.withoutNoise().isNotBlank() }.toList()
    val rest = quotedTitle.replace(title, " ")
    // 【周杰伦】晴天 里的括号是歌手，【4K修复】晴天 里的是说明，去掉说明后空了的就不要
    val noted = (squareNote.findAll(rest) + roundNote.findAll(rest)).map { it.groupValues[1].withoutNoise() }.filter { it.isNotBlank() }.toList()
    val body = roundNote.replace(squareNote.replace(rest, " "), " ")
    val parts = body.split(separator).map { it.withoutNoise() }.filter { it.isNotBlank() }
    val surroundings = (parts + noted).distinct()
    val queries = when {
        quoted.isNotEmpty() -> listOf(
            listOf(quoted.first(), surroundings.firstOrNull().orEmpty()).query(),
            listOf(quoted.first(), uploader).query(),
            quoted.first()
        )
        else -> listOf((parts.take(2).ifEmpty { surroundings }).query(), surroundings.query(), (parts.take(1) + uploader).query())
    }
    return VideoTitleReading(
        queries = queries.map { it.take(MAX_QUERY_LENGTH).trim() }.filter { it.isNotBlank() }.distinct().take(MAX_QUERIES),
        segments = (quoted + surroundings + surroundings.flatMap { it.split(' ') }).mapTo(HashSet()) { normalizeImportText(it).compact() }
    )
}

private fun List<String>.query(): String = filter { it.isNotBlank() }.joinToString(" ")

private fun String.withoutNoise(): String = replace(videoNoise, " ").replace(Regex("""[^\p{L}\p{N}\p{M}'&×.!?？！]+"""), " ").trim()
