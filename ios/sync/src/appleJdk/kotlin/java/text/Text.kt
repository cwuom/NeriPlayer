@file:Suppress("PackageDirectoryMismatch")

package java.text

import java.util.Date
import java.util.Locale
import java.util.TimeZone
import platform.Foundation.NSDateFormatter
import platform.Foundation.NSLocale
import platform.Foundation.NSTimeZone
import platform.Foundation.timeIntervalSince1970
import platform.Foundation.timeZoneWithName

class ParsePosition(var index: Int)

class SimpleDateFormat(pattern: String, locale: Locale) {
    private val formatter = NSDateFormatter().apply {
        dateFormat = pattern
        this.locale = NSLocale(locale.name + "_POSIX")
    }

    var timeZone: TimeZone = TimeZone.getTimeZone("GMT")
        set(value) {
            field = value
            NSTimeZone.timeZoneWithName(value.id)?.let { formatter.timeZone = it }
        }

    var isLenient: Boolean
        get() = formatter.lenient
        set(value) { formatter.lenient = value }

    /** 要么整段认出来，要么一点不认；共用代码只接受整段匹配 */
    fun parse(text: String, position: ParsePosition): Date? {
        val date = formatter.dateFromString(text) ?: return null
        position.index = text.length
        return Date((date.timeIntervalSince1970 * 1000).toLong())
    }
}
