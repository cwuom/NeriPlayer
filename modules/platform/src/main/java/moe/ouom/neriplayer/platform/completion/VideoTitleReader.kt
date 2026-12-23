package moe.ouom.neriplayer.platform.completion

import moe.ouom.neriplayer.platform.playlistimport.match.compact
import moe.ouom.neriplayer.platform.playlistimport.match.importTitleCore
import moe.ouom.neriplayer.platform.playlistimport.match.normalizeImportText

private const val MAX_QUERY_LENGTH = 60
private const val MAX_PRECISE = 3
private const val LONGEST_SINGER = 24
private const val NAME = """([^\s()\[\]《》「」【】|/,。!:-]{2,20})"""

private val quotedText = Regex("""《([^》]{1,60})》|「([^」]{1,60})」|『([^』]{1,60})』|“([^”]{1,60})”|"([^"]{1,60})"""")
private val bracketNote = Regex("""[\[【〔]([^\]】〕]*)[\]】〕]|\(([^)]*)(?:\)|$)""")
private val dash = Regex("""\s+[-–—]+\s+|(?<=[^\x00-\x7F])[-–—]+|[-–—]+(?=[^\x00-\x7F])""")
private val separator = Regex(
    """${dash.pattern}|\s+[-–—]+|[-–—]+\s+|[–—]{2,}|(?<=[A-Za-z]{4})-(?=[A-Za-z]{4})|[|丨¦/·•:~〜_,。;!?]+(?=\D|$)|\s+[x×]\s+"""
)
private val joinMark = Regex("""\s*[×+]\s*|\s+x\s+""", RegexOption.IGNORE_CASE)
private val creditedSinger = Regex("""(?:原唱|演唱者?|歌手|翻自|cover(?:ed)?(?:\s+by)?)\s*:?\s*$NAME""", RegexOption.IGNORE_CASE)
private val creditedOriginal = Regex("""(?:原唱|翻自)\s*:\s*$NAME""")
private val workBefore = Regex("""(?:专辑|电影|电视剧|动漫|动画|综艺|游戏|选自|出自|来自|收录于)\s*:?\s*$""")
private val workAfter = Regex(
    """^\s*(?:[^\s,|《》-]{0,8}(?:主题曲|片[头尾]曲|插曲)|原声|预告|专辑|中的|里的|ost|op(?![a-z])|ed(?![a-z]))""",
    RegexOption.IGNORE_CASE
)
private val singerTail = Regex("""(?:的|这版|这才是|一首|这首|那首|最新|新歌|深情|再唱|演唱|献唱|代表作|成名曲|唱)+$""")

/** 引号里的一段。书名号里多半是歌名，但也可能是电影、专辑或节目；别的引号里常常是一句歌词 */
private class QuotedText(val text: String, val before: String, val after: String, val inBookMarks: Boolean) {
    private val isWork = workBefore.containsMatchIn(before) || workAfter.containsMatchIn(after)
    private val isLyric = text.looksLikeLyric()
    val couldBeTitle get() = !isWork && !isLyric
    val isSurelyTitle get() = inBookMarks && couldBeTitle

    /** 紧挨着歌名的名字，多半是歌手 */
    fun neighbours(): List<String> = listOfNotNull(before.lastName(), after.firstName())

    fun doubt(): Int = (if (isLyric) 4 else 0) + (if (isWork) 2 else 0) + if (inBookMarks) 0 else 1
}

/**
 * 从视频标题里读出来的线索
 *
 * B 站的标题没有固定写法，谁是歌名谁是歌手常常分不清。这里不急着下结论，
 * 而是按把握大小给出好几种读法，由曲库的搜索结果来判断哪种对
 */
internal class VideoTitleReading(
    /** 统一过写法的标题 */
    val text: String,
    private val uploader: String,
    /** 开头的数字，多半是曲目编号，也可能就是歌名 */
    private val number: String? = null
) {
    private val quoted = quotedIn(text)
    private val body = quotedText.replace(text, " | ")
    private val notes = notesIn(body)
    private val parts = bracketNote.replace(body, " | ").pieces()
    private val tidyParts = (parts + notes).tidied()
    private val words = (parts + notes).words()
    private val quotedTitles = quotedTitles()

    /** 可能的歌名，最像的在前；写得不规矩时歌手也会混在里面 */
    val titles: List<String> = (quotedTitles + tidyParts + words + quoted.texts()).distinct()

    /** 翻唱视频写明了原唱时，歌名旁边的名字就是翻唱的人 */
    val performer: String? = performer()

    /** 把握最大的几种读法 */
    val precise: List<String> = preciseQueries().asQueries().take(MAX_PRECISE)

    /** 前面都没找到时再换的读法，越往后越宽 */
    val loose: List<String> = looseQueries().asQueries()

    private val normalized = " ${normalizeImportText(text)} "
    private val segments = (quoted.texts() + parts + notes + titles + listOfNotNull(number)).keys()
    private val noteWords = notes.words().keys()
    private val anchors = anchors()
    private val joined = joinMark.split(text).map { it.key() }

    /** 歌名在标题里自成一段，而不是碰巧包含在更长的词里 */
    fun names(songTitle: String): Boolean {
        val core = importTitleCore(songTitle)
        return core.compact() in segments || normalized.standsAlone(core)
    }

    /** [name] 占了那一段的大半；一句长话里碰巧出现的词不算 */
    fun mostlyIs(name: String): Boolean = anchors.any { name in it && name.length * 2 > it.length }

    /** 只有一个字的歌名要写在正经位置上，括号里零散的一个字不算 */
    fun isStray(name: String): Boolean = name.length == 1 && name in noteWords && titles.first().key() != name

    /** 「A × B」连着唱两首：[name] 挨着连接号，另一边又不是它的歌手 */
    fun joinsAnother(name: String, singers: Collection<String>): Boolean = joined.zipWithNext().any { (left, right) ->
        val other = if (left.endsWith(name)) right else if (right.startsWith(name)) left else return@any false
        singers.none { other.startsWith(it) || other.endsWith(it) }
    }

    /** 标题里单独写着的名字，或者夹在中文里的中文名 */
    fun mentionsSinger(name: String): Boolean {
        val key = name.key()
        return key in segments || (key.length >= 2 && !key.isWestern() && key in normalized.compact())
    }

    /** 已经从曲库认出标题里的 [singer] 是歌手，剩下的几段挨个和 TA 一起搜 */
    fun withSinger(singer: String): List<String> =
        (titles + listOfNotNull(number)).map { it.replace(singer, " ", ignoreCase = true) }.tidied().map { query(it, singer) }.asQueries()

    /** 歌名应该就在这几段里：有书名号的只看书名号，没有的才看其余各段 */
    private fun anchors(): Set<String> = quoted.filter { it.isSurelyTitle }.texts().ifEmpty { titles }
        .flatMap { listOf(it) + it.split(joinMark) + bracketNote.replace(it, " | ").pieces() }.keys()

    private fun looseQueries(): List<String> = titles.take(1).map { query(it, uploader) } + quotedTitles.drop(1) + tidyParts + words +
        (parts + notes).joinToString(" ") + listOfNotNull(number?.let { query(it, titles.firstOrNull().orEmpty()) })

    /** 「歌手 - 歌名」已经写全了的话，书名号以外的引号里多半是歌词 */
    private fun quotedTitles(): List<String> {
        val certain = quoted.filter { it.isSurelyTitle }.texts()
        if (certain.isNotEmpty()) return certain
        val written = bracketNote.replace(body, " ").split(dash).map { it.withoutNoise() }.tidied()
        return if (written.size >= 2) emptyList() else quoted.filter { it.couldBeTitle }.texts()
    }

    private fun preciseQueries(): List<String> {
        val title = quotedTitles.firstOrNull() ?: return unquotedQueries()
        val singers = singers()
        return listOf(singers.getOrNull(0), null, singers.getOrNull(1)).map { query(title, it.orEmpty()) }
    }

    private fun unquotedQueries(): List<String> {
        // 开头就是一句感想的，歌名在括号里
        val remark = notes.isNotEmpty() && parts.firstOrNull()?.looksLikeLyric() == true
        val main = if (remark) emptyList() else parts.tidied()
        val pair = main.take(2).joinToString(" ")
        return when (main.size) {
            0 -> listOf(notes.take(2).joinToString(" ")) + notes
            1 -> listOf(pair) + notes.map { query(pair, it) }
            else -> listOf(pair, main[0], main[1])
        }
    }

    /** 写明了「原唱：」的最可信，其次是紧挨着歌名的名字 */
    private fun singers(): List<String> {
        val credited = creditedSinger.findAll(text).map { it.groupValues[1] }.toList()
        val beside = quoted.filter { it.couldBeTitle }.take(1).flatMap { it.neighbours() }
        return (credited + beside + notes + parts).filter { it.couldBeSinger() }.distinct()
    }

    private fun performer(): String? {
        val original = creditedOriginal.find(text) ?: return null
        val before = quoted.firstOrNull { it.couldBeTitle }?.before ?: return null
        val name = before.lastName() ?: notesIn(before).lastOrNull() ?: return null
        return name.takeUnless { it.length > LONGEST_SINGER || it.equals(original.groupValues[1], ignoreCase = true) }
    }
}

internal fun readVideoTitle(title: String, uploader: String): VideoTitleReading = VideoTitleReading(plainVideoTitle(title), uploader, uncertainNumber(title))

private fun quotedIn(text: String): List<QuotedText> = quotedText.findAll(text)
    .map { QuotedText(it.inner().trim(), text.substring(0, it.range.first), text.substring(it.range.last + 1), it.value.startsWith('《')) }
    .filter { it.text.withoutNoise().isNotEmpty() }
    .sortedBy { it.doubt() }
    .toList()

private fun notesIn(text: String): List<String> = bracketNote.findAll(text).flatMap { it.inner().pieces() }.toList()

/** 歌名前面、后面紧挨着的那个名字；中文只取离歌名最近的词 */
private fun String.lastName(): String? = outsideNotes().lastOrNull()?.titleWords()?.lastOrNull().asSinger()

private fun String.firstName(): String? = outsideNotes().firstOrNull()?.titleWords()?.firstOrNull().asSinger()

private fun String.outsideNotes(): List<String> = bracketNote.replace(quotedText.replace(this, " | "), " | ").pieces()

private fun String.couldBeSinger(): Boolean = length <= LONGEST_SINGER && !looksLikeLyric()

private fun String?.asSinger(): String? = this?.replace(singerTail, "")?.trim()?.takeIf { it.isNotEmpty() }

private fun MatchResult.inner(): String = groupValues.drop(1).firstOrNull { it.isNotEmpty() }.orEmpty()

private fun String.pieces(): List<String> = split(separator).map { it.withoutNoise() }.filter { it.isNotEmpty() }

private fun List<String>.tidied(): List<String> = map { it.titleWords().joinToString(" ") }.filter { it.isNotEmpty() }

private fun List<String>.words(): List<String> = flatMap { it.titleWords() }.distinct()

private fun List<String>.keys(): Set<String> = mapTo(HashSet()) { it.key() }

private fun List<QuotedText>.texts(): List<String> = map { it.text }

private fun query(title: String, singer: String): String = "$title $singer".trim()

private fun List<String>.asQueries(): List<String> = map { it.take(MAX_QUERY_LENGTH).trim() }.filter { it.isNotEmpty() }.distinct()

/** 比较用的写法：不分繁简、大小写，不留空格和标点 */
internal fun String.key(): String = normalizeImportText(this).compact()
