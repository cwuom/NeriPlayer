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
                rememberName(cacheKey, reservedName, nowMs(), isReservation = true)
            }
        }
    }

    fun rememberName(dir: File, childName: String) {
        rememberName(
            cacheKey = dir.absolutePath,
            childName = childName,
            refreshedAtMs = nowMs(),
            isReservation = false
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
        cached.reservations -= childName
    }

    fun clear() {
        namesByDirectory.clear()
        reservationLocks.clear()
    }

    private fun cachedNames(dir: File, cacheKey: String): Set<String> {
        val now = nowMs()
        val cached = namesByDirectory[cacheKey]
        if (
            cached != null &&
            cached.isComplete &&
            now - cached.refreshedAtMs <= writeCacheValidateIntervalMs
        ) {
            return cached.candidateNames()
        }

        val listedChildren = dir.listFiles()
        if (listedChildren == null) {
            // listFiles() 返回 null 表示目录不存在或列举失败（SAF 抖动、目录被占用、I/O 错误），
            // 不能当成"完整的空目录"缓存：否则接下来一整个 interval 内所有续名都按空目录
            // 计算，冲突检测失效。已记住的预留名必须原样返回，避免同一批并发写拿到同名。
            cached?.isComplete = false
            return cached?.candidateNames().orEmpty()
        }
        val listedNames = listedChildren.mapNotNull(File::getName)
        // 重新列举时要把"已预留但还没落盘"的名字带过去：磁盘列举看不到尚未创建的文件，
        // 直接拿列举结果替换快照会让并发的两个写者拿到同一个名字。
        val carriedReservations = cached
            ?.pendingReservations(listedNames)
            .orEmpty()
        val refreshed = CachedChildNames(
            initialNames = listedNames,
            initialReservations = carriedReservations,
            initialRefreshedAtMs = now,
            initialComplete = true
        )
        namesByDirectory[cacheKey] = refreshed
        return refreshed.candidateNames()
    }

    private fun rememberName(
        cacheKey: String,
        childName: String,
        refreshedAtMs: Long,
        isReservation: Boolean
    ) {
        namesByDirectory[cacheKey]?.let { cached ->
            cached.names += childName
            if (isReservation) {
                cached.reservations += childName
            } else {
                // 文件已经落盘，不再需要作为"未完成的预留"继续占位
                cached.reservations -= childName
            }
            cached.refreshedAtMs = refreshedAtMs
            return
        }
        namesByDirectory[cacheKey] = CachedChildNames(
            initialNames = listOf(childName),
            initialReservations = if (isReservation) listOf(childName) else emptyList(),
            initialRefreshedAtMs = refreshedAtMs,
            initialComplete = false
        )
    }

    private class CachedChildNames(
        initialNames: Collection<String>,
        initialReservations: Collection<String>,
        initialRefreshedAtMs: Long,
        initialComplete: Boolean
    ) {
        val names: MutableSet<String> = ConcurrentHashMap.newKeySet<String>().apply {
            addAll(initialNames)
        }

        /** 已分配但可能还没落盘的名字；与列举结果分开保存，刷新时不会丢 */
        val reservations: MutableSet<String> = ConcurrentHashMap.newKeySet<String>().apply {
            addAll(initialReservations)
        }

        @Volatile
        var refreshedAtMs: Long = initialRefreshedAtMs

        @Volatile
        var isComplete: Boolean = initialComplete

        fun candidateNames(): Set<String> {
            return if (reservations.isEmpty()) names else names + reservations
        }

        fun pendingReservations(listedNames: Collection<String>): Set<String> {
            return reservations.filterNot(listedNames::contains).toSet()
        }
    }
}
