package moe.ouom.neriplayer.core.download.storage.root

import java.util.concurrent.ConcurrentHashMap

internal class ManagedDownloadTreeDirectoryLocks(
    private val locks: ConcurrentHashMap<String, Any> = ConcurrentHashMap()
) {
    fun lockFor(key: String): Any = locks.computeIfAbsent(key) { Any() }
}
