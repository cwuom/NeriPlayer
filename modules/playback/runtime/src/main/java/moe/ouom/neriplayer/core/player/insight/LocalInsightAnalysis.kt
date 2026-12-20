package moe.ouom.neriplayer.core.player.insight

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.audio.analysis.TimedLyric
import moe.ouom.neriplayer.core.player.audio.analysis.TrackAnalysis
import moe.ouom.neriplayer.core.player.audio.analysis.TrackFeatures
import moe.ouom.neriplayer.core.player.audio.analysis.TrackInsightAnalyzer
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.insight.InsightParts
import moe.ouom.neriplayer.data.model.insight.InsightSource
import moe.ouom.neriplayer.data.model.insight.coversAudio
import moe.ouom.neriplayer.data.stats.insight.InsightAnswer
import moe.ouom.neriplayer.data.stats.insight.TrackInsightRecord

/**
 * 解码并分析一首歌的音频；每首歌只算一次，结果存库。
 *
 * [background] 为 true 时分析的是下载的文件，可能与正在播放的不是同一版录音；
 * 库里已有另一版的结论时让给它，那是按实际播放的音频算的。
 */
internal class LocalInsightAnalysis(
    private val port: LocalInsightPort,
    private val dispatcher: CoroutineDispatcher,
    private val background: Boolean = false
) {
    /** 本进程内读不了的音频不再反复尝试；同一首歌换了音频就重新来过。 */
    private val unreadable = HashSet<String>()

    /**
     * 补齐 [wanted] 里还没有的结论。
     *
     * [audio] 给出要分析的音频，可以一直等到它可用，返回 null 表示放弃；
     * 途中进入省电模式会中断，之后再问一次 [audio]，从头再来。
     */
    suspend fun refresh(
        key: String,
        song: SongItem,
        wanted: InsightParts,
        allowNetworkLyrics: Boolean,
        audio: suspend () -> TrackAudio?
    ) {
        if (song.durationMs > TrackInsightAnalyzer.MAX_SECONDS * 1_000L) return
        if (!wanted.any || pendingParts(key, song, wanted) == null) return
        while (true) {
            val target = audio()?.takeIf { it.identity !in unreadable } ?: return
            try {
                analyzeAudio(key, song, target, wanted, allowNetworkLyrics)
                return
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: AnalysisDeferredException) {
                // 与音频无关，等 audio 再次给出它时重来
            } catch (error: Exception) {
                unreadable += target.identity
                NPLogger.w(TAG, "本地分析失败: $key", error)
                return
            }
        }
    }

    private suspend fun pendingParts(
        key: String,
        song: SongItem,
        wanted: InsightParts,
        decodedMs: Long? = null
    ): InsightParts? {
        val stored = port.find(key, InsightSource.Local) ?: return wanted
        if (stored.revision > REVISION) return null
        val playingMs = port.playingDurationMs() ?: song.durationMs
        if (!stored.covers(playingMs) || !stored.covers(decodedMs)) return wanted.takeUnless { background }
        val known = stored.reusableAt(REVISION) ?: return wanted
        return InsightParts(wanted.chorus && known.chorus == null, wanted.mood && known.mood == null)
            .takeIf { it.any }
    }

    private suspend fun analyzeAudio(
        key: String,
        song: SongItem,
        target: TrackAudio,
        wanted: InsightParts,
        allowNetworkLyrics: Boolean
    ) {
        val startedAt = port.nowMs()
        val features = withContext(dispatcher) { port.decode(target) }
        continueOrDefer()
        if (features == null) return
        if (!matchesRecording(key, song, features)) {
            unreadable += target.identity
            return
        }
        val decodedAt = port.nowMs()
        // 时长容差没有传递性，省略一项前须用入库时的解码时长重新核对最新记录
        val needed = pendingParts(key, song, wanted, features.durationMs) ?: return
        val found = analyze(features, loadLyrics(song, allowNetworkLyrics), song.name, needed)
        port.save(key, recordOf(features, needed, found), overwrite = !background && needed == wanted)
        NPLogger.i(
            TAG, "本地分析完成: $key, 时长 ${features.durationSeconds.toInt()} 秒, " +
                "解码 ${decodedAt - startedAt} 毫秒, 分析 ${port.nowMs() - decodedAt} 毫秒"
        )
    }

    private fun continueOrDefer() {
        if (port.shouldDeferAnalysis()) throw AnalysisDeferredException()
    }

    /** 只带上这次算出的部分，另一项由记录库保留原有的答案。 */
    private fun recordOf(features: TrackFeatures, needed: InsightParts, found: TrackAnalysis?) = TrackInsightRecord(
        source = InsightSource.Local,
        chorus = if (needed.chorus) InsightAnswer(found?.chorus) else null,
        mood = if (needed.mood) InsightAnswer(found?.mood) else null,
        audioMs = features.durationMs,
        revision = REVISION,
        updatedAt = port.nowMs()
    )

    /** 缓存或下载的可能是另一版录音，时间点放上去就是错的。 */
    private fun matchesRecording(key: String, song: SongItem, features: TrackFeatures): Boolean {
        val expectedMs = port.playingDurationMs() ?: song.durationMs
        if (InsightSource.Local.coversAudio(features.durationMs, expectedMs)) return true
        NPLogger.w(TAG, "解码时长与播放时长不符，放弃本地分析: $key, decoded=${features.durationMs}, playing=$expectedMs")
        return false
    }

    private val TrackFeatures.durationMs: Long get() = (durationSeconds * 1_000).toLong()

    private fun TrackInsightRecord.covers(recordingMs: Long?): Boolean = source.coversAudio(audioMs, recordingMs)

    private suspend fun analyze(
        features: TrackFeatures,
        lyrics: List<TimedLyric>,
        title: String,
        needed: InsightParts
    ): TrackAnalysis? = withContext(dispatcher) {
        val job = currentCoroutineContext()
        TrackInsightAnalyzer.analyze(features, lyrics, title, needed) {
            job.ensureActive()
            continueOrDefer()
        }
    }

    private suspend fun loadLyrics(song: SongItem, allowNetwork: Boolean): List<TimedLyric> = try {
        port.lyrics(song, allowNetwork)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        // 歌词只是加分项，没有它音频证据照样能判断
        NPLogger.w(TAG, "分析时读取歌词失败", error)
        emptyList()
    }

    internal companion object {
        private const val TAG = "TrackInsight"
        const val REVISION = TrackInsightRecord.LOCAL_REVISION
    }
}

/** 此刻不宜继续占用处理器，音频本身没有问题。 */
private class AnalysisDeferredException : Exception()
