package moe.ouom.neriplayer.data.sync

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

object SyncCoordinator {
    private val lock = Mutex()

    fun tryLock(): Boolean = lock.tryLock()

    /** 最多等 [timeoutMs]，超时返回 false；超时或取消都不会留下没人放开的锁 */
    suspend fun lockWithin(timeoutMs: Long): Boolean {
        var locked = false
        try {
            withTimeoutOrNull(timeoutMs) {
                lock.lock()
                locked = true
            }
        } catch (cancelled: CancellationException) {
            if (locked) lock.unlock()
            throw cancelled
        }
        // 拿到锁的同时也可能刚好超时，以是否真的拿到为准
        return locked
    }

    fun unlock() {
        lock.unlock()
    }

    suspend fun <T> withExclusive(block: suspend () -> T): T {
        return lock.withLock {
            block()
        }
    }
}
