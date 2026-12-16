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
    override suspend fun find(identityKey: String, source: InsightSource): TrackInsightRecord? =
        repository().find(identityKey, source)

    override suspend fun save(identityKey: String, record: TrackInsightRecord) = repository().save(identityKey, record)

    override suspend fun forget(identityKey: String, source: InsightSource) = repository().forget(identityKey, source)

    override fun nowMs(): Long = System.currentTimeMillis()

    override fun playingDurationMs(): Long? = durationMs()

    override suspend fun decode(audio: TrackAudio): TrackFeatures? {
        val job = currentCoroutineContext()
        var nextPowerCheck = 0L
        return TrackFeatureDecoder(context()).decode(audio) {
            job.ensureActive()
            val now = SystemClock.elapsedRealtime()
            // 查询省电状态要跨进程，不必每一帧都问
            val due = now >= nextPowerCheck
            if (due) nextPowerCheck = now + POWER_CHECK_MS
            !due || !shouldDeferAnalysis()
        }
    }

    override suspend fun lyrics(song: SongItem, allowNetwork: Boolean): List<TimedLyric> =
        readLyrics(song, allowNetwork).withoutLyricCredits()
            .filter { it.text.isNotBlank() }
            .map { TimedLyric(it.startTimeMs, it.text) }

    override fun shouldDeferAnalysis(): Boolean =
        (context().getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isPowerSaveMode == true

    internal companion object {
        private const val POWER_CHECK_MS = 1_000L

        /** 单线程且低优先级：系统会把它排到省电的小核上，也不与音频线程和界面争抢。 */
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
