package moe.ouom.neriplayer.ui.util

import moe.ouom.neriplayer.data.identity.stableKey
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import android.os.SystemClock
import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.player.download.AudioDownloadManager
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.local.media.CustomSongCoverStorage
import moe.ouom.neriplayer.data.local.media.LocalMediaSupport
import moe.ouom.neriplayer.data.local.media.isMediaStoreCoverReference
import moe.ouom.neriplayer.data.local.media.isUsableCoverReference
import moe.ouom.neriplayer.data.local.media.isLocalSong
import moe.ouom.neriplayer.data.local.storage.LocalAssetInvalidationBus
import moe.ouom.neriplayer.data.local.media.displayCoverUrl
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.identity.playbackVisualKey
import moe.ouom.neriplayer.data.identity.playbackVisualKeyAliases
import moe.ouom.neriplayer.data.model.stableKey
import java.util.LinkedHashMap
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
internal val coverProbeDispatcher = Dispatchers.IO.limitedParallelism(4)
@OptIn(ExperimentalCoroutinesApi::class)
internal val embeddedCoverResolutionDispatcher = Dispatchers.IO.limitedParallelism(2)
private const val UI_COVER_MEMORY_CACHE_LIMIT = 2048

private const val COVER_PERF_LOG_LIMIT = 48
private const val COVER_SLOW_LOG_THRESHOLD_MS = 120L
private const val FAST_COVER_PROBE_CACHE_LIMIT = 2048
private const val FAST_COVER_PROBE_TTL_MS = 900L

// 找到的封面每次用之前还会确认文件在不在，应用自己的改动会换掉键，不用每次滑回来都重新翻目录
private const val FOUND_COVER_PROBE_TTL_MS = 15_000L
private val coverPerfLogCount = AtomicInteger()
private data class FastCoverProbeCacheEntry(
    val coverUrl: String?,
    val checkedAtMs: Long
)

private val fastCoverProbeCache = object : LinkedHashMap<String, FastCoverProbeCacheEntry>(
    FAST_COVER_PROBE_CACHE_LIMIT,
    0.75f,
    true
) {
    override fun removeEldestEntry(
        eldest: MutableMap.MutableEntry<String, FastCoverProbeCacheEntry>
    ): Boolean = size > FAST_COVER_PROBE_CACHE_LIMIT
}

private val resolvedCoverMemoryCache = object : LinkedHashMap<String, String>(
    UI_COVER_MEMORY_CACHE_LIMIT,
    0.75f,
    true
) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>): Boolean {
        return size > UI_COVER_MEMORY_CACHE_LIMIT
    }
}

internal fun shouldResolveSlowLocalCoverFallback(
    resolveLocalFallback: Boolean
): Boolean = resolveLocalFallback

internal fun shouldResolveEmbeddedCoverFallback(
    resolveLocalFallback: Boolean,
    allowEmbeddedCoverFallback: Boolean
): Boolean = shouldResolveSlowLocalCoverFallback(resolveLocalFallback) &&
    allowEmbeddedCoverFallback

internal fun String?.normalizedCoverReference(): String? = this?.trim()?.takeIf(String::isNotBlank)

internal fun SongItem?.hasKnownEmptyLocalCover(): Boolean = this != null &&
    isLocalSong() && originalCoverUrl == "" && listOf(coverUrl, customCoverUrl).all { it.isNullOrBlank() }

internal fun shouldProbeFastLocalCoverCandidate(
    isLocalSong: Boolean,
    immediateCover: String?,
    hasDownloadedCover: Boolean = false
): Boolean = isLocalSong || hasDownloadedCover || immediateCover.isNullOrBlank()

internal fun shouldAllowRemoteCoverFallback(
    isLocalSong: Boolean,
    hasExplicitCustomCover: Boolean = false
): Boolean = !isLocalSong || hasExplicitCustomCover

internal fun isAllowedCoverCandidate(
    reference: String?,
    allowRemoteCoverFallback: Boolean = true
): Boolean {
    val normalized = reference.normalizedCoverReference() ?: return false
    if (isMediaStoreCoverReference(normalized)) return false
    return allowRemoteCoverFallback || !CustomSongCoverStorage.isRemoteReference(normalized)
}

internal fun SongItem.allowsRemoteCoverFallback(): Boolean = shouldAllowRemoteCoverFallback(
    isLocalSong = isLocalSong(),
    hasExplicitCustomCover = customCoverUrl.normalizedCoverReference()
        ?.let(CustomSongCoverStorage::isRemoteReference) == true
)

internal fun resolvePrevalidatedCoverCandidate(
    primaryCoverUrl: String?,
    fallbackCoverUrl: String?,
    allowRemoteCoverFallback: Boolean = true
): String? {
    if (!allowRemoteCoverFallback) return null
    val candidate = primaryCoverUrl.normalizedCoverReference()
        ?: fallbackCoverUrl.normalizedCoverReference()
    return candidate?.takeIf(CustomSongCoverStorage::isRemoteReference)
}

private fun isPotentialCoverReference(reference: String): Boolean {
    val normalized = reference.trim()
    if (normalized.isEmpty()) return false
    if (
        normalized.startsWith("https://", ignoreCase = true) ||
        normalized.startsWith("http://", ignoreCase = true) ||
        normalized.startsWith("content://", ignoreCase = true) ||
        normalized.startsWith("file://", ignoreCase = true)
    ) {
        return true
    }
    return normalized.startsWith("/")
}

internal fun resolveImmediateCoverCandidate(
    primaryCoverUrl: String?,
    fallbackCoverUrl: String?,
    allowRemoteCoverFallback: Boolean = true
): String? = primaryCoverUrl.immediateCoverCandidate(allowRemoteCoverFallback)
    ?: fallbackCoverUrl.immediateCoverCandidate(allowRemoteCoverFallback)

private fun String?.immediateCoverCandidate(allowRemoteCoverFallback: Boolean): String? =
    this?.trim()?.takeIf {
        isPotentialCoverReference(it) && isAllowedCoverCandidate(it, allowRemoteCoverFallback)
    }

internal fun retainCoverDuringResolution(
    currentCover: String?,
    resolvedCover: String?
): String? {
    return resolvedCover?.takeIf(String::isNotBlank) ?: currentCover
}

internal fun finishCoverResolution(
    currentCover: String?,
    resolvedCover: String?,
    resolutionComplete: Boolean,
    currentCoverUsable: Boolean? = null
): String? {
    if (!resolutionComplete) {
        return retainCoverDuringResolution(currentCover, resolvedCover)
    }
    return resolvedCover?.takeIf(String::isNotBlank)
        ?: when (currentCoverUsable) {
            false -> null
            else -> currentCover
        }
}

@Composable
fun rememberSongDisplayCoverUrl(
    song: SongItem?,
    resolveLocalFallback: Boolean = true
): String? {
    val songRevisionKey = song?.stableKey().orEmpty()
    val songRevisionFlow = remember(songRevisionKey) {
        LocalAssetInvalidationBus.revisionFlow(songRevisionKey)
    }
    val songRevision by songRevisionFlow.collectAsStateWithLifecycle(
        initialValue = LocalAssetInvalidationBus.currentSongRevision(songRevisionKey)
    )
    val rootGeneration by LocalAssetInvalidationBus.rootGenerationFlow
        .collectAsStateWithLifecycle()
    return rememberSongDisplayCoverUrl(
        song = song,
        resolveLocalFallback = resolveLocalFallback,
        downloadPresenceVersion = 0,
        localAssetGeneration = "$rootGeneration:$songRevision"
    )
}

@Composable
internal fun rememberSongDisplayCoverUrl(
    song: SongItem?,
    resolveLocalFallback: Boolean,
    downloadPresenceVersion: Int,
    allowEmbeddedCoverFallback: Boolean = true,
    localAssetGeneration: String? = null
): String? {
    if (song.hasKnownEmptyLocalCover()) return null
    val context = LocalContext.current
    val appContext = remember(context) { context.applicationContext }
    val localCoverReference = remember(song, downloadPresenceVersion, localAssetGeneration) {
        song?.let(AudioDownloadManager::peekLocalCoverUri)
    }
    val songDisplayKey = remember(song, localCoverReference) {
        song?.coverDisplayCacheKey(localCoverReference)
    }
    val songVisualAliases = remember(song) {
        song?.playbackVisualKeyAliases().orEmpty()
    }
    val songStateKey = remember(song) {
        song?.coverDisplayStateKey()
    }
    val songKey = remember(song, localCoverReference) {
        song?.coverResolutionKey(localCoverReference)
    }
    val localReferenceRevisionKey = remember(song, localCoverReference) {
        listOf(
            song?.mediaUri.orEmpty(),
            song?.localFilePath.orEmpty(),
            song?.localFileName.orEmpty(),
            localCoverReference.orEmpty()
        ).joinToString("|")
    }
    val allowRemoteCoverFallback = song?.allowsRemoteCoverFallback() ?: true
    val effectiveGeneration = localAssetGeneration ?: "global=$downloadPresenceVersion"
    val probeGeneration = effectiveGeneration.hashCode()
    val resolvedCacheKey = versionedCoverCacheKey(songDisplayKey, effectiveGeneration)
    val stableCoverValidationKey = "$effectiveGeneration|$localReferenceRevisionKey"
    val stableCachedCover = cachedStableResolvedCover(
        aliases = songVisualAliases,
        validationKey = stableCoverValidationKey,
        allowRemoteCoverFallback = allowRemoteCoverFallback
    )
    val latestSongDisplayKey by rememberUpdatedState(songDisplayKey)
    val latestSongKey by rememberUpdatedState(songKey)
    val latestReferenceRevisionKey by rememberUpdatedState(localReferenceRevisionKey)
    var coverUrl by remember(songStateKey) {
        val cachedCover = cachedResolvedCover(resolvedCacheKey)
            ?.takeIf { isAllowedCoverCandidate(it, allowRemoteCoverFallback) }
        val explicitSongCover = song?.displayCoverUrl()
            ?.trim()
            ?.takeIf(String::isNotBlank)
            ?.takeIf { isAllowedCoverCandidate(it, allowRemoteCoverFallback) }
        mutableStateOf(
            resolveImmediateCoverCandidate(
                primaryCoverUrl = cachedCover ?: explicitSongCover ?: stableCachedCover,
                fallbackCoverUrl = song?.originalCoverUrl,
                allowRemoteCoverFallback = allowRemoteCoverFallback
            )
        )
    }

    fun isCurrentResolution(): Boolean {
        return latestSongDisplayKey == songDisplayKey &&
            latestSongKey == songKey &&
            latestReferenceRevisionKey == localReferenceRevisionKey
    }

    fun rememberStableCover(cover: String?) {
        if (
            cover.isNullOrBlank() ||
                !isAllowedCoverCandidate(cover, allowRemoteCoverFallback) ||
                !isCurrentResolution()
        ) {
            return
        }
        rememberStableResolvedCover(
            aliases = songVisualAliases,
            coverUrl = cover,
            validationKey = stableCoverValidationKey
        )
    }

    LaunchedEffect(
        songDisplayKey,
        songKey,
        localReferenceRevisionKey,
        appContext,
        effectiveGeneration,
        resolveLocalFallback,
        allowEmbeddedCoverFallback,
        allowRemoteCoverFallback
    ) {
        val startedAt = SystemClock.elapsedRealtime()
        var resolutionStage = "none"
        if (song == null) {
            if (isCurrentResolution()) {
                coverUrl = null
            }
            return@LaunchedEffect
        }

        val rawImmediateCover = song.displayCoverUrl()
        var currentCoverValidated = false
        val prevalidatedCover = resolvePrevalidatedCoverCandidate(
            primaryCoverUrl = rawImmediateCover,
            fallbackCoverUrl = song.originalCoverUrl,
            allowRemoteCoverFallback = allowRemoteCoverFallback
        )
        if (!prevalidatedCover.isNullOrBlank()) {
            resolutionStage = "song-pending"
            rememberResolvedCover(resolvedCacheKey, prevalidatedCover)
            rememberStableCover(prevalidatedCover)
            if (isCurrentResolution()) {
                coverUrl = prevalidatedCover
            }
            currentCoverValidated = true
        }
        val immediateCover = withContext(coverProbeDispatcher) {
            rawImmediateCover
                ?.takeIf { isAllowedCoverCandidate(it, allowRemoteCoverFallback) }
                ?.takeIf { isUsableCoverReference(appContext, it) }
        }
        currentCoroutineContext().ensureActive()
        if (!isCurrentResolution()) return@LaunchedEffect
        val immediateCandidate = resolveImmediateCoverCandidate(
            primaryCoverUrl = rawImmediateCover,
            fallbackCoverUrl = null,
            allowRemoteCoverFallback = allowRemoteCoverFallback
        )
        if (!immediateCandidate.isNullOrBlank() && immediateCover != null &&
            (coverUrl.isNullOrBlank() || prevalidatedCover == immediateCandidate)
        ) {
            resolutionStage = resolutionStage.takeUnless { it == "none" } ?: "song"
            coverUrl = immediateCandidate
            rememberStableCover(immediateCandidate)
            currentCoverValidated = true
        }
        val memoryCover = cachedResolvedCover(resolvedCacheKey)
        val prevalidatedMemoryCover = immediateCover
            ?: resolvePrevalidatedCoverCandidate(
                primaryCoverUrl = rawImmediateCover,
                fallbackCoverUrl = memoryCover,
                allowRemoteCoverFallback = allowRemoteCoverFallback
            )
        if (!prevalidatedMemoryCover.isNullOrBlank()) {
            coverUrl = prevalidatedMemoryCover
            rememberStableCover(prevalidatedMemoryCover)
            currentCoverValidated = true
        }
        val cachedCover = withContext(coverProbeDispatcher) {
            if (
                shouldProbeFastLocalCoverCandidate(
                    isLocalSong = song.isLocalSong(),
                    immediateCover = immediateCover,
                    hasDownloadedCover = !localCoverReference.isNullOrBlank()
                )
            ) {
                resolveCachedSongDisplayCoverUrl(
                    context = appContext,
                    song = song,
                    probeGeneration = probeGeneration,
                    allowRemoteCoverFallback = allowRemoteCoverFallback,
                    localCoverReference = localCoverReference
                )
            } else {
                memoryCover
                    ?.takeIf { isAllowedCoverCandidate(it, allowRemoteCoverFallback) }
                    ?.takeIf { isUsableCoverReference(appContext, it) }
                    ?: immediateCover
            }
        }
        currentCoroutineContext().ensureActive()
        if (!isCurrentResolution()) return@LaunchedEffect
        if (!cachedCover.isNullOrBlank()) {
            resolutionStage = when {
                cachedCover == memoryCover -> "memory"
                cachedCover == immediateCover -> "song"
                else -> "local-cache"
            }
            rememberResolvedCover(resolvedCacheKey, cachedCover)
            coverUrl = retainCoverDuringResolution(coverUrl, cachedCover)
            rememberStableCover(cachedCover)
            currentCoverValidated = true
        }
        if (!shouldResolveEmbeddedCoverFallback(
                resolveLocalFallback = resolveLocalFallback,
                allowEmbeddedCoverFallback = allowEmbeddedCoverFallback
            ) || (!cachedCover.isNullOrBlank() &&
                (!CustomSongCoverStorage.isRemoteReference(cachedCover) ||
                    !GlobalDownloadManager.hasDownloadedSongCached(song)))
        ) {
            if (cachedCover.isNullOrBlank() && immediateCover.isNullOrBlank()) {
                coverUrl = finishCoverResolution(
                    currentCover = coverUrl,
                    resolvedCover = null,
                    resolutionComplete = true,
                    currentCoverUsable = currentCoverValidated
                )
            }
            return@LaunchedEffect
        }

        val resolvedCover = withContext(embeddedCoverResolutionDispatcher) {
            song.displayCoverUrl(appContext, resolveLocalFallback)
                ?.takeIf { isAllowedCoverCandidate(it, allowRemoteCoverFallback) }
                ?.takeIf { isUsableCoverReference(appContext, it) }
        }
        currentCoroutineContext().ensureActive()
        if (!isCurrentResolution()) return@LaunchedEffect
        if (!resolvedCover.isNullOrBlank()) {
            resolutionStage = "fallback"
            rememberResolvedCover(resolvedCacheKey, resolvedCover)
            coverUrl = retainCoverDuringResolution(coverUrl, resolvedCover)
            rememberStableCover(resolvedCover)
        } else {
            coverUrl = finishCoverResolution(
                currentCover = coverUrl,
                resolvedCover = null,
                resolutionComplete = true,
                currentCoverUsable = currentCoverValidated
            )
        }
        logCoverResolution(
            song = song,
            stage = resolutionStage,
            startedAt = startedAt,
            immediateCover = immediateCover,
            resolvedCover = resolvedCover
        )
    }

    return coverUrl
}

private fun logCoverResolution(
    song: SongItem,
    stage: String,
    startedAt: Long,
    immediateCover: String?,
    resolvedCover: String?
) {
    val elapsedMs = SystemClock.elapsedRealtime() - startedAt
    if (elapsedMs < COVER_SLOW_LOG_THRESHOLD_MS ||
        coverPerfLogCount.getAndIncrement() >= COVER_PERF_LOG_LIMIT
    ) {
        return
    }
    NPLogger.d(
        "LocalCoverPerf",
        coverResolutionLogMessage(song, stage, elapsedMs, immediateCover, resolvedCover)
    )
}

internal fun coverResolutionLogMessage(
    song: SongItem,
    stage: String,
    elapsedMs: Long,
    immediateCover: String?,
    resolvedCover: String?
): String = "songKeyHash=${Integer.toHexString(song.stableKey().hashCode())}, " +
    "stage=$stage, elapsed=${elapsedMs}ms, " +
    "hasImmediate=${!immediateCover.isNullOrBlank()}, " +
    "hasResolved=${!resolvedCover.isNullOrBlank()}, " +
    "sourceKind=${coverSourceKind(song)}"

internal fun coverSourceKind(song: SongItem): String = when {
    song.mediaUri?.startsWith("content://", ignoreCase = true) == true -> "content"
    !song.localFilePath.isNullOrBlank() -> "file"
    else -> "metadata"
}

internal fun resolveCachedSongDisplayCoverUrl(
    context: android.content.Context,
    song: SongItem,
    probeGeneration: Int = 0,
    allowRemoteCoverFallback: Boolean = true,
    localCoverReference: String? = null
): String? {
    val effectiveLocalCoverReference = localCoverReference
        ?: AudioDownloadManager.peekLocalCoverUri(song)
    val cacheKey = fastCoverProbeCacheKey(
        song = song,
        probeGeneration = probeGeneration,
        allowRemoteCoverFallback = allowRemoteCoverFallback,
        localCoverReference = effectiveLocalCoverReference
    )
    val now = SystemClock.elapsedRealtime()
    synchronized(fastCoverProbeCache) {
        fastCoverProbeCache[cacheKey]?.let { cached ->
            if (now - cached.checkedAtMs <= fastCoverProbeTtlMs(cached.coverUrl)) {
                val cachedCover = cached.coverUrl
                if (
                    cachedCover.isNullOrBlank() ||
                        (
                            isAllowedCoverCandidate(cachedCover, allowRemoteCoverFallback) &&
                                isUsableCoverReference(context, cachedCover)
                            )
                ) {
                    return cachedCover
                }
            }
            fastCoverProbeCache.remove(cacheKey)
        }
    }

    val resolved = resolveCachedSongDisplayCoverUrlUncached(
        context = context,
        song = song,
        allowRemoteCoverFallback = allowRemoteCoverFallback,
        localCoverReference = effectiveLocalCoverReference
    )
    synchronized(fastCoverProbeCache) {
        fastCoverProbeCache[cacheKey] = FastCoverProbeCacheEntry(
            coverUrl = resolved,
            checkedAtMs = now
        )
    }
    return resolved
}

/** 没找到时只记很短一会儿，封面可能正在下载或从歌曲文件里提取 */
internal fun fastCoverProbeTtlMs(coverUrl: String?): Long =
    if (coverUrl.isNullOrBlank()) FAST_COVER_PROBE_TTL_MS else FOUND_COVER_PROBE_TTL_MS

private fun resolveCachedSongDisplayCoverUrlUncached(
    context: android.content.Context,
    song: SongItem,
    allowRemoteCoverFallback: Boolean = true,
    localCoverReference: String? = null
): String? {
    fun usable(reference: String?): String? {
        return reference
            ?.takeIf {
                it.isNotBlank() &&
                    isAllowedCoverCandidate(it, allowRemoteCoverFallback) &&
                    isFastCoverReference(it)
            }
            ?.takeIf { isUsableCoverReference(context, it) }
    }

    usable(song.customCoverUrl)?.let { return it }
    usable(localCoverReference)?.let { return it }
    if (song.isLocalSong()) {
        // sidecars are authoritative for local files and do not depend on MediaStore grants
        val nearbyCover = try {
            LocalMediaSupport.resolveNearbyCoverUri(context, song)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            if (error is SecurityException) {
                LocalMediaSupport.invalidateSafReadCaches()
                NPLogger.w(
                    "LocalCover",
                    "SAF cover probe out of scope: song=${song.stableKey()}, " +
                        "message=${error.message}"
                )
            }
            null
        }
        usable(nearbyCover)?.let { return it }
        usable(LocalMediaSupport.peekMediaStoreAlbumArtUri(context, song))?.let { return it }
        usable(LocalMediaSupport.peekCachedEmbeddedCoverUri(context, song))?.let { return it }
    }
    usable(song.displayCoverUrl())?.let { return it }
    return usable(song.originalCoverUrl)
}

internal fun fastCoverProbeCacheKey(
    song: SongItem,
    probeGeneration: Int,
    allowRemoteCoverFallback: Boolean,
    localCoverReference: String? = null
): String {
    val referenceRevision = listOf(
        song.mediaUri.orEmpty(),
        song.localFilePath.orEmpty(),
        song.localFileName.orEmpty()
    ).joinToString("|").hashCode()
    return "${song.coverResolutionKey(localCoverReference)}|${localFileProbeState(song.localFilePath)}" +
        "|reference=$referenceRevision" +
        "|downloadedCover=${localCoverReference.orEmpty()}" +
        "|generation=$probeGeneration|allowRemote=$allowRemoteCoverFallback"
}

private fun localFileProbeState(localFilePath: String?): String {
    val file = localFilePath
        ?.takeUnless { it.startsWith("content://", ignoreCase = true) }
        ?.let(::File)
        ?: return ""
    return "${file.length()}:${file.lastModified()}:${file.parentFile?.lastModified()}"
}

private val FAST_COVER_SCHEMES = arrayOf("http://", "https://", "content://")

internal fun isFastCoverReference(reference: String): Boolean {
    val normalized = reference.trim()
    if (normalized.isEmpty()) return false
    if (FAST_COVER_SCHEMES.any { normalized.startsWith(it, ignoreCase = true) }) return true
    return isFastUriCoverReference(normalized)
}

private fun isFastUriCoverReference(reference: String): Boolean {
    val uri = runCatching { reference.toUri() }.getOrNull() ?: return false
    val scheme = uri.scheme.orEmpty().lowercase()
    if (scheme.isEmpty()) return isExistingFile(reference.takeIf { it.startsWith("/") })
    return scheme != "file" || isExistingFile(uri.path)
}

private fun isExistingFile(path: String?): Boolean = path != null && File(path).isFile

internal fun cachedResolvedCover(key: String?): String? {
    if (key.isNullOrBlank()) return null
    return synchronized(resolvedCoverMemoryCache) {
        resolvedCoverMemoryCache[key]
    }
}

internal fun versionedCoverCacheKey(baseKey: String?, generation: Int): String? {
    return versionedCoverCacheKey(baseKey, generation.toString())
}

internal fun versionedCoverCacheKey(baseKey: String?, generation: String): String? {
    if (baseKey.isNullOrBlank()) return null
    return "$baseKey|generation=$generation"
}

internal fun forgetResolvedCover(key: String?) {
    if (key.isNullOrBlank()) return
    synchronized(resolvedCoverMemoryCache) {
        resolvedCoverMemoryCache.remove(key)
    }
}

internal fun rememberResolvedCover(key: String?, coverUrl: String?) {
    if (key.isNullOrBlank() || coverUrl.isNullOrBlank()) return
    synchronized(resolvedCoverMemoryCache) {
        resolvedCoverMemoryCache[key] = coverUrl
    }
}

private fun SongItem.coverResolutionKey(localCoverReference: String? = null): String {
    return listOf(
        playbackVisualKey(),
        customCoverUrl.orEmpty(),
        coverUrl.orEmpty(),
        originalCoverUrl.orEmpty(),
        localFileName.orEmpty(),
        localCoverReference.orEmpty()
    ).joinToString("|")
}

internal fun SongItem.coverDisplayCacheKey(localCoverReference: String? = null): String {
    return listOf(
        "song",
        playbackVisualKey(),
        customCoverUrl.orEmpty(),
        coverUrl.orEmpty(),
        originalCoverUrl.orEmpty(),
        localCoverReference.orEmpty()
    ).joinToString(":")
}

internal fun SongItem.coverDisplayStateKey(): String {
    return "song-state:${playbackVisualKey()}"
}
