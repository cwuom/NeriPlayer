package moe.ouom.neriplayer.lyrics.align

import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.lyrics.parser.hasRealLineTimes
import java.security.MessageDigest

/** 查一行歌词的读音，每个单位一组符号编号，读不出的是空的 */
fun interface LyricPronouncer {
    fun pronounce(text: String, unitEnds: IntArray, language: LyricAlignLanguage): List<IntArray>
}

internal class PlannedLine(val entryIndex: Int, val unitEnds: IntArray)

/** 交给对齐器的全部输入：读音符号按顺序平铺，另外两个数组是字和行的终点 */
class LyricAlignPlan internal constructor(
    internal val lines: List<PlannedLine>,
    val symbols: IntArray,
    val unitEnds: IntArray,
    val lineEnds: IntArray,
    /** 歌词自带的行时间；歌词没有时间戳时是空的 */
    val lineStartMs: IntArray,
    /** 括号里的垫词，听不到时可以跳过；每行至少有一个字不是 */
    val asides: BooleanArray
) {
    val timed: Boolean get() = lineStartMs.isNotEmpty()

    /** [times] 前一半是每个字的开始时间，后一半是结束时间，对不上的行是 -1 */
    fun toAlignment(times: IntArray, trusted: BooleanArray, offsetMs: Int?): LyricAlignment {
        val units = unitEnds.size
        var from = 0
        val aligned = lines.mapIndexed { index, line ->
            val to = lineEnds[index]
            AlignedLyricLine(
                entryIndex = line.entryIndex,
                unitEnds = line.unitEnds,
                startMs = times.copyOfRange(from, to),
                endMs = times.copyOfRange(units + from, units + to),
                trusted = trusted[index] && times[from] >= 0
            ).also { from = to }
        }
        return LyricAlignment(aligned, offsetMs, timed)
    }
}

private const val MIN_SUNG_LINES = 2
/** 超过这个数多半不是歌词，对齐要的内存也会很大 */
private const val MAX_SYMBOLS = 20_000
/** 写坏的时间可以大到放不进 Int，原生层相减时还会溢出；一天以后的都当成一天 */
private const val LATEST_LINE_MS = 24L * 60 * 60 * 1_000

/** 准备对齐 [entries]；没有模型读得出来的歌词时返回 null */
fun planLyricAlignment(entries: List<LyricEntry>, pronouncer: LyricPronouncer): LyricAlignPlan? {
    val timed = entries.hasRealLineTimes()
    val sung = assignLineRoles(entries, timed).sung
    val languages = lyricLanguages(sung.map { ScriptCount(entries[it].text) })
    val symbols = ArrayList<Int>()
    val unitEnds = ArrayList<Int>()
    val lineEnds = ArrayList<Int>()
    val lines = ArrayList<PlannedLine>()
    val asides = ArrayList<Boolean>()
    sung.forEachIndexed { index, entryIndex ->
        val line = readLine(entries[entryIndex].text, languages[index], pronouncer) ?: return@forEachIndexed
        line.symbols.forEach { unit ->
            unit.forEach(symbols::add)
            unitEnds += symbols.size
        }
        lineEnds += unitEnds.size
        asides += line.asides
        lines += PlannedLine(entryIndex, line.unitEnds)
    }
    if (lines.size < MIN_SUNG_LINES || symbols.size > MAX_SYMBOLS) return null
    return LyricAlignPlan(
        lines = lines,
        symbols = symbols.toIntArray(),
        unitEnds = unitEnds.toIntArray(),
        lineEnds = lineEnds.toIntArray(),
        lineStartMs = if (timed) IntArray(lines.size) { entries[lines[it].entryIndex].startTimeMs.coerceIn(0L, LATEST_LINE_MS).toInt() } else IntArray(0),
        asides = asides.toBooleanArray()
    )
}

private class ReadLine(val unitEnds: IntArray, val symbols: List<IntArray>, val asides: List<Boolean>)

/** 读不出的字并进前一个字；整行都读不出时返回 null */
private fun readLine(text: String, language: LyricAlignLanguage, pronouncer: LyricPronouncer): ReadLine? {
    val units = splitLyricUnits(text)
    val read = pronouncer.pronounce(pronounceableText(text), units, language)
    val readable = units.indices.filter { read.canRead(it) }
    if (readable.isEmpty()) return null
    val ends = IntArray(readable.size) { index ->
        if (index == readable.lastIndex) text.length else units[readable[index + 1] - 1]
    }
    val asides = bracketedUnits(text, units).slice(readable)
    // 整行都在括号里时，这一行就是它们
    return ReadLine(ends, readable.map(read::get), if (asides.all { it }) asides.map { false } else asides)
}

private fun List<IntArray>.canRead(unit: Int): Boolean = unit < size && this[unit].isNotEmpty()

/** 同样的文字和行时间得到同样的值，用来认出以前对齐过的歌词 */
fun lyricFingerprint(entries: List<LyricEntry>): String {
    val digest = MessageDigest.getInstance("SHA-256")
    entries.forEach { entry ->
        digest.update(entry.startTimeMs.toString().toByteArray())
        digest.update(0)
        digest.update(entry.text.toByteArray())
        digest.update(0)
    }
    return digest.digest().take(FINGERPRINT_BYTES).joinToString("") { "%02x".format(it) }
}

private const val FINGERPRINT_BYTES = 16
