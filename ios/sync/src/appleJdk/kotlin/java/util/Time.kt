@file:Suppress("PackageDirectoryMismatch")

package java.util

class Date(val time: Long)

class TimeZone private constructor(val id: String) {
    companion object {
        fun getTimeZone(id: String): TimeZone = TimeZone(id)
    }
}
