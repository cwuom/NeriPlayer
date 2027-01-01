package moe.ouom.neriplayer.core.player.spatial

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.insight.PcmConsumer
import moe.ouom.neriplayer.core.player.insight.TrackAudio

/** 用起来的人声来源，用完要关；[threads] 见 [BackgroundVocals.threads] */
internal class OpenVocals(val windows: VocalWindows, val threads: Set<Int> = emptySet(), private val onClose: () -> Unit) : AutoCloseable {
    override fun close() = onClose()
}

/** 整首听一遍，返回空表示这次没轮到解码器或者被停下了 */
internal interface SongListener {
    fun <R : Any> listen(audio: TrackAudio, consumer: (sampleRate: Int) -> PcmConsumer<R?>, mayContinue: () -> Boolean): R?
}

/** 提前算好一首歌的空间摆法；算过的不再算，下载的音频和分离出的人声都不留 */
internal class SpatialPreparer(
    private val store: SpatialMapStore,
    private val openVocals: suspend () -> OpenVocals?,
    private val listener: SongListener,
    private val dispatcher: CoroutineDispatcher,
    private val builder: (sampleRate: Int) -> SpatialMapBuilder = ::NativeSpatialMapBuilder
) {
    /**
     * [recording] 是播放时用来找结果的录音；[audio] 到真的要听时才取。返回这首歌有没有结果
     *
     * @throws java.io.IOException 这份音频读不了，模型载入不了，或者结果存不下
     */
    suspend fun prepare(recording: String, audio: suspend () -> TrackAudio?): Boolean {
        if (store.contains(recording)) return true
        while (true) {
            try {
                val result = openVocals()?.use { vocals -> audio()?.let { withContext(dispatcher) { analyze(it, vocals.windows) } } } ?: return false
                store.write(recording, result)
                return true
            } catch (taken: VocalsTakenException) {
                NPLogger.i(TAG, "start over with another model: ${taken.message}")
            }
        }
    }

    private suspend fun analyze(audio: TrackAudio, vocals: VocalWindows): SpatialResult? {
        val job = currentCoroutineContext()
        var analysis: SpatialAnalysis? = null
        try {
            val open = { rate: Int -> SpatialAnalysis(rate, vocals, builder).also { analysis = it } }
            return listener.listen(audio, open) { job.isActive }.also { job.ensureActive() }
        } finally {
            analysis?.close()
        }
    }

    private companion object {
        const val TAG = "SpatialAudio"
    }
}
