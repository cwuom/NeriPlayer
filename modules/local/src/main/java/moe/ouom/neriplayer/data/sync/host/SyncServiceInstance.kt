package moe.ouom.neriplayer.data.sync.host

import androidx.annotation.VisibleForTesting

internal class SyncServiceInstance<T : Any> {
    @Volatile
    private var instance: T? = null

    @VisibleForTesting
    internal fun replaceForTest(replacement: T?): T? = synchronized(this) {
        val previous = instance
        instance = replacement
        previous
    }

    fun get(create: () -> T): T = instance ?: synchronized(this) {
        instance ?: create().also { instance = it }
    }
}
