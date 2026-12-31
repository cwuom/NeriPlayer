@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.lan

import moe.ouom.neriplayer.common.logging.describeCauseChain
import moe.ouom.neriplayer.core.player.lan.track.LanLocalIdentity
import android.graphics.Bitmap
import android.os.SystemClock
import androidx.core.net.toUri
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.HttpDataSource
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.host.PlayerDependencies
import moe.ouom.neriplayer.core.player.lan.relay.LanCompleteAudioSnapshot
import moe.ouom.neriplayer.core.player.lan.media.LanHostAudioPublication
import moe.ouom.neriplayer.core.player.lan.relay.LanRelayOrigin
import moe.ouom.neriplayer.core.player.lan.relay.LanPlaybackCacheSnapshot
import moe.ouom.neriplayer.core.player.lan.relay.openLanNeteaseFallback
import moe.ouom.neriplayer.core.player.lan.track.lanModStreamUrls
import moe.ouom.neriplayer.core.player.media.PlaybackMediaItemFactory
import moe.ouom.neriplayer.core.player.url.listenTogetherQualityKeyFromStreamUrl
import moe.ouom.neriplayer.core.player.url.lanPlayableStreamUrls
import moe.ouom.neriplayer.core.player.url.listenTogetherYouTubeRecoveryForHttpStatus
import moe.ouom.neriplayer.core.player.url.stripListenTogetherStreamQualityMetadata
import moe.ouom.neriplayer.core.player.url.cache.keepForPart
import moe.ouom.neriplayer.core.player.url.resolve.isModPreviewCacheKey
import moe.ouom.neriplayer.data.local.media.displayAlbum
import moe.ouom.neriplayer.data.local.media.displayArtist
import moe.ouom.neriplayer.data.local.media.displayCoverUrl
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.local.media.localMediaUri
import moe.ouom.neriplayer.data.local.media.localMediaReadUri
import moe.ouom.neriplayer.data.ltw.mapping.trustedListenTogetherStreamUrls
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.isModSong
import moe.ouom.neriplayer.data.model.lan.*
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack
import moe.ouom.neriplayer.data.model.playback.SongUrlResult
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioInfo
import moe.ouom.neriplayer.data.model.server.ServerSongRef
import moe.ouom.neriplayer.core.player.runtime.refresh.YouTubePlaybackRecoveryStrategy
import moe.ouom.neriplayer.lanltw.media.*
import moe.ouom.neriplayer.lanltw.playback.LanPreparedSource

internal class LanHostStreamPublisher(private val playerHost: LanPlayerHost = PlayerManagerLanHostPort) {
    @Volatile var server: LanMediaServer? = null
    var onInvalidated: (String, String) -> Unit = { _, _ -> }
    var onProgress: (Long, Long?, () -> Boolean) -> Unit = { _, _, _ -> }
    private data class Published(val server: LanMediaServer, val source: LanPreparedSource,
        val audio: LanHostAudioPublication,
        val covers: ArrayDeque<LanFileResource> = ArrayDeque())
    private data class InitialSource(val trackKey: String, val urls: List<String>, val cacheKey: String?)
    private data class CachedSource(val snapshot: LanCompleteAudioSnapshot, val audioInfo: PlaybackAudioInfo)
    private var active: Published? = null
    private var initial: InitialSource? = null

    fun captureCurrentSource() {
        val track = LanPlaybackBinding.track(playerHost.currentSongFlow.value) ?: return
        initial = InitialSource(track.stableKey, trustedListenTogetherStreamUrls(track.channelId,
            playerHost.currentShareableStreamUrls()), playerHost.currentPlaybackCacheKeyForRecovery())
    }

    suspend fun offer(track: ListenTogetherTrack, song: SongItem, refresh: Boolean): LanPreparedSource {
        val host = checkNotNull(server) { "LOCAL_TRANSFER" }
        val report = onProgress
        val operationContext = currentCoroutineContext()
        val started = SystemClock.elapsedRealtime()
        var stage = "CACHE"
        // A published media ID belongs to the server that registered it.
        active?.takeIf { !refresh && it.server === host && it.source.track.stableKey == track.stableKey }
            ?.let { return it.source }
        val local = song.localMediaUri()?.let {
            withContext(Dispatchers.IO) { checkNotNull(song.localMediaReadUri(playerHost.application)) { "SOURCE" } }
        }
        val mediaId = UUID.randomUUID().toString()
        val invalidate = { reason: String -> onInvalidated(mediaId, reason) }
        // 在后台打开音源时如果房间已退出，仍由本次请求关闭已打开的连接
        var opened: LanRelayOrigin? = null
        var snapshot: LanCompleteAudioSnapshot? = null
        try {
            val reportProgress: (Long, Long?) -> Unit = { received, total ->
                val current = { operationContext.isActive && host === server }
                if (current()) report(received, total, current)
            }
            val renew = refresh && active?.source?.track?.stableKey == track.stableKey
            val cached = if (local == null && (song.isModSong() || track.channelId != ServerSongRef.CHANNEL) && !renew) {
                readCachedSnapshot(track, song, host, reportProgress)
            } else null
            snapshot = cached?.snapshot
            NPLogger.i(LOG_TAG, "stage=CACHE elapsedMs=${SystemClock.elapsedRealtime() - started} hit=${cached != null}")
            stage = "OPEN"
            val quality = if (cached != null) {
                initial = null
                cached.audioInfo.qualityKey
            } else if (local != null) {
                withContext(Dispatchers.IO) {
                    opened = LanRelayOrigin.open(DefaultDataSource.Factory(playerHost.application),
                        local, playerHost.application.contentResolver.getType(local))
                }
                null
            } else if (song.isModSong()) {
                openModSource(song, renew, invalidate) { opened = it }
                null
            } else if (track.channelId == ServerSongRef.CHANNEL) {
                val ref = checkNotNull(ServerSongRef.from(song)) { "SOURCE" }
                val result = PlayerDependencies.repositories.subsonicRepository?.playback(song, refresh) as? SongUrlResult.Success
                    ?: error("SOURCE")
                check(result.url == ref.resourceUrl()) { "SOURCE" }
                val factory = checkNotNull(playerHost.lanRelayDataSourceFactory()) { "SOURCE" }
                opened = LanRelayOrigin.openRemote(factory::forLanRelay,
                    PlayerDependencies.repositories.sharedOkHttpClient, result.url.toUri(),
                    playerHost.application.cacheDir, result.mimeType, invalidate)
                result.audioInfo?.qualityKey
            } else {
                selectCandidate(track, song, renew, invalidate) { opened = it }
            }
            currentCoroutineContext().ensureActive()
            check(host === server) { "LOCAL_TRANSFER" }
            NPLogger.i(LOG_TAG, "stage=OPEN elapsedMs=${SystemClock.elapsedRealtime() - started} cacheHit=${cached != null}")
            stage = "PUBLISH"
            val origin = opened
            val mime = cached?.let { it.audioInfo.mimeType ?: "application/octet-stream" } ?: checkNotNull(origin).mime
            opened = null
            snapshot = null
            val publication = LanHostAudioPublication.publish(host, mediaId, mime, quality, cached?.snapshot, origin)
            val resource = publication.resource
            val clean = track.copy(streamUrl = null, streamUrls = emptyList(), mediaUri = null, coverUrl = null)
            val source = LanPreparedSource(clean, resource)
            val previous = active
            active = Published(host, source, publication)
            previous?.let(::retire)
            if (local != null) LanLocalIdentity.bind(song, clean)
            NPLogger.i(LOG_TAG, "stage=READY elapsedMs=${SystemClock.elapsedRealtime() - started} bytes=${resource.byteLength ?: 0} cacheHit=${cached != null}")
            return source
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) {
            logFailure(stage, error, started)
            throw error
        } finally {
            snapshot?.close()
            opened?.close()
        }
    }

    private suspend fun readCachedSnapshot(
        track: ListenTogetherTrack, song: SongItem, host: LanMediaServer, report: (Long, Long?) -> Unit,
    ): CachedSource? {
        val key = initial?.takeIf { it.trackKey == track.stableKey }?.cacheKey ?: playerHost.computeCacheKey(song)
        // 更新前存下的整首音频还在旧键下
        return listOfNotNull(key, PlaybackMediaItemFactory.sharedBiliKey(song, key))
            .firstNotNullOfOrNull { readSnapshot(it, song, host, report) }
    }

    private suspend fun readSnapshot(
        key: String, song: SongItem, host: LanMediaServer, report: (Long, Long?) -> Unit,
    ): CachedSource? {
        val cache = playerHost.awaitPlaybackMediaCache() ?: return null
        if (key.startsWith("netease-preview-v1-") || isModPreviewCacheKey(key)) return null
        val operation = currentCoroutineContext()
        val current = {
            operation.isActive && host === server && playerHost.currentPlaybackCache === cache &&
                !playerHost.isPlaybackCacheKeyUnsafe(key)
        }
        val cached = try {
            withContext(Dispatchers.IO) {
                playerHost.readVerifiedCacheForRoom(key, song)?.takeIf { cache.keepForPart(key, song) }
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            logFailure("CACHE", error, null)
            return null
        } ?: return null
        val info = cached.audioInfo ?: return null
        val ready = LanPlaybackCacheSnapshot.create(cache, key,
            File(playerHost.application.cacheDir, "lan-complete-audio"), info,
            cached.expectedContentLength, cached.representationIdentity, current, report) ?: return null
        return CachedSource(ready, info)
    }

    private suspend fun openModSource(song: SongItem, renew: Boolean, invalidate: (String) -> Unit, onOpen: (LanRelayOrigin) -> Unit) {
        val factory = checkNotNull(playerHost.lanRelayDataSourceFactory()) { "SOURCE" }
        initial = null
        for (url in lanModStreamUrls(playerHost.resolveModStream(song, renew))) {
            try {
                return onOpen(LanRelayOrigin.openRemote(factory::forLanRelay, PlayerDependencies.repositories.sharedOkHttpClient,
                    url.toUri(), playerHost.application.cacheDir, onInvalidated = invalidate))
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                logFailure("CANDIDATE", error, null)
            }
        }
        error("SOURCE")
    }

    private suspend fun selectCandidate(track: ListenTogetherTrack, song: SongItem, renew: Boolean,
        invalidate: (String) -> Unit, onOpen: (LanRelayOrigin) -> Unit): String? {
        val attempted = mutableSetOf<String>()
        var youtubeRecovery: YouTubePlaybackRecoveryStrategy? = null
        val factory = checkNotNull(playerHost.lanRelayDataSourceFactory()) { "SOURCE" }
        suspend fun tryUrls(urls: List<String>): String? {
            for (url in lanPlayableStreamUrls(track.channelId, urls)) {
                val origin = stripListenTogetherStreamQualityMetadata(url)
                if (!attempted.add(origin)) continue
                try {
                    onOpen(LanRelayOrigin.openRemote(factory::forLanRelay,
                        PlayerDependencies.repositories.sharedOkHttpClient, origin.toUri(),
                        playerHost.application.cacheDir, onInvalidated = invalidate))
                    return url
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (error: Exception) {
                    currentCoroutineContext().ensureActive()
                    youtubeRecovery = listenTogetherYouTubeRecoveryForHttpStatus(track.channelId, httpStatus(error)) ?: youtubeRecovery
                    logFailure("CANDIDATE", error, null)
                }
            }
            return null
        }
        fun quality(url: String) = listenTogetherQualityKeyFromStreamUrl(url, lanAudioSource(track.channelId))
        val captured = initial?.takeIf { it.trackKey == track.stableKey }?.urls.orEmpty()
        initial = null
        tryUrls(captured)?.let { return quality(it) }
        val resolved = playerHost.resolveRoomStreamUrls(song,
            firstQualityOnly = true, forceRefresh = renew || youtubeRecovery != null, youtubeRecovery = youtubeRecovery)
        var previewOnly = resolved.isPreviewOnly
        tryUrls(resolved.streamUrls)?.let { return quality(it) }
        if (resolved.streamUrls.isNotEmpty()) {
            val alternatives = playerHost.resolveRoomStreamUrls(song,
                forceRefresh = true, youtubeRecovery = youtubeRecovery)
            previewOnly = previewOnly || alternatives.isPreviewOnly
            tryUrls(alternatives.streamUrls)?.let { return quality(it) }
        }
        val fallback = openLanNeteaseFallback(track.channelId, {
            withContext(Dispatchers.IO) { playerHost.resolveNeteaseMatchedLocalSource(song) }
        }, {
            withContext(Dispatchers.IO) { playerHost.resolveNeteaseAutoBiliSource(song) }
        }, { candidate ->
            if (candidate.local) {
                withContext(Dispatchers.IO) {
                    LanRelayOrigin.open(DefaultDataSource.Factory(playerHost.application),
                        candidate.url.toUri(), candidate.mimeType).also(onOpen)
                }
            } else {
                LanRelayOrigin.openRemote(factory::forLanRelay,
                    PlayerDependencies.repositories.sharedOkHttpClient, candidate.url.toUri(),
                    playerHost.application.cacheDir, candidate.mimeType, invalidate).also(onOpen)
            }
        }, { logFailure("NETEASE_FALLBACK", it, null) })
        if (fallback != null) return fallback.audioInfo.qualityKey
        error(if (previewOnly) "FULL_AUDIO_REQUIRED" else "SOURCE")
    }

    private fun logFailure(stage: String, error: Exception, started: Long?) {
        val code = error.message?.takeIf { it in FAILURE_CODES } ?: "SOURCE"
        val status = httpStatus(error)
        NPLogger.i(LOG_TAG, "stage=$stage failed code=$code httpStatus=$status elapsedMs=${started?.let { SystemClock.elapsedRealtime() - it } ?: 0} cause=${error.describeCauseChain()}")
    }

    private fun httpStatus(error: Throwable): Int = generateSequence(error) { it.cause }.take(6)
        .filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()?.responseCode ?: 0

    private companion object {
        const val LOG_TAG = "LAN-HostSource"
        val FAILURE_CODES = setOf("SOURCE", "SOURCE_CHANGED", "AUDIO_FORMAT", "AUDIO_CONTENT", "LOCAL_READ",
            "LOCAL_STORAGE", "LOCAL_TRANSFER", "MEMORY_LIMIT", "FULL_AUDIO_REQUIRED", "LOAD_TIMEOUT")
    }

    fun presentationUpdates(track: ListenTogetherTrack, mediaId: String, song: SongItem): Flow<LanSharedPresentation> = flow {
        val shared = active?.takeIf { it.source.streamResource.mediaId == mediaId &&
            it.source.track.stableKey == track.stableKey } ?: return@flow
        val initial = LanSharedPresentation(song.displayName(), song.displayArtist(),
            song.displayAlbum(playerHost.application), lyricOffsetMs = song.userLyricOffsetMs)
        emitAll(lanPresentationUpdates(initial, {
            try { resolveLanSharedLyrics(song, playerHost) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { NPLogger.fallback(LOG_TAG, "stage=LYRICS share without lyrics", error); initial }
        }, coverUpdates(shared, song)))
    }

    private fun coverUpdates(shared: Published, song: SongItem): Flow<LanFileResource> = channelFlow {
        val trackKey = shared.source.track.stableKey
        val fallback = launch {
            if (LanPlaybackArtwork.ready.value?.trackKey == trackKey) return@launch
            val bitmap = loadFallbackCover(song) ?: return@launch
            publishCover(shared, bitmap) { LanPlaybackArtwork.ready.value?.trackKey != trackKey }?.let { send(it) }
        }
        LanPlaybackArtwork.ready.collect { artwork ->
            if (artwork == null || artwork.trackKey != trackKey) return@collect
            fallback.cancel()
            publishCover(shared, artwork.bitmap) { LanPlaybackArtwork.ready.value === artwork }?.let { send(it) }
        }
    }

    private suspend fun loadFallbackCover(song: SongItem): Bitmap? {
        val app = playerHost.application
        return try {
            val ref = withContext(Dispatchers.IO) { song.displayCoverUrl(app) } ?: return null
            PlayerDependencies.presentation.loadArtwork(app, ref, 512)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { NPLogger.fallback(LOG_TAG, "stage=COVER load failed", error); null }
    }

    private suspend fun publishCover(shared: Published, bitmap: Bitmap, isCurrent: () -> Boolean): LanFileResource? {
        return try {
            val bytes = withContext(Dispatchers.Default) { ByteArrayOutputStream().use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                it.toByteArray()
            } }
            if (bytes.size > LanPresentationCodec.MAX_BYTES) return null
            val (source, hash) = LanReadableMedia.fingerprint { bytes.inputStream() }
            currentCoroutineContext().ensureActive()
            if (active !== shared || !isCurrent()) return null
            shared.covers.lastOrNull()?.takeIf { it.sha256 == hash }?.let { return it }
            val resource = LanFileResource(UUID.randomUUID().toString(), hash, source.byteLength, "image/png")
            shared.server.publishBorrowed(resource.mediaId, source, resource.mimeType)
            shared.covers.addLast(resource)
            // 上一份展示仍可能在下载，暂时保留它引用的封面
            if (shared.covers.size > 2) shared.server.retire(shared.covers.removeFirst().mediaId)
            resource
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { NPLogger.fallback(LOG_TAG, "stage=COVER publish failed", error); null }
    }

    private fun retire(value: Published) {
        value.audio.close()
        value.covers.forEach { value.server.retire(it.mediaId) }
    }

    fun clear() {
        active?.let(::retire)
        active = null
        initial = null
        server = null
    }
}
