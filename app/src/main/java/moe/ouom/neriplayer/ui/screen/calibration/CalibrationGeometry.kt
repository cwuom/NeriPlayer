package moe.ouom.neriplayer.ui.screen.calibration

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.util.lerp
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sin
import moe.ouom.neriplayer.core.player.spatial.calibration.MicrophonePlace
import moe.ouom.neriplayer.core.player.spatial.calibration.PhoneEdge

/**
 * 校准页中间那一块的位置关系，都按画布大小算
 *
 * 平时是手机的半截，麦克风孔在边上；[open] 到 1 时手机的外框长成一张曲线卡片，同一个框从头用到尾
 *
 * 手机、耳机都先按麦克风朝下来摆，画的时候整个绕中心转 [turn] 度，再挪 [shift]；曲线和字不跟着转，只有 [plot] 是最后看到的位置
 */
internal class CalibrationGeometry(size: Size, open: Float, place: MicrophonePlace = MicrophonePlace()) {
    val turn = place.edge.turn
    private val sideways = place.edge.isSide
    private val centre = Offset(size.width / 2, size.height / 2)

    /** 横着时画面没那么宽，手机往里让一点，耳机才放得下 */
    val shift = Offset(if (!sideways) 0f else size.width * lerp(0.1f, 0f, open) * if (turn > 0) 1 else -1, 0f)

    private val closed = Rect(size.width * 0.2f, -size.height * 0.34f, size.width * 0.8f, size.height * 0.56f)
    private val card = Size(size.width, size.height * 0.72f).let { if (sideways) Size(it.height, it.width) else it }.let { Rect(centre - Offset(it.width, it.height) / 2f, it) }

    val phone = Rect(
        lerp(closed.left, card.left, open), lerp(closed.top, card.top, open), lerp(closed.right, card.right, open), lerp(closed.bottom, card.bottom, open)
    )
    val corner = lerp(size.width * 0.1f, size.width * 0.07f, open)

    /** 曲线画在屏幕里面；手机的另外半截在画布外面，只用看得见的那一块。靠麦克风的那头留得多一些 */
    val plot = onScreen(phone).intersect(Rect(Offset.Zero, size)).let { seen ->
        fun inset(edge: PhoneEdge, usual: Float) = place.edge.inset(edge, usual, open)
        Rect(
            seen.left + size.width * inset(PhoneEdge.LEFT, 0.05f), seen.top + size.height * inset(PhoneEdge.TOP, 0.07f),
            seen.right - size.width * inset(PhoneEdge.RIGHT, 0.05f), seen.bottom - size.height * inset(PhoneEdge.BOTTOM, lerp(0.07f, 0.1f, open))
        )
    }

    /** 麦克风孔，也是声音传进来的地方。[MicrophonePlace.along] 是看到的方向，转过去以后有两条边是反的 */
    private val aside = (place.along.coerceIn(0f, 1f) - 0.5f) * size.width * 0.3f * place.edge.along
    val microphone = Offset(closed.center.x + aside, closed.bottom)
    val bud = size.width * 0.36f

    /** 耳机贴上去之前飘在哪里 */
    val leftAway = Offset(size.width * 0.21f, size.height * 0.67f)
    val rightAway = Offset(size.width * 0.79f, size.height * 0.69f)

    /** 找麦克风时的圆环，在看得见的那块屏幕正中 */
    val ring = Offset(closed.center.x, closed.bottom - if (sideways) size.width * 0.19f else size.height * 0.29f)
    val ringRadius = size.width * 0.13f

    private val round = size.width * 0.1f
    private val bend = round * PI.toFloat() / 2
    private val side = if (sideways) size.width * 0.22f else closed.bottom - round - size.height * 0.17f

    /** 贴着手机边缘滑到了哪里：麦克风是 0，往右往左各到 1 和 -1；另一个数是出声口要转多少度才正对着手机 */
    fun edgeAt(place: Float): Pair<Offset, Float> {
        val way = if (place < 0) -1f else 1f
        val flat = closed.width / 2 - round - way * aside
        val gone = abs(place).coerceAtMost(1f) * (flat + bend + side)
        val (across, angle) = when {
            gone <= flat -> Offset(gone, 0f) to 0f
            gone <= flat + bend -> ((gone - flat) / round).let { turned -> Offset(flat + round * sin(turned), round * (1 - cos(turned))) to Math.toDegrees(turned.toDouble()).toFloat() }
            else -> Offset(flat + round, round + gone - flat - bend) to 90f
        }
        return Offset(microphone.x + way * across.x, microphone.y - across.y) to -way * angle
    }

    /** 摆好的 [point] 最后画在哪里 */
    fun onScreen(point: Offset): Offset {
        val from = point - centre
        return centre + shift + when (turn) {
            90f -> Offset(-from.y, from.x)
            180f -> -from
            -90f -> Offset(from.y, -from.x)
            else -> from
        }
    }

    private fun onScreen(rect: Rect): Rect {
        val a = onScreen(rect.topLeft)
        val b = onScreen(rect.bottomRight)
        return Rect(minOf(a.x, b.x), minOf(a.y, b.y), maxOf(a.x, b.x), maxOf(a.y, b.y))
    }
}

/** 麦克风朝下的画面要转多少度，麦克风才在这条边上 */
private val PhoneEdge.turn: Float
    get() = when (this) {
        PhoneEdge.BOTTOM -> 0f
        PhoneEdge.LEFT -> 90f
        PhoneEdge.TOP -> 180f
        PhoneEdge.RIGHT -> -90f
    }

private val PhoneEdge.isSide: Boolean get() = this == PhoneEdge.LEFT || this == PhoneEdge.RIGHT

/** 转过去以后，从左到右、从上到下还是不是原来的方向 */
private val PhoneEdge.along: Int get() = if (this == PhoneEdge.BOTTOM || this == PhoneEdge.LEFT) 1 else -1

/** 曲线离 [edge] 这条边多远；麦克风就在这条边上时，没展开前要让开它 */
private fun PhoneEdge.inset(edge: PhoneEdge, usual: Float, open: Float): Float = if (this == edge) lerp(0.12f, usual, open) else usual

/**
 * 一只左耳机，出声口在原点、朝上，长按 1 算
 *
 * 头和柄是一整块：柄的外侧从头的边上顺着下来，只有里侧收一个圆角，看着才像耳机，不像勺子
 */
internal object EarbudShape {
    val middle = Offset(0f, 0.37f)
    const val STEM_TILT = 58f

    val tip = Path().apply {
        moveTo(-0.14f, 0.075f)
        quadraticTo(-0.14f, 0f, -0.06f, 0f)
        lineTo(0.06f, 0f)
        quadraticTo(0.14f, 0f, 0.14f, 0.075f)
        quadraticTo(0.14f, 0.12f, 0.095f, 0.12f)
        lineTo(-0.095f, 0.12f)
        quadraticTo(-0.14f, 0.12f, -0.14f, 0.075f)
        close()
    }
    val neck = Path().apply {
        moveTo(-0.085f, 0.06f)
        lineTo(0.085f, 0.06f)
        lineTo(0.13f, 0.26f)
        lineTo(-0.13f, 0.26f)
        close()
    }

    /** 以头的中心为原点，柄朝下 */
    val body = Path().apply {
        addOval(Rect(Offset.Zero, HEAD))
    }
    val stem = Path().apply {
        moveTo(HEAD, 0f)
        lineTo(HEAD, LONG - STEM)
        arcTo(Rect(Offset(HEAD - STEM, LONG - STEM), STEM), 0f, 180f, forceMoveTo = false)
        lineTo(HEAD - 2 * STEM, 0.4f)
        quadraticTo(HEAD - 2 * STEM, 0.235f, -0.14f, 0.188f)
        lineTo(0f, 0f)
        close()
    }

    /** 柄上按压的那一小条 */
    val slit = Path().apply { addRoundRect(RoundRect(HEAD - STEM - 0.016f, LONG - 0.27f, HEAD - STEM + 0.016f, LONG - 0.13f, 0.016f, 0.016f)) }

    private const val HEAD = 0.235f
    private const val STEM = 0.1f
    private const val LONG = 0.74f
}

/** 画出来的声波：和真正放的一样从低到高，所以越往后圈越密 */
internal object CalibrationWaves {
    /** 画面上每秒几圈，从头到尾 */
    private const val SLOWEST = 2.4
    private const val FASTEST = 15.0

    /** 一段里有几成时间在出声，后面是空的 */
    const val SOUNDING = 0.8

    private val rise = ln(FASTEST / SLOWEST)

    /** 这一段放到 [seconds] 秒时，已经出去的每一圈各走了多久；[length] 是这一段出声多久 */
    fun ages(seconds: Double, length: Double, longest: Double): List<Double> {
        val ages = ArrayList<Double>()
        var ring = 0
        while (true) {
            val born = length / rise * ln(1 + ring * rise / (SLOWEST * length))
            if (born > minOf(seconds, length)) return ages
            if (seconds - born <= longest) ages += seconds - born
            ring++
        }
    }
}

/** 相邻两点之间用圆滑的线连起来，每一点的走向看它前后两点，下坡时才不会一级一级像楼梯 */
internal fun curvePath(into: Path, plot: Rect, points: Int, until: Float, level: (point: Int) -> Float): Offset {
    into.reset()
    val step = plot.width / (points - 1)
    fun at(point: Int) = Offset(plot.left + step * point, plot.center.y - level(point) * plot.height / 2)
    fun towards(point: Int): Offset {
        val before = (point - 1).coerceAtLeast(0)
        val after = (point + 1).coerceAtMost(points - 1)
        return Offset(step, (at(after).y - at(before).y) / (after - before)) / 3f
    }
    var end = at(0)
    into.moveTo(end.x, end.y)
    val reach = until.coerceIn(0f, 1f) * (points - 1)
    for (point in 0 until points - 1) {
        if (point >= reach) break
        val from = at(point)
        val to = at(point + 1)
        end = curveUntil(into, from, from + towards(point), to - towards(point + 1), to, (reach - point).coerceAtMost(1f))
    }
    return end
}

/** 一段曲线只画前面 [part] 这么多 */
private fun curveUntil(into: Path, from: Offset, first: Offset, second: Offset, to: Offset, part: Float): Offset {
    val a = lerp(from, first, part)
    val middle = lerp(first, second, part)
    val b = lerp(a, middle, part)
    val end = lerp(b, lerp(middle, lerp(second, to, part), part), part)
    into.cubicTo(a.x, a.y, b.x, b.y, end.x, end.y)
    return end
}
