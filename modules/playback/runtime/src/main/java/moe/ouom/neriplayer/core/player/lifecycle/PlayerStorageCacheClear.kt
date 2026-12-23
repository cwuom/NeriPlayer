@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.lifecycle

import androidx.media3.datasource.cache.Cache
import coil.Coil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.cache.clearRetainingImageCache
import moe.ouom.neriplayer.data.history.PlayHistoryRepository
import moe.ouom.neriplayer.data.history.toSongItem
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.storage.ExtraCacheClearResult
import moe.ouom.neriplayer.data.model.storage.PlayerCacheClearOutcome
import moe.ouom.neriplayer.data.model.storage.StorageCacheClearOptions
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import moe.ouom.neriplayer.core.player.cache.estimateRetainingImageCache
import moe.ouom.neriplayer.core.player.lifecycle.quality.IdleAudioRemoval
import moe.ouom.neriplayer.data.model.storage.PlayerCacheClearEstimate
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner
import moe.ouom.neriplayer.core.player.url.refresh.CurrentPlaybackMediaOwner
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackAttemptOwner
import moe.ouom.neriplayer.core.player.url.cache.PlaybackUrlCache

internal class StorageCacheMaintenance(
    private val engine: PlayerEngineHandles,
    private val nowPlaying: NowPlayingStateOwner,
    private val currentMedia: CurrentPlaybackMediaOwner,
    private val playbackAttempt: PlaybackAttemptOwner,
    private val storageCachePlaybackLock: Any,
    private val historyRepo: () -> PlayHistoryRepository,
    private val urlCache: PlaybackUrlCache
) {
    private val storageCacheClearMutex = Mutex()

    suspend fun clearStorageCaches(options: StorageCacheClearOptions): PlayerCacheClearOutcome =
        storageCacheClearMutex.withLock {
            withContext(Dispatchers.IO) {
                val empty = ExtraCacheClearResult(true, 0, 0, 0)
                if (!options.needsPlayerCacheClear) return@withContext PlayerCacheClearOutcome(empty)
                var completed = empty
                var retentionUnavailable = options.retainRecentSongs > 0
                try {
                    val recent = loadRetainedStorageCacheSongs(options.retainRecentSongs)
                        ?: run {
                            NPLogger.w("NERI-Player", "Storage cache clear skipped: play history is not loaded, retain=${options.retainRecentSongs}")
                            return@withContext PlayerCacheClearOutcome(empty.copy(success = false), retentionUnavailable = true)
                        }
                    retentionUnavailable = false
                    val plan = snapshotStorageCacheRetention(recent, options.retainRecentSongs)
                    // 预热未完成时按目录打开会和预热争缓存锁，且打开时会启动迁移，所以先等预热再停迁移
                    val active = if (options.audioCache) engine.awaitPlaybackMediaCache() else null
                    if (options.audioCache) {
                        engine.stopMediaCacheMigration()
                    }
                    var audio = empty
                    if (options.audioCache) {
                        val available = withStoredAudioCaches(engine.application, active, engine.playbackMediaCacheOwner?.activeDirectory) { stored ->
                            val result = clearAudioStorageCache(stored, plan.retainedSongs, plan.protectedKeys, plan.preserveUnmapped) { remove ->
                                removeUnlessTrackChanged(plan, remove)
                            }
                            audio = ExtraCacheClearResult(audio.success && result.success,
                                audio.freedBytes + result.freedBytes, 0, audio.deletedFiles + result.deletedFiles)
                        }
                        if (!available) audio = audio.copy(success = false)
                    }
                    completed = audio
                    val image = if (options.imageCache) {
                        clearRetainingImageCache(Coil.imageLoader(engine.application), plan.retainedCoverUrls, plan.preserveUnmapped)
                    } else empty
                    NPLogger.i(
                        "NERI-Player",
                        "Storage cache cleared: audio=${options.audioCache}/${audio.success}/${audio.freedBytes}B/${audio.deletedFiles} files, " +
                            "image=${options.imageCache}/${image.success}/${image.freedBytes}B/${image.deletedFiles} files, retainRecent=${options.retainRecentSongs}"
                    )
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

    suspend fun estimateStorageCacheClear(
        retainRecentSongs: Int
    ): PlayerCacheClearEstimate = withContext(Dispatchers.IO) {
        var audioBytes: Long? = null
        try {
            currentCoroutineContext().ensureActive()
            val recent = loadRetainedStorageCacheSongs(retainRecentSongs)
                ?: return@withContext PlayerCacheClearEstimate(null, null)
            val plan = snapshotStorageCacheRetention(recent, retainRecentSongs)
            val audioCache = engine.awaitPlaybackMediaCache()
            if (audioCache != null || engine.playbackMediaCacheOwner != null) {
                var measured = 0L
                var known = true
                val available = withStoredAudioCaches(engine.application, audioCache, engine.playbackMediaCacheOwner?.activeDirectory) { stored ->
                    val bytes = estimateAudioStorageCache(stored, plan.retainedSongs, plan.protectedKeys, plan.preserveUnmapped)
                    if (bytes == null) known = false else measured += bytes
                }
                audioBytes = measured.takeIf { available && known }
            }
            val imageBytes = estimateRetainingImageCache(
                Coil.imageLoader(engine.application), plan.retainedCoverUrls, plan.preserveUnmapped
            )
            PlayerCacheClearEstimate(audioBytes, imageBytes)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            NPLogger.w("NERI-Player", "Storage cache estimate failed: audioBytes=$audioBytes", error)
            PlayerCacheClearEstimate(audioBytes, null)
        }
    }

    /**
     * 后台慢慢清理用：最多清掉 [limit] 条符合 [isExpired] 的音频，正在放的歌哪种音质都不动。
     * 用户正在手动清理时不排队，切歌时立刻停手，剩下的留给下一次；缓存设为 0 时已有音频按约定保留
     */
    suspend fun removeIdleAudio(limit: Int, isExpired: (String) -> Boolean): IdleAudioRemoval {
        if (!storageCacheClearMutex.tryLock()) return IdleAudioRemoval.NOTHING.copy(hasMore = true)
        try {
            return withContext(Dispatchers.IO) {
                val cache = engine.awaitPlaybackMediaCache() ?: return@withContext IdleAudioRemoval.NOTHING
                val owner = engine.playbackMediaCacheOwner ?: return@withContext IdleAudioRemoval.NOTHING
                if (owner.maxCacheSize == 0L) return@withContext IdleAudioRemoval.NOTHING
                // 只有记录没有音频的键删不掉，留在里面会一直占着名额
                val expired = cache.keys.filter { isExpired(it) && cache.getCachedSpans(it).isNotEmpty() }
                if (expired.isEmpty()) return@withContext IdleAudioRemoval.NOTHING
                val plan = snapshotStorageCacheRetention(emptyList(), retainRecentSongs = 0)
                val retention = AudioStorageCacheRetention(plan.retainedSongs, plan.protectedKeys, plan.preserveUnmapped)
                removeAudio(owner, cache, expired.filterNot { retention.retains(cache, it) }, plan, limit)
            }
        } finally {
            storageCacheClearMutex.unlock()
        }
    }

    private suspend fun removeAudio(
        owner: PlaybackMediaCacheOwner,
        cache: Cache,
        keys: List<String>,
        plan: StorageCacheRetentionPlan,
        limit: Int
    ): IdleAudioRemoval {
        var removed = 0
        var freedBytes = 0L
        for (key in keys.take(limit)) {
            currentCoroutineContext().ensureActive()
            val bytes = cache.getCachedSpans(key).sumOf { it.length }
            var keyRemoved = false
            removeUnlessTrackChanged(plan) { keyRemoved = owner.removeWhileEnabled(cache, key) }
            // 换了歌、缓存设为 0 或缓存正忙，剩下的都留着
            if (!keyRemoved) break
            removed++
            freedBytes += bytes
        }
        return IdleAudioRemoval(removed, freedBytes, hasMore = removed < keys.size)
    }

    /** 清理期间换了歌就不再删，否则可能删掉刚开始放的那首 */
    private fun removeUnlessTrackChanged(plan: StorageCacheRetentionPlan, remove: () -> Unit): Boolean =
        synchronized(storageCachePlaybackLock) {
            if (playbackAttempt.requestToken != plan.requestToken || nowPlaying.currentSong.value?.stableKey() != plan.currentSongKey) {
                false
            } else {
                remove()
                true
            }
        }

    private suspend fun loadRetainedStorageCacheSongs(count: Int): List<SongItem>? {
        if (count <= 0) return emptyList()
        val history = historyRepo()
        if (!history.awaitInitialized()) return null
        return selectRetainedCacheSongs(history.historyFlow.value.map { it.toSongItem() }, count)
    }

    private suspend fun snapshotStorageCacheRetention(
        recentSongs: List<SongItem>,
        retainRecentSongs: Int
    ): StorageCacheRetentionPlan = withContext(Dispatchers.Main.immediate) {
        val mediaUri = if (engine.isPlayerInitialized()) engine.player.currentMediaItem?.localConfiguration?.uri?.toString() else null
        StorageCacheRetentionPlan(
            recentSongs = recentSongs,
            currentSong = nowPlaying.currentSong.value,
            protectedKeys = setOfNotNull(urlCache.currentPlaybackCacheKeyForRecovery(), currentMedia.mediaUrl.value, mediaUri),
            requestToken = playbackAttempt.requestToken,
            preserveUnmapped = retainRecentSongs > 0
        )
    }
}
