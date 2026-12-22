package moe.ouom.neriplayer.platform.completion

import kotlin.math.abs
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchConfidence
import moe.ouom.neriplayer.data.model.music.SongSearchInfo
import moe.ouom.neriplayer.platform.playlistimport.match.compact
import moe.ouom.neriplayer.platform.playlistimport.match.importTitleCore
import moe.ouom.neriplayer.platform.playlistimport.match.importVersionMarkers
import moe.ouom.neriplayer.platform.playlistimport.match.normalizeImportText
import moe.ouom.neriplayer.platform.playlistimport.text.parseFlexibleDurationMs

private const val MAX_POSITION = 10
private const val CLOSE_MS = 3_000L
private const val NEAR_MS = 8_000L
private const val ROUGH_MS = 20_000L

/** 视频常常多一段片头片尾；比歌短很多的多半只是片段 */
private const val SHORTER_MS = 45_000L
private const val LONGER_MS = 90_000L

private val coverMarker = Regex("""翻唱|翻自|原唱\s*[:：]|(?<![a-z])cover(?![a-z])|(?<![a-z])covered\s+by""", RegexOption.IGNORE_CASE)

/** 这些词不代表另一个版本：「录音棚试听」不是试听版，「原唱最好听」不是翻唱 */
private val harmlessWords = Regex("""试听|原唱(?!\s*:)|[鼓琴吉他]谱|cd音轨""", RegexOption.IGNORE_CASE)
private val notJustTheSong = Regex(
    """教学|教程|reaction|盘点|合集|串烧|混剪|舞蹈|编舞|翻跳|手势舞|解说|乐评|测评|连唱|type\s*beat""",
    RegexOption.IGNORE_CASE
)
private val quoteInName = Regex("""[《【「『“]""")
private val nameNote = Regex("""[(（\[]([^)）\]]*)[)）\]]""")
private val sameScript = Regex("""[\u4e00-\u9fff\u3040-\u30ff]{2,}|[a-z][a-z0-9 ]+[a-z0-9]""")
private val nobodySingers = setOf("dj", "mc", "群星", "华语群星", "va", "variousartists", "佚名", "网络歌手", "纯音乐", "伴奏", "音乐", "港乐", "粤语", "翻唱", "现场", "官方")

/** 视频是别人翻唱的：歌还是那首歌，唱的人是 UP 主 */
internal fun isCoverVideo(title: String): Boolean = coverMarker.containsMatchIn(title)

/** 曲库里的一首歌和这个视频有多像 */
internal class SongVideoMatch(
    val track: CatalogTrack,
    val score: Int,
    val confidence: EditableLyricMatchConfidence,
    /** 歌名和歌手都见到了，最多只差版本或时长 */
    val identified: Boolean,
    /** 曲库这首多写了「Live」「Remix」，视频却没提 */
    val otherVersion: Boolean,
    /** 标题里出现的歌手 */
    val singers: Set<String>
)

/** 曲库的一条结果，拆成比较时要用的样子 */
internal class CatalogTrack(val info: SongSearchInfo) {
    val core = importTitleCore(info.songName)
    val name = core.compact()
    val fullName = info.songName.key()
    val identity = fullName + info.singer.key()
    val durationMs = parseFlexibleDurationMs(info.duration)
    val coverUrl = info.coverUrl?.takeIf(String::isNotBlank)

    /** 有人把整个视频标题当歌名传到了曲库，拿来当歌名等于没改 */
    val isVideoTitle = quoteInName.containsMatchIn(info.songName)

    /** 每位歌手的几种写法；和歌名同名时，标题里那几个字只能算歌名 */
    val singers = info.singer.split('/', '、', '&', ',').map(::spellings).filter { it.isNotEmpty() }
        .map { spellings -> spellings.filterTo(LinkedHashSet()) { it.compact() != name } }

    /** 「G.E.M.邓紫棋」在标题里常常只写邓紫棋，「BTS (防弹少年团)」只写一半 */
    private fun spellings(singer: String): List<String> {
        val plain = normalizeImportText(nameNote.replace(singer, " "))
        val notes = nameNote.findAll(singer).map { normalizeImportText(it.groupValues[1]) }
        return (listOf(plain) + notes + sameScript.findAll(plain).map { it.value.trim() })
            .filter { it.isNotEmpty() && it.compact() !in nobodySingers }.distinct()
    }
}

private enum class NameEvidence(val points: Int) { NAMED(50), INSIDE(40), MISSPELT(34), NONE(0) }

private class SingerEvidence(val seen: List<Set<String>>, val uploaded: Boolean, total: Int) {
    val found = seen.isNotEmpty() || uploaded
    val points = if (uploaded) 22 else if (total == 0) 0 else 30 * seen.size / total
}

private class Evidence(val name: NameEvidence, val singer: SingerEvidence, val versions: Int, val gapMs: Long?) {
    val points = name.points + singer.points + versionPoints(versions) + durationPoints(gapMs)
}

/** 反过来看：把曲库的歌当成要找的，看它的歌名、歌手、版本和时长在不在这个视频上 */
internal class SongVideoMatcher(private val query: SongCompletionQuery, private val reading: VideoTitleReading) {
    private val title = " ${normalizeImportText(reading.text)} "
    private val uploader = " ${normalizeImportText(query.artist)} "
    private val versionText = normalizeImportText(harmlessWords.replace(reading.text, " "))
    private val sung = isCoverVideo(reading.text)
    private val mixed = notJustTheSong.containsMatchIn(reading.text)
    private val likeliest = reading.titles.firstOrNull()?.key()

    /** [position] 是这首歌在搜索结果里排第几：歌名一样时，排在前面的多半是大家在找的那首 */
    fun match(info: SongSearchInfo, position: Int): SongVideoMatch? {
        val track = CatalogTrack(info)
        val evidence = Evidence(nameEvidence(track), singerEvidence(track), versionGap(track), durationGap(track))
        if (!isPossible(track, evidence)) return null
        return SongVideoMatch(
            track = track,
            score = evidence.points + namePoints(track) + (MAX_POSITION - position).coerceAtLeast(0),
            confidence = confidence(track, evidence),
            identified = isIdentified(track, evidence),
            otherVersion = evidence.versions > 0,
            singers = evidence.singer.seen.flatten().mapTo(HashSet()) { it.compact() }
        )
    }

    private fun isPossible(track: CatalogTrack, evidence: Evidence): Boolean = when (evidence.name) {
        NameEvidence.NONE -> false
        NameEvidence.MISSPELT -> true
        else -> evidence.singer.found || reading.mostlyIs(track.name)
    }

    private fun isIdentified(track: CatalogTrack, evidence: Evidence): Boolean =
        evidence.singer.found && !track.isVideoTitle && evidence.name != NameEvidence.MISSPELT

    private fun confidence(track: CatalogTrack, evidence: Evidence): EditableLyricMatchConfidence {
        val identified = isIdentified(track, evidence)
        val sameLength = evidence.versions == 0 && evidence.gapMs.isPlausible()
        return when {
            identified && sameLength && isWholeSong(track) -> EditableLyricMatchConfidence.HIGH
            identified || isSameRecording(track, evidence) -> EditableLyricMatchConfidence.MEDIUM
            else -> EditableLyricMatchConfidence.LOW
        }
    }

    private fun durationGap(track: CatalogTrack): Long? =
        if (track.durationMs > 0L && query.durationMs > 0L) query.durationMs - track.durationMs else null

    /** 不管歌名对不对，先看这首歌的歌手是不是写在标题里 */
    fun singersIn(info: SongSearchInfo): List<String> =
        CatalogTrack(info).singers.mapNotNull { spellings -> spellings.firstOrNull(reading::mentionsSinger) }

    private fun nameEvidence(track: CatalogTrack): NameEvidence {
        val name = track.name
        return when {
            name.isEmpty() -> NameEvidence.NONE
            reading.isStray(name) -> NameEvidence.MISSPELT
            reading.names(track.info.songName) -> NameEvidence.NAMED
            name.length >= shortestInside(name) && name in title.compact() -> NameEvidence.INSIDE
            reading.titles.any { it.key().almost(name) } -> NameEvidence.MISSPELT
            else -> NameEvidence.NONE
        }
    }

    private fun singerEvidence(track: CatalogTrack): SingerEvidence {
        val rest = title.replace(track.core, " ")
        val seen = track.singers.filter { spellings -> spellings.any(rest::mentions) }
        val uploaded = seen.isEmpty() && track.singers.any { spellings -> spellings.any(uploader::mentions) }
        return SingerEvidence(seen, uploaded, track.singers.size)
    }

    /** 不是翻唱、教学，也不是连着唱好几首 */
    private fun isWholeSong(track: CatalogTrack): Boolean =
        !sung && !mixed && !reading.joinsAnother(track.name, track.singers.flatten().map { it.compact() })

    /** 时长几乎分秒不差，歌名写错了或者没写歌手也多半是它 */
    private fun isSameRecording(track: CatalogTrack, evidence: Evidence): Boolean {
        if (evidence.versions != 0 || track.isVideoTitle || track.name.length < 3) return false
        val allowed = if (evidence.singer.found) NEAR_MS else if (reading.titles.size == 1) CLOSE_MS else return false
        return evidence.gapMs != null && abs(evidence.gapMs) <= allowed
    }

    /** 0 一样；正数是曲库这首多出来的版本说明，负数是视频写了而曲库没有 */
    private fun versionGap(track: CatalogTrack): Int {
        // 「DJ Snake」里的 DJ 是人名，不是 DJ 版
        val video = importVersionMarkers(track.singers.flatten().fold(versionText) { text, singer -> text.replace(singer, " ") })
        val catalog = importVersionMarkers(track.info.songName)
        val extra = (catalog - video).size
        return if (extra > 0) extra else -(video - catalog).size
    }

    private fun namePoints(track: CatalogTrack): Int {
        val likely = if (track.name == likeliest) 10 else 0
        val written = if (track.fullName != track.name && track.fullName in title.compact()) 8 else 0
        return likely + written - if (track.isVideoTitle) 30 else 0
    }
}

/** 西文短词太容易从别的词里冒出来 */
private fun shortestInside(name: String): Int = if (name.isWestern()) 5 else 2

private fun versionPoints(gap: Int): Int = if (gap > 0) -20 * gap else 6 * gap

private fun durationPoints(gap: Long?): Int = when {
    gap == null -> 0
    abs(gap) <= CLOSE_MS -> 18
    abs(gap) <= NEAR_MS -> 14
    abs(gap) <= ROUGH_MS -> 8
    gap.isPlausible() -> 3
    else -> -12
}

private fun Long?.isPlausible(): Boolean = this == null || this in -SHORTER_MS..LONGER_MS

/** 短名字和西文名字要自成一词，免得「烟」「Joe」从别的词里冒出来 */
private fun String.mentions(name: String): Boolean {
    val compact = name.compact()
    return standsAlone(name) || compact.length >= shortestInside(compact) && compact in compact()
}
