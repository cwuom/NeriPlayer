package moe.ouom.neriplayer.core.player.spatial.calibration

import kotlin.math.roundToInt
import kotlinx.coroutines.CompletableDeferred

/** 一小块一小块现写的声音，先空半秒；写完以后一直是安静。[spatial] 时是六个声道，经过空间音频 */
internal abstract class LiveSound(val spatial: Boolean) {
    val width = if (spatial) SURROUND else STEREO
    private var sent = -LEAD

    /** 接下来的 [frames] 帧，各声道交错着放 */
    fun next(frames: Int): ShortArray = ShortArray(frames * width).also {
        write(it, sent, sent + frames)
        sent += frames
    }

    /** [out] 里是第 [from] 到 [until] 帧 */
    protected abstract fun write(out: ShortArray, from: Int, until: Int)

    /** [sound] 从第 [place] 帧开始，落在这一块里的那一截 */
    protected fun ShortArray.put(sound: FloatArray, place: Int, from: Int, until: Int, vararg channels: Int) {
        for (frame in maxOf(place, from) until minOf(place + sound.size, until)) {
            val sample = (sound[frame - place] * Short.MAX_VALUE).roundToInt().toShort()
            for (channel in channels) this[(frame - from) * width + channel] = sample
        }
    }

    companion object {
        private const val STEREO = 2
        private const val SURROUND = 6

        /** 先空半秒，录音那边也先录半秒 */
        const val LEAD = CalibrationSweep.RATE / 2
    }
}

/**
 * 正式放之前的探路音：一声一声短促地放，每两声隔多久都不一样
 *
 * 蓝牙耳机从零点三秒晚到一秒多的都有，同一副也每次不同，只听一声会认成前一声或后一声。听到接连两声，看隔了多久就知道是哪两声
 */
internal object CalibrationPings {
    private const val FIRST_GAP = CalibrationSweep.RATE / 2
    private const val MORE_EACH = CalibrationSweep.RATE / 32

    /** 最长的间隔也不到最短的两倍，中间漏听一声不会认错。有的耳机要过八秒才出声，一共放十秒多 */
    const val COUNT = 16

    /** 第 [index] 声从第几帧开始放 */
    fun placeOf(index: Int): Int = index * FIRST_GAP + index * (index - 1) / 2 * MORE_EACH

    /** 隔了 [gap] 帧的是第几声和它的下一声；对不上任何两声时是空 */
    fun indexOf(gap: Int): Int? {
        val index = ((gap - FIRST_GAP).toDouble() / MORE_EACH).roundToInt()
        return index.takeIf { it in 0 until COUNT - 1 && placeOf(it + 1) - placeOf(it) - gap in -OFF..OFF }
    }

    /** 蓝牙忽快忽慢，半秒里差不出这么多 */
    private const val OFF = CalibrationSweep.RATE / 100
}

/** 先放探路音，等听的那边认出耳机晚多少，再接着依次放 [steps]；[sweep] 是每一段放的声音 */
internal class CalibrationScore(val steps: List<CalibrationStep>, private val sweep: FloatArray, private val ping: FloatArray) :
    LiveSound(steps.first().spatial) {
    private var pings = (0 until CalibrationPings.COUNT).map(CalibrationPings::placeOf)

    @Volatile
    private var found = false

    /** 第一段从第几帧开始放，[goOn] 以后很快就有 */
    val begins = CompletableDeferred<Int>()

    /** 同 [begins]，还没定是负数 */
    @Volatile
    var first = NOT_YET
        private set

    /** 认出来了，不用再探路 */
    fun goOn() {
        found = true
    }

    override fun write(out: ShortArray, from: Int, until: Int) {
        if (found && first == NOT_YET) begin(from)
        for (place in pings) out.put(ping, place, from, until, 0)
        if (first != NOT_YET) writeSteps(out, from, until)
    }

    /** 响到一半的那一声放完，后面的不再放，接着就是正式的 */
    private fun begin(from: Int) {
        pings = pings.filter { it < from }
        first = maxOf(from, pings.maxOfOrNull { it + ping.size } ?: 0) + PAUSE
        begins.complete(first)
    }

    private fun writeSteps(out: ShortArray, from: Int, until: Int) =
        steps.forEachIndexed { index, step -> out.put(sweep, first + index * CalibrationSweep.SLOT, from, until, *step.channels) }

    private companion object {
        const val NOT_YET = -1

        /** 探路音的尾巴散掉再开始 */
        const val PAUSE = CalibrationSweep.RATE * 3 / 10
    }
}

/** 试音：一轮一轮地放，[left] 只给左耳机，隔半轮 [right] 只给右耳机 */
internal class TryOutScore(private val left: FloatArray, private val right: FloatArray) : LiveSound(spatial = false) {
    override fun write(out: ShortArray, from: Int, until: Int) {
        for (round in maxOf(0, from / TryOutSound.SLOT - 1)..maxOf(0, until / TryOutSound.SLOT)) {
            val place = round * TryOutSound.SLOT
            out.put(left, place, from, until, 0)
            out.put(right, place + TryOutSound.SLOT / 2, from, until, 1)
        }
    }
}
