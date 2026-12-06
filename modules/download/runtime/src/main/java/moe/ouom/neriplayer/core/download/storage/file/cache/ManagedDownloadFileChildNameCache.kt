package moe.ouom.neriplayer.core.download.storage.file.cache

import moe.ouom.neriplayer.core.download.storage.naming.ManagedDownloadStorageNaming
import java.io.File
import java.util.concurrent.ConcurrentHashMap

internal class ManagedDownloadFileChildNameCache(
    private val writeCacheValidateIntervalMs: Long,
    private val nowMs: () -> Long = System::currentTimeMillis
) {
    private val namesByDirectory = ConcurrentHashMap<String, CachedChildNames>()
    private val reservationLocks = ConcurrentHashMap<String, Any>()

    fun reserveUniqueName(dir: File, desiredName: String): String {
        val cacheKey = dir.absolutePath
        val lock = reservationLocks.computeIfAbsent(cacheKey) { Any() }
        return synchronized(lock) {
            ManagedDownloadStorageNaming.createUniqueAudioName(
                existingNames = cachedNames(dir, cacheKey),
                desiredName = desiredName
            ).also { reservedName ->
                rememberName(cacheKey, reservedName, nowMs())
            }
        }
    }

    fun rememberName(dir: File, childName: String) {
        rememberName(
            cacheKey = dir.absolutePath,
            childName = childName,
            refreshedAtMs = nowMs()
        )
    }

    fun forgetName(dir: File, childName: String) {
        val cacheKey = dir.absolutePath
        val cached = namesByDirectory[cacheKey] ?: return
        // 只从集合里移除，不能把 refreshedAtMs 推到当前时间：
        // 删除后的集合仍然来自删除前那次列举，把它标记成"刚列举完"等于把旧快照的
        // 信任窗再延长一整个 interval，期间任何进程外写入（文件管理器改名/移入、
        // MediaStore 或 SAF 重新物化文档）都看不到，续名会撞上磁盘上已存在的文件。
        cached.names -= childName
    }

    fun clear() {
        namesByDirectory.clear()
        reservationLocks.clear()
    }

    private fun cachedNames(dir: File, cacheKey: String): Set<String> {
        val now = nowMs()
        namesByDirectory[cacheKey]
            ?.takeIf { cached ->
                cached.isComplete &&
                    now - cached.refreshedAtMs <= writeCacheValidateIntervalMs
            }
            ?.let { return it.names }

        val cached = namesByDirectory[cacheKey]
        val listedChildren = dir.listFiles()
        if (listedChildren == null) {
            // listFiles() 返回 null 表示目录不存在或列举失败（SAF 抖动、目录被占用、I/O 错误），
            // 不能当成"完整的空目录"缓存：否则接下来一整个 interval 内所有续名都按空目录
            // 计算，冲突检测失效。已记住的预留名必须原样返回，避免同一批并发写拿到同名。
            cached?.isComplete = false
            return cached?.names.orEmpty()
        }
        val refreshed = CachedChildNames(
            initialNames = listedChildren.mapNotNull(File::getName),
            initialRefreshedAtMs = now,
            initialComplete = true
        )
        namesByDirectory[cacheKey] = refreshed
        return refreshed.names
    }

    private fun rememberName(
        cacheKey: String,
        childName: String,
        refreshedAtMs: Long
    ) {
        namesByDirectory[cacheKey]?.let { cached ->
            cached.names += childName
            cached.refreshedAtMs = refreshedAtMs
            return
        }
        namesByDirectory[cacheKey] = CachedChildNames(
            initialNames = listOf(childName),
            initialRefreshedAtMs = refreshedAtMs,
            initialComplete = false
        )
    }

    private class CachedChildNames(
        initialNames: Collection<String>,
        initialRefreshedAtMs: Long,
        initialComplete: Boolean
    ) {
        val names: MutableSet<String> = ConcurrentHashMap.newKeySet<String>().apply {
            addAll(initialNames)
        }

        @Volatile
        var refreshedAtMs: Long = initialRefreshedAtMs

        @Volatile
        var isComplete: Boolean = initialComplete
    }
}
