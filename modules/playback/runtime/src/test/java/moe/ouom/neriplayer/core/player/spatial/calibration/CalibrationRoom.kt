package moe.ouom.neriplayer.core.player.spatial.calibration

import java.util.Random
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlinx.coroutines.yield

/**
 * 假装一副耳机、一台手机和一个麦克风：蓝牙晚到，放出来比录音慢一点，所以一段比一段晚；每个声道到左耳机各有多响由 [spread] 决定
 *
 * @param stopsAfter 放完这么多段以后耳机就没有声音了
 * @param shiftsAt 从这一段起耳机动了，响度变成几倍
 * @param movesAfter 放完这么多段以后耳机动了
 * @param gain 媒体音量开到几成时，耳机放出来是最响的几倍
 * @param knocks 放到这几段时有人敲了一下桌子，补录的也接着数
 * @param talking 旁边一直有人说话，有多响
 * @param whine 一直有 3 kHz 的啸叫，有多响
 * @param echo 空间音频给声音加了一个紧跟着的回声，有几成响；音色因此起伏
 * @param wakesAfter 一开始放的这么多帧不出声，只有头一次
 * @param swallows 正式量的时候，这几段没放出来
 * @param oneChannel 左右合成一路，直到试音放过这么多次
 * @param plainLater 试完音以后，左右耳机各有多响
 * @param noiseLater 试完音以后，周围有多吵
 */
internal class CalibrationRoom(
    private val plain: List<Double> = listOf(0.5, 0.01),
    private val spread: List<Double> = listOf(0.5, 0.15, 0.4, 0.0, 0.25, 0.1),
    private val noise: Double = 2e-4,
    private val slow: Double = 0.002,
    private val delay: Int = 11_040,
    private val stopsAfter: Int = Int.MAX_VALUE,
    private val shiftsAt: Int = Int.MAX_VALUE,
    private val shift: Double = 1.0,
    private val movesAfter: Int = Int.MAX_VALUE,
    private val gain: (Float) -> Double = { 1.0 },
    private val knocks: Set<Int> = emptySet(),
    private val talking: Double = 0.0,
    private val whine: Double = 0.0,
    private val echo: Float = 0f,
    private val wakesAfter: Int = 0,
    private val swallows: Set<Int> = emptySet(),
    private val oneChannel: Int = 0,
    private val plainLater: List<Double> = plain,
    private val noiseLater: Double = noise
) : CalibrationDeck {
    private val random = Random(1)
    private var played = 0

    /** 每次放的时候音量开到几成、放了哪几段 */
    val asked = mutableListOf<Pair<Float, List<CalibrationStep>>>()

    /** 试音时音量开到几成 */
    val tried = mutableListOf<Float>()

    override suspend fun hold(block: suspend () -> Unit) = block()

    override suspend fun tryOut(left: FloatArray, right: FloatArray, volume: Float, into: LiveRecording) {
        surround(into.samples, noise)
        val start = CalibrationSweep.RATE
        val merged = tried.size < oneChannel
        val asleep = if (tried.isEmpty()) start + wakesAfter else 0
        val (near, far) = plain.map { it * gain(volume) * if (stopsAfter == 0) 0.0 else 1.0 }
        tried += volume
        for (at in start until into.samples.size - TryOutSound.SLOT * 2 step TryOutSound.SLOT) {
            val begin = (at + delay).toDouble()
            add(into.samples, left, begin, near, asleep)
            add(into.samples, right, begin + TryOutSound.SLOT / 2, if (merged) near else far, asleep)
        }
        record(into, start)
    }

    override suspend fun play(steps: List<CalibrationStep>, sweep: FloatArray, volume: Float, into: LiveRecording) {
        asked += volume to steps
        surround(into.samples, noiseLater)
        val start = CalibrationSweep.RATE
        val coloured = FloatArray(sweep.size) { sweep[it] + echo * sweep.getOrElse(it - ECHO_AFTER) { 0f } }
        steps.forEachIndexed { index, step ->
            val begin = start + delay + index * CalibrationSweep.SLOT * (1 + slow)
            if (played in knocks) knock(into.samples, begin.toInt() + CalibrationSweep.LENGTH * 3 / 5)
            if (played !in swallows && played < stopsAfter) add(into.samples, if (step.spatial) coloured else sweep, begin, levelOf(step) * gain(volume))
            played++
        }
        record(into, start)
    }

    private suspend fun record(into: LiveRecording, start: Int) {
        into.start = start
        // 一小块一小块地录到，和真的一样
        for (count in 0..into.samples.size step CHUNK) into.recorded.value = count
        into.recorded.value = into.samples.size
        // 真的放音要等，不会一口气放完
        yield()
    }

    /** 说话一个字一个字的，忽大忽小 */
    private fun surround(samples: FloatArray, steady: Double) {
        var loud = 0.0
        for (i in samples.indices) {
            if (i % WORD == 0) loud = talking * 10.0.pow(random.nextGaussian())
            samples[i] = ((steady + loud) * random.nextGaussian() + whine * sin(2 * PI * 3_000 * i / CalibrationSweep.RATE)).toFloat()
        }
    }

    private fun knock(samples: FloatArray, at: Int) {
        for (i in 0 until KNOCK) samples[at + i] += (0.1 * random.nextGaussian() * exp(-i * 5.0 / KNOCK)).toFloat()
    }

    private fun levelOf(step: CalibrationStep): Double {
        val gains = if (step.spatial) spread else plainLater
        return step.channels.sumOf { gains[it] } * (if (step.ordinal >= shiftsAt) shift else 1.0) * if (played > movesAfter) 0.6 else 1.0
    }

    /** [from] 之前的还没醒，放不出来 */
    private fun add(to: FloatArray, sweep: FloatArray, begin: Double, level: Double, from: Int = 0) {
        for (i in maxOf(from, ceil(begin).toInt()) until to.size) {
            val at = (i - begin) / (1 + slow)
            val k = at.toInt()
            if (k + 1 >= sweep.size) return
            to[i] += (level * (sweep[k] + (at - k) * (sweep[k + 1] - sweep[k]))).toFloat()
        }
    }

    companion object {
        private const val ECHO_AFTER = 3

        /** 正好抵消 [echo] */
        fun without(echo: Float) = CalibrationTone { sweep, _ ->
            FloatArray(sweep.size).also { out -> for (i in out.indices) out[i] = sweep[i] - echo * out.getOrElse(i - ECHO_AFTER) { 0f } }
        }

        private const val CHUNK = 12_000
        private const val WORD = CalibrationSweep.RATE / 5
        private const val KNOCK = CalibrationSweep.RATE / 20
    }
}
