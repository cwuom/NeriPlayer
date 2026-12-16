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
import moe.ouom.neriplayer.core.player.url.matchesCachedContentLength
import moe.ouom.neriplayer.core.player.url.readCachedPlaybackDescriptor
import moe.ouom.neriplayer.core.player.url.toPlaybackAudioInfo

internal data class MediaCacheMigrationResult(
    val copiedResources: Int = 0,
    val skippedResources: Int = 0,
    val failedResources: Int = 0,
    val copiedBytes: Long = 0L
)

private data class RetainedMediaCacheResource(
    val key: String,
    val length: Long,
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

private fun Cache.retainedMediaCacheResource(key: String): RetainedMediaCacheResource? {
    val metadata = getContentMetadata(key) as? DefaultContentMetadata ?: return null
    if (metadata.contains(CACHED_PLAYBACK_CACHE_UNSAFE_METADATA_KEY)) return null
    val descriptor = readCachedPlaybackDescriptor(key) ?: return null
    if (descriptor.toPlaybackAudioInfo { "" } == null) return null
    val length = ContentMetadata.getContentLength(metadata)
    if (length <= 0L || !descriptor.matchesCachedContentLength(length) || !isCached(key, 0L, length)) return null
    val spans = getCachedSpans(key).toList()
    if (spans.any { it.file?.length() != it.length }) return null
    return RetainedMediaCacheResource(key, length, metadata, spans)
}

private suspend fun copyRetainedMediaCacheResource(
    primary: Cache,
    legacy: Cache,
    resource: RetainedMediaCacheResource,
    buffer: ByteArray,
    canImportResource: (Long) -> Boolean,
    shouldContinue: () -> Boolean
): Boolean {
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
