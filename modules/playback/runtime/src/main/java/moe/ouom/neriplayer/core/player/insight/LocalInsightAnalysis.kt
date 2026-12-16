package moe.ouom.neriplayer.core.player.insight

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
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

/** 解码并分析正在播放的音频。 */
internal class LocalInsightAnalysis(
    private val port: LocalInsightPort,
    private val dispatcher: CoroutineDispatcher
) {
    /** 本进程内解码失败的歌不再反复尝试。 */
    private val unreadable = HashSet<String>()

    suspend fun refresh(key: String, song: SongItem, wanted: InsightParts, allowNetworkLyrics: Boolean) {
        if (song.durationMs > TrackInsightAnalyzer.MAX_SECONDS * 1_000L || key in unreadable) return
        val known = port.find(key, InsightSource.Local)?.takeIf(::isCurrent)
        val needed = InsightParts(wanted.chorus && known?.chorus == null, wanted.mood && known?.mood == null)
        if (!needed.any) return
        try {
            val features = decodeWhenAllowed(song) ?: return
            val decodedMs = (features.durationSeconds * 1_000).toLong()
            val expectedMs = port.playingDurationMs() ?: song.durationMs
            if (!InsightSource.Local.coversAudio(decodedMs, expectedMs)) {
                NPLogger.w(TAG, "解码时长与播放时长不符，放弃本地分析: $key, decoded=$decodedMs, playing=$expectedMs")
                unreadable += key
                return
            }
            val found = analyze(features, loadLyrics(song, allowNetworkLyrics), song.name, needed)
            port.save(key, TrackInsightRecord(
                source = InsightSource.Local,
                chorus = if (needed.chorus) InsightAnswer(found?.chorus) else known?.chorus,
                mood = if (needed.mood) InsightAnswer(found?.mood) else known?.mood,
                audioMs = decodedMs,
                revision = REVISION,
                updatedAt = port.nowMs()
            ))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            unreadable += key
            NPLogger.w(TAG, "本地分析失败: $key", error)
        }
    }

    private fun isCurrent(record: TrackInsightRecord): Boolean =
        record.revision >= REVISION && InsightSource.Local.coversAudio(record.audioMs, port.playingDurationMs())

    private suspend fun analyze(
        features: TrackFeatures,
        lyrics: List<TimedLyric>,
        title: String,
        needed: InsightParts
    ): TrackAnalysis? = withContext(dispatcher) {
        val job = currentCoroutineContext()
        TrackInsightAnalyzer.analyze(features, lyrics, title, needed) { job.ensureActive() }
    }

    /** 解码途中进入省电模式会中断，恢复后从头再来；其他原因没轮上就等下次播放。 */
    private suspend fun decodeWhenAllowed(song: SongItem): TrackFeatures? {
        while (true) {
            val audio = awaitAudio(song)
            withContext(dispatcher) { port.decode(audio) }?.let { return it }
            if (!port.shouldDeferAnalysis()) return null
        }
    }

    /** 播放器自己会把整首歌缓存下来，这里只等它完成；暂停时不轮询，切歌时随外层一起取消。 */
    private suspend fun awaitAudio(song: SongItem): TrackAudio {
        while (true) {
            port.isPlaying.first { it }
            if (!port.shouldDeferAnalysis()) port.currentAudio(song)?.let { return it }
            delay(AUDIO_POLL_MS)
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
        const val REVISION = 1
        const val AUDIO_POLL_MS = 6_000L
    }
}
