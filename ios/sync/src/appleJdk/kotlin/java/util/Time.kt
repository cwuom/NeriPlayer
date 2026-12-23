@file:Suppress("PackageDirectoryMismatch")

package java.util

import platform.Foundation.NSTimeZone
import platform.Foundation.localTimeZone

class Date(val time: Long)

class TimeZone private constructor(val id: String) {
    companion object {
        fun getTimeZone(id: String): TimeZone = TimeZone(id)
        fun getDefault(): TimeZone = TimeZone(NSTimeZone.localTimeZone.name)
    }
}
