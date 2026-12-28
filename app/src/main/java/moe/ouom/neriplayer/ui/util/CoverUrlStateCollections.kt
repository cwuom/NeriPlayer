package moe.ouom.neriplayer.ui.util

import moe.ouom.neriplayer.data.identity.stableKey
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.data.local.media.isUsableCoverReference
import moe.ouom.neriplayer.data.local.media.isLocalSong
import moe.ouom.neriplayer.data.model.playlist.LocalArtistSummary
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.local.playlist.system.LocalFilesPlaylist
import moe.ouom.neriplayer.data.local.storage.LocalAssetInvalidationBus
import moe.ouom.neriplayer.data.local.media.displayCoverUrl
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.stableKey
import java.util.LinkedHashMap
import kotlin.time.Duration.Companion.milliseconds

private const val STABLE_COVER_MEMORY_CACHE_LIMIT = 2048
private const val PLAYLIST_COVER_FALLBACK_IDLE_DELAY_MS = 96L
private const val PLAYLIST_COVER_IMMEDIATE_CANDIDATE_LIMIT = 24

private data class StableResolvedCoverEntry(
    val coverUrl: String,
    val validationKey: String
)

private val stableResolvedCoverMemoryCache = object :
    LinkedHashMap<String, StableResolvedCoverEntry>(
    STABLE_COVER_MEMORY_CACHE_LIMIT,
    0.75f,
    true
) {
    override fun removeEldestEntry(
        eldest: MutableMap.MutableEntry<String, StableResolvedCoverEntry>
    ): Boolean {
        return size > STABLE_COVER_MEMORY_CACHE_LIMIT
    }
}

internal fun shouldResolvePlaylistCoverFallback(
    resolveLocalFallback: Boolean,
    hasImmediateCover: Boolean
): Boolean = resolveLocalFallback && !hasImmediateCover

internal fun shouldKeepPlaylistForCoverResolution(
    isSystemPlaylist: Boolean,
    hasSongs: Boolean,
    hasAdditionalCoverCandidates: Boolean
): Boolean = !isSystemPlaylist || hasSongs || hasAdditionalCoverCandidates

internal fun choosePreferredPlaylistCover(
    preferredCoverUrl: String?,
    fallbackCoverUrl: String?,
    preferredCoverUsable: Boolean?
): String? {
    val fallback = fallbackCoverUrl.normalizedCoverReference()
    if (preferredCoverUsable == false) return fallback
    return preferredCoverUrl.normalizedCoverReference() ?: fallback
}

@Composable
fun rememberPlaylistDisplayCoverUrl(
    playlist: LocalPlaylist?,
    resolveLocalFallback: Boolean = true,
    additionalCoverCandidates: List<SongItem> = emptyList(),
    allowEmbeddedCoverFallback: Boolean = true,
    preferredCoverUrl: String? = null
): String? {
    val context = LocalContext.current
    val appContext = remember(context) { context.applicationContext }
    val revision = rememberCollectionCoverRevision()
    val normalizedPreferredCover = preferredCoverUrl
        ?.trim()
        ?.takeIf(String::isNotBlank)
    val effectivePlaylist = playlist?.takeUnless {
        !shouldKeepPlaylistForCoverResolution(
            isSystemPlaylist = LocalFilesPlaylist.isSystemPlaylist(it, appContext),
            hasSongs = it.songs.isNotEmpty(),
            hasAdditionalCoverCandidates = normalizedPreferredCover != null ||
                additionalCoverCandidates.isNotEmpty()
        )
    }
    val effectiveCoverCandidates = if (effectivePlaylist == null) {
        emptyList()
    } else {
        additionalCoverCandidates
    }
    val visualKey = effectivePlaylist?.coverResolutionKey(effectiveCoverCandidates, ::playlistCoverVisualSignature)
        ?.let { "$it|preferred=${normalizedPreferredCover.orEmpty()}" }
        ?: normalizedPreferredCover?.let { "preferred:$it" }
    val resolutionKey = effectivePlaylist?.let {
        playlistCoverResolutionCacheKey(it, effectiveCoverCandidates)
    }
    val cache = remember(visualKey, resolutionKey, revision) {
        CollectionCoverCache("playlist", visualKey, resolutionKey, revision)
    }
    var coverUrl by remember(visualKey, revision.root) {
        mutableStateOf(
            cache.resolved()
                ?: normalizedPreferredCover
                ?: effectivePlaylist?.customCoverUrl?.takeIf { it.isNotBlank() }
                ?: cache.previous()
        )
    }

    LaunchedEffect(
        cache,
        appContext,
        resolveLocalFallback,
        allowEmbeddedCoverFallback,
        normalizedPreferredCover
    ) {
        if (effectivePlaylist == null && normalizedPreferredCover == null) {
            coverUrl = null
            return@LaunchedEffect
        }

        if (normalizedPreferredCover != null) {
            val preferredUsable = withContext(coverProbeDispatcher) {
                isUsableCoverReference(appContext, normalizedPreferredCover)
            }
            currentCoroutineContext().ensureActive()
            if (preferredUsable) {
                if (cache.publish(normalizedPreferredCover)) {
                    coverUrl = choosePreferredPlaylistCover(
                        preferredCoverUrl = normalizedPreferredCover,
                        fallbackCoverUrl = null,
                        preferredCoverUsable = true
                    )
                }
                return@LaunchedEffect
            }
            // keep the last frame visible until a replacement is resolved or rejected
        }

        if (effectivePlaylist == null) {
            return@LaunchedEffect
        }

        val cachedCover = cache.resolved()
        if (!cachedCover.isNullOrBlank()) {
            val cacheIsUsable = withContext(coverProbeDispatcher) {
                isUsableCoverReference(appContext, cachedCover)
            }
            if (cacheIsUsable) {
                if (cache.isCurrent()) coverUrl = cachedCover
                return@LaunchedEffect
            }
        }
        val immediateCover = withContext(coverProbeDispatcher) {
            resolveImmediatePlaylistCover(
                context = appContext,
                playlist = effectivePlaylist,
                additionalCoverCandidates = effectiveCoverCandidates,
                probeGeneration = revision.downloadPresence
            )
        }
        if (!immediateCover.isNullOrBlank()) {
            if (cache.publish(immediateCover)) coverUrl = immediateCover
        }
        if (!resolveLocalFallback || !allowEmbeddedCoverFallback) {
            if (immediateCover.isNullOrBlank() && cache.publish(null)) coverUrl = null
            return@LaunchedEffect
        }
        if (
            !shouldResolvePlaylistCoverFallback(
                resolveLocalFallback = resolveLocalFallback,
                hasImmediateCover = !immediateCover.isNullOrBlank()
            )
        ) {
            return@LaunchedEffect
        }

        val resolvedCover = resolvePlaylistCoverFallbackGradually(
            context = appContext,
            playlist = effectivePlaylist,
            additionalCoverCandidates = effectiveCoverCandidates,
            probeGeneration = revision.downloadPresence
        )
        if (cache.publish(resolvedCover)) coverUrl = resolvedCover
    }

    return coverUrl
}

private suspend fun resolvePlaylistCoverFallbackGradually(
    context: android.content.Context,
    playlist: LocalPlaylist,
    additionalCoverCandidates: List<SongItem>,
    probeGeneration: Int
): String? {
    suspend fun resolveCandidates(candidates: Iterable<SongItem>): String? {
        for (song in candidates) {
            currentCoroutineContext().ensureActive()
            if (!song.isLocalSong()) continue

            val allowRemoteCoverFallback = song.allowsRemoteCoverFallback()
            val resolvedCover = withContext(embeddedCoverResolutionDispatcher) {
                resolveCachedSongDisplayCoverUrl(
                    context = context,
                    song = song,
                    probeGeneration = probeGeneration,
                    allowRemoteCoverFallback = allowRemoteCoverFallback
                ) ?: song.displayCoverUrl(context = context, resolveLocalMetadataFallback = true)
                    ?.takeIf { isAllowedCoverCandidate(it, allowRemoteCoverFallback) }
                    ?.takeIf { isUsableCoverReference(context, it) }
            }
            currentCoroutineContext().ensureActive()
            if (!resolvedCover.isNullOrBlank()) return resolvedCover

            // 每个候选之间留出时间，避免无封面的大歌单持续占用 CPU 和内存
            delay(PLAYLIST_COVER_FALLBACK_IDLE_DELAY_MS.milliseconds)
        }
        return null
    }

    return resolveCandidates(playlist.songs)
        ?: resolveCandidates(additionalCoverCandidates)
}

private fun resolveImmediatePlaylistCover(
    context: android.content.Context,
    playlist: LocalPlaylist,
    additionalCoverCandidates: List<SongItem>,
    probeGeneration: Int
): String? {
    playlist.customCoverUrl
        ?.takeIf {
            it.isNotBlank() &&
                isFastCoverReference(it) &&
                isUsableCoverReference(context, it)
        }
        ?.let { return it }
    return (playlist.songs.asSequence() + additionalCoverCandidates.asSequence())
        .take(PLAYLIST_COVER_IMMEDIATE_CANDIDATE_LIMIT)
        .firstNotNullOfOrNull { song ->
            resolveCachedSongDisplayCoverUrl(
                context = context,
                song = song,
                probeGeneration = probeGeneration,
                allowRemoteCoverFallback = song.allowsRemoteCoverFallback()
            )
                ?: song.displayCoverUrl()
                    ?.takeIf { isAllowedCoverCandidate(it, song.allowsRemoteCoverFallback()) }
                    ?.takeIf {
                        isFastCoverReference(it) && isUsableCoverReference(context, it)
                    }
        }
}

@Composable
fun rememberLocalArtistDisplayCoverUrl(
    artist: LocalArtistSummary?,
    resolveLocalFallback: Boolean = true
): String? {
    val context = LocalContext.current
    val appContext = remember(context) { context.applicationContext }
    val revision = rememberCollectionCoverRevision()
    val artistKey = remember(artist) {
        artist?.coverResolutionKey()
    }
    val visualKey = remember(artist) {
        artist?.coverResolutionKey(::playlistCoverVisualSignature)
    }
    val cache = remember(visualKey, artistKey, revision) {
        CollectionCoverCache("artist", visualKey, artistKey, revision)
    }
    val allowRemoteCoverFallback = artist?.songs?.any {
        it.allowsRemoteCoverFallback()
    } == true
    var coverUrl by remember(visualKey, revision.root, allowRemoteCoverFallback) {
        val cachedCover = cache.resolved(allowRemoteCoverFallback)
            ?: cache.previous(allowRemoteCoverFallback)
        val immediateCover = artist?.songs?.asSequence()
            ?.mapNotNull { song ->
                song.displayCoverUrl()
                    ?.takeIf {
                        isAllowedCoverCandidate(it, song.allowsRemoteCoverFallback())
                    }
            }
            ?.firstOrNull()
        mutableStateOf(cachedCover ?: immediateCover)
    }

    LaunchedEffect(
        cache,
        appContext,
        resolveLocalFallback,
        allowRemoteCoverFallback
    ) {
        if (artist == null) {
            coverUrl = null
            return@LaunchedEffect
        }

        val immediateCover = withContext(coverProbeDispatcher) {
            artist.songs.asSequence()
                .mapNotNull { song ->
                    song.displayCoverUrl()?.takeIf {
                        isAllowedCoverCandidate(it, song.allowsRemoteCoverFallback()) &&
                            isFastCoverReference(it) && isUsableCoverReference(appContext, it)
                    }
                }
                .firstOrNull()
                ?: cache.resolved(allowRemoteCoverFallback)?.takeIf { isUsableCoverReference(appContext, it) }
        }
        if (!immediateCover.isNullOrBlank()) {
            if (cache.publish(immediateCover)) coverUrl = immediateCover
        }
        if (!resolveLocalFallback) {
            if (immediateCover.isNullOrBlank() && cache.publish(null)) coverUrl = null
            return@LaunchedEffect
        }

        val resolvedCover = withContext(embeddedCoverResolutionDispatcher) {
            resolveArtistCoverCandidates(artist.songs) { song ->
                song.displayCoverUrl(appContext, resolveLocalFallback)
                    ?.takeIf { isAllowedCoverCandidate(it, song.allowsRemoteCoverFallback()) }
                    ?.takeIf { isUsableCoverReference(appContext, it) }
            }
        }
        if (!resolvedCover.isNullOrBlank() || immediateCover.isNullOrBlank()) {
            if (cache.publish(resolvedCover)) coverUrl = resolvedCover
        }
    }

    return coverUrl
}

internal suspend fun resolveArtistCoverCandidates(
    songs: List<SongItem>,
    resolve: (SongItem) -> String?
): String? {
    val context = currentCoroutineContext()
    var cover: String? = null
    for (song in songs) {
        context.ensureActive()
        cover = resolve(song)
        if (cover != null) break
    }
    // 最后一次同步读取期间也可能离屏，取消后不能用结果更新缓存
    context.ensureActive()
    return cover
}

internal fun cachedStableResolvedCover(
    aliases: List<String>,
    validationKey: String?,
    allowRemoteCoverFallback: Boolean = true
): String? {
    if (aliases.isEmpty()) return null
    return synchronized(stableResolvedCoverMemoryCache) {
        aliases.firstNotNullOfOrNull { alias ->
            stableResolvedCoverMemoryCache[alias]
                ?.takeIf { validationKey == null || it.validationKey == validationKey }
                ?.takeIf {
                    isAllowedCoverCandidate(it.coverUrl, allowRemoteCoverFallback)
                }
                ?.coverUrl
        }
    }
}

internal fun rememberStableResolvedCover(
    aliases: List<String>,
    coverUrl: String,
    validationKey: String
) {
    if (aliases.isEmpty() || coverUrl.isBlank()) return
    synchronized(stableResolvedCoverMemoryCache) {
        aliases.forEach { alias ->
            if (alias.isNotBlank()) {
                stableResolvedCoverMemoryCache[alias] = StableResolvedCoverEntry(
                    coverUrl = coverUrl,
                    validationKey = validationKey
                )
            }
        }
    }
}

private data class CollectionCoverRevision(val downloadPresence: Int, val storage: String, val root: Long)

@Composable
private fun rememberCollectionCoverRevision(): CollectionCoverRevision {
    val downloadPresence by GlobalDownloadManager.downloadPresenceVersion.collectAsStateWithLifecycle()
    val storage by ManagedDownloadStorage.coverLookupRevisions.collectAsStateWithLifecycle(
        initialValue = ManagedDownloadStorage.coverLookupRevision()
    )
    val root by LocalAssetInvalidationBus.rootGenerationFlow.collectAsStateWithLifecycle()
    return CollectionCoverRevision(downloadPresence, storage, root)
}

private class CollectionCoverCache(
    kind: String,
    visualKey: String?,
    resolutionKey: String?,
    private val revision: CollectionCoverRevision
) {
    private val aliases = listOfNotNull(visualKey?.let { "$kind:${revision.root}:$it" })
    private val validationKey = "${revision.downloadPresence}:${revision.storage}:${resolutionKey.orEmpty()}"

    fun resolved(allowRemoteFallback: Boolean = true): String? =
        cachedStableResolvedCover(aliases, validationKey, allowRemoteFallback)

    fun previous(allowRemoteFallback: Boolean = true): String? =
        cachedStableResolvedCover(aliases, null, allowRemoteFallback)

    fun isCurrent(): Boolean =
        revision.downloadPresence == GlobalDownloadManager.downloadPresenceVersion.value &&
            revision.storage == ManagedDownloadStorage.coverLookupRevision() &&
            revision.root == LocalAssetInvalidationBus.rootGenerationFlow.value

    fun publish(reference: String?): Boolean {
        if (!isCurrent()) return false
        if (reference == null) {
            synchronized(stableResolvedCoverMemoryCache) {
                aliases.forEach(stableResolvedCoverMemoryCache::remove)
            }
        } else {
            rememberStableResolvedCover(aliases, reference, validationKey)
        }
        return true
    }
}

internal fun playlistCoverResolutionCacheKey(
    playlist: LocalPlaylist,
    additionalCoverCandidates: List<SongItem> = emptyList()
): String {
    return playlist.coverResolutionKey(additionalCoverCandidates)
}

private fun LocalPlaylist.coverResolutionKey(
    additionalCoverCandidates: List<SongItem>,
    signature: (List<SongItem>) -> Long = ::playlistCoverResolutionSignature
): String {
    return listOf(
        id.toString(),
        modifiedAt.toString(),
        customCoverUrl.orEmpty(),
        songs.size.toString(),
        signature(songs).toString(),
        additionalCoverCandidates.size.toString(),
        signature(additionalCoverCandidates).toString()
    ).joinToString("|")
}

private fun LocalArtistSummary.coverResolutionKey(
    signature: (List<SongItem>) -> Long = ::playlistCoverResolutionSignature
): String {
    return listOf(
        stableKey,
        name,
        songs.size.toString(),
        signature(songs).toString()
    ).joinToString("|")
}

// LocalPlaylist 要求 MutableList，AbstractList 默认拒绝写入，只有这份独立副本可以复用签名
internal class PlaylistCoverSongSnapshot(songs: List<SongItem>) : java.util.AbstractList<SongItem>(), RandomAccess {
    private val items = songs.toList()
    override val size: Int get() = items.size
    override fun get(index: Int): SongItem = items[index]

    val resolutionSignature = playlistCoverResolutionSignature(items)
    val visualSignature = playlistCoverVisualSignature(items)
}

internal fun playlistCoverResolutionSignature(songs: List<SongItem>): Long =
    if (songs is PlaylistCoverSongSnapshot) songs.resolutionSignature
    else songs.fold(1_125_899_906_842_597L) { signature, song -> signature.mixCoverSignature(song) }

internal fun playlistCoverVisualSignature(songs: List<SongItem>): Long =
    if (songs is PlaylistCoverSongSnapshot) songs.visualSignature
    else songs.fold(1_125_899_906_842_597L) { signature, song -> signature.mixCoverVisualSignature(song) }

private fun Long.mixCoverSignature(song: SongItem): Long = mixCoverVisualSignature(song)
    .mixSignature(song.name)
    .mixSignature(song.artist)
    .mixSignature(song.customName ?: song.name)
    .mixSignature(song.customArtist ?: song.artist)
    .mixSignature(song.originalName)
    .mixSignature(song.originalArtist)
    .mixSignature(song.durationMs)

private fun Long.mixCoverVisualSignature(song: SongItem): Long = this
    .mixSignature(song.id)
    .mixSignature(song.album.hashCode().toLong())
    .mixSignature(song.albumId)
    .mixSignature(song.customCoverUrl)
    .mixSignature(song.coverUrl)
    .mixSignature(song.originalCoverUrl)
    .mixSignature(song.localFileName)
    .mixSignature(song.localFilePath)
    .mixSignature(song.mediaUri)
    .mixSignature(song.explicitLocalSourceReference)
    .mixSignature(song.channelId)
    .mixSignature(song.audioId)
    .mixSignature(song.subAudioId)
    .mixSignature(song.sourceStableKey)

private fun Long.mixSignature(value: Long): Long = 31L * this + value

private fun Long.mixSignature(value: String?): Long = mixSignature(value.orEmpty().hashCode().toLong())
