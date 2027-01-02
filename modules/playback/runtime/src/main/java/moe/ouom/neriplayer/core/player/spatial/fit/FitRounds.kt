package moe.ouom.neriplayer.core.player.spatial.fit

import java.util.Random
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt
import moe.ouom.neriplayer.data.model.playback.spatial.SPATIAL_HEAD_APART

/** 拖一次：把声音从两耳中间拖到一只耳朵旁边，再说它在哪边 */
data class FitRound(val number: Int, val all: Int, val onLeft: Boolean, val smallest: Double, val largest: Double) {
    /** 滑块拖到 [at]（0 到 1）时，当作头有多大来放；1 是普通大小 */
    fun sizeAt(at: Float): Double = smallest + (largest - smallest) * at.coerceIn(0f, 1f)
}

/** 一共调成了什么 */
sealed interface FitResult {
    /** 头是普通大小的几倍，直接存进设置 */
    data class Fitted(val head: Float) : FitResult

    /** 几次差得太多，说不准 */
    data object Unsteady : FitResult

    /** 左边的听成右边，右边的听成左边 */
    data object Reversed : FitResult
}

/**
 * 左右各拖两次，次序打乱。滑块两头每次都不一样，手停在老地方没有用，只能靠听
 *
 * 听错了边的那次不算，换个时候再来一次；两次都反了，就是左右接反了
 */
class FitRounds(private val random: Random = Random()) {
    private val sides = MutableList(ROUNDS) { it % 2 == 0 }.apply { shuffle(random) }
    private val sizes = mutableListOf<Double>()
    private var mistaken = 0

    var now: FitRound? = next()
        private set
    var result: FitResult? = null
        private set

    private fun next(): FitRound? = sides.getOrNull(sizes.size)?.let { onLeft ->
        FitRound(sizes.size + 1, ROUNDS, onLeft, smallest = LEAST * random.nextDouble(), largest = MOST + MOST_EXTRA * random.nextDouble())
    }

    /** 拖到 [at] 时觉得正好，并且听着在左边（[left]）或者右边 */
    fun answer(at: Float, left: Boolean) {
        val round = now ?: return
        if (left == round.onLeft) sizes += round.sizeAt(at) else mistaken++
        now = if (mistaken < MOST_MISTAKEN) next() else null
        if (now == null) result = if (mistaken < MOST_MISTAKEN) fitted(sizes) else FitResult.Reversed
    }

    companion object {
        const val ROUNDS = 4
        private const val MOST_MISTAKEN = 2

        /** 几次的标准差超过这么多，平均下来也没有意义 */
        private const val UNSTEADY = 0.3

        /** 滑块两头最多错开这么多，中间才总有合适的位置 */
        private const val LEAST = 0.25
        private const val MOST = 1.5
        private const val MOST_EXTRA = 0.4

        /**
         * 各次的平均，再按稳不稳往普通大小收：人和人的头差不出多少，几次差得越多，越可能只是没听准
         */
        internal fun fitted(sizes: List<Double>): FitResult {
            val mean = sizes.average()
            val spread = sizes.sumOf { (it - mean).pow(2) } / (sizes.size - 1)
            if (sqrt(spread) > UNSTEADY) return FitResult.Unsteady
            val likely = SPATIAL_HEAD_APART.toDouble().pow(2)
            val trust = likely / (likely + spread / sizes.size)
            val head = 1 + trust * (mean - 1)
            val most = SPATIAL_HEAD_APART.toDouble()
            return FitResult.Fitted((head.coerceIn(1 - most, 1 + most) * 100).roundToInt() / 100f)
        }
    }
}
