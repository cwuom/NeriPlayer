package moe.ouom.neriplayer.core.download.storage.snapshot

import android.content.Context
import java.lang.ref.SoftReference
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import moe.ouom.neriplayer.core.download.DownloadLibrarySnapshot

/**
 * 冷启动时好几处要读同一份下载索引：读一次给大家用，内容没变也不重复写
 *
 * 只留软引用，内存紧张时会被回收，再要用就重新读文件
 */
internal class SharedSnapshotPersistence(
    private val openStore: (Context) -> ManagedDownloadSnapshotPersistenceStore
) : (Context) -> ManagedDownloadSnapshotPersistenceStore {
    private val restoreMutex = Mutex()
    private val lock = Any()
    private var stored = SoftReference<Pair<String, DownloadLibrarySnapshot>>(null)
    private var storedVersion = 0L

    override fun invoke(context: Context): ManagedDownloadSnapshotPersistenceStore = SharedStore(openStore(context))

    private fun remember(content: Pair<String, DownloadLibrarySnapshot>?) = synchronized(lock) {
        stored = SoftReference(content)
        storedVersion += 1L
    }

    private inner class SharedStore(
        private val store: ManagedDownloadSnapshotPersistenceStore
    ) : ManagedDownloadSnapshotPersistenceStore {
        override suspend fun restore(expectedKey: String?): Pair<String, DownloadLibrarySnapshot>? =
            restoreMutex.withLock {
                val (known, version) = synchronized(lock) { stored.get() to storedVersion }
                if (known != null && (expectedKey == null || expectedKey == known.first)) return@withLock known
                store.restore(expectedKey)?.also { restored ->
                    // 读的时候文件被改写或清空了，这份就不能再给别人用
                    synchronized(lock) { if (storedVersion == version) remember(restored) }
                }
            }

        override suspend fun persist(cacheKey: String, snapshot: DownloadLibrarySnapshot): Boolean {
            val content = cacheKey to snapshot
            if (synchronized(lock) { stored.get() } == content) return true
            remember(null)
            return store.persist(cacheKey, snapshot).also { persisted -> if (persisted) remember(content) }
        }

        override suspend fun clear() {
            remember(null)
            try {
                store.clear()
            } finally {
                remember(null)
            }
        }
    }
}
