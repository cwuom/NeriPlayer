@file:Suppress("PackageDirectoryMismatch")

package java.time

import platform.Foundation.NSCalendar
import platform.Foundation.NSCalendarUnitHour
import platform.Foundation.NSDate

/** 测试只问现在是几点 */
class LocalTime private constructor(val hour: Int) {
    companion object {
        fun now(): LocalTime = LocalTime(NSCalendar.currentCalendar.component(NSCalendarUnitHour, fromDate = NSDate()).toInt())
    }
}
