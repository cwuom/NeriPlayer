package moe.ouom.neriplayer.core.player.spatial

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.core.player.insight.PcmConsumer
import moe.ouom.neriplayer.core.player.insight.TrackAudio

/** 整首听一遍，返回空表示这次没轮到解码器或者被停下了 */
internal interface SongListener {
    fun <R : Any> listen(audio: TrackAudio, consumer: (sampleRate: Int) -> PcmConsumer<R?>, mayContinue: () -> Boolean): R?
}

/** 算好一首歌的空间摆法；算过的不再算，下载的音频不留。后台排队的和正在放的都走这里，同一时间只算一首 */
internal class SpatialPreparer(
    private val store: SpatialMapStore,
    private val listener: SongListener,
    private val dispatcher: CoroutineDispatcher,
    /** 认乐器的模型；没有下载时先下载，网络不允许或者没下成时为空 */
    val model: suspend (permitted: () -> Boolean) -> ByteArray?,
    /** 刚存好一份，正在放的可以马上用 */
    private val onPrepared: (recording: String) -> Unit = {},
    private val builder: (sampleRate: Int, model: ByteArray) -> SpatialMapBuilder
) {
    private val turn = Mutex()
    private val doors = List(DOORS) { Mutex() }

    fun isPrepared(recording: String): Boolean = store.contains(recording)

    /**
     * [recording] 是播放时用来找结果的录音；[audio] 到真的要听时才取。返回这首歌有没有结果
     *
     * @throws java.io.IOException 这份音频读不了，或者结果存不下
     */
    suspend fun prepare(recording: String, model: ByteArray, audio: suspend () -> TrackAudio?): Boolean {
        if (store.contains(recording)) return true
        // 播放和预处理可能同时要这一首，后来的等着用现成的，不再取一份音频
        return doors[Math.floorMod(recording.hashCode(), doors.size)].withLock {
            if (store.contains(recording)) return@withLock true
            val song = audio() ?: return@withLock false
            turn.withLock { analyzeAndKeep(recording, song, model) }
        }
    }

    private suspend fun analyzeAndKeep(recording: String, audio: TrackAudio, model: ByteArray): Boolean {
        val result = withContext(dispatcher) { analyze(audio, model) } ?: return false
        store.write(recording, result)
        onPrepared(recording)
        return true
    }

    private suspend fun analyze(audio: TrackAudio, model: ByteArray): ByteArray? {
        val job = currentCoroutineContext()
        var analysis: SpatialAnalysis? = null
        try {
            val open = { rate: Int -> SpatialAnalysis(builder(rate, model)) { job.isActive }.also { analysis = it } }
            return listener.listen(audio, open) { job.isActive }.also { job.ensureActive() }
        } finally {
            analysis?.close()
        }
    }

    private companion object {
        /** 不同的歌很少会互相等 */
        const val DOORS = 16
    }
}
