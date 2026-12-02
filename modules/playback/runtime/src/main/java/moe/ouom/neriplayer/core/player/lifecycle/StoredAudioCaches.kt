@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package moe.ouom.neriplayer.core.player.lifecycle

import android.content.Context
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.local.storage.source.PlaybackMediaCacheStorage

internal fun storedAudioDirectories(storage: PlaybackMediaCacheStorage): List<File> {
    val root = storage.retainedLegacyRoot
    val archived = if (Files.isSymbolicLink(root.toPath())) listOf(root) else {
        root.listFiles()?.filter(File::isDirectory) ?: listOf(root).filter(File::exists)
    }
    return (listOf(storage.primaryDirectory, storage.legacyDirectory, storage.recoveryDirectory) + archived)
        .distinctBy { it.absolutePath }
}

internal fun prepareStoredMediaCacheIdentities(storage: PlaybackMediaCacheStorage) {
    storedAudioDirectories(storage).filter(File::exists).forEach { directory ->
        runCatching { restoreMediaCacheIdentity(directory) }.onFailure { error ->
            NPLogger.w("NERI-PlayerCache", "stored audio identity could not be restored; original data preserved", error)
        }
    }
}

internal suspend fun withStoredAudioCaches(
    context: Context,
    active: Cache?,
    activeDirectory: File?,
    operation: suspend (Cache) -> Unit
): Boolean {
    var complete = true
    active?.let { operation(it) }
    val storage = PlaybackMediaCacheStorage(context.filesDir, context.cacheDir)
    val provider = StandaloneDatabaseProvider(context)
    try {
        for (directory in storedAudioDirectories(storage)) {
            currentCoroutineContext().ensureActive()
            if (directory.absolutePath == activeDirectory?.absolutePath || !directory.exists()) continue
            var cache: SimpleCache? = null
            try {
                restoreMediaCacheIdentity(directory)
                verifyMediaCacheIndex(directory, provider)
                cache = SimpleCache(directory, NoOpCacheEvictor(), provider)
                cache.checkInitialization()
                persistMediaCacheIdentity(directory, cache.uid)
                operation(cache)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                complete = false
                NPLogger.w("NERI-PlayerCache", "stored audio is temporarily unavailable; data preserved", error)
            } finally {
                cache?.release()
            }
        }
    } finally {
        provider.close()
    }
    return complete
}
