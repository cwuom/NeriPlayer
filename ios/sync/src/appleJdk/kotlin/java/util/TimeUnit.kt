@file:Suppress("PackageDirectoryMismatch")

package java.util.concurrent

enum class TimeUnit(private val nanoseconds: Long) {
    NANOSECONDS(1), MILLISECONDS(1_000_000), SECONDS(1_000_000_000), MINUTES(60_000_000_000);

    fun toNanos(amount: Long): Long = amount * nanoseconds
    fun toMillis(amount: Long): Long = if (this == NANOSECONDS) amount / 1_000_000 else amount * (nanoseconds / 1_000_000)
    fun toMinutes(amount: Long): Long = toMillis(amount) / 60_000
}
