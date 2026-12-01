@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package moe.ouom.neriplayer.core.player.lifecycle

import coil.Coil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.cache.clearRetainingImageCache
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.storage.ExtraCacheClearResult
import moe.ouom.neriplayer.data.model.storage.PlayerCacheClearOutcome
import moe.ouom.neriplayer.data.model.storage.StorageCacheClearOptions

private val storageCacheClearMutex = Mutex()

internal suspend fun PlayerManager.clearStorageCachesImpl(options: StorageCacheClearOptions): PlayerCacheClearOutcome =
    storageCacheClearMutex.withLock {
        withContext(Dispatchers.IO) {
            val empty = ExtraCacheClearResult(true, 0, 0, 0)
            if (!options.needsPlayerCacheClear) return@withContext PlayerCacheClearOutcome(empty)
            var completed = empty
            var retentionUnavailable = options.retainRecentSongs > 0
            try {
                val recent = loadRetainedStorageCacheSongs(options.retainRecentSongs)
                    ?: return@withContext PlayerCacheClearOutcome(empty.copy(success = false), retentionUnavailable = true)
                retentionUnavailable = false
                val plan = snapshotStorageCacheRetention(recent, options.retainRecentSongs)
                // 预热未完成时按目录打开会和预热争缓存锁，且打开时会启动迁移，所以先等预热再停迁移
                val active = if (options.audioCache) awaitPlaybackMediaCache() else null
                if (options.audioCache) {
                    mediaCacheMigrationJob?.cancelAndJoin()
                    mediaCacheMigrationJob = null
                }
                var audio = empty
                if (options.audioCache) {
                    val available = withStoredAudioCaches(application, active, playbackMediaCacheOwner?.activeDirectory) { stored ->
                        val result = clearAudioStorageCache(stored, plan.retainedSongs, plan.protectedKeys, plan.preserveUnmapped) { remove ->
                            synchronized(storageCachePlaybackLock) {
                                if (playbackRequestToken != plan.requestToken || currentSongFlow.value?.stableKey() != plan.currentSongKey) {
                                    false
                                } else {
                                    remove()
                                    true
                                }
                            }
                        }
                        audio = ExtraCacheClearResult(audio.success && result.success,
                            audio.freedBytes + result.freedBytes, 0, audio.deletedFiles + result.deletedFiles)
                    }
                    if (!available) audio = audio.copy(success = false)
                }
                completed = audio
                val image = if (options.imageCache) {
                    clearRetainingImageCache(Coil.imageLoader(application), plan.retainedCoverUrls, plan.preserveUnmapped)
                } else empty
                PlayerCacheClearOutcome(
                    ExtraCacheClearResult(audio.success && image.success, audio.freedBytes + image.freedBytes, 0,
                        audio.deletedFiles + image.deletedFiles)
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                NPLogger.w("NERI-Player", "Storage cache clear failed", error)
                PlayerCacheClearOutcome(completed.copy(success = false), retentionUnavailable)
            }
        }
    }
