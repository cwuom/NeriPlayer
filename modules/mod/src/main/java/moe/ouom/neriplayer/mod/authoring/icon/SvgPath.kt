package moe.ouom.neriplayer.mod.authoring.icon

import java.math.BigDecimal
import java.math.RoundingMode

/**
 * 缩放、平移一段 SVG 路径
 *
 * 只做这一件事：各家图标的画布大小不同，要换算到 24×24。相对坐标只乘比例，绝对坐标还要加上偏移
 */
internal class SvgPath private constructor(private val commands: List<Command>) {
    private class Command(val letter: Char, val numbers: DoubleArray)

    fun moved(scale: Double, dx: Double, dy: Double): String = buildString {
        commands.forEachIndexed { index, command ->
            // 开头的 m 没有起点可以相对，按绝对坐标算
            val relative = command.letter.isLowerCase() && index > 0
            append(if (index == 0) 'M' else command.letter)
            val axes = AXES.getValue(command.letter.uppercaseChar())
            command.numbers.forEachIndexed { position, number ->
                if (position > 0) append(' ')
                append(format(move(axes[position], number, scale, if (relative) 0.0 else dx, if (relative) 0.0 else dy)))
            }
        }
    }

    private fun move(axis: Char, number: Double, scale: Double, dx: Double, dy: Double): Double = when (axis) {
        'x' -> number * scale + dx
        'y' -> number * scale + dy
        'r' -> number * scale
        else -> number
    }

    companion object {
        /** 每个指令一组参数的含义：坐标、半径，或者照抄的角度和标志 */
        private val AXES = mapOf(
            'M' to "xy", 'L' to "xy", 'H' to "x", 'V' to "y", 'C' to "xyxyxy", 'S' to "xyxy", 'Q' to "xyxy", 'T' to "xy", 'A' to "rr=??xy", 'Z' to ""
        )
        private val NUMBER = Regex("""[+-]?(?:\d+\.?\d*|\.\d+)(?:[eE][+-]?\d+)?""")

        /** 写错的路径返回 null */
        fun parse(text: String): SvgPath? {
            val commands = Reader(text).read()?.takeIf { it.firstOrNull()?.letter?.uppercaseChar() == 'M' } ?: return null
            return SvgPath(commands)
        }

        /** 大得离谱的数字算出来是无穷大，画不了 */
        fun format(number: Double): String {
            if (!number.isFinite()) throw SvgException(SvgProblem.NotAnIcon)
            val text = BigDecimal(number).setScale(2, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
            return if (text == "-0") "0" else text
        }
    }

    private class Reader(private val text: String) {
        private var at = 0

        fun read(): List<Command>? {
            val commands = ArrayList<Command>()
            var letter = ' '
            while (skip()) {
                if (text[at].uppercaseChar() in AXES) letter = text[at++]
                else if (letter == ' ' || letter.uppercaseChar() == 'Z') return null
                commands += Command(letter, numbers(AXES.getValue(letter.uppercaseChar())) ?: return null)
                // M 后面多出来的坐标是直线
                if (letter == 'M') letter = 'L' else if (letter == 'm') letter = 'l'
            }
            return commands
        }

        private fun numbers(axes: String): DoubleArray? {
            val numbers = DoubleArray(axes.length)
            for (index in axes.indices) {
                if (!skip()) return null
                numbers[index] = (if (axes[index] == '?') flag() else number()) ?: return null
            }
            return numbers
        }

        /** 圆弧的两个标志可以和后面的数字连着写，例如 `a1 1 0 011 1` */
        private fun flag(): Double? = when (text[at]) {
            '0' -> 0.0
            '1' -> 1.0
            else -> null
        }.also { at++ }

        private fun number(): Double? {
            val match = NUMBER.matchAt(text, at) ?: return null
            at = match.range.last + 1
            return match.value.toDouble()
        }

        private fun skip(): Boolean {
            while (at < text.length && (text[at].isWhitespace() || text[at] == ',')) at++
            return at < text.length
        }
    }
}
