@file:Suppress("PackageDirectoryMismatch")

package java.util.concurrent

import platform.Foundation.NSCondition
import platform.Foundation.NSDate
import platform.Foundation.dateWithTimeIntervalSinceNow

class CountDownLatch(private var count: Int) {
    private val condition = NSCondition()

    fun countDown() {
        condition.lock()
        if (count > 0) count--
        condition.broadcast()
        condition.unlock()
    }

    fun await() {
        condition.lock()
        while (count > 0) condition.wait()
        condition.unlock()
    }

    fun await(amount: Long, unit: TimeUnit): Boolean {
        val deadline = NSDate.dateWithTimeIntervalSinceNow(unit.toMillis(amount) / 1000.0)
        condition.lock()
        try {
            while (count > 0) if (!condition.waitUntilDate(deadline)) return count == 0
            return true
        } finally {
            condition.unlock()
        }
    }
}
