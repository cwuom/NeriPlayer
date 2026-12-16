@file:androidx.annotation.OptIn(
    markerClass = [androidx.media3.common.util.UnstableApi::class, androidx.media3.common.util.ExperimentalApi::class]
)

package moe.ouom.neriplayer.core.player.lifecycle

import coil.Coil
import kotlinx.coroutines.Dispatchers
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.logging.logFailure
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.playback.localizedPlaybackString
import moe.ouom.neriplayer.data.settings.storage.CacheSizePolicy

internal class PlaybackCacheClearing(
    private val engine: PlayerEngineHandles
) {
    suspend fun clearCacheImpl(
        clearAudio: Boolean = true,
        clearImage: Boolean = true
    ): Pair<Boolean, String> {
        return kotlinx.coroutines.withContext(Dispatchers.IO) {
            try {
                val audio = if (clearAudio) clearMediaCacheResources() else MediaCacheClearCount()
                val imagesCleared = !clearImage || clearImageCaches()
                NPLogger.d(
                    "NERI-Player",
                    "Cache Clear: removed ${audio.removed} resources through SimpleCache, " +
                        "failed=${audio.failed}, imagesCleared=$imagesCleared."
                )
                cacheClearResult(audio, clearImage, imagesCleared)
            } catch (e: Exception) {
                NPLogger.e("NERI-Player", "Clear cache failed", e)
                Pair(
                    false,
                    localizedPlaybackString(
                        engine.application,
                        CoreCommonR.string.toast_cache_clear_error,
                        arrayOf(e.message ?: "Unknown")
                    )
                )
            }
        }
    }

    private suspend fun clearMediaCacheResources(): MediaCacheClearCount {
        val mediaCache = engine.awaitPlaybackMediaCache() ?: return MediaCacheClearCount()
        var removed = 0
        var failed = 0
        HashSet(mediaCache.keys).forEach { key ->
            val removal = runCatching { mediaCache.removeResource(key) }
            if (removal.isSuccess) removed++ else failed++
            if (failed == 1) removal.logFailure("NERI-Player") { "Remove cached audio failed, first key=$key" }
        }
        return MediaCacheClearCount(removed, failed)
    }

    /** 通过 Coil 自己的缓存接口清理，避免绕过正在使用的磁盘缓存日志，内存里的图片也一起清掉 */
    @OptIn(coil.annotation.ExperimentalCoilApi::class)
    private fun clearImageCaches(): Boolean = runCatching {
        val imageLoader = Coil.imageLoader(engine.application)
        imageLoader.memoryCache?.clear()
        imageLoader.diskCache?.clear()
    }.onFailure { NPLogger.w("NERI-Player", "Clear image cache failed", it) }.isSuccess

    private fun cacheClearResult(
        audio: MediaCacheClearCount,
        clearImage: Boolean,
        imagesCleared: Boolean
    ): Pair<Boolean, String> {
        val (success, messageRes) = cacheClearOutcome(audio, clearImage, imagesCleared)
        return Pair(success, localizedPlaybackString(engine.application, messageRes))
    }
}

internal data class MediaCacheClearCount(val removed: Int = 0, val failed: Int = 0)

/** 任何一项没删掉都报告部分失败，避免设置页把未完成的清理显示成成功 */
internal fun cacheClearOutcome(
    audio: MediaCacheClearCount,
    clearImage: Boolean,
    imagesCleared: Boolean
): Pair<Boolean, Int> {
    val success = audio.failed == 0 && imagesCleared
    val messageRes = when {
        !success -> CoreCommonR.string.cache_clear_partial
        audio.removed > 0 || clearImage -> CoreCommonR.string.cache_clear_complete
        else -> CoreCommonR.string.settings_cache_empty
    }
    return success to messageRes
}

internal fun shouldUsePlaybackMediaCache(maxCacheSize: Long): Boolean {
    if (maxCacheSize > 0) return true
    return maxCacheSize == CacheSizePolicy.UNLIMITED_CACHE_SIZE_BYTES
}
