@file:Suppress("PackageDirectoryMismatch")

package java.time

import java.time.format.DateTimeFormatter
import platform.Foundation.NSDate
import platform.Foundation.NSTimeZone
import platform.Foundation.dateWithTimeIntervalSince1970
import platform.Foundation.localTimeZone

/** 公历日期，只到天 */
class LocalDate private constructor(private val epochDay: Long) : Comparable<LocalDate> {
    fun toEpochDay(): Long = epochDay
    fun plusDays(days: Long): LocalDate = LocalDate(epochDay + days)
    fun minusDays(days: Long): LocalDate = LocalDate(epochDay - days)
    fun atStartOfDay(zone: ZoneId): ZonedDateTime = (epochDay * DAY_SECONDS).let { ZonedDateTime(it - zone.offsetAt(it - zone.offsetAt(it))) }
    fun atTime(hour: Int, minute: Int): LocalDateTime = LocalDateTime(epochDay * DAY_SECONDS + hour * 3_600L + minute * 60L)
    fun lengthOfYear(): Int = if (isLeap(year)) 366 else 365
    fun withDayOfYear(day: Int): LocalDate = LocalDate(of(year, 1, 1).epochDay + day - 1)

    val year: Int get() = fields().first
    val monthValue: Int get() = fields().second
    val dayOfMonth: Int get() = fields().third

    /** 1970 年 1 月 1 日是星期四 */
    val dayOfWeek: DayOfWeek get() = DayOfWeek.entries[(epochDay + 3).mod(7)]

    override fun compareTo(other: LocalDate): Int = epochDay.compareTo(other.epochDay)
    override fun equals(other: Any?): Boolean = other is LocalDate && other.epochDay == epochDay
    override fun hashCode(): Int = epochDay.hashCode()

    override fun toString(): String = fields().let { (year, month, day) -> listOf(year.toString().padStart(4, '0'), two(month), two(day)).joinToString("-") }

    /** 年、月、日。按四百年一轮的公历周期换算，三月算一年的开头，闰日因此总在最后 */
    private fun fields(): Triple<Int, Int, Int> {
        val shifted = epochDay + EPOCH_SHIFT
        val era = shifted.floorDiv(ERA_DAYS)
        val day = shifted.mod(ERA_DAYS)
        val year = (day - day / 1460 + day / 36524 - day / 146096) / 365
        val rest = day - (365 * year + year / 4 - year / 100)
        val month = (5 * rest + 2) / 153
        val calendarMonth = if (month < 10) month + 3 else month - 9
        val calendarYear = year + era * 400 + if (calendarMonth <= 2) 1 else 0
        return Triple(calendarYear.toInt(), calendarMonth.toInt(), (rest - (153 * month + 2) / 5 + 1).toInt())
    }

    companion object {
        private const val DAY_SECONDS = 86_400L

        /** 和 JDK 一样是正负九亿多年，拿来当没有限制的那一头 */
        val MIN = LocalDate(-365_243_219_162L)
        val MAX = LocalDate(365_241_780_471L)
        private const val ERA_DAYS = 146_097L
        private const val EPOCH_SHIFT = 719_468L
        private val pattern = Regex("(\\d{4})-(\\d{2})-(\\d{2})")

        private fun two(value: Int): String = value.toString().padStart(2, '0')

        private fun isLeap(year: Int): Boolean = year % 4 == 0 && (year % 100 != 0 || year % 400 == 0)

        internal fun daysIn(year: Int, month: Int): Int = when (month) {
            2 -> if (isLeap(year)) 29 else 28
            4, 6, 9, 11 -> 30
            in 1..12 -> 31
            else -> 0
        }

        fun ofEpochDay(day: Long): LocalDate = LocalDate(day)
        fun now(zone: ZoneId): LocalDate = kotlin.time.Clock.System.now().epochSeconds.let { LocalDate((it + zone.offsetAt(it)).floorDiv(DAY_SECONDS)) }
        fun now(): LocalDate = now(Clock.systemDefaultZone())
        fun now(clock: Clock): LocalDate = LocalDate(clock.localSeconds().floorDiv(DAY_SECONDS))

        fun of(year: Int, month: Int, day: Int): LocalDate {
            if (day !in 1..daysIn(year, month)) throw DateTimeException("Invalid date: $year-$month-$day")
            val shifted = if (month <= 2) year - 1L else year.toLong()
            val era = shifted.floorDiv(400L)
            val yearOfEra = shifted.mod(400L)
            val dayOfYear = (153 * (month + if (month > 2) -3 else 9) + 2) / 5 + day - 1
            return LocalDate(era * ERA_DAYS + yearOfEra * 365 + yearOfEra / 4 - yearOfEra / 100 + dayOfYear - EPOCH_SHIFT)
        }

        fun parse(text: String): LocalDate {
            val (year, month, day) = (pattern.matchEntire(text) ?: throw DateTimeException("Text '$text' could not be parsed")).destructured
            return of(year.toInt(), month.toInt(), day.toInt())
        }
    }
}

enum class DayOfWeek {
    MONDAY, TUESDAY, WEDNESDAY, THURSDAY, FRIDAY, SATURDAY, SUNDAY;

    val value: Int get() = ordinal + 1
}

class LocalDateTime internal constructor(private val localSeconds: Long) {
    fun toInstant(offset: ZoneOffset): Instant = Instant(localSeconds - offset.totalSeconds)
}

class ZonedDateTime internal constructor(private val epochSeconds: Long) {
    fun toInstant(): Instant = Instant(epochSeconds)

    companion object {
        fun parse(text: String, formatter: DateTimeFormatter): ZonedDateTime =
            ZonedDateTime(formatter.epochSeconds(text) ?: throw DateTimeException("Text '$text' could not be parsed"))
    }
}

class Instant internal constructor(internal val epochSeconds: Long) {
    fun toEpochMilli(): Long = epochSeconds * 1000
}

open class DateTimeException(message: String) : RuntimeException(message)

class YearMonth private constructor(private val year: Int, private val month: Int) {
    fun atEndOfMonth(): LocalDate = LocalDate.of(year, month, LocalDate.daysIn(year, month))

    companion object {
        fun from(date: LocalDate): YearMonth = YearMonth(date.year, date.monthValue)
    }
}

/** 只有手机当前的时区，和固定的偏移 */
open class ZoneId internal constructor(val id: String, internal val offsetAt: (Long) -> Long) {
    override fun equals(other: Any?): Boolean = other is ZoneId && other.id == id
    override fun hashCode(): Int = id.hashCode()
    override fun toString(): String = id

    companion object {
        fun systemDefault(): ZoneId = NSTimeZone.localTimeZone.let { zone ->
            ZoneId(zone.name) { zone.secondsFromGMTForDate(NSDate.dateWithTimeIntervalSince1970(it.toDouble())) }
        }
    }
}

class ZoneOffset private constructor(internal val totalSeconds: Int) : ZoneId("Z", { totalSeconds.toLong() }) {
    companion object {
        val UTC = ZoneOffset(0)
    }
}

/** 只回答“现在是哪一天”，时区跟着系统或者由调用方给定 */
class Clock private constructor(private val now: () -> Long, private val offset: (Long) -> Int) {
    internal fun localSeconds(): Long = now().let { it + offset(it) }

    companion object {
        fun systemDefaultZone(): Clock = Clock(
            { kotlin.time.Clock.System.now().epochSeconds },
            { NSTimeZone.localTimeZone.secondsFromGMTForDate(NSDate.dateWithTimeIntervalSince1970(it.toDouble())).toInt() }
        )

        fun fixed(instant: Instant, zone: ZoneOffset): Clock = Clock({ instant.epochSeconds }, { zone.totalSeconds })
    }
}
