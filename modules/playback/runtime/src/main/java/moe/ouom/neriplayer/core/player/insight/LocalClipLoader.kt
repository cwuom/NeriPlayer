package moe.ouom.neriplayer.core.player.insight

import android.content.Context
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/** 一段解码好的单声道声音 */
class LocalClip(val samples: FloatArray, val sampleRate: Int)

/** 读出本地音频或视频开头一段声音，供听歌识曲使用；能播放的格式这里都能读。 */
class LocalClipLoader(context: Context) {
    private val decoder = TrackAudioDecoder(context)

    /** 最多读 [maxSeconds] 秒；没有音轨或解不开时抛 [IOException] */
    suspend fun load(uri: String, maxSeconds: Int): LocalClip = withContext(Dispatchers.IO) {
        val scope: CoroutineScope = this
        var head: ClipHead? = null
        decoder.decode(
            audio = TrackAudio.Local(uri),
            consumer = { rate -> ClipHead(rate, maxSeconds).also { head = it } },
            // 读够就停，长视频不必整段解码
            mayContinue = { scope.isActive && head?.full != true }
        )
        head?.finish()?.takeIf { it.samples.isNotEmpty() } ?: throw IOException("No sound could be decoded")
    }
}

/** 只留下开头的一段 */
internal class ClipHead(sampleRate: Int, maxSeconds: Int) : PcmConsumer<LocalClip> {
    /** 识别用不到高采样率，按整数倍合并，192 kHz 的录音才不会占掉几十兆内存 */
    private val merge = maxOf(1, (sampleRate + HIGHEST_RATE - 1) / HIGHEST_RATE)
    private val keptRate = sampleRate / merge
    private var samples = FloatArray(minOf(maxSeconds, FIRST_SECONDS) * keptRate)
    private val limit = maxSeconds * keptRate
    private var size = 0
    private var pendingSum = 0f
    private var pendingCount = 0

    val full: Boolean get() = size >= limit

    override fun push(mid: FloatArray, side: FloatArray, count: Int) {
        for (index in 0 until count) {
            pendingSum += mid[index]
            if (++pendingCount < merge) continue
            if (full) return
            if (size == samples.size) samples = samples.copyOf(minOf(limit, size * 2))
            samples[size++] = pendingSum / merge
            pendingSum = 0f
            pendingCount = 0
        }
    }

    override fun finish(): LocalClip = LocalClip(samples.copyOf(size), keptRate)

    private companion object {
        const val HIGHEST_RATE = 48_000
        const val FIRST_SECONDS = 15
    }
}
