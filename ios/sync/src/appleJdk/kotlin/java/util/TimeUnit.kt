@file:Suppress("PackageDirectoryMismatch")

package java.util.concurrent

enum class TimeUnit(private val milliseconds: Long) {
    MILLISECONDS(1), SECONDS(1_000), MINUTES(60_000);

    fun toMillis(amount: Long): Long = amount * milliseconds
    fun toMinutes(amount: Long): Long = toMillis(amount) / 60_000
}
