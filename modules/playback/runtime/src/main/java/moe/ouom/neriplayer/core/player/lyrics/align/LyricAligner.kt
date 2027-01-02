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
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterNot
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.insight.PlayingAudio
import moe.ouom.neriplayer.core.player.insight.TrackAudio
import moe.ouom.neriplayer.core.player.lyrics.align.assets.LyricAlignAssets
import moe.ouom.neriplayer.core.player.lyrics.align.engine.AlignableSong
import moe.ouom.neriplayer.core.player.lyrics.align.engine.LyricAlignEngine
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.lyrics.align.AlignedLyrics
import moe.ouom.neriplayer.lyrics.align.LyricAlignPlan
import moe.ouom.neriplayer.lyrics.align.lyricFingerprint
import moe.ouom.neriplayer.lyrics.align.measureLyricShift
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

/** 对齐过程需要从外面读取的状态 */
internal interface LyricAlignPort {
    /** 没有开启或没有装好时为 null；刚启动、还没查清楚时不给结果 */
    val assets: Flow<LyricAlignAssets?>

    /** 装好了就有，不管有没有开启；用户自己点的校准只看它 */
    val installedAssets: Flow<LyricAlignAssets?>

    /** 自带逐字时间的歌词也要校准 */
    val alwaysCalibrate: Flow<Boolean>

    /** 播放器换了音频地址就有新值；同一首歌也可能中途换成另一版录音 */
    val media: Flow<Any?>

    /** [song] 不是当前歌曲时返回 null */
    suspend fun playingAudio(song: SongItem): PlayingAudio?

    /** [playing] 是这首歌自己平台上的录音时，返回它不分音质的名字，见 [recordingIdentity] */
    fun recordingOf(song: SongItem, playing: PlayingAudio): String?

    /** 联网另取一份最低音质，录音和 [playing] 相同；取不到时返回 null。用完必须关闭 */
    suspend fun fetchAudio(song: SongItem, playing: PlayingAudio): FetchedAudio?
}

/**
 * 给正在播放的歌词补上逐字时间，或者校准它的偏移
 *
 * 只有界面或外部歌词正在收集 [align]、[measureOffset] 时才工作，停止收集就取消。同一时间只算一首，
 * 算过的直接从存储里读；声音听过就留着，换歌词来源后马上就能重新对齐。
 * 装了两个模型时各听一遍，按两边的平均来放；没有行时间作证的行，两边都放在同一处才逐字显示。
 * 歌曲没有缓存完整时另取一份最低音质来听，取不到或者网络按流量计费时才等缓存
 */
class LyricAligner internal constructor(
    private val port: LyricAlignPort,
    private val engine: LyricAlignEngine,
    private val store: LyricAlignmentStore,
    private val choices: LyricChoices,
    private val scope: CoroutineScope,
    private val dispatcher: CoroutineDispatcher,
    /** 播放页以外显示的歌词不会自己跟着变，要重新取一遍 */
    private val onTimesChanged: () -> Unit = {}
) {
    private class Request(val song: SongItem, val entries: List<LyricEntry>, val lyricOffsetMs: () -> Long) {
        val fingerprint: String = lyricFingerprint(entries)
        val hasWords: Boolean = entries.any { !it.words.isNullOrEmpty() }
    }

    /** 对齐走到的一步 */
    private sealed interface Step {
        class Progress(val update: LyricAlignProgress) : Step

        class Done(val key: String, val stored: StoredAlignment) : Step
    }

    private class Heard(val audio: String, val version: String, val song: AlignableSong) {
        fun serves(listening: Listening): Boolean =
            audio == listening.playing.identity && version == listening.assets.version
    }

    /** 这次要听哪一份、用什么听 */
    private class Listening(val playing: PlayingAudio, val assets: LyricAlignAssets)

    /** 以下状态只在持有它时读写 */
    private val turn = Mutex()

    /** 正在播放的歌排队等着用模型的次数 */
    private val waiting = AtomicInteger()

    /** 正在播放的歌等着用模型，后台借去用的应当尽快还回来 */
    internal val wantedByPlayback: Boolean get() = waiting.get() > 0
    private var heard: Heard? = null
    private var unreadable: Pair<String, String>? = null
    private var forgetJob: Job? = null

    /** 另取来的音频，解码器没空时留着，下次不用再下载 */
    private var fetched: Pair<String, FetchedAudio>? = null

    /** 另取音频失败的那份录音，只能等它缓存完整；听成别的歌之后可以再试 */
    @Volatile
    private var unreachable: String? = null

    /** [lyricOffsetMs] 在算完的那一刻才读取，刚打开页面时设置可能还没有加载 */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun align(song: SongItem, entries: List<LyricEntry>, lyricOffsetMs: () -> Long): Flow<LyricAlignUpdate> {
        if (entries.isEmpty()) return flowOf(LyricAlignUpdate.Idle)
        val request = Request(song, entries, lyricOffsetMs)
        return combine(port.assets, port.media, calibrationOf(request)) { assets, _, calibration -> assets to calibration }
            .transformLatest { (assets, calibration) ->
                emitAll(steps(request, assets.takeIf { calibration != LyricCalibration.NONE }).map { it.shown(request, calibration) })
            }
            .distinctUntilChanged()
            .flowOn(dispatcher)
    }

    /**
     * 现在显示的歌词用多少偏移才和歌声同步。没有开启自动生成也能用，只要模型装好了
     *
     * 换上了听出来的时间的歌词本来就是同步的，回到刚换上时的偏移就行
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun measureOffset(song: SongItem, entries: List<LyricEntry>, lyricOffsetMs: () -> Long): Flow<LyricOffsetUpdate> {
        if (entries.isEmpty()) return flowOf(LyricAlignUpdate.Idle)
        val request = Request(song, entries, lyricOffsetMs)
        val shown = combine(port.assets, calibrationOf(request)) { assets, calibration ->
            if (assets == null) LyricCalibration.NONE else calibration
        }
        return combine(port.installedAssets, port.media, shown) { assets, _, calibration -> assets to calibration }
            .transformLatest { (assets, calibration) ->
                emitAll(steps(request, assets).map { it.measured(request, calibration) })
            }
            .distinctUntilChanged()
            .flowOn(dispatcher)
    }

    /**
     * 等到有结果为止；没有开启、读不了或者对不上时返回 null，调用方继续用原来的歌词
     *
     * 给不显示进度的外部歌词用，换歌时由调用方取消；返回以后情况变了，由 [onTimesChanged] 通知重新取
     */
    suspend fun await(song: SongItem, entries: List<LyricEntry>, lyricOffsetMs: () -> Long): AlignedLyrics? {
        val result = align(song, entries, lyricOffsetMs).first { it !is LyricAlignProgress || !it.pending }
        return (result as? LyricAlignUpdate.Aligned)?.lyrics
    }

    /**
     * 播放途中打开或关掉、装好或换了模型，用 [await] 取歌词的地方也要跟上；启动后只调用一次
     *
     * 没有模型时算不出 [forgetOffset] 要改的是哪一份，所以删掉模型时结果也一起删掉
     */
    internal fun followAvailability() {
        scope.launch {
            combine(port.assets.map { it?.version }, port.alwaysCalibrate, ::Pair).distinctUntilChanged().drop(1).collect { onTimesChanged() }
        }
        scope.launch(dispatcher) {
            port.installedAssets.map { it != null }.distinctUntilChanged().drop(1).filterNot { it }.collect { turn.withLock { store.clear() } }
        }
    }

    /** 歌词自带逐字时间时，改用听出来的；它们从换上那一刻的偏移算起 */
    fun recalibrate(song: SongItem, entries: List<LyricEntry>) = change {
        clearStartingOffset(song, entries)
        choices.recalibrate(lyricFingerprint(entries))
    }

    /** 用回歌词自带的逐字时间 */
    fun restore(entries: List<LyricEntry>) = change { choices.keepOriginal(lyricFingerprint(entries)) }

    private fun change(change: suspend () -> Unit) {
        scope.launch {
            withContext(dispatcher) { change() }
            onTimesChanged()
        }
    }

    /**
     * 用户给原来的歌词调过偏移
     *
     * 以前换上逐字时间时记下的偏移已经不对，下次换上时重新记，否则调过的部分会算两次
     */
    fun forgetOffset(song: SongItem, entries: List<LyricEntry>) {
        scope.launch(dispatcher) { clearStartingOffset(song, entries) }
    }

    private suspend fun clearStartingOffset(song: SongItem, entries: List<LyricEntry>) {
        val assets = port.installedAssets.first() ?: return
        val playing = port.playingAudio(song) ?: return
        val key = alignmentKey(playing.identity, lyricFingerprint(entries), assets.version)
        store.read(key)?.let { store.write(key, StoredAlignment(it.alignment)) }
    }

    /** 没有逐字时间的歌词自动换上；自带的要看用户的选择和始终校准的开关 */
    private fun calibrationOf(request: Request): Flow<LyricCalibration> =
        if (request.hasWords) choices.calibrationOf(request.fingerprint, port.alwaysCalibrate) else flowOf(LyricCalibration.ALL_WORDS)

    private fun steps(request: Request, assets: LyricAlignAssets?): Flow<Step> = flow {
        if (assets == null) emit(Step.Progress(LyricAlignUpdate.Idle)) else follow(request, assets)
    }

    private fun Step.shown(request: Request, calibration: LyricCalibration): LyricAlignUpdate = when (this) {
        is Step.Progress -> update
        is Step.Done -> calibrated(request, calibration) ?: LyricAlignUpdate.NoMatch
    }

    private fun Step.measured(request: Request, calibration: LyricCalibration): LyricOffsetUpdate = when (this) {
        is Step.Progress -> update
        is Step.Done -> when {
            !stored.alignment.usable -> LyricAlignUpdate.NoMatch
            calibrated(request, calibration) != null -> LyricOffsetUpdate.Measured(startingOffset(request))
            else -> measureLyricShift(request.entries, stored.alignment)?.let { LyricOffsetUpdate.Measured(-it) }
                ?: LyricOffsetUpdate.Uneven
        }
    }

    /** 返回 null 时继续显示原来的歌词 */
    private fun Step.Done.calibrated(request: Request, calibration: LyricCalibration): LyricAlignUpdate.Aligned? =
        stored.alignment.calibrate(request.entries, calibration) { startingOffset(request) }

    /** 第一次换上时记下当时的偏移 */
    private fun Step.Done.startingOffset(request: Request): Long =
        stored.lyricOffsetMs ?: request.lyricOffsetMs().also { store.write(key, StoredAlignment(stored.alignment, it)) }

    private suspend fun FlowCollector<Step>.follow(request: Request, assets: LyricAlignAssets) {
        var patient = false
        while (true) {
            val playing = port.playingAudio(request.song)
            if (playing == null) {
                waitForAudio()
                continue
            }
            val key = alignmentKey(playing.identity, request.fingerprint, assets.version)
            readStored(key, request, playing, assets)?.let { return emit(Step.Done(key, it)) }
            // 刚换歌时先等一轮：很快切走的歌不用下载，播放器也能先把开头缓冲好
            if (playing.ready == null && (!patient || playing.identity == unreachable)) {
                patient = true
                waitForAudio()
                continue
            }
            compute(request, assets, playing, key)?.let { return emit(it) }
            if (playing.identity != unreachable) delay(DECODER_RETRY_MS)
        }
    }

    /**
     * 预处理时不知道以后用哪种音质播放，结果记在录音名下；用到时抄一份到正在播放的这份音频名下，
     * 用户给它调的偏移只记在抄来的那份里
     */
    private fun readStored(key: String, request: Request, playing: PlayingAudio, assets: LyricAlignAssets): StoredAlignment? =
        store.read(key) ?: port.recordingOf(request.song, playing)
            ?.let { store.read(alignmentKey(it, request.fingerprint, assets.version)) }
            ?.also { store.write(key, it) }

    private suspend fun FlowCollector<Step>.waitForAudio() {
        emit(Step.Progress(LyricAlignUpdate.WaitingForAudio))
        delay(AUDIO_POLL_MS)
    }

    /** 返回 null 表示这次听不了：没有轮到解码器，过一会儿再试；或者取不到音频，等缓存完整 */
    private suspend fun FlowCollector<Step>.compute(
        request: Request,
        assets: LyricAlignAssets,
        playing: PlayingAudio,
        key: String
    ): Step? = takeTurn {
        // 排队时另一个界面可能刚算完同一首
        store.read(key)?.let { return@takeTurn Step.Done(key, it) }
        if (unreadable == playing.identity to assets.version) return@takeTurn Step.Progress(LyricAlignUpdate.Failed)
        try {
            val plan = engine.plan(request.entries, assets) ?: return@takeTurn Step.Progress(LyricAlignUpdate.UnsupportedLyrics)
            val song = hear(request.song, Listening(playing, assets)) ?: return@takeTurn null
            alignNow(song, plan, key)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: IOException) {
            fail(playing, assets, error)
        } catch (error: RuntimeException) {
            fail(playing, assets, error)
        } catch (error: LinkageError) {
            fail(playing, assets, error)
        } finally {
            forgetLater()
        }
    }

    private suspend fun <T> takeTurn(work: suspend () -> T): T {
        waiting.incrementAndGet()
        try {
            turn.lock()
        } finally {
            waiting.decrementAndGet()
        }
        try {
            return work()
        } finally {
            turn.unlock()
        }
    }

    private fun fail(playing: PlayingAudio, assets: LyricAlignAssets, error: Throwable): Step {
        NPLogger.w(TAG, "lyrics could not be aligned", error)
        unreadable = playing.identity to assets.version
        return Step.Progress(LyricAlignUpdate.Failed)
    }

    private suspend fun FlowCollector<Step>.hear(song: SongItem, listening: Listening): AlignableSong? {
        heard?.takeIf { it.serves(listening) }?.let { return it.song }
        releaseHeard()
        val onProgress: suspend (Float) -> Unit = { emit(Step.Progress(LyricAlignUpdate.Listening(it))) }
        onProgress(0f)
        val ready = listening.playing.ready
        val heardNow = if (ready == null) hearFetched(song, listening, onProgress) else listening.hear(ready, onProgress)
        val listened = heardNow ?: return null
        heard = Heard(listening.playing.identity, listening.assets.version, listened)
        unreachable = null
        unreadable = null
        return listened
    }

    private suspend fun Listening.hear(audio: TrackAudio, onProgress: suspend (Float) -> Unit): AlignableSong? =
        engine.hear(audio, assets, onProgress = onProgress)

    private suspend fun hearFetched(
        song: SongItem,
        listening: Listening,
        onProgress: suspend (Float) -> Unit
    ): AlignableSong? {
        val playing = listening.playing
        if (fetched?.first != playing.identity) {
            dropFetched()
            fetched = port.fetchAudio(song, playing)?.let { playing.identity to it }
        }
        val copy = fetched?.second
        if (copy == null) {
            unreachable = playing.identity
            return null
        }
        var busy = false
        return try {
            listening.hear(copy.audio, onProgress).also { busy = it == null }
        } catch (error: IOException) {
            // 另取的这份读不了，正在播放的那份缓存完整后也许能读
            NPLogger.w(TAG, "fetched audio could not be read", error)
            unreachable = playing.identity
            null
        } finally {
            if (!busy) dropFetched()
        }
    }

    private fun dropFetched() {
        fetched?.second?.close()
        fetched = null
    }

    private fun alignNow(song: AlignableSong, plan: LyricAlignPlan, key: String): Step {
        // 记下来，以后再放这首歌不用重新下载、重新听一遍
        val stored = store.remember(key, song.align(plan))
        val alignment = stored.alignment
        NPLogger.d(
            TAG,
            "aligned ${alignment.trustedLines}/${alignment.lines.size} lines, " +
                "timed=${alignment.timed}, offset=${alignment.offsetMs}"
        )
        return Step.Done(key, stored)
    }

    /** 听过的内容、读音表和另取的音频，一会儿没人再用就释放 */
    private fun forgetLater() {
        forgetJob?.cancel()
        forgetJob = scope.launch(dispatcher) {
            delay(KEEP_HEARD_MS)
            turn.withLock { forget() }
        }
    }

    /**
     * 借用模型去听不在播放的歌，和正在播放的歌轮流来
     *
     * 先放掉听过的那首，两首歌的分析结果不会同时占着内存
     */
    internal suspend fun <T> borrow(work: suspend (LyricAlignEngine) -> T): T = withContext(dispatcher) {
        turn.withLock {
            releaseHeard()
            try {
                work(engine)
            } finally {
                forgetLater()
            }
        }
    }

    private fun releaseHeard() {
        heard?.song?.close()
        heard = null
    }

    private fun forget() {
        // 也许只是缓存刚好被清掉，以后再打开这首歌时值得重试
        unreadable = null
        releaseHeard()
        dropFetched()
        engine.rest()
    }

    internal companion object {
        private const val TAG = "LyricAlign"
        const val AUDIO_POLL_MS = 1_000L
        const val DECODER_RETRY_MS = 10_000L
        const val KEEP_HEARD_MS = 120_000L
    }
}
