package moe.ouom.neriplayer.core.player.insight

import android.content.Context
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import moe.ouom.neriplayer.core.player.audio.analysis.TimedLyric
import moe.ouom.neriplayer.core.player.audio.analysis.TrackFeatures
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.insight.InsightSource
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.stats.insight.TrackInsightRecord
import moe.ouom.neriplayer.data.stats.insight.TrackInsightRepository
import moe.ouom.neriplayer.lyrics.parser.withoutLyricCredits

/** 本地分析的运行环境；播放中的歌与已下载的歌共用。 */
internal class AppLocalInsightPort(
    private val context: () -> Context,
    private val repository: () -> TrackInsightRepository,
    private val durationMs: () -> Long?,
    private val readLyrics: suspend (SongItem, allowNetwork: Boolean) -> List<LyricEntry>
) : LocalInsightPort {
    @Volatile
    private var powerState: PowerState? = null

    override suspend fun find(identityKey: String, source: InsightSource): TrackInsightRecord? =
        repository().find(identityKey, source)

    override suspend fun save(identityKey: String, record: TrackInsightRecord, overwrite: Boolean) =
        repository().save(identityKey, record, overwrite)

    override suspend fun rematch(identityKey: String, subject: String?) = repository().rematch(identityKey, subject, nowMs())

    override fun nowMs(): Long = System.currentTimeMillis()

    override fun playingDurationMs(): Long? = durationMs()

    override suspend fun decode(audio: TrackAudio): TrackFeatures? {
        val job = currentCoroutineContext()
        return TrackAudioDecoder(context()).decodeFeatures(audio) {
            job.ensureActive()
            !shouldDeferAnalysis()
        }
    }

    override suspend fun lyrics(song: SongItem, allowNetwork: Boolean): List<TimedLyric> =
        readLyrics(song, allowNetwork).withoutLyricCredits()
            .filter { it.text.isNotBlank() }
            .map { TimedLyric(it.startTimeMs, it.text) }

    /** 查询省电状态要跨进程，而解码和分析途中随时会问，一秒内沿用上次的答案。 */
    override fun shouldDeferAnalysis(): Boolean {
        val now = SystemClock.elapsedRealtime()
        val known = powerState
        if (known != null && now - known.askedAt < POWER_CHECK_MS) return known.saving
        val saving = (context().getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isPowerSaveMode == true
        powerState = PowerState(now, saving)
        return saving
    }

    private class PowerState(val askedAt: Long, val saving: Boolean)

    internal companion object {
        private const val POWER_CHECK_MS = 1_000L

        /** 单线程且低优先级：同一时间只分析一首，不与音频线程和界面争抢。 */
        val analysisDispatcher: CoroutineDispatcher by lazy {
            Executors.newSingleThreadExecutor { task ->
                Thread({
                    Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
                    task.run()
                }, "track-insight").apply { isDaemon = true }
            }.asCoroutineDispatcher()
        }
    }
}
