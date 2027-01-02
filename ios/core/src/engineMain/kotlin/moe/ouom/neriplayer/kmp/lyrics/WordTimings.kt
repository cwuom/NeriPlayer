package moe.ouom.neriplayer.kmp.lyrics

import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.ln
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.model.lyrics.WordTiming
import moe.ouom.neriplayer.engine.lyrics.CalibrationRules
import moe.ouom.neriplayer.engine.lyrics.WordCalibration
import moe.ouom.neriplayer.kmp.library.Database
import moe.ouom.neriplayer.kmp.net.LenientJson
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.net.guarded
import moe.ouom.neriplayer.lyrics.align.AlignedLyricLine
import moe.ouom.neriplayer.lyrics.align.LyricAlignPlan
import moe.ouom.neriplayer.lyrics.align.LyricAlignment
import moe.ouom.neriplayer.lyrics.align.LyricPronouncer
import moe.ouom.neriplayer.lyrics.align.lyricFingerprint
import moe.ouom.neriplayer.lyrics.align.measureLyricShift
import moe.ouom.neriplayer.lyrics.align.planLyricAlignment
import moe.ouom.neriplayer.lyrics.parser.hasRealLineTimes

/** 查读音用的表，由应用那边打开 */
interface LyricReader {
    /** 依次是每个字的符号个数和符号编号，读不了时为空；[language] 是普通话 0、英语 1、日语 2、粤语 3 */
    fun pronounce(text: String, unitEnds: IntArray, language: Int): IntArray?
}

/** 已经听完的一首歌，可以和任意一份歌词对齐 */
interface HeardSong {
    /** 歌词比声音还长之类对不了的情况返回空 */
    fun time(plan: LyricAlignPlan): HeardTimes?
}

/**
 * [times] 前一半是每个字的开始时间，后一半是结束时间，单位毫秒，音频里没有的行是 -1
 *
 * [offsetMs] 是歌词自带时间的整体偏移，看不出规律时为空
 */
class HeardTimes(val times: IntArray, val confidence: FloatArray, val trusted: BooleanArray, val offsetMs: Int?)

/** 一份要对时间的歌词 */
class TimingRequest internal constructor(internal val lyrics: Lyrics) {
    internal val entries: List<LyricEntry> = lyrics.lines.map { line ->
        LyricEntry(
            text = line.text, startTimeMs = line.startMs, endTimeMs = line.endMs, translation = line.translation,
            words = line.words.map { WordTiming(it.startMs, it.endMs, it.text.length) }.ifEmpty { null }
        )
    }
    val fingerprint: String = lyricFingerprint(entries)

    /** 自带逐字时间；用户选了才换成听出来的 */
    val hasWords: Boolean = lyrics.hasWordTiming

    /** 有行时间才谈得上偏移 */
    val hasOffset: Boolean = lyrics.isSynced && entries.hasRealLineTimes()
}

/** 对出来的结果 */
class WordTimes internal constructor(internal val alignment: LyricAlignment, internal val offsetMs: Long?) {
    /** 假表示大部分行对不上，多半不是同一首歌或同一个版本 */
    val usable: Boolean get() = alignment.usable
    val alignedLines: Int get() = alignment.trustedLines
    val totalLines: Int get() = alignment.lines.size
}

/** 换上时间以后的歌词。[isShifted] 表示自带的逐字时间没有换，只是整份挪到和歌声同步 */
class RetimedLyrics internal constructor(val lyrics: Lyrics, val isShifted: Boolean)

/** 逐字时间的规划、存取和合并。规则和安卓是同一份代码，听歌和查读音由应用那边做 */
class WordTimings internal constructor(private val database: Database, private val limit: Int = MAX_STORED, private val now: () -> Long) {
    fun request(lyrics: Lyrics): TimingRequest = TimingRequest(lyrics)

    /** [song] 是同一份声音才相同的名字，[model] 是模型的版本 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun stored(request: TimingRequest, song: String, model: String): WordTimes? = guarded {
        val id = id(request, song, model)
        database.transaction {
            val found = queryOne("SELECT payload, offset_ms FROM word_timings WHERE id = ?", id) {
                it.getText(0) to if (it.isNull(1)) null else it.getLong(1)
            } ?: return@transaction null
            execute("UPDATE word_timings SET used_at = ? WHERE id = ?", now(), id)
            found
        }?.let { (payload, offsetMs) ->
            runCatching { LenientJson.decodeFromString(SavedAlignment.serializer(), payload) }.getOrNull()?.let { WordTimes(it.restore(), offsetMs) }
        }
    }

    /** 没有模型读得出来的歌词时返回空 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun plan(request: TimingRequest, reader: LyricReader): LyricAlignPlan? = guarded {
        withContext(Dispatchers.Default) {
            planLyricAlignment(request.entries, LyricPronouncer { text, unitEnds, language ->
                reader.pronounce(text, unitEnds, language.nativeId)?.let { splitReadings(it, unitEnds.size) }.orEmpty()
            })
        }
    }

    /** 对不了时返回空 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun align(request: TimingRequest, plan: LyricAlignPlan, heard: HeardSong, song: String, model: String): WordTimes? = guarded {
        val alignment = withContext(Dispatchers.Default) {
            likelierReading(heard.read(plan), plan.cantonese?.let(heard::read))?.alignment
        } ?: return@guarded null
        val payload = LenientJson.encodeToString(SavedAlignment.serializer(), alignment.saved())
        database.transaction {
            execute("INSERT OR REPLACE INTO word_timings(id, payload, offset_ms, used_at) VALUES (?, ?, NULL, ?)", id(request, song, model), payload, now())
            execute("DELETE FROM word_timings WHERE id IN (SELECT id FROM word_timings ORDER BY used_at DESC LIMIT -1 OFFSET ?)", limit)
        }
        WordTimes(alignment, null)
    }

    /**
     * 换上听出来的时间。返回空时继续用歌词自带的：整份挪不准，又没听清多少行
     *
     * 对齐已经把歌词放到了唱的那一刻，所以记下第一次换上时的偏移 [offsetMs]，用户以后再调，就在它的基础上整体移动
     */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun apply(
        request: TimingRequest, times: WordTimes, song: String, model: String, offsetMs: Long, calibration: WordCalibration = WordCalibration.ALL_WORDS
    ): RetimedLyrics? = guarded {
        val retimed = withContext(Dispatchers.Default) {
            CalibrationRules.apply(times.alignment, request.entries, calibration) { times.offsetMs ?: offsetMs }
                ?.let { RetimedLyrics(request.retimed(it.lyrics.lyrics), it.shiftOnly) }
        } ?: return@guarded null
        if (times.offsetMs == null) {
            database.transaction { execute("UPDATE word_timings SET offset_ms = ? WHERE id = ?", offsetMs, id(request, song, model)) }
        }
        retimed
    }

    /** 现在显示的歌词用多少总偏移才和歌声同步；前后错开得不一样时返回空。[isReplaced] 表示显示的已经是听出来的时间 */
    fun measure(request: TimingRequest, times: WordTimes, isReplaced: Boolean): Long? =
        if (isReplaced) times.offsetMs else measureLyricShift(request.entries, times.alignment)?.let { -it }

    /** 用户给原来的歌词调过偏移，或者换回过原来的：以前记下的偏移已经不对，下次换上时重新记 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun forgetOffset(request: TimingRequest, song: String, model: String) = guarded {
        database.transaction { execute("UPDATE word_timings SET offset_ms = NULL WHERE id = ?", id(request, song, model)) }
    }

    /** 这份歌词听完以后怎么改。没有逐字时间的都补上；自带的看用户对它的选择，没选过时看 [always] 这个总开关 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun calibration(request: TimingRequest, always: Boolean): WordCalibration = guarded {
        if (!request.hasWords) return@guarded WordCalibration.ALL_WORDS
        val keeps = database.use { queryOne("SELECT keeps FROM retimed_lyrics WHERE fingerprint = ?", request.fingerprint) { it.getLong(0) != 0L } }
        CalibrationRules.choose(isRetimed = keeps == false, isKept = keeps == true, always = always)
    }

    /** 自带逐字时间的歌词，用户选了按歌声重新校准，或者 [retimed] 为假时留着原来的 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun choose(request: TimingRequest, retimed: Boolean) = guarded {
        database.transaction {
            execute("INSERT OR REPLACE INTO retimed_lyrics(fingerprint, chosen_at, keeps) VALUES (?, ?, ?)", request.fingerprint, now(), if (retimed) 0L else 1L)
            execute("DELETE FROM retimed_lyrics WHERE fingerprint IN (SELECT fingerprint FROM retimed_lyrics ORDER BY chosen_at DESC LIMIT -1 OFFSET ?)", MAX_STORED)
        }
    }

    /** 存满以后每来一首就删掉最久没用的。自动对齐到这里就停，不把听过的挤掉 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun hasRoom(): Boolean = guarded { database.use { queryOne("SELECT COUNT(*) FROM word_timings") { it.getLong(0) } ?: 0L } < limit }

    /** 删掉模型时结果也一起删 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun clear() = guarded { database.transaction { execute("DELETE FROM word_timings") } }

    /** 音频、歌词、模型和对齐的规则都相同，结果才相同 */
    private fun id(request: TimingRequest, song: String, model: String): String = "$REVISION|$model|${request.fingerprint}|$song"

    private companion object {
        /** 对齐的规则改了就加一，以前存的结果不再使用 */
        const val REVISION = 1
        const val MAX_STORED = 2_000
    }
}

private fun splitReadings(flat: IntArray, units: Int): List<IntArray> {
    val result = ArrayList<IntArray>(units)
    var position = 0
    while (position < flat.size) {
        val count = flat[position++]
        result += flat.copyOfRange(position, position + count)
        position += count
    }
    return result
}

/** 按一种语言读歌词，对齐出来的结果 */
private class Reading(val alignment: LyricAlignment, confidence: FloatArray) {
    /** 每行的可信度取对数再平均，越大越像。个别听不清的行不能左右结果，所以有下限 */
    val likelihood: Double = confidence.map { ln(it.toDouble().coerceAtLeast(FAINTEST_LINE)) }.average()
}

private const val FAINTEST_LINE = 1e-3

private fun HeardSong.read(plan: LyricAlignPlan): Reading? =
    time(plan)?.let { Reading(plan.toAlignment(it.times, it.trusted, it.offsetMs), it.confidence) }

/** 同一份歌词的两种读法里更像这首歌的；分不出时用前一种 */
private fun likelierReading(mandarin: Reading?, cantonese: Reading?): Reading? = when {
    mandarin == null || cantonese == null -> mandarin ?: cantonese
    cantonese.likelihood > mandarin.likelihood -> cantonese
    else -> mandarin
}

/** 对齐时可能把单独成行的译文并进了原文，音译要跟着原来的那一行走 */
private fun TimingRequest.retimed(entries: List<LyricEntry>): Lyrics {
    var from = 0
    val lines = entries.map { entry ->
        val source = (from until lyrics.lines.size).firstOrNull { lyrics.lines[it].text == entry.text }
        if (source != null) from = source + 1
        with(LyricsAssembler) { entry.toLine(entry.translation, source?.let { lyrics.lines[it].romanized }) }
    }
    return lyrics.copy(lines = lines, isSynced = true)
}

@Serializable
private class SavedLine(val entry: Int, val ends: List<Int>, val from: List<Int>, val to: List<Int>, val trusted: Boolean)

@Serializable
private class SavedAlignment(val lines: List<SavedLine>, val offsetMs: Int? = null, val timed: Boolean) {
    fun restore() = LyricAlignment(
        lines.map { AlignedLyricLine(it.entry, it.ends.toIntArray(), it.from.toIntArray(), it.to.toIntArray(), it.trusted) }, offsetMs, timed
    )
}

private fun LyricAlignment.saved() = SavedAlignment(
    lines.map { SavedLine(it.entryIndex, it.unitEnds.asList(), it.startMs.asList(), it.endMs.asList(), it.trusted) }, offsetMs, timed
)
