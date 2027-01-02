package moe.ouom.neriplayer.core.player.spatial.probe

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.core.player.insight.PcmConsumer
import moe.ouom.neriplayer.core.player.insight.TrackAudio
import moe.ouom.neriplayer.core.player.spatial.SongListener

/** 同一段音乐的三个版本，顺序和核心库给出的一样 */
enum class SpatialTake(
    /** 接在歌名后面的文件名，按字母排就是听的顺序 */
    val label: String
) {
    ORIGINAL("A original"),
    PLACED("B placed"),
    ROOM("C placed + room")
}

/** 一个 WAV 文件 */
class SpatialTakeFile(val take: SpatialTake, val wav: ByteArray)

/** 一段声音，左右交错，第一帧在歌里的 [seconds] 秒处 */
internal class Excerpt(val stereo: FloatArray, val sampleRate: Int, val seconds: Double) {
    val frames: Int get() = stereo.size / 2
}

/** 只留下从 [from] 秒起 [length] 秒长的一段；后面不够长时往前挪，没有声音时为空 */
internal class ExcerptConsumer(private val sampleRate: Int, from: Double, length: Double) : PcmConsumer<Excerpt?> {
    private val room = (length * sampleRate).toInt()
    private val end = (from.coerceAtLeast(0.0) * sampleRate).toLong() + room
    private val kept = FloatArray(room * 2)
    private var heard = 0L

    /** 够了，后面的不用再解码 */
    val full: Boolean get() = heard >= end

    override fun push(mid: FloatArray, side: FloatArray, count: Int) {
        val wanted = minOf(count.toLong(), end - heard).toInt()
        for (frame in 0 until wanted) {
            val at = (heard++ % room).toInt() * 2
            kept[at] = mid[frame] + side[frame]
            kept[at + 1] = mid[frame] - side[frame]
        }
    }

    override fun finish(): Excerpt? {
        val frames = minOf(heard, room.toLong()).toInt()
        if (frames == 0) return null
        val first = heard - frames
        val split = (first % room).toInt() * 2
        val ordered = if (heard <= room) kept.copyOf(frames * 2) else kept.copyOfRange(split, kept.size) + kept.copyOfRange(0, split)
        return Excerpt(ordered, sampleRate, first.toDouble() / sampleRate)
    }
}

/** 从歌里截一段，交给核心库做成三个版本 */
internal class SpatialTakes(
    private val listener: SongListener,
    private val dispatcher: CoroutineDispatcher,
    /** [placement] 认不出、采样率不支持或者没有声音时为空；开头 lead 秒只用来热身 */
    private val render: (placement: ByteArray, excerpt: Excerpt, lead: Double) -> List<ByteArray>?
) {
    suspend fun make(audio: TrackAudio, placement: ByteArray, from: Double): List<SpatialTakeFile>? = withContext(dispatcher) {
        val job = currentCoroutineContext()
        var opened: ExcerptConsumer? = null
        val open = { rate: Int -> ExcerptConsumer(rate, from - LEAD_SECONDS, LEAD_SECONDS + SECONDS).also { opened = it } }
        val whole = listener.listen(audio, open) { job.isActive && opened?.full != true }
        job.ensureActive()
        // 截够以后是自己叫停的，这时解码器给的是空
        val excerpt = whole ?: opened?.takeIf { it.full }?.finish() ?: return@withContext null
        render(placement, excerpt, LEAD_SECONDS)?.zip(SpatialTake.entries) { wav, take -> SpatialTakeFile(take, wav) }
    }

    companion object {
        const val SECONDS = 30.0

        /** 反射和核对位置都要先攒一会儿，才和平时听到的一样 */
        const val LEAD_SECONDS = 1.0
    }
}
