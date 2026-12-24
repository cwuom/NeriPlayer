@file:Suppress("PackageDirectoryMismatch")

package java.time.format

import java.time.LocalDate

/** 只认得 HTTP 头里的日期，例如 `Wed, 21 Oct 2015 07:28:00 GMT` */
class DateTimeFormatter private constructor(internal val epochSeconds: (String) -> Long?) {
    companion object {
        private val pattern = Regex("(?:[A-Za-z]{3}, ?)?(\\d{1,2}) ([A-Za-z]{3}) (\\d{4}) (\\d{2}):(\\d{2})(?::(\\d{2}))? (GMT|[+-]\\d{4})")
        private val months = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")

        val RFC_1123_DATE_TIME = DateTimeFormatter { text ->
            pattern.matchEntire(text.trim())?.destructured?.let { (day, month, year, hour, minute, second, zone) ->
                val date = LocalDate.of(year.toInt(), months.indexOf(month.lowercase()) + 1, day.toInt())
                val offset = if (zone == "GMT") 0 else (zone.substring(1, 3).toInt() * 60 + zone.substring(3).toInt()) * if (zone[0] == '-') -60 else 60
                date.toEpochDay() * 86_400 + hour.toInt() * 3600 + minute.toInt() * 60 + (second.toIntOrNull() ?: 0) - offset
            }
        }
    }
}
