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

/** 模块没装或刚好在重启，播放中隔这么久再问一次 */
private val UNAVAILABLE_RETRY_DELAY = 5.seconds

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
        var delivery = Delivery.PENDING
        var positionMs = -1L
        var lineIndex = -1
    }

    private enum class Delivery { PENDING, LINE_BY_LINE, SETTLED }

    /** 模块里还留着的歌词 */
    private class Shown(val song: SongItem, val wholeSong: Boolean)

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private var current: Current? = null
    private var offsetMs = 0L
    private var wholeSongJob: Job? = null

    /** 只在 [scope] 里读写 */
    private var shown: Shown? = null

    /** [lyrics] 为 null 表示还在加载，空列表表示这首歌没有歌词 */
    @Synchronized
    fun updateSong(song: SongItem, lyrics: List<LyricEntry>?, translations: Map<Int, LyricEntry>, lyricOffsetMs: Long) {
        wholeSongJob?.cancel()
        offsetMs = lyricOffsetMs
        current = lyrics?.takeIf { it.isNotEmpty() }?.let { Current(song, it, translations) }
        when {
            current != null -> publishWholeSong()
            lyrics == null -> clearPreviousSong(song)
            else -> clearShown()
        }
    }

    @Synchronized
    fun setLyricOffset(lyricOffsetMs: Long) {
        if (offsetMs == lyricOffsetMs) return
        offsetMs = lyricOffsetMs
        if (current?.delivery != Delivery.LINE_BY_LINE) publishWholeSong(OFFSET_SETTLE_DELAY)
    }

    /** [displayPositionMs] 已经算上歌词偏移和提前量，只有 3.x 模块需要 */
    @Synchronized
    fun updatePosition(displayPositionMs: Long) {
        val current = current ?: return
        current.positionMs = displayPositionMs
        if (current.delivery == Delivery.PENDING && wholeSongJob?.isActive != true) publishWholeSong()
        sendLineAtPosition(current)
    }

    @Synchronized
    private fun sendLineAtPosition(current: Current) {
        if (current !== this.current || current.delivery != Delivery.LINE_BY_LINE) return
        val index = current.lyrics.indexOfLast { it.startTimeMs <= current.positionMs }
        // 避免同一句歌词被进度轮询重复发送
        if (index < 0 || index == current.lineIndex) return
        current.lineIndex = index
        val line = current.lyrics[index].toSuperLyricLine(current.translations[index]?.text)
        scope.launch { publish(current.song, listOf(line), wholeSong = false) }
    }

    @Synchronized
    fun release() {
        wholeSongJob?.cancel()
        current = null
        offsetMs = 0L
        clearShown()
    }

    private fun publishWholeSong(wait: Duration = Duration.ZERO) {
        val current = current ?: return
        val offsetMs = offsetMs
        wholeSongJob?.cancel()
        wholeSongJob = scope.launch {
            delay(wait)
            current.delivery = deliver(current, offsetMs)
            // 问模块的时候进度可能已经来过，暂停时不会再来第二次
            sendLineAtPosition(current)
            // 等的时候任务还在，进度更新就不会接着再试
            if (current.delivery == Delivery.PENDING) delay(UNAVAILABLE_RETRY_DELAY)
        }
    }

    private suspend fun deliver(current: Current, offsetMs: Long): Delivery {
        val tracksWholeSong = runCatching { if (module.isInstalled()) module.tracksWholeSong() else null }.getOrNull()
        return when (tracksWholeSong) {
            null -> Delivery.PENDING
            false -> Delivery.LINE_BY_LINE
            true -> when (publishFitting(current.song, superLyricLines(current.lyrics, current.translations, offsetMs))) {
                null, PublishResult.SERVICE_UNAVAILABLE -> Delivery.PENDING
                else -> Delivery.SETTLED
            }
        }
    }

    /** 模块一次最多收 512 KiB。很长的内容先去掉逐字时间，再去掉翻译，至少留下歌词 */
    private suspend fun publishFitting(song: SongItem, lines: List<Line>): PublishResult? {
        val result = publishUntilSessionCatchesUp(song, lines)
        if (result != PublishResult.PAYLOAD_TOO_LARGE) return result
        val withoutWords = publishUntilSessionCatchesUp(song, lines.map { Line(it.text, it.start, it.end, null, it.translation, null) })
        if (withoutWords != PublishResult.PAYLOAD_TOO_LARGE) return withoutWords
        return publishUntilSessionCatchesUp(song, lines.map { Line(it.text, it.start, it.end) })
    }

    /** 模块会核对媒体会话里的歌名，刚切歌时会话可能还停在上一首 */
    private suspend fun publishUntilSessionCatchesUp(song: SongItem, lines: List<Line>): PublishResult? {
        repeat(TRACK_MISMATCH_ATTEMPTS - 1) {
            val result = publish(song, lines, wholeSong = true)
            if (result != PublishResult.REJECTED_TRACK_MISMATCH) return result
            delay(TRACK_MISMATCH_RETRY_DELAY)
        }
        return publish(song, lines, wholeSong = true)
    }

    private fun publish(song: SongItem, lines: List<Line>, wholeSong: Boolean): PublishResult? = runCatching {
        module.publish(song.toSuperLyric(lines))
    }.onSuccess { result ->
        if (result == PublishResult.OK) shown = Shown(song, wholeSong)
        else NPLogger.w(TAG, "SuperLyric did not take the lyrics: id=${song.id}, lines=${lines.size}, result=$result")
    }.onFailure { NPLogger.w(TAG, "Failed to send lyrics to SuperLyric: id=${song.id}", it) }.getOrNull()

    /** 4.x 会让上一首的歌词跟着新歌的进度走，新歌词来之前先撤下；3.x 只停在最后一行，等新的来 */
    private fun clearPreviousSong(song: SongItem) = clearShown { it.wholeSong && !it.song.isSameTrackAs(song) }

    private fun clearShown(only: (Shown) -> Boolean = { true }) {
        scope.launch {
            if (shown?.let(only) != true) return@launch
            shown = null
            runCatching { module.clear() }.onFailure { NPLogger.w(TAG, "Failed to clear the SuperLyric lyrics", it) }
        }
    }
}

private fun SongItem.isSameTrackAs(other: SongItem): Boolean =
    id == other.id && album == other.album && mediaUri == other.mediaUri

/** 歌名要和媒体会话里的一致，用户改过名时会话用的是改后的 */
private fun SongItem.toSuperLyric(lines: List<Line>) = Lyric(
    id = id.toString(),
    title = customName ?: name,
    artist = customArtist ?: artist,
    album = album,
    duration = durationMs.coerceAtLeast(0L),
    lines = lines,
)

/** 模块按媒体进度换行，歌词偏移和提前量只能算进每一行的时间里 */
internal fun superLyricLines(
    lyrics: List<LyricEntry>,
    translations: Map<Int, LyricEntry>,
    offsetMs: Long,
): List<Line> = lyrics
    .mapIndexed { index, entry ->
        entry.toSuperLyricLine(translations[index]?.text) { mediaPositionToDisplay(lyricMs = it, lyricOffsetMs = offsetMs) }
    }
    .sortedBy { it.start }

private fun LyricEntry.toSuperLyricLine(translation: String?, toModuleTime: (Long) -> Long = { it }): Line {
    val start = toModuleTime(startTimeMs)
    return Line(
        text = text,
        start = start,
        end = toModuleTime(endTimeMs).coerceAtLeast(start),
        words = timedWords().map { word ->
            val wordStart = toModuleTime(word.startTimeMs)
            Word(word.text, wordStart, toModuleTime(word.endTimeMs).coerceAtLeast(wordStart))
        }.sortedBy { it.start },
        translation = translation,
        phonetic = null,
    )
}
