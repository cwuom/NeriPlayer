package moe.ouom.neriplayer.core.player.prepare

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import moe.ouom.neriplayer.common.coroutines.runCatchingNonCancellation
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.audio.analysis.TrackFeatures
import moe.ouom.neriplayer.core.player.audio.analysis.TrackInsightAnalyzer
import moe.ouom.neriplayer.core.player.insight.FeatureConsumer
import moe.ouom.neriplayer.core.player.insight.LocalInsightAnalysis
import moe.ouom.neriplayer.core.player.insight.LocalInsightPort
import moe.ouom.neriplayer.core.player.insight.PcmConsumer
import moe.ouom.neriplayer.core.player.insight.TrackAudio
import moe.ouom.neriplayer.core.player.lyrics.align.FetchedAudio
import moe.ouom.neriplayer.core.player.lyrics.align.LyricPreparation
import moe.ouom.neriplayer.core.player.lyrics.align.LyricPreparer
import moe.ouom.neriplayer.core.player.spatial.SpatialPreparer
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.insight.InsightParts
import moe.ouom.neriplayer.data.model.insight.InsightSource
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/** 要听哪一份 */
internal class PrepareSource(
    /** 播放时用来找结果的名字 */
    val identity: String,
    /** 已经在手机上的那一份；为空时要另取最低音质 */
    val audio: TrackAudio?
)

internal interface SongPreparePort {
    /** 认不出是哪份录音时为空 */
    suspend fun source(song: SongItem): PrepareSource?

    /** 取一份最低音质，用完必须关闭。途中会一直问 [permitted]，不允许了就停下 */
    suspend fun fetch(song: SongItem, permitted: () -> Boolean): FetchedAudio?

    /** 现在用的不是移动网络，也不按流量计费 */
    fun canDownload(): Boolean

    /** 和播放时显示的是同一份歌词，否则算出的结果用不上。确实没有歌词时是空的，没读到时是 null */
    suspend fun lyrics(song: SongItem): List<LyricEntry>?
}

/** 依次做一首歌选中的几项；已经有结果的不再做，几项共用同一次下载和同一次解码 */
internal class SongPreparer(
    private val port: SongPreparePort,
    private val lyrics: LyricPreparer,
    private val insight: LocalInsightPort,
    private val insightDispatcher: CoroutineDispatcher,
    private val spatial: SpatialPreparer
) {
    /** 到真的要听时才取 */
    private inner class SharedAudio(private val song: SongItem, private val source: PrepareSource) : AutoCloseable {
        private var fetched: FetchedAudio? = null
        var waitsForNetwork = false
            private set

        suspend fun get(): TrackAudio? {
            (source.audio ?: fetched?.audio)?.let { return it }
            reading { permitted ->
                if (permitted()) fetched = port.fetch(song, permitted)
                fetched
            }
            return fetched?.audio
        }

        /** 要用网络读的一样东西，没读到时返回空。途中 Wi-Fi 断过一下的也要等网络，不能当作这首歌取不到 */
        suspend fun <T : Any> reading(read: suspend (permitted: () -> Boolean) -> T?): T? {
            val interrupted = AtomicBoolean(!port.canDownload())
            val found = read { port.canDownload().also { if (!it) interrupted.set(true) } }
            if (found == null && (interrupted.get() || !port.canDownload())) waitsForNetwork = true
            return found
        }

        /** 网络没断，模型还是没下成 */
        var lacksModel = false

        override fun close() {
            fetched?.close()
        }
    }

    suspend fun prepare(task: PrepareTask): PrepareOutcome {
        val source = port.source(task.song) ?: return PrepareOutcome.FAILED
        return SharedAudio(task.song, source).use { audio ->
            var ready = true
            var heard: TrackFeatures? = null
            if (PrepareItem.LYRICS in task.items) {
                // 听歌词时顺便把情绪要用的特征也算好
                val alongside = if (PrepareItem.MOOD in task.items && moodMissing(task.song)) featuresOf { heard = it } else null
                ready = guarded { timeLyrics(task.song, source, alongside, audio) }
            }
            if (PrepareItem.MOOD in task.items) ready = guarded { findMood(task.song, heard, audio) } && ready
            if (PrepareItem.SPATIAL in task.items) ready = guarded { placeSounds(source.identity, audio) } && ready
            when {
                ready -> PrepareOutcome.READY
                audio.waitsForNetwork -> PrepareOutcome.NEEDS_NETWORK
                audio.lacksModel -> PrepareOutcome.NEEDS_MODEL
                else -> PrepareOutcome.FAILED
            }
        }
    }

    private suspend fun timeLyrics(
        song: SongItem,
        source: PrepareSource,
        alongside: ((Int) -> PcmConsumer<*>)?,
        audio: SharedAudio
    ): Boolean {
        val lines = audio.reading { runCatchingNonCancellation { port.lyrics(song) }.onFailure(::logFailure).getOrNull() }
        return lines != null && lyrics.prepare(source.identity, lines, alongside, audio::get) != LyricPreparation.UNAVAILABLE
    }

    private suspend fun findMood(song: SongItem, heard: TrackFeatures?, audio: SharedAudio): Boolean {
        val known = heard?.let { HeardFeatures(insight, it) } ?: insight
        LocalInsightAnalysis(known, insightDispatcher, background = true)
            .refresh(song.stableKey(), song, InsightParts(chorus = true, mood = true), allowNetworkLyrics = true) {
                if (insight.shouldDeferAnalysis()) null else audio.get()
            }
        return !moodMissing(song)
    }

    private suspend fun placeSounds(recording: String, audio: SharedAudio): Boolean {
        if (spatial.isPrepared(recording)) return true
        // 模型下不来时每首都一样，留着过一阵再做，不算这首歌做不了
        val model = audio.reading { permitted -> spatial.model(permitted) } ?: return false.also { audio.lacksModel = true }
        return spatial.prepare(recording, model, audio::get)
    }

    private suspend fun moodMissing(song: SongItem): Boolean {
        // 太长的不是歌，播放时也不分析
        if (song.durationMs > TrackInsightAnalyzer.MAX_SECONDS * 1_000L) return false
        val stored = insight.find(song.stableKey(), InsightSource.Local) ?: return true
        return stored.revision < LocalInsightAnalysis.REVISION || stored.mood == null || stored.chorus == null
    }

    private fun featuresOf(onFeatures: (TrackFeatures) -> Unit): (Int) -> PcmConsumer<*> = { rate ->
        val features = FeatureConsumer(rate)
        object : PcmConsumer<Unit> {
            override fun push(mid: FloatArray, side: FloatArray, count: Int) = features.push(mid, side, count)
            override fun finish() = onFeatures(features.finish())
        }
    }

    private class HeardFeatures(port: LocalInsightPort, private val features: TrackFeatures) : LocalInsightPort by port {
        override suspend fun decode(audio: TrackAudio): TrackFeatures = features
    }
}

/** 一项出错不影响下一项，也不影响播放 */
internal suspend fun guarded(work: suspend () -> Boolean): Boolean = try {
    work()
} catch (cancellation: CancellationException) {
    throw cancellation
} catch (error: IOException) {
    logFailure(error)
} catch (error: RuntimeException) {
    logFailure(error)
} catch (error: LinkageError) {
    logFailure(error)
}

private fun logFailure(error: Throwable): Boolean {
    NPLogger.w("SongPrepare", "song could not be prepared", error)
    return false
}
