@file:Suppress("PackageDirectoryMismatch")

package java.time

/** 只用来检查同步数据里的日期写法对不对 */
class LocalDate private constructor(private val text: String) {
    override fun toString(): String = text

    companion object {
        private val pattern = Regex("(\\d{4})-(\\d{2})-(\\d{2})")

        fun parse(text: String): LocalDate {
            val (year, month, day) = requireNotNull(pattern.matchEntire(text)) { "invalid date" }.destructured
            val leap = year.toInt().let { it % 4 == 0 && (it % 100 != 0 || it % 400 == 0) }
            val days = when (month.toInt()) {
                2 -> if (leap) 29 else 28
                4, 6, 9, 11 -> 30
                in 1..12 -> 31
                else -> 0
            }
            require(day.toInt() in 1..days) { "invalid date" }
            return LocalDate(text)
        }
    }
}
