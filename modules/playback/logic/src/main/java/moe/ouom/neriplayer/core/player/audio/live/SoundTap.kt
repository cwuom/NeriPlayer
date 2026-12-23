@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.audio.live

import androidx.media3.common.C
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** 现在有没有声音可以分析 */
enum class SoundState {
    /** 没有在播放 */
    Paused,

    /** 正在播放，但声音没有经过应用，例如交给芯片解码或直接输出 */
    Unsupported,
    Ready
}

/**
 * 播放线程写、分析线程读的最近两秒多的声音
 *
 * 没有人听时 [wanted] 为假，播放线程只多读一个 volatile，不分配也不拷贝。
 * 有人听时混成单声道写进环形缓冲，不加锁、不分配。写进来的声音要过一会儿才真正放出来，
 * 所以同时记下播放进度，读的时候取正在响的那一段
 */
class SoundTap(private val nanoTime: () -> Long = System::nanoTime) {
    private data class Format(val sampleRate: Int, val channels: Int, val encoding: Int) {
        val sampleBytes = bytesOf(encoding)
        val frameBytes = sampleBytes * channels

        /** 高采样率先降到 50 kHz 以下再存，听不见的频率不值得占内存 */
        val factor = (sampleRate + MAX_RATE - 1) / MAX_RATE
        val rate = sampleRate / factor
        val scale = 1f / (channels * factor)
        private val order = orderOf(encoding)

        fun readable(buffer: ByteBuffer): ByteBuffer =
            if (sampleBytes == 1 || buffer.order() == order) buffer else buffer.duplicate().order(order)
    }

    /** 从有人听到没有人听算一次。缓冲和它是第几次放在一起，换的时候不会只看到一半 */
    private class Ring(val session: Int) {
        val samples = FloatArray(CAPACITY)
    }

    @Volatile
    private var ring: Ring? = null
    private var listeners = 0
    private var opened = 0

    @Volatile
    private var onDemand: ((Boolean) -> Unit)? = null

    val wanted: Boolean get() = ring != null

    /** 第一个人开始听和最后一个人听完时各通知一次，用来决定要不要让声音经过应用 */
    fun setDemandListener(listener: ((Boolean) -> Unit)?) {
        onDemand = listener
    }

    fun open() {
        synchronized(this) {
            if (listeners++ > 0) return
            ring = Ring(++opened)
        }
        onDemand?.invoke(true)
    }

    fun close() {
        synchronized(this) { if (--listeners > 0) return else ring = null }
        onDemand?.invoke(false)
    }

    // ---------- 播放线程 ----------
    private var format: Format? = null
    private var playing = false
    private var held = 0f
    private var heldFrames = 0
    private val stateFlow = MutableStateFlow(SoundState.Paused)
    val state: StateFlow<SoundState> = stateFlow

    /** [encoding] 不是 PCM 时传 [C.ENCODING_INVALID] */
    fun configure(sampleRate: Int, channels: Int, encoding: Int) {
        val next = formatOf(sampleRate, channels, encoding)
        if (next != format) restart()
        format = next
        updateState()
    }

    fun setPlaying(value: Boolean) {
        playing = value
        positionAt = UNKNOWN
        updateState()
    }

    private fun updateState() {
        stateFlow.value = if (!playing) SoundState.Paused else if (format == null) SoundState.Unsupported else SoundState.Ready
    }

    /** 跳转以后缓冲里剩下的不会再放出来 */
    fun restart() {
        held = 0f
        heldFrames = 0
        positionAt = UNKNOWN
        endUs = UNKNOWN
        start = end
    }

    /** 只读不消费。同一块数据只能交进来一次，[timeUs] 是它第一个采样的时刻 */
    fun write(buffer: ByteBuffer, timeUs: Long) {
        val current = ring ?: return
        val pcm = format ?: return
        if (filled != current.session) {
            restart()
            filled = current.session
        }
        val target = current.samples
        val source = pcm.readable(buffer)
        val frames = buffer.remaining() / pcm.frameBytes
        var at = buffer.position()
        var cursor = end
        var sum = held
        var summed = heldFrames
        repeat(frames) {
            repeat(pcm.channels) {
                sum += source.sampleAt(at, pcm.encoding)
                at += pcm.sampleBytes
            }
            if (++summed == pcm.factor) {
                target[(cursor++ and MASK).toInt()] = sum * pcm.scale
                sum = 0f
                summed = 0
            }
        }
        held = sum
        heldFrames = summed
        // 奇数表示正在改，读的人看到前后两次一样的偶数才算数
        version++
        end = cursor
        endUs = timeUs + frames * MICROS / pcm.sampleRate
        rate = pcm.rate
        version++
    }

    /** 正在放出来的是哪一刻，和 [write] 的时刻同一条时间线 */
    fun onPosition(us: Long, speed: Float) {
        positionAt = UNKNOWN
        positionUs = us
        this.speed = speed
        positionAt = nanoTime()
    }

    // ---------- 分析线程 ----------
    /** 声音写进了第几次的缓冲，和 [ring] 的一样时里面才有东西 */
    @Volatile
    private var filled = 0

    @Volatile
    private var version = 0

    @Volatile
    private var endUs = UNKNOWN

    @Volatile
    private var positionUs = 0L

    @Volatile
    private var positionAt = UNKNOWN

    @Volatile
    private var speed = 1f

    /** 跳转后从这一帧重新开始，之前的已经作废 */
    @Volatile
    internal var start = 0L
        private set

    /** 一共写了多少帧 */
    @Volatile
    internal var end = 0L
        private set

    /** 存下来的声音每秒多少帧 */
    @Volatile
    internal var rate = 0
        private set

    /** 正在响的是第几帧，还不知道时是 -1 */
    internal fun audible(): Long {
        val before = version
        val lastUs = endUs
        val last = end
        val perSecond = rate
        if (!isWhole(before) || lastUs == UNKNOWN) return -1
        val position = position()
        if (position == UNKNOWN) return -1
        // 倍速很高时输出缓冲比这里存得久，只能取还留着的最早一段
        val oldest = maxOf(start, last - KEPT + LONGEST_WINDOW)
        return (last - (lastUs - position) * perSecond / MICROS).coerceIn(minOf(oldest, last), last)
    }

    /** 从 [before] 到现在没有写进新的声音，这中间读到的几个数才对得上 */
    private fun isWhole(before: Int): Boolean {
        val current = ring ?: return false
        return filled == current.session && before == version && before % 2 == 0
    }

    /** 正在放出来的时刻，还不知道时是 [UNKNOWN] */
    private fun position(): Long {
        val at = positionAt
        val us = positionUs + ((nanoTime() - at).coerceIn(0, MAX_AHEAD_NANOS) / 1_000 * speed).toLong()
        return if (at == UNKNOWN || at != positionAt) UNKNOWN else us
    }

    /** 从 [first] 开始拷出 [count] 帧。还没写到、已经作废或被盖掉的返回 false */
    fun read(first: Long, into: FloatArray, count: Int): Boolean {
        val current = ring ?: return false
        if (filled != current.session || first < start || first + count > end) return false
        val source = current.samples
        val at = (first and MASK).toInt()
        val head = minOf(count, CAPACITY - at)
        source.copyInto(into, 0, at, at + head)
        if (head < count) source.copyInto(into, head, 0, count - head)
        return first >= start && first >= end - KEPT
    }

    internal companion object {
        const val CAPACITY = 1 shl 17
        const val MASK = CAPACITY - 1L

        /** 播放线程一次写进来的一块不会超过这么多，正在写的那块占掉的位置不能算还留着 */
        const val LARGEST_WRITE = 1 shl 14
        const val KEPT = CAPACITY - LARGEST_WRITE
        const val LONGEST_WINDOW = 1 shl 12
        const val MAX_RATE = 50_000
        const val MICROS = 1_000_000L
        const val UNKNOWN = Long.MIN_VALUE

        /** 播放线程可能睡上一会儿才更新进度，超过这么久就不再往前推 */
        const val MAX_AHEAD_NANOS = 2_000_000_000L
        private val CHANNELS = 1..16
        private val RATES = 4_000..768_000

        private fun formatOf(sampleRate: Int, channels: Int, encoding: Int): Format? {
            if (bytesOf(encoding) == 0 || channels !in CHANNELS || sampleRate !in RATES) return null
            return Format(sampleRate, channels, encoding)
        }

        /** 一个采样几个字节，不认识的是 0 */
        private fun bytesOf(encoding: Int): Int = when (encoding) {
            C.ENCODING_PCM_8BIT -> 1
            C.ENCODING_PCM_16BIT, C.ENCODING_PCM_16BIT_BIG_ENDIAN -> 2
            C.ENCODING_PCM_24BIT, C.ENCODING_PCM_24BIT_BIG_ENDIAN -> 3
            C.ENCODING_PCM_32BIT, C.ENCODING_PCM_32BIT_BIG_ENDIAN, C.ENCODING_PCM_FLOAT -> 4
            else -> 0
        }

        private fun orderOf(encoding: Int): ByteOrder = when (encoding) {
            C.ENCODING_PCM_16BIT_BIG_ENDIAN, C.ENCODING_PCM_24BIT_BIG_ENDIAN, C.ENCODING_PCM_32BIT_BIG_ENDIAN -> ByteOrder.BIG_ENDIAN
            else -> ByteOrder.LITTLE_ENDIAN
        }

        private fun ByteBuffer.sampleAt(at: Int, encoding: Int): Float = when (encoding) {
            C.ENCODING_PCM_16BIT, C.ENCODING_PCM_16BIT_BIG_ENDIAN -> getShort(at) / 32_768f
            C.ENCODING_PCM_FLOAT -> getFloat(at).let { if (it.isFinite()) it.coerceIn(-1f, 1f) else 0f }
            C.ENCODING_PCM_24BIT -> int24(get(at + 2), get(at + 1), get(at))
            C.ENCODING_PCM_24BIT_BIG_ENDIAN -> int24(get(at), get(at + 1), get(at + 2))
            C.ENCODING_PCM_8BIT -> ((get(at).toInt() and 0xFF) - 128) / 128f
            else -> getInt(at) / 2_147_483_648f
        }

        private fun int24(high: Byte, middle: Byte, low: Byte): Float =
            (high.toInt() shl 16 or (middle.toInt() and 0xFF shl 8) or (low.toInt() and 0xFF)) / 8_388_608f
    }
}
