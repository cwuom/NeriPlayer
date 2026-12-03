package moe.ouom.neriplayer.data.local.storage.source

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.util.UUID

data class PreparedPlaybackMediaCacheStorage(
    val activeDirectory: File,
    val retainedDirectories: List<File>,
    val migrationDeferred: Boolean
)

class PlaybackMediaCacheStorage(
    filesDir: File,
    cacheDir: File,
    private val moveDirectory: (File, File) -> Boolean = ::moveMediaCacheDirectoryAtomically
) {
    val primaryDirectory = File(filesDir, "media_cache")
    val legacyDirectory = File(cacheDir, "media_cache")
    val retainedLegacyRoot = File(filesDir, "media_cache_legacy")
    val recoveryDirectory = File(filesDir, "media_cache_recovery")
    val directories: List<File> = listOf(primaryDirectory, legacyDirectory, retainedLegacyRoot, recoveryDirectory)
        .distinctBy { it.absolutePath }

    fun prepare(): PreparedPlaybackMediaCacheStorage = synchronized(migrationLock) {
        val retained = retainedStores().toMutableList()
        if (!legacyDirectory.hasMediaCacheContents()) {
            return@synchronized prepared(primaryDirectory, retained, legacyDirectory.isUnsafeMediaCacheEntry())
        }
        if (primaryDirectory.isMissingOrEmptyMediaCacheDirectory()) {
            return@synchronized if (moveStore(legacyDirectory, primaryDirectory)) {
                prepared(primaryDirectory, retained, false)
            } else {
                prepared(legacyDirectory, retained, true)
            }
        }
        if (!primaryDirectory.isSafeMediaCacheDirectory()) {
            return@synchronized prepared(legacyDirectory, retained, true)
        }

        // 不同 UID 的 span 编号不能直接合并，先保存完整旧 store 再由播放器按资源导入
        val archived = archiveLegacyStore()
        retained += archived ?: legacyDirectory
        prepared(primaryDirectory, retained, archived == null)
    }

    private fun retainedStores(): List<File> {
        val archived = if (retainedLegacyRoot.isSafeMediaCacheDirectory()) {
            retainedLegacyRoot.listFiles().orEmpty().filter(File::hasMediaCacheContents)
        } else emptyList()
        return archived + listOf(recoveryDirectory).filter(File::hasMediaCacheContents)
    }

    private fun archiveLegacyStore(): File? = runCatching {
        if (!retainedLegacyRoot.isMissingOrEmptyMediaCacheDirectory() &&
            !retainedLegacyRoot.isSafeMediaCacheDirectory()
        ) return@runCatching null
        if (!retainedLegacyRoot.isDirectory && !retainedLegacyRoot.mkdirs()) return@runCatching null
        val destination = File(retainedLegacyRoot, UUID.randomUUID().toString())
        destination.takeIf { moveStore(legacyDirectory, it) }
    }.getOrNull()

    private fun moveStore(source: File, destination: File): Boolean = runCatching {
        if (!destination.isMissingOrEmptyMediaCacheDirectory()) return@runCatching false
        moveDirectory(source, destination)
    }.getOrDefault(false)

    private fun prepared(active: File, retained: List<File>, deferred: Boolean) = PreparedPlaybackMediaCacheStorage(
        activeDirectory = active,
        retainedDirectories = retained.filter { it.absolutePath != active.absolutePath }.distinctBy { it.absolutePath },
        migrationDeferred = deferred
    )

    private companion object {
        val migrationLock = Any()
    }
}

private fun File.isSafeMediaCacheDirectory(): Boolean =
    !Files.isSymbolicLink(toPath()) && isDirectory

private fun File.hasMediaCacheContents(): Boolean =
    isSafeMediaCacheDirectory() && listFiles()?.isNotEmpty() == true

private fun File.isMissingOrEmptyMediaCacheDirectory(): Boolean =
    !Files.exists(toPath(), LinkOption.NOFOLLOW_LINKS) ||
        (isSafeMediaCacheDirectory() && listFiles()?.isEmpty() == true)

private fun File.isUnsafeMediaCacheEntry(): Boolean =
    Files.exists(toPath(), LinkOption.NOFOLLOW_LINKS) && !isSafeMediaCacheDirectory()

private fun moveMediaCacheDirectoryAtomically(source: File, destination: File): Boolean = try {
    Files.move(source.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE)
    true
} catch (_: Exception) {
    false
}
