package moe.ouom.neriplayer.lyrics.lyricon

import com.hchen.superlyricapi.Publisher.PublishResult
import com.hchen.superlyricapi.SuperLyric
import com.hchen.superlyricapi.model.Line
import com.hchen.superlyricapi.model.Lyric
import com.hchen.superlyricapi.model.Word
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private const val TAG = "SuperLyricOutput"
private const val TRACK_MISMATCH_ATTEMPTS = 5
private val TRACK_MISMATCH_RETRY_DELAY = 1.seconds

/** 拖动偏移滑块时会连着变很多次，停下来再发 */
private val OFFSET_SETTLE_DELAY = 300.milliseconds

/** 系统里装着的 SuperLyric 模块，每个调用都可能跨进程 */
internal interface SuperLyricModule {
    fun isInstalled(): Boolean

    /** 4.x 收整首歌，自己跟着媒体会话换行；3.x 只显示收到的那一行 */
    fun tracksWholeSong(): Boolean

    fun publish(lyric: Lyric): PublishResult
    fun clear()
}

private object InstalledSuperLyricModule : SuperLyricModule {
    override fun isInstalled(): Boolean = SuperLyric.isAvailable()
    override fun tracksWholeSong(): Boolean = SuperLyric.serverApiVersion() > 0
    override fun publish(lyric: Lyric): PublishResult = SuperLyric.publisher().publish(lyric)
    override fun clear() = SuperLyric.publisher().clear()
}

/** [dispatcher] 一次只能跑一个任务，跨进程调用按发出的顺序到达 */
internal class SuperLyricOutput(
    private val module: SuperLyricModule = InstalledSuperLyricModule,
    dispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1),
) {
    private class Current(val song: SongItem, val lyrics: List<LyricEntry>, val translations: Map<Int, LyricEntry>) {
        @Volatile
        var sentLineByLine = false
        var lineIndex = -1
    }

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private var current: Current? = null
    private var offsetMs = 0L
    private var wholeSongJob: Job? = null

    @Volatile
    private var hasPublished = false

    /** [lyrics] 为 null 表示还在加载，空列表表示这首歌没有歌词 */
    @Synchronized
    fun updateSong(song: SongItem, lyrics: List<LyricEntry>?, translations: Map<Int, LyricEntry>, lyricOffsetMs: Long) {
        wholeSongJob?.cancel()
        offsetMs = lyricOffsetMs
        current = lyrics?.takeIf { it.isNotEmpty() }?.let { Current(song, it, translations) }
        if (current != null) publishWholeSong() else if (lyrics != null) clearPublished()
    }

    @Synchronized
    fun setLyricOffset(lyricOffsetMs: Long) {
        if (offsetMs == lyricOffsetMs) return
        offsetMs = lyricOffsetMs
        if (current?.sentLineByLine == false) publishWholeSong(OFFSET_SETTLE_DELAY)
    }

    /** [displayPositionMs] 已经算上歌词偏移和提前量，只有 3.x 模块需要 */
    @Synchronized
    fun updatePosition(displayPositionMs: Long) {
        val current = current?.takeIf { it.sentLineByLine } ?: return
        val index = current.lyrics.indexOfLast { it.startTimeMs <= displayPositionMs }
        // 避免同一句歌词被进度轮询重复发送
        if (index < 0 || index == current.lineIndex) return
        current.lineIndex = index
        val line = current.lyrics[index].toSuperLyricLine(current.translations[index]?.text)
        scope.launch { publish(current.song, listOf(line)) }
    }

    @Synchronized
    fun release() {
        wholeSongJob?.cancel()
        current = null
        offsetMs = 0L
        clearPublished()
    }

    private fun publishWholeSong(wait: Duration = Duration.ZERO) {
        val current = current ?: return
        val offsetMs = offsetMs
        wholeSongJob?.cancel()
        wholeSongJob = scope.launch {
            delay(wait)
            if (!module.isInstalled()) return@launch
            if (!module.tracksWholeSong()) {
                current.sentLineByLine = true
                return@launch
            }
            publishUntilSessionCatchesUp(current.song, superLyricLines(current.lyrics, current.translations, offsetMs))
        }
    }

    /** 模块会核对媒体会话里的歌名，刚切歌时会话可能还停在上一首 */
    private suspend fun publishUntilSessionCatchesUp(song: SongItem, lines: List<Line>) {
        repeat(TRACK_MISMATCH_ATTEMPTS) { attempt ->
            if (attempt > 0) delay(TRACK_MISMATCH_RETRY_DELAY)
            if (publish(song, lines) != PublishResult.REJECTED_TRACK_MISMATCH) return
        }
    }

    private fun publish(song: SongItem, lines: List<Line>): PublishResult? = runCatching {
        module.publish(song.toSuperLyric(lines))
    }.onSuccess { result ->
        if (result == PublishResult.OK) hasPublished = true
        else NPLogger.w(TAG, "SuperLyric did not take the lyrics: id=${song.id}, lines=${lines.size}, result=$result")
    }.onFailure { NPLogger.w(TAG, "Failed to send lyrics to SuperLyric: id=${song.id}", it) }.getOrNull()

    private fun clearPublished() {
        scope.launch {
            if (!hasPublished) return@launch
            hasPublished = false
            runCatching { module.clear() }.onFailure { NPLogger.w(TAG, "Failed to clear the SuperLyric lyrics", it) }
        }
    }
}

/** 歌名要和媒体会话里的一致，用户改过名时会话用的是改后的 */
private fun SongItem.toSuperLyric(lines: List<Line>) = Lyric(
    id = id.toString(),
    title = customName ?: name,
    artist = customArtist ?: artist,
    album = album,
    duration = durationMs.coerceAtLeast(0L),
    lines = lines,
)

/** 模块按媒体进度换行，歌词偏移只能算进每一行的时间里 */
internal fun superLyricLines(
    lyrics: List<LyricEntry>,
    translations: Map<Int, LyricEntry>,
    offsetMs: Long,
): List<Line> = lyrics
    .mapIndexed { index, entry -> entry.toSuperLyricLine(translations[index]?.text, offsetMs) }
    .sortedBy { it.start }

private fun LyricEntry.toSuperLyricLine(translation: String?, offsetMs: Long = 0L): Line {
    val start = startTimeMs.toMediaTime(offsetMs)
    return Line(
        text = text,
        start = start,
        end = endTimeMs.toMediaTime(offsetMs).coerceAtLeast(start),
        words = timedWords().map { word ->
            val wordStart = word.startTimeMs.toMediaTime(offsetMs)
            Word(word.text, wordStart, word.endTimeMs.toMediaTime(offsetMs).coerceAtLeast(wordStart))
        }.sortedBy { it.start },
        translation = translation,
        phonetic = null,
    )
}

/** 歌词时间 = 媒体时间 + 偏移，反过来就是减去偏移。末行的结束时间可能是 Long.MAX_VALUE */
private fun Long.toMediaTime(offsetMs: Long): Long =
    if (this == Long.MAX_VALUE) this else (this - offsetMs).coerceAtLeast(0L)
