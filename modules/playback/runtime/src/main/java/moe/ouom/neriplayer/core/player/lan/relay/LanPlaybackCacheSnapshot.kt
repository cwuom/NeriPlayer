@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.lan.relay

import android.net.Uri
import androidx.media3.datasource.DataSourceInputStream
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.ContentMetadata
import java.io.File
import java.io.InputStream
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.url.CACHED_PLAYBACK_CACHE_UNSAFE_METADATA_KEY
import moe.ouom.neriplayer.core.player.url.CachedPlaybackDescriptor
import moe.ouom.neriplayer.core.player.url.inspectCachedResourceSpans
import moe.ouom.neriplayer.core.player.url.matches
import moe.ouom.neriplayer.core.player.url.matchesCachedContentLength
import moe.ouom.neriplayer.core.player.url.readCachedPlaybackDescriptor
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioInfo

internal object LanPlaybackCacheSnapshot {
    private data class SpanVersion(val position: Long, val length: Long, val path: String, val modified: Long)
    private data class CacheVersion(val descriptor: CachedPlaybackDescriptor, val length: Long, val spans: List<SpanVersion>)

    suspend fun create(
        cache: Cache,
        key: String,
        directory: File,
        audioInfo: PlaybackAudioInfo,
        expectedContentLength: Long?,
        representationIdentity: String?,
        isCurrent: () -> Boolean,
        onProgress: (Long, Long?) -> Unit = { _, _ -> },
    ): LanCompleteAudioSnapshot? {
        var completed: LanCompleteAudioSnapshot? = null
        try {
            return withContext(Dispatchers.IO) {
                val before = version(cache, key, audioInfo, expectedContentLength, representationIdentity, isCurrent)
                    ?: return@withContext null
                val source = AtomicReference<InputStream?>()
                var retained = false
                try {
                    val ready = LanCompleteAudioSnapshot.create(directory, before.length, {
                        val dataSource = CacheDataSource.Factory().setCache(cache)
                            .setUpstreamDataSourceFactory(null).createDataSource()
                        val spec = DataSpec.Builder().setUri(Uri.EMPTY).setKey(key).setLength(before.length).build()
                        val input = DataSourceInputStream(dataSource, spec)
                        source.set(input)
                        readProgressivePrefix(input).also(source::set)
                    }, { source.getAndSet(null)?.close() }, onProgress)
                    completed = ready
                    currentCoroutineContext().ensureActive()
                    if (version(cache, key, audioInfo, expectedContentLength, representationIdentity, isCurrent) != before) {
                        return@withContext null
                    }
                    retained = true
                    ready
                } finally {
                    try { source.getAndSet(null)?.close() }
                    finally { if (!retained) { completed?.close(); completed = null } }
                }
            }
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable + Dispatchers.IO) { completed?.close() }
            throw cancelled
        } catch (error: Exception) {
            withContext(NonCancellable + Dispatchers.IO) { completed?.close() }
            currentCoroutineContext().ensureActive()
            if (error.message == "LOCAL_STORAGE" || error.message == "MEMORY_LIMIT") {
                NPLogger.i("LAN-CacheSnapshot", "snapshot unavailable code=${error.message}")
            } else {
                NPLogger.fallback("LAN-CacheSnapshot", "snapshot failed, relay upstream instead", error)
            }
            return null
        }
    }

    private fun version(
        cache: Cache, key: String, audioInfo: PlaybackAudioInfo, expectedContentLength: Long?,
        representationIdentity: String?, isCurrent: () -> Boolean,
    ): CacheVersion? {
        if (key.isBlank() || !isCurrent() || !progressiveMediaType(audioInfo.mimeType.orEmpty())) return null
        val metadata = cache.getContentMetadata(key)
        if (metadata.get(CACHED_PLAYBACK_CACHE_UNSAFE_METADATA_KEY, "") == "1") return null
        val length = ContentMetadata.getContentLength(metadata)
        val descriptor = cache.readCachedPlaybackDescriptor(key) ?: return null
        if (!descriptor.matches(audioInfo, expectedContentLength, representationIdentity) ||
            !descriptor.matchesCachedContentLength(length)) return null
        val spans = cache.getCachedSpans(key)
        if (!inspectCachedResourceSpans(spans, length).isComplete) return null
        val identity = spans.map { span ->
            val file = span.file ?: return null
            SpanVersion(span.position, span.length, file.absolutePath, file.lastModified())
        }
        return CacheVersion(descriptor, length, identity)
    }
}
