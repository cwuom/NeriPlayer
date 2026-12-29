@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package moe.ouom.neriplayer.core.player.lifecycle

import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheSpan
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.DefaultContentMetadata
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.url.CACHED_PLAYBACK_CACHE_UNSAFE_METADATA_KEY
import moe.ouom.neriplayer.core.player.url.listenTogetherQualityRank
import moe.ouom.neriplayer.core.player.url.matchesCachedContentLength
import moe.ouom.neriplayer.core.player.url.readCachedPlaybackDescriptor
import moe.ouom.neriplayer.core.player.url.toPlaybackAudioInfo
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioInfo
import moe.ouom.neriplayer.data.settings.storage.CacheSizePolicy

internal data class MediaCacheMigrationResult(
    val copiedResources: Int = 0,
    val skippedResources: Int = 0,
    val failedResources: Int = 0,
    val copiedBytes: Long = 0L
)

private data class RetainedMediaCacheResource(
    val key: String,
    val length: Long,
    val audio: PlaybackAudioInfo,
    val metadata: DefaultContentMetadata,
    val spans: List<CacheSpan>
)

internal suspend fun migrateRetainedMediaCacheResources(
    primary: Cache,
    legacy: Cache,
    canImportResource: (Long) -> Boolean = { true },
    shouldContinue: () -> Boolean = { true }
): MediaCacheMigrationResult {
    if (primary === legacy) return MediaCacheMigrationResult()
    var copied = 0
    var skipped = 0
    var failed = 0
    var copiedBytes = 0L
    val buffer = ByteArray(64 * 1024)
    for (key in legacy.keys.toList()) {
        ensureMediaCacheMigrationActive(shouldContinue)
        try {
            val resource = legacy.retainedMediaCacheResource(key)
            if (resource == null || !copyRetainedMediaCacheResource(primary, legacy, resource, buffer, canImportResource, shouldContinue)) {
                skipped++
            } else {
                copied++
                copiedBytes += resource.length
            }
            if (resource != null) primary.dropReplaced(legacy, resource)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            failed++
            // 几千个资源可能因同一原因失败，堆栈只留第一个，总数由调用方汇总
            if (failed == 1) NPLogger.w("NERI-PlayerManager", "retained media cache import failed; original store preserved", error)
        }
    }
    return MediaCacheMigrationResult(copied, skipped, failed, copiedBytes)
}

/** 搬进来的歌算最新的，放不下还硬搬会挤掉新库里真正常听的；[limit] 为零表示用户关了缓存 */
internal fun fitsWithoutEviction(limit: Long, used: Long, length: Long): Boolean =
    limit == CacheSizePolicy.UNLIMITED_CACHE_SIZE_BYTES || (limit > 0L && length <= limit - used)

/**
 * 新库已有完整的一份，旧库那份才不会再被读到。
 * 键名是用户选的音质，存的可能是降级后的音频，所以旧库那份更好时留着
 */
private fun Cache.replaces(resource: RetainedMediaCacheResource): Boolean {
    val own = retainedMediaCacheResource(resource.key) ?: return false
    val ownRank = listenTogetherQualityRank(own.audio.source, own.audio.qualityKey) ?: return own.length == resource.length
    val otherRank = listenTogetherQualityRank(resource.audio.source, resource.audio.qualityKey)
    return own.audio.source == resource.audio.source && otherRank != null && ownRank >= otherRank
}

/** 上次搬到一半进程就没了：留下的半份和旧库的记录完全一样，删掉才能重搬；正有人续写或删了也放不下时不动 */
private fun Cache.dropInterruptedImport(
    resource: RetainedMediaCacheResource,
    canImportResource: (Long) -> Boolean
): Unit = synchronized(this) {
    if (getContentMetadata(resource.key) != resource.metadata) return
    val imported = getCachedLength(resource.key, 0L, resource.length).coerceAtLeast(0L)
    if (imported >= resource.length) return
    if (!canImportResource(resource.length - getCachedBytes(resource.key, 0L, resource.length))) return
    val rest = startReadWriteNonBlocking(resource.key, imported, resource.length - imported) ?: return
    try {
        // 锁会在下一段已缓存的内容前截断：没锁住整个剩余部分，说明后面还有内容，可能正有人在写
        if (rest.length == resource.length - imported) removeResource(resource.key)
    } finally {
        releaseHoleSpan(rest)
    }
}

/**
 * 搬完就从旧库删掉：否则一首歌占两份空间，新库淘汰它之后下次启动又会搬回来。
 * 确认和删除要在新库的同一把锁里，中间不能插进一次淘汰，否则两边都没了
 */
private fun Cache.dropReplaced(legacy: Cache, resource: RetainedMediaCacheResource) {
    synchronized(this) {
        if (!replaces(resource)) return
        runCatching { legacy.removeResource(resource.key) }.onFailure { error ->
            NPLogger.w("NERI-PlayerManager", "imported audio could not be removed from the old store: key=${resource.key}", error)
        }
    }
}

private fun Cache.retainedMediaCacheResource(key: String): RetainedMediaCacheResource? {
    val metadata = getContentMetadata(key) as? DefaultContentMetadata ?: return null
    if (metadata.contains(CACHED_PLAYBACK_CACHE_UNSAFE_METADATA_KEY)) return null
    val descriptor = readCachedPlaybackDescriptor(key) ?: return null
    val audio = descriptor.toPlaybackAudioInfo { "" } ?: return null
    val length = ContentMetadata.getContentLength(metadata)
    if (length <= 0L || !descriptor.matchesCachedContentLength(length) || !isCached(key, 0L, length)) return null
    val spans = getCachedSpans(key).toList()
    if (spans.any { it.file?.length() != it.length }) return null
    return RetainedMediaCacheResource(key, length, audio, metadata, spans)
}

private suspend fun copyRetainedMediaCacheResource(
    primary: Cache,
    legacy: Cache,
    resource: RetainedMediaCacheResource,
    buffer: ByteArray,
    canImportResource: (Long) -> Boolean,
    shouldContinue: () -> Boolean
): Boolean {
    primary.dropInterruptedImport(resource, canImportResource)
    val hole = synchronized(primary) {
        // 已有元数据也可能属于正在解析的播放请求，迁移不能抢占该 key
        if (!canImportResource(resource.length) || resource.key in primary.keys) null
        else primary.startReadWriteNonBlocking(resource.key, 0L, resource.length)?.also { reserved ->
            try {
                primary.applyContentMetadataMutations(resource.key, resource.metadata.asMutations())
            } catch (error: Exception) {
                finishRetainedMediaCacheImport(primary, resource, reserved, null)
                throw error
            }
        }
    } ?: return false
    var staging: File? = null
    try {
        ensureMediaCacheMigrationActive(shouldContinue)
        val output = synchronized(primary) {
            // 无法完整保留的资源不能先驱逐现有音频，容量也可能在复制前刚被调低
            if (canImportResource(resource.length)) primary.startFile(resource.key, 0L, resource.length) else null
        } ?: return false
        staging = output
        copyRetainedMediaCacheSpans(resource, output, buffer, shouldContinue)
        ensureMediaCacheMigrationActive(shouldContinue)
        return synchronized(primary) {
            if (!shouldContinue() || !canImportResource(resource.length) ||
                primary.getContentMetadata(resource.key) != resource.metadata ||
                legacy.getContentMetadata(resource.key) != resource.metadata ||
                !legacy.isCached(resource.key, 0L, resource.length)
            ) false
            else {
                primary.commitFile(output, resource.length)
                primary.isCached(resource.key, 0L, resource.length)
            }
        }
    } finally {
        finishRetainedMediaCacheImport(primary, resource, hole, staging)
    }
}

private suspend fun copyRetainedMediaCacheSpans(
    resource: RetainedMediaCacheResource,
    output: File,
    buffer: ByteArray,
    shouldContinue: () -> Boolean
) {
    FileOutputStream(output).use { destination ->
        var position = 0L
        for (span in resource.spans) {
            if (position >= resource.length) break
            if (span.position > position) throw IOException("retained media cache contains a gap")
            val offset = (position - span.position).coerceAtLeast(0L)
            val count = minOf(span.length - offset, resource.length - position)
            if (count <= 0L) continue
            FileInputStream(requireNotNull(span.file)).use { source ->
                source.channel.position(offset)
                copyRetainedMediaCacheBytes(source, destination, count, buffer, shouldContinue)
            }
            position += count
        }
        if (position != resource.length) throw IOException("retained media cache ended before its declared length")
        destination.fd.sync()
    }
}

private suspend fun copyRetainedMediaCacheBytes(
    source: FileInputStream,
    destination: FileOutputStream,
    count: Long,
    buffer: ByteArray,
    shouldContinue: () -> Boolean
) {
    var remaining = count
    while (remaining > 0L) {
        ensureMediaCacheMigrationActive(shouldContinue)
        val read = source.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
        if (read < 0) throw IOException("retained media cache span was truncated")
        destination.write(buffer, 0, read)
        remaining -= read
    }
}

private fun finishRetainedMediaCacheImport(
    primary: Cache,
    resource: RetainedMediaCacheResource,
    hole: CacheSpan,
    staging: File?
) {
    runCatching {
        synchronized(primary) {
            val spans = primary.getCachedSpans(resource.key)
            if (staging != null && spans.none { it.file == staging }) staging.delete()
            val currentMetadata = primary.getContentMetadata(resource.key)
            val replacementMetadata = (currentMetadata as? DefaultContentMetadata)?.takeIf {
                spans.isEmpty() && it != resource.metadata && it.entrySet().isNotEmpty()
            }
            if (spans.isEmpty() && currentMetadata == resource.metadata) {
                val remove = ContentMetadataMutations()
                resource.metadata.entrySet().forEach { remove.remove(it.key) }
                primary.applyContentMetadataMutations(resource.key, remove)
            }
            primary.releaseHoleSpan(hole)
            // SimpleCache 释放空 span 的锁时会删除该 key，保留解析器刚发布的新身份
            if (replacementMetadata != null) {
                primary.applyContentMetadataMutations(resource.key, replacementMetadata.asMutations())
            }
        }
    }.onFailure { error ->
        NPLogger.w("NERI-PlayerManager", "retained cache import cleanup deferred; original store preserved", error)
        runCatching { primary.releaseHoleSpan(hole) }
    }
}

private fun DefaultContentMetadata.asMutations(): ContentMetadataMutations = ContentMetadataMutations().also { mutations ->
    entrySet().forEach { mutations.set(it.key, it.value) }
}

private suspend fun ensureMediaCacheMigrationActive(shouldContinue: () -> Boolean) {
    currentCoroutineContext().ensureActive()
    if (!shouldContinue()) throw CancellationException("media cache owner changed during import")
}
