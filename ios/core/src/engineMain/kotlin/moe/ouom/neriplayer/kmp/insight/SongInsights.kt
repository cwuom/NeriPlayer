package moe.ouom.neriplayer.kmp.insight

import androidx.sqlite.SQLiteStatement
import kotlin.concurrent.Volatile
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.core.player.audio.analysis.TimedLyric
import moe.ouom.neriplayer.core.player.audio.analysis.TrackInsightAnalyzer
import moe.ouom.neriplayer.data.insight.TrackInsights
import moe.ouom.neriplayer.data.local.database.dao.TrackMoodListeningRow
import moe.ouom.neriplayer.data.model.insight.ChorusSpan
import moe.ouom.neriplayer.data.model.insight.InsightFusion
import moe.ouom.neriplayer.data.model.insight.InsightParts
import moe.ouom.neriplayer.data.model.insight.InsightRevision
import moe.ouom.neriplayer.data.model.insight.InsightSource
import moe.ouom.neriplayer.data.model.insight.TrackChorus
import moe.ouom.neriplayer.data.model.insight.TrackInsight
import moe.ouom.neriplayer.data.model.insight.TrackMood
import moe.ouom.neriplayer.data.model.insight.coversAudio
import moe.ouom.neriplayer.kmp.library.ChorusMark
import moe.ouom.neriplayer.kmp.library.Database
import moe.ouom.neriplayer.kmp.library.LibraryContext
import moe.ouom.neriplayer.kmp.library.ListeningRange
import moe.ouom.neriplayer.kmp.library.ListeningStore
import moe.ouom.neriplayer.kmp.library.MoodReport
import moe.ouom.neriplayer.kmp.library.MoodTime
import moe.ouom.neriplayer.kmp.library.MoodWeight
import moe.ouom.neriplayer.kmp.library.SongInsight
import moe.ouom.neriplayer.kmp.library.SongMoodLine
import moe.ouom.neriplayer.kmp.library.TagTime
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.lyrics.LyricTexts
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.net.guarded
import moe.ouom.neriplayer.kmp.netease.NeteaseSongFacts

/**
 * 逐首歌的高潮与情绪。
 *
 * 识别、分类和合成都是安卓的同一份代码。平台标注和本机分析各存一行，读的时候再合成，
 * 所以换一个优先来源立刻生效，不用重算
 */
class SongInsights internal constructor(
    private val context: LibraryContext,
    private val listening: ListeningStore,
    private val facts: NeteaseSongFacts,
    private val lyrics: suspend (Song, LyricTexts?) -> List<TimedLyric>
) {
    private val database get() = context.database

    /** 存进新的结论就加一 */
    internal val revision = MutableStateFlow(0L)

    /** 两边都有结论时以本机分析为准；同时不再向平台查询 */
    @Volatile
    var prefersAnalysis: Boolean = false

    /** 用户可以分别关掉。关掉的那一项不再查询，也不给出结论；算过的留着，再打开马上就有 */
    @Volatile
    var showsChorus: Boolean = true

    @Volatile
    var showsMood: Boolean = true

    private val preferred get() = if (prefersAnalysis) InsightSource.Local else InsightSource.Netease

    /** 已经有的结论。[durationMs] 是正在播放的这版录音的时长，时长对不上的高潮位置不会给出 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun stored(song: Song, durationMs: Long): SongInsight? = guarded { resolve(rows(song.key), durationMs) }

    /** 向平台补齐还没问过的部分；平台说没有的，过两周再问一次 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun lookUp(song: Song, durationMs: Long): SongInsight? = guarded {
        withContext(Dispatchers.Default) {
            if (song.platform == Platform.NETEASE && !prefersAnalysis) refreshFromPlatform(song)
            resolve(rows(song.key), durationMs)
        }
    }

    private suspend fun refreshFromPlatform(song: Song) {
        val known = row(song.key, InsightSource.Netease)
        val expired = known != null && context.now() - known.updatedAt > EMPTY_ANSWER_TTL_MS
        val asksChorus = showsChorus && (known?.chorus == null || (expired && known.chorus.isEmpty()))
        val asksMood = showsMood && (known?.moods == null || (expired && known.moods.isEmpty()))
        if (!asksChorus && !asksMood) return
        var next = known ?: Row(song.key, InsightSource.Netease, revision = InsightRevision.NETEASE)
        // 两项分开存：一项请求失败时，另一项的答案不必再问一遍
        var failure: NeriException? = null
        suspend fun ask(block: suspend () -> Unit) = try {
            block()
        } catch (error: NeriException) {
            failure = error
        }
        if (asksChorus) ask {
            val spans = facts.chorus(song.id).map { (start, end) -> ChorusSpan(start, end) }
            val chorus = spans.firstOrNull()?.let { TrackChorus(it, spans.drop(1).sortedBy(ChorusSpan::startMs), InsightSource.Netease) }
            next = next.copy(chorus = TrackInsights.encodeChorus(chorus), audioMs = song.durationMs, updatedAt = context.now())
        }
        if (asksMood) ask {
            val found = facts.facts(song.id)
            val mood = TrackInsights.platformMood(found?.tags.orEmpty(), found?.genres.orEmpty(), found?.bpm)
            next = next.copy(
                moods = TrackInsights.encodeMoods(mood.moods), tags = TrackInsights.encodeTags(mood.tags), bpm = mood.bpm ?: 0, updatedAt = context.now()
            )
        }
        if (next != known) save(next)
        failure?.let { throw it }
    }

    /** 这版录音还没有本机分析的结论，或者算法已经更新 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun needsAnalysis(song: Song, durationMs: Long): Boolean = guarded {
        if (!showsChorus && !showsMood) return@guarded false
        if (durationMs !in MIN_LENGTH_MS..TrackInsightAnalyzer.MAX_SECONDS * 1000L) return@guarded false
        val known = row(song.key, InsightSource.Local) ?: return@guarded true
        // 从其他设备同步来的只有情绪，没有高潮；换新算法以来变的只有情绪，算过的高潮一直能用
        (showsMood && known.revision < InsightRevision.LOCAL) || (showsChorus && known.chorus == null) || !InsightSource.Local.coversAudio(known.audioMs, durationMs)
    }

    /** 整首都送进 [analysis] 之后调用。解出来的时长和正在播放的对不上时不保存，那是另一版录音 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun finish(song: Song, durationMs: Long, analysis: AudioAnalysis, embeddedLyrics: LyricTexts?): SongInsight? = guarded {
        withContext(Dispatchers.Default) {
            val features = analysis.finish()
            val audioMs = (features.durationSeconds * 1000).toLong()
            if (InsightSource.Local.coversAudio(audioMs, durationMs)) {
                // 算过的高潮留着：那时可能有歌词帮着定位，后台重算时不一定有。它和这两个时长都要对得上，否则不会显示，还会每次都重算
                val known = row(song.key, InsightSource.Local)?.takeIf { old ->
                    old.chorus != null && listOf(audioMs, durationMs).all { InsightSource.Local.coversAudio(old.audioMs, it) }
                }
                val lines = lyrics(song, embeddedLyrics)
                val found = TrackInsightAnalyzer.analyze(features, lines, song.title, InsightParts(chorus = known == null, mood = true)) { ensureActive() }
                save(
                    Row(
                        key = song.key, source = InsightSource.Local, chorus = known?.chorus ?: TrackInsights.encodeChorus(found?.chorus),
                        moods = TrackInsights.encodeMoods(found?.mood?.moods.orEmpty()), bpm = found?.mood?.bpm ?: 0,
                        audioMs = known?.audioMs ?: audioMs, revision = InsightRevision.LOCAL, updatedAt = context.now()
                    )
                )
            }
            resolve(rows(song.key), durationMs)
        }
    }

    /** 最近 [days] 天听的歌按情绪汇总，0 表示全部 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun report(range: ListeningRange?): MoodReport = guarded {
        if (!showsMood) return@guarded MoodReport()
        withContext(Dispatchers.Default) {
            val heard = listening.heardSongs(range)
            val byKey = heard.associateBy { it.song.key }
            val listened = database.use { query("SELECT $COLUMNS FROM track_insights", map = ::readRow) }.filterNotNull().mapNotNull { row ->
                byKey[row.key]?.let { TrackMoodListeningRow(row.key, row.source.storageKey, row.moods.orEmpty(), row.tags, it.heardMs) }
            }
            val summary = TrackInsights.summarize(listened, preferred, heard.size, SONGS_PER_MOOD)
            MoodReport(
                moods = summary.moods.map { mood ->
                    MoodTime(mood.mood.storageKey, mood.listenMs, mood.share, mood.tracks.mapNotNull { byKey[it.identityKey] })
                },
                tags = summary.tags.map { TagTime(it.tag, it.listenMs, it.trackCount) },
                analyzedSongs = summary.analyzedTracks,
                totalSongs = summary.totalTracks
            )
        }
    }

    /** 排行榜里每一行的情绪，没有结论的歌不在结果里 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun lines(songs: List<Song>): Map<String, SongMoodLine> = guarded {
        if (!showsMood || songs.isEmpty()) return@guarded emptyMap()
        withContext(Dispatchers.Default) {
            songs.map { it.key }.distinct().chunked(LINES_PER_QUERY).flatMap { keys ->
                database.use { query("SELECT $COLUMNS FROM track_insights WHERE song_key IN (${keys.joinToString { "?" }})", *keys.toTypedArray(), map = ::readRow) }
            }.filterNotNull().groupBy { it.key }.mapNotNull { (key, rows) ->
                val found = mood(rows) ?: return@mapNotNull null
                val line = SongMoodLine(found.moods.take(MOODS_PER_LINE).map { it.mood.storageKey }, found.tags.firstOrNull())
                (key to line).takeIf { line.moods.isNotEmpty() || line.tag != null }
            }.toMap()
        }
    }

    /** 每首分析过的歌合成以后的情绪。有几千行，另开连接来读 */
    internal suspend fun moods(): Map<String, TrackMood> = withContext(Dispatchers.Default) {
        database.readAside { query("SELECT $COLUMNS FROM track_insights", map = ::readRow) }.value.filterNotNull().groupBy { it.key }
            .mapNotNull { (key, rows) -> mood(rows)?.let { key to it } }.toMap()
    }

    private fun mood(rows: List<Row>): TrackMood? = InsightFusion.mood(
        rows.map { TrackMood(TrackInsights.decodeMoods(it.moods.orEmpty()), TrackInsights.decodeTags(it.tags), it.bpm.takeIf { bpm -> bpm > 0 }, it.source) },
        preferred
    )

    /** 和 [stored] 是同一个结论，给模组看的 */
    internal suspend fun fused(key: String, durationMs: Long): TrackInsight? = fuse(rows(key), durationMs)

    private fun fuse(rows: List<Row>, durationMs: Long): TrackInsight? {
        val chorus = if (!showsChorus) null else InsightFusion.chorus(
            rows.filter { it.source.coversAudio(it.audioMs, durationMs) }.mapNotNull { TrackInsights.decodeChorus(it.chorus.orEmpty(), it.source) },
            preferred, durationMs.takeIf { it > 0 } ?: rows.firstNotNullOfOrNull { row -> row.audioMs.takeIf { it > 0 } }
        )
        val mood = if (showsMood) mood(rows) else null
        return if (chorus == null && mood == null) null else TrackInsight(chorus, mood)
    }

    private fun resolve(rows: List<Row>, durationMs: Long): SongInsight? {
        val (chorus, mood) = fuse(rows, durationMs) ?: return null
        val origins = listOfNotNull(chorus?.source, chorus?.supplement, mood?.source, mood?.supplement)
        return SongInsight(
            moods = mood?.moods.orEmpty().map { MoodWeight(it.mood.storageKey, it.weight) },
            tags = mood?.tags.orEmpty(),
            bpm = mood?.bpm ?: 0,
            chorus = chorus?.let { listOf(it.main) + it.others }.orEmpty().map { ChorusMark(it.startMs, it.endMs, it.peakMs ?: -1) },
            isChorusTentative = chorus?.tentative == true,
            usesPlatform = InsightSource.Netease in origins,
            usesAnalysis = InsightSource.Local in origins
        )
    }

    // region 存储

    private data class Row(
        val key: String,
        val source: InsightSource,
        /** 空文本是“问过但没有”，null 是“还没问过” */
        val chorus: String? = null,
        val moods: String? = null,
        val tags: String = "",
        val bpm: Int = 0,
        val audioMs: Long = 0,
        val revision: Int,
        val updatedAt: Long = 0
    )

    private suspend fun rows(key: String): List<Row> =
        database.use { query("SELECT $COLUMNS FROM track_insights WHERE song_key = ?", key, map = ::readRow) }.filterNotNull()

    private suspend fun row(key: String, source: InsightSource): Row? = rows(key).firstOrNull { it.source == source }

    private fun readRow(row: SQLiteStatement): Row? {
        fun text(index: Int) = if (row.isNull(index)) null else row.getText(index)
        return Row(
            key = row.getText(0), source = InsightSource.fromStorageKey(row.getText(1)) ?: return null, chorus = text(2), moods = text(3),
            tags = row.getText(4), bpm = row.getLong(5).toInt(), audioMs = row.getLong(6), revision = row.getLong(7).toInt(), updatedAt = row.getLong(8)
        )
    }

    private suspend fun save(row: Row) = database.use {
        execute(
            "INSERT OR REPLACE INTO track_insights($COLUMNS) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
            row.key, row.source.storageKey, row.chorus, row.moods, row.tags, row.bpm, row.audioMs, row.revision, row.updatedAt
        )
    }.also { revision.update { it + 1 } }

    // endregion

    private companion object {
        const val COLUMNS = "song_key, source, chorus, moods, tags, bpm, audio_ms, revision, updated_at"
        const val EMPTY_ANSWER_TTL_MS = 14L * 24 * 60 * 60 * 1000
        /** 更短的多半是试听片段或提示音 */
        const val MIN_LENGTH_MS = 30_000L
        const val SONGS_PER_MOOD = 30
        const val LINES_PER_QUERY = 200
        const val MOODS_PER_LINE = 3
    }
}
