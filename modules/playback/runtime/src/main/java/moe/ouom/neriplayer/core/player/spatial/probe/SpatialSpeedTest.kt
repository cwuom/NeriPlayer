package moe.ouom.neriplayer.core.player.spatial.probe

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.insight.FeatureConsumer
import moe.ouom.neriplayer.core.player.insight.PcmConsumer
import moe.ouom.neriplayer.core.player.insight.TrackAudio
import moe.ouom.neriplayer.core.player.spatial.OpenVocals
import moe.ouom.neriplayer.core.player.spatial.SongListener
import moe.ouom.neriplayer.core.player.spatial.SpatialAnalysis
import moe.ouom.neriplayer.core.player.spatial.SpatialMapBuilder
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException

enum class SpatialStep {
    DECODE,

    /** 解码并算情绪识别要的特征 */
    FEATURES,

    /** 在处理器上分离人声，并算出整首歌的摆法 */
    PROCESSOR,

    /** 同上，人声在加速芯片上分离 */
    ACCELERATOR
}

/** 一步用了多久；[seconds] 为空表示没做成 */
class SpatialSpeed(val step: SpatialStep, val threads: Int, val model: String, val songSeconds: Double, val seconds: Double?)

/** 分离人声的一种办法 */
internal class VocalWay(val step: SpatialStep, val threads: Int, val model: String, val open: () -> OpenVocals)

/** 拿一首歌把预处理的每一步各做一遍，和平时在同一个后台线程上，量出来的就是平时的速度 */
internal class SpatialSpeedTest(
    private val listener: SongListener,
    private val dispatcher: CoroutineDispatcher,
    private val builder: (sampleRate: Int) -> SpatialMapBuilder,
    private val nanoTime: () -> Long = System::nanoTime
) {
    suspend fun run(audio: TrackAudio, ways: List<VocalWay>, report: (SpatialSpeed) -> Unit) {
        val counted = Counter()
        measure(SpatialStep.DECODE, counted, report) { listener.hear(audio) { rate -> counted.also { it.sampleRate = rate } } }
        measure(SpatialStep.FEATURES, counted, report) { listener.hear(audio) { rate -> Drained(FeatureConsumer(rate)) } }
        for (way in ways) measure(way.step, counted, report, way.threads, way.model) {
            way.open().use { vocals ->
                var analysis: SpatialAnalysis? = null
                try {
                    listener.hear(audio) { rate -> Drained(SpatialAnalysis(rate, vocals.windows, builder).also { analysis = it }) }
                } finally {
                    analysis?.close()
                }
            }
        }
    }

    private suspend fun measure(
        step: SpatialStep, song: Counter, report: (SpatialSpeed) -> Unit, threads: Int = 1, model: String = "", work: () -> Unit
    ) {
        val seconds = withContext(dispatcher) {
            val began = nanoTime()
            try {
                work()
                (nanoTime() - began) / NANOS_PER_SECOND
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: IOException) {
                failed(step, error)
            } catch (error: RuntimeException) {
                failed(step, error)
            }
        }
        report(SpatialSpeed(step, threads, model, song.seconds, seconds))
        // 喘口气，别让上一步的热量影响下一步
        delay(REST_MS)
    }

    private fun failed(step: SpatialStep, error: Exception): Double? {
        NPLogger.w("SpatialAudio", "speed test step failed: $step", error)
        return null
    }

    private fun SongListener.hear(audio: TrackAudio, consumer: (Int) -> PcmConsumer<Unit>) {
        listen(audio, consumer) { true } ?: throw IOException("The decoder was taken away")
    }

    /** 只数有多长 */
    private class Counter : PcmConsumer<Unit> {
        var sampleRate = 0
        private var frames = 0L
        val seconds: Double get() = if (sampleRate == 0) 0.0 else frames.toDouble() / sampleRate

        override fun push(mid: FloatArray, side: FloatArray, count: Int) {
            frames += count
        }

        override fun finish() = Unit
    }

    /** 只要做完，不要结果 */
    private class Drained(private val inner: PcmConsumer<*>) : PcmConsumer<Unit> {
        override fun push(mid: FloatArray, side: FloatArray, count: Int) = inner.push(mid, side, count)
        override fun finish() {
            inner.finish()
        }
    }

    private companion object {
        const val NANOS_PER_SECOND = 1e9
        const val REST_MS = 1_500L
    }
}
