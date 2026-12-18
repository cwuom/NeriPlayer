package moe.ouom.neriplayer.core.player.lyrics.align

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.insight.PlayingAudio
import moe.ouom.neriplayer.core.player.lyrics.align.assets.LyricAlignAssets
import moe.ouom.neriplayer.core.player.lyrics.align.engine.AlignableSong
import moe.ouom.neriplayer.core.player.lyrics.align.engine.LyricAlignEngine
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.lyrics.align.AlignedLyrics
import moe.ouom.neriplayer.lyrics.align.LyricAlignPlan
import moe.ouom.neriplayer.lyrics.align.applyLyricAlignment
import moe.ouom.neriplayer.lyrics.align.lyricFingerprint
import java.io.IOException

/** 对齐过程需要从外面读取的状态 */
internal interface LyricAlignPort {
    /** 没有开启或没有装好时为 null；刚启动、还没查清楚时不给结果 */
    val assets: Flow<LyricAlignAssets?>

    /** 播放器换了音频地址就有新值；同一首歌也可能中途换成另一版录音 */
    val media: Flow<Any?>

    /** [song] 不是当前歌曲时返回 null */
    suspend fun playingAudio(song: SongItem): PlayingAudio?
}

/**
 * 给正在播放的歌词补上逐字时间
 *
 * 只有界面或外部歌词正在收集 [align] 时才工作，停止收集就取消。同一时间只算一首，
 * 算过的直接从存储里读；声音只听一遍，换歌词来源后马上就能重新对齐
 */
class LyricAligner internal constructor(
    private val port: LyricAlignPort,
    private val engine: LyricAlignEngine,
    private val store: LyricAlignmentStore,
    private val scope: CoroutineScope,
    private val dispatcher: CoroutineDispatcher
) {
    private class Request(val song: SongItem, val entries: List<LyricEntry>, val lyricOffsetMs: () -> Long)

    private class Heard(val audio: String, val version: String, val song: AlignableSong)

    /** 以下状态只在持有它时读写 */
    private val turn = Mutex()
    private var heard: Heard? = null
    private var unreadable: Pair<String, String>? = null
    private var forgetJob: Job? = null

    /** [lyricOffsetMs] 在算完的那一刻才读取，刚打开页面时设置可能还没有加载 */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun align(song: SongItem, entries: List<LyricEntry>, lyricOffsetMs: () -> Long): Flow<LyricAlignUpdate> {
        if (entries.isEmpty() || entries.any { !it.words.isNullOrEmpty() }) return flowOf(LyricAlignUpdate.Idle)
        val request = Request(song, entries, lyricOffsetMs)
        return combine(port.assets, port.media) { assets, _ -> assets }
            .transformLatest { assets -> if (assets == null) emit(LyricAlignUpdate.Idle) else follow(request, assets) }
            .distinctUntilChanged()
            .flowOn(dispatcher)
    }

    /**
     * 等到有结果为止；没有开启、读不了或者对不上时返回 null，调用方继续用原来的歌词
     *
     * 给不显示进度的外部歌词用，换歌时由调用方取消
     */
    suspend fun await(song: SongItem, entries: List<LyricEntry>, lyricOffsetMs: () -> Long): AlignedLyrics? {
        val result = align(song, entries, lyricOffsetMs)
            .first { it != LyricAlignUpdate.WaitingForAudio && it !is LyricAlignUpdate.Listening }
        return (result as? LyricAlignUpdate.Aligned)?.lyrics
    }

    private suspend fun FlowCollector<LyricAlignUpdate>.follow(request: Request, assets: LyricAlignAssets) {
        val fingerprint = lyricFingerprint(request.entries)
        while (true) {
            val playing = port.playingAudio(request.song)
            if (playing == null) {
                waitForAudio()
                continue
            }
            val key = alignmentKey(playing.identity, fingerprint, assets.version)
            store.read(key)?.let { return emit(it.show(request)) }
            if (playing.ready == null) {
                waitForAudio()
                continue
            }
            compute(request, assets, playing, key)?.let { return emit(it) }
            delay(DECODER_RETRY_MS)
        }
    }

    private suspend fun FlowCollector<LyricAlignUpdate>.waitForAudio() {
        emit(LyricAlignUpdate.WaitingForAudio)
        delay(AUDIO_POLL_MS)
    }

    /** 返回 null 表示这次没有轮到解码器，过一会儿再试 */
    private suspend fun FlowCollector<LyricAlignUpdate>.compute(
        request: Request,
        assets: LyricAlignAssets,
        playing: PlayingAudio,
        key: String
    ): LyricAlignUpdate? = turn.withLock {
        // 排队时另一个界面可能刚算完同一首
        store.read(key)?.let { return it.show(request) }
        if (unreadable == playing.identity to assets.version) return LyricAlignUpdate.Failed
        try {
            val plan = engine.plan(request.entries, assets) ?: return LyricAlignUpdate.UnsupportedLyrics
            val song = hear(playing, assets) ?: return null
            alignNow(song, plan, request, key)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: IOException) {
            fail(playing, assets, error)
        } catch (error: RuntimeException) {
            fail(playing, assets, error)
        } catch (error: LinkageError) {
            fail(playing, assets, error)
        }
    }

    private fun fail(playing: PlayingAudio, assets: LyricAlignAssets, error: Throwable): LyricAlignUpdate {
        NPLogger.w(TAG, "lyrics could not be aligned", error)
        unreadable = playing.identity to assets.version
        return LyricAlignUpdate.Failed
    }

    private suspend fun FlowCollector<LyricAlignUpdate>.hear(playing: PlayingAudio, assets: LyricAlignAssets): AlignableSong? {
        heard?.takeIf { it.audio == playing.identity && it.version == assets.version }?.let { return it.song }
        forget()
        emit(LyricAlignUpdate.Listening(0f))
        val audio = playing.ready ?: return null
        val song = engine.hear(audio, assets) { emit(LyricAlignUpdate.Listening(it)) } ?: return null
        heard = Heard(playing.identity, assets.version, song)
        return song
    }

    private fun alignNow(song: AlignableSong, plan: LyricAlignPlan, request: Request, key: String): LyricAlignUpdate {
        forgetLater()
        val alignment = song.align(plan) ?: return LyricAlignUpdate.NoMatch
        val stored = StoredAlignment(alignment, request.lyricOffsetMs())
        store.write(key, stored)
        NPLogger.d(
            TAG,
            "aligned ${alignment.trustedLines}/${alignment.lines.size} lines, " +
                "timed=${alignment.timed}, offset=${alignment.offsetMs}"
        )
        return stored.show(request)
    }

    private fun StoredAlignment.show(request: Request): LyricAlignUpdate =
        if (!alignment.usable) {
            LyricAlignUpdate.NoMatch
        } else {
            LyricAlignUpdate.Aligned(
                lyrics = applyLyricAlignment(request.entries, alignment, lyricOffsetMs),
                alignedLines = alignment.trustedLines,
                totalLines = alignment.lines.size
            )
        }

    /** 听过的内容占几 MB 内存，一会儿没人再换歌词就释放 */
    private fun forgetLater() {
        forgetJob?.cancel()
        forgetJob = scope.launch(dispatcher) {
            delay(KEEP_HEARD_MS)
            turn.withLock { forget() }
        }
    }

    private fun forget() {
        heard?.song?.close()
        heard = null
    }

    internal companion object {
        private const val TAG = "LyricAlign"
        const val AUDIO_POLL_MS = 1_000L
        const val DECODER_RETRY_MS = 10_000L
        const val KEEP_HEARD_MS = 120_000L
    }
}
