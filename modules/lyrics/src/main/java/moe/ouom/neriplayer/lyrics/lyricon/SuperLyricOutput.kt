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
private const val PUBLISH_ATTEMPTS = 5
private val FIRST_RETRY_DELAY = 1.seconds

/** 拖动偏移滑块时会连着变很多次，停下来再发 */
private val OFFSET_SETTLE_DELAY = 300.milliseconds

/** 整首装不下时一段有多少行，每次连着下一段一起发 */
private const val PART_LINES = 250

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
        var lineByLine = false
        var positionMs = -1L
        var lineIndex = -1

        /** 整首装不下，要一段一段发 */
        var inParts = false
        var part = -1

        fun lineAtPosition(): Int = lyrics.indexOfLast { it.startTimeMs <= positionMs }
    }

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
        if (current?.lineByLine != true) publishWholeSong(OFFSET_SETTLE_DELAY)
    }

    /** [displayPositionMs] 已经算上歌词偏移和提前量，3.x 模块和整首装不下的歌才需要 */
    @Synchronized
    fun updatePosition(displayPositionMs: Long) {
        val current = current ?: return
        current.positionMs = displayPositionMs
        sendLineAtPosition(current)
        sendPartAtPosition(current)
    }

    @Synchronized
    private fun sendLineAtPosition(current: Current) {
        if (current !== this.current || !current.lineByLine) return
        val index = current.lineAtPosition()
        // 避免同一句歌词被进度轮询重复发送
        if (index < 0 || index == current.lineIndex) return
        current.lineIndex = index
        val line = current.lyrics[index].toSuperLyricLine(current.translations[index]?.text)
        scope.launch { publish(current.song, listOf(line), wholeSong = false) }
    }

    @Synchronized
    private fun publishInParts(current: Current) {
        current.inParts = true
        current.part = -1
        sendPartAtPosition(current)
    }

    /** 只发正在放的这一段和下一段，放到下一段再换 */
    @Synchronized
    private fun sendPartAtPosition(current: Current) {
        if (current !== this.current || !current.inParts) return
        val part = current.lineAtPosition().coerceAtLeast(0) / PART_LINES
        if (part == current.part) return
        current.part = part
        val offsetMs = offsetMs
        wholeSongJob?.cancel()
        wholeSongJob = scope.launch {
            val lines = superLyricLines(current.lyrics, current.translations, offsetMs)
            publishFitting(current.song, lines.drop(part * PART_LINES).take(2 * PART_LINES))
        }
    }

    /** 撤下歌词，停掉还没发完的；之后换了歌可以接着用 */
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
            // 模块跟着系统一起启动，这首歌没有它，播放中也不会冒出来，下一首再问
            val tracksWholeSong = runCatching { if (module.isInstalled()) module.tracksWholeSong() else null }.getOrNull()
            current.lineByLine = tracksWholeSong == false
            // 问模块的时候进度可能已经来过，暂停时不会再来第二次
            sendLineAtPosition(current)
            if (tracksWholeSong != true) return@launch
            val lines = superLyricLines(current.lyrics, current.translations, offsetMs)
            if (!publishFitting(current.song, lines)) publishInParts(current)
        }
    }

    /** 模块一次最多收 512 KiB。很长的内容先去掉逐字时间，再去掉翻译；还是装不下就返回 false */
    private suspend fun publishFitting(song: SongItem, lines: List<Line>): Boolean {
        if (publishWithRetries(song, lines) != PublishResult.PAYLOAD_TOO_LARGE) return true
        val withoutWords = lines.map { Line(it.text, it.start, it.end, null, it.translation, null) }
        if (publishWithRetries(song, withoutWords) != PublishResult.PAYLOAD_TOO_LARGE) return true
        return publishWithRetries(song, lines.map { Line(it.text, it.start, it.end) }) != PublishResult.PAYLOAD_TOO_LARGE
    }

    /**
     * 过一会儿就能发出去的再试几次，每次多等一倍
     *
     * 模块会核对媒体会话里的歌名，刚切歌时会话可能还停在上一首；模块所在的进程也可能一时连不上
     */
    private suspend fun publishWithRetries(song: SongItem, lines: List<Line>): PublishResult? {
        var wait = FIRST_RETRY_DELAY
        repeat(PUBLISH_ATTEMPTS - 1) {
            val result = publish(song, lines, wholeSong = true)
            if (result != PublishResult.REJECTED_TRACK_MISMATCH && result != PublishResult.SERVICE_UNAVAILABLE) return result
            delay(wait)
            wait *= 2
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
            // 没撤成功的歌词还在模块里，要记着，下次再撤
            runCatching { module.clear() }
                .onSuccess { shown = null }
                .onFailure { NPLogger.w(TAG, "Failed to clear the SuperLyric lyrics", it) }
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
