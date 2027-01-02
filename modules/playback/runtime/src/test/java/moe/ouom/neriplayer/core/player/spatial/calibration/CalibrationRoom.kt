package moe.ouom.neriplayer.core.player.spatial.calibration

import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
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
 * @param late 第几次放，晚多少帧才到耳机；试音是第 0 次
 * @param sleeps 试完音以后，每次一开始放的这么多帧都不出声
 * @param hand 找麦克风时，录了这么多秒的时候耳机离麦克风几厘米；每放一次从头数
 * @param held 找麦克风时，第这么多秒贴上来的左右耳机各有多响
 * @param reach 离麦克风这么多厘米时，录到的是贴准时的几倍
 */
internal class CalibrationRoom(
    private val plain: List<Double> = listOf(0.5, 0.01),
    private val spread: List<Double> = listOf(0.5, 0.15, 0.4, 0.0, 0.25, 0.1),
    private val noise: Double = 2e-4,
    private val slow: Double = 0.002,
    private val late: (Int) -> Int = { 11_040 },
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
    private val noiseLater: Double = noise,
    private val sleeps: Int = 0,
    private val hand: (Double) -> Double = ::onceAround,
    private val held: (Double) -> List<Double> = { plain },
    private val reach: (Double) -> Double = ::reachAt
) : CalibrationDeck {
    private val random = Random(1)
    private var played = 0
    private var volume = 0f

    /** 每次放的时候音量开到几成、放了哪几段 */
    val asked = mutableListOf<Pair<Float, List<CalibrationStep>>>()

    /** 试音时音量开到几成 */
    val tried = mutableListOf<Float>()

    /** 找麦克风时音量开到几成，和最后一次找了几秒 */
    val searched = mutableListOf<Float>()
    var searchedFor = 0.0
        private set

    override suspend fun hold(block: suspend () -> Unit) = block()

    override fun turnUp(volume: Float) {
        this.volume = volume
        searched += volume
    }

    override suspend fun play(sound: LiveSound, volume: Float, into: LiveRecording) {
        this.volume = volume
        val score = sound as? CalibrationScore
        val air = Air(sound, if (score == null) asked.size else asked.size + 1)
        if (score != null) asked += volume to score.steps else if (sound is FindingScore) searched += volume else tried += volume
        surround(into.samples, if (score == null) noise else noiseLater)
        into.start = LiveSound.LEAD * 2
        var at = 0
        // 一小块一小块地录到，和真的一样。听的那边和这边在同一个线程里，让一让它就听到这一块为止
        while (at < into.until) {
            val until = minOf(at + CHUNK, into.until)
            air.write(until)
            for (i in at until until) {
                val seconds = i.toDouble() / CalibrationSweep.RATE
                val near = if (sound is FindingScore) reach(hand(seconds)).also { searchedFor = seconds } else 1.0
                into.samples[i] += (gain(this.volume) * near * air.heardAt(i - into.start)).toFloat()
            }
            score?.steps?.indices?.filter { played + it in knocks }?.forEach { index ->
                val knock = into.begins + index * CalibrationSweep.SLOT + CalibrationSweep.LENGTH * 3 / 5
                if (into.begins >= 0 && knock in at until until) knock(into.samples, knock)
            }
            at = until
            into.recorded.value = at
            repeat(3) { yield() }
        }
        played += score?.steps?.size ?: 0
    }

    /** 耳机放出来、左耳机那边听到的。放音那边比耳机早写一小段 */
    private inner class Air(private val sound: LiveSound, private val turn: Int) {
        private val score = sound as? CalibrationScore
        private val heard = ArrayList<FloatArray>()
        private val asleep = if (score != null) sleeps else if (searched.isEmpty()) wakesAfter else 0
        private val merged = score == null && tried.size < oneChannel

        /** 录到第 [recorded] 帧时，该写到哪里 */
        fun write(recorded: Int) {
            while (heard.size * CHUNK < recorded + AHEAD) {
                val from = heard.size * CHUNK - LiveSound.LEAD
                val block = sound.next(CHUNK)
                heard += FloatArray(CHUNK) { i -> if (from + i < asleep) 0f else (0 until sound.width).sumOf { channel -> block[i * sound.width + channel] / 32_767.0 * levelAt(from + i, channel) }.toFloat() }
            }
        }

        private fun levelAt(frame: Int, channel: Int): Double {
            if (sound is FindingScore) return if (stopsAfter == 0) 0.0 else held(frame.toDouble() / CalibrationSweep.RATE)[channel]
            if (score == null) return if (stopsAfter == 0) 0.0 else plain[if (merged) 0 else channel]
            val gain = (if (sound.spatial) spread else plainLater)[channel]
            if (score.first < 0 || frame < score.first) return if (played < stopsAfter) gain else 0.0
            val index = ((frame - score.first) / CalibrationSweep.SLOT).coerceAtMost(score.steps.lastIndex)
            val number = played + index
            return if (number in swallows || number >= stopsAfter) 0.0
            else gain * (if (score.steps[index].ordinal >= shiftsAt) shift else 1.0) * (if (number >= movesAfter) 0.6 else 1.0)
        }

        private fun sampleAt(frame: Int): Float {
            val at = frame + LiveSound.LEAD
            return if (at < 0) 0f else heard[at / CHUNK][at % CHUNK]
        }

        fun heardAt(frame: Int): Double {
            val at = (frame - late(turn)) / (1 + slow)
            val before = floor(at).toInt()
            fun colouredAt(k: Int) = sampleAt(k) + if (sound.spatial) echo * sampleAt(k - ECHO_AFTER) else 0f
            return colouredAt(before) + (at - before) * (colouredAt(before + 1) - colouredAt(before))
        }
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

    companion object {
        /** 从十二厘米外滑过来，经过麦克风滑走，再绕回来停住 */
        fun onceAround(seconds: Double): Double = if (seconds < 5) abs(3.5 - seconds) * 8 else maxOf(0.0, 6.5 - seconds) * 8

        /** 离得远一倍就小一半，再远也还有房间里的回声 */
        fun reachAt(centimetres: Double): Double = 0.4 / (0.4 + centimetres) + 0.01

        private const val ECHO_AFTER = 3

        /** 正好抵消 [echo] */
        fun without(echo: Float) = CalibrationTone { sweep, _ ->
            FloatArray(sweep.size).also { out -> for (i in out.indices) out[i] = sweep[i] - echo * out.getOrElse(i - ECHO_AFTER) { 0f } }
        }

        private const val CHUNK = 12_000
        private const val AHEAD = CHUNK
        private const val WORD = CalibrationSweep.RATE / 5
        private const val KNOCK = CalibrationSweep.RATE / 20
    }
}
