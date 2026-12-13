package moe.ouom.neriplayer.core.download.storage.file.cache

import moe.ouom.neriplayer.core.download.storage.naming.ManagedDownloadStorageNaming
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.concurrent.ConcurrentHashMap

internal class ManagedDownloadFileChildNameCache(
    private val writeCacheValidateIntervalMs: Long,
    private val nowMs: () -> Long = System::currentTimeMillis
) {
    private val namesByDirectory = ConcurrentHashMap<String, CachedChildNames>()

    fun reserveUniqueName(dir: File, desiredName: String): String {
        val cached = directoryCache(dir)
        return synchronized(cached) {
            refreshIfNeeded(dir, cached)
            var name = ManagedDownloadStorageNaming.createUniqueAudioName(cached.names, desiredName)
            // 列举失败时仍可逐个核实候选路径，无法确认的文件不能当成空位
            while (cached.listedAtMs == null) {
                val path = File(dir, name).toPath()
                if (Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) break
                if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS) || !cached.names.add(name)) {
                    throw IOException("无法确认下载目标可用: $name")
                }
                name = ManagedDownloadStorageNaming.createUniqueAudioName(cached.names, desiredName)
            }
            if (!cached.names.add(name)) throw IOException("下载目标名称已占用: $name")
            cached.reservations[name] = null
            name
        }
    }

    fun rememberName(dir: File, childName: String, pendingFile: File? = null) {
        val cached = directoryCache(dir)
        synchronized(cached) {
            cached.names += childName
            if (pendingFile == null) {
                cached.reservations.remove(childName)
            } else {
                cached.reservations[childName] = pendingFile
            }
        }
    }

    fun forgetName(dir: File, childName: String, deletedPendingFile: File? = null) {
        val cached = namesByDirectory[dir.absolutePath] ?: return
        synchronized(cached) {
            // 旧任务的删除回调不能释放新写入者或已发布的同名文件
            if (deletedPendingFile != null && cached.reservations[childName] != deletedPendingFile) return
            cached.reservations.remove(childName)
            if (deletedPendingFile == null || Files.notExists(File(dir, childName).toPath())) {
                cached.names -= childName
            }
        }
    }

    fun clear() {
        namesByDirectory.clear()
    }

    private fun directoryCache(dir: File): CachedChildNames =
        namesByDirectory.computeIfAbsent(dir.absolutePath) { CachedChildNames() }

    private fun refreshIfNeeded(dir: File, cached: CachedChildNames) {
        val now = nowMs()
        val listedAt = cached.listedAtMs
        if (listedAt != null && now - listedAt in 0L..writeCacheValidateIntervalMs) return

        val children = dir.listFiles()
        if (children == null) {
            // 保留已知名称，下次预留时重试列举
            cached.listedAtMs = null
            return
        }
        cached.names.clear()
        children.mapTo(cached.names, File::getName)
        cached.reservations.entries.removeAll { (name, pending) ->
            name in cached.names ||
                (pending != null && Files.notExists(pending.toPath()) && Files.notExists(File(dir, name).toPath()))
        }
        cached.names.addAll(cached.reservations.keys)
        cached.listedAtMs = now
    }

    private class CachedChildNames {
        val names = hashSetOf<String>()
        // 空值表示写入尚未完成，落盘后用唯一的 pending 路径识别本次写入
        val reservations = hashMapOf<String, File?>()
        var listedAtMs: Long? = null
    }
}
