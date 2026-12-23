package moe.ouom.neriplayer.mod.broker

import java.io.IOException
import kotlin.math.ceil

/** 每小时能做多少次。用掉的随时间慢慢补回来，补满以后不再增加 */
internal class ModAllowance(private val perHour: Int, private val now: () -> Long) {
    private var left = perHour.toDouble()
    private var countedAt = now()

    /** 不够时什么都不扣，告诉脚本过多久再来 */
    @Synchronized
    fun take(count: Int, what: String) {
        val time = now()
        left = (left + (time - countedAt).coerceAtLeast(0L) * perHour / HOUR_MILLIS).coerceAtMost(perHour.toDouble())
        countedAt = time
        if (left < count) {
            val minutes = ceil((count - left) / perHour * 60).toInt().coerceAtLeast(1)
            throw IOException("too many $what within an hour, try again in $minutes min")
        }
        left -= count
    }

    private companion object {
        const val HOUR_MILLIS = 3_600_000.0
    }
}
