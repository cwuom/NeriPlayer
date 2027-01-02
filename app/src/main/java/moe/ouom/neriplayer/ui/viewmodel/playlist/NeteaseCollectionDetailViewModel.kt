package moe.ouom.neriplayer.ui.viewmodel.playlist

/*
 * NeriPlayer - A unified Android player for streaming music and videos from multiple online platforms.
 * Copyright (C) 2025-2025 NeriPlayer developers
 * https://github.com/cwuom/NeriPlayer
 *
 * This software is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 3 of the License, or
 * (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this software.
 * If not, see <https://www.gnu.org/licenses/>.
 *
 * File: moe.ouom.neriplayer.ui.viewmodel.playlist/NeteaseCollectionDetailViewModel
 * Created: 2025/8/10
 */

import moe.ouom.neriplayer.core.player.persistence.toSongItem
import moe.ouom.neriplayer.data.model.netease.collection.NeteaseCollectionDetailUiState
import moe.ouom.neriplayer.data.model.netease.collection.NeteaseCollectionHeader
import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.platform.netease.api.client.mergeNeteaseSessionCookies
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient
import moe.ouom.neriplayer.platform.netease.auth.NeteaseCookieRepository
import moe.ouom.neriplayer.platform.netease.mapping.withCachedNeteaseSubtitle
import moe.ouom.neriplayer.platform.netease.NeteasePlaylistCacheRepository
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.model.netease.cache.CachedNeteaseArtist
import moe.ouom.neriplayer.data.model.netease.cache.CachedNeteasePlaylistDetail
import moe.ouom.neriplayer.data.model.netease.cache.CachedNeteasePlaylistHeader
import moe.ouom.neriplayer.data.model.netease.cache.CachedNeteasePlaylistTrack
import moe.ouom.neriplayer.data.model.netease.cache.NETEASE_TRACK_CACHE_PREFIX
import moe.ouom.neriplayer.platform.netease.neteaseRadarCacheContext
import moe.ouom.neriplayer.data.model.NeteaseArtistSummary
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.viewmodel.tab.AlbumSummary
import moe.ouom.neriplayer.ui.viewmodel.tab.PlaylistSummary
import moe.ouom.neriplayer.ui.viewmodel.tab.isNeteaseRadarPlaylist
import moe.ouom.neriplayer.ui.viewmodel.tab.parseNeteasePlaylistDetailSummaryOrNull
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.ui.component.playlist.playlistLoadFailure
import moe.ouom.neriplayer.data.model.playlist.PlaylistLoadFailure
import java.io.IOException

private const val TAG_PD = "NERI-PlaylistVM"

class NeteaseCollectionDetailViewModel internal constructor(
    application: Application,
    private val client: NeteaseClient,
    private val cookieRepo: NeteaseCookieRepository,
    private val playlistCacheRepo: NeteasePlaylistCacheRepository,
    playlistChanges: Flow<Long>
) : AndroidViewModel(application) {
    constructor(application: Application) : this(
        application,
        AppContainer.neteaseClient,
        AppContainer.neteaseCookieRepo,
        AppContainer.neteasePlaylistCacheRepo,
        LocalPlaylistRepository.getInstance(application).neteasePlaylistChanges
    )
    private val responseErrors = NeteaseCollectionResponseErrors(
        apiCode = { code -> getApplication<Application>().getString(CoreCommonR.string.error_api_code, code) },
        missingNode = { node -> getApplication<Application>().getString(CoreCommonR.string.error_missing_node, node) }
    )

    val uiState: StateFlow<NeteaseCollectionDetailUiState>
        field = MutableStateFlow(NeteaseCollectionDetailUiState())

    private var playlistId: Long = 0L
    private var currentPlaylist: PlaylistSummary? = null
    private var currentOfflineMode: Boolean = false
    private var currentOwner: Any? = null
    private var visibleRadarCacheContext: String? = null
    private var playlistLoadJob: Job? = null
    private var playlistLoadGeneration: Long = 0L
    private val initialRadarCacheContext = neteaseRadarCacheContext(cookieRepo.getCookiesOnce())

    init {
        viewModelScope.launch {
            playlistChanges.collect { changedId ->
                if (currentPlaylist?.id == changedId && !currentOfflineMode) {
                    retry()
                }
            }
        }
        viewModelScope.launch {
            var isFirstRadarContextEmission = true
            cookieRepo.cookieFlow
                .map(::neteaseRadarCacheContext)
                .distinctUntilChanged()
                .collect { radarCacheContext ->
                    val shouldHandleEmission = shouldHandleInitialNeteaseRadarContextEmission(
                        isFirstEmission = isFirstRadarContextEmission,
                        initialRadarCacheContext = initialRadarCacheContext,
                        emittedRadarCacheContext = radarCacheContext
                    )
                    isFirstRadarContextEmission = false
                    if (!shouldHandleEmission) return@collect
                    val playlist = currentPlaylist
                        ?.takeIf { isNeteaseRadarPlaylist(it.id) }
                        ?: return@collect
                    if (visibleRadarCacheContext == radarCacheContext) return@collect
                    startPlaylist(
                        playlist = resetNeteaseRadarPlaylistSummaryForContextChange(playlist),
                        forceRefresh = true,
                        offlineMode = currentOfflineMode,
                        owner = currentOwner
                    )
                }
        }
    }

    fun startPlaylist(playlist: PlaylistSummary, forceRefresh: Boolean = false, offlineMode: Boolean = false, owner: Any? = null) {
        playlistLoadJob?.cancel()
        playlistLoadGeneration += 1L
        val loadGeneration = playlistLoadGeneration
        val radarCacheContext = neteaseRadarCacheContext(cookieRepo.getCookiesOnce())
        val entryPlaylist = prepareNeteasePlaylistEntryForContext(
            playlist = playlist,
            knownCacheContext = visibleRadarCacheContext,
            currentCacheContext = radarCacheContext
        )
        currentPlaylist = entryPlaylist
        currentOfflineMode = offlineMode
        currentOwner = owner
        playlistId = entryPlaylist.id
        val isRadarPlaylist = isNeteaseRadarPlaylist(entryPlaylist.id)
        val previous = uiState.value.takeIf {
            val header = it.header
            forceRefresh &&
                header?.id == entryPlaylist.id &&
                header.isAlbum == false &&
                (!isRadarPlaylist || visibleRadarCacheContext == radarCacheContext)
        }
        visibleRadarCacheContext = radarCacheContext.takeIf { isRadarPlaylist }

        // 用入口数据把 header 预填
        uiState.value = NeteaseCollectionDetailUiState(
            loading = true,
            header = previous?.header ?: NeteaseCollectionHeader(
                id = entryPlaylist.id,
                isAlbum = false,
                name = entryPlaylist.name,
                coverUrl = toHttps(entryPlaylist.picUrl) ?: "",
                playCount = entryPlaylist.playCount,
                trackCount = entryPlaylist.trackCount
            ),
            tracks = previous?.tracks.orEmpty()
        )

        playlistLoadJob = viewModelScope.launch {
            loadPlaylist(
                playlist = entryPlaylist,
                forceRefresh = forceRefresh,
                loadGeneration = loadGeneration,
                offlineMode = offlineMode
            )
        }
    }

    private suspend fun loadPlaylist(
        playlist: PlaylistSummary,
        forceRefresh: Boolean,
        loadGeneration: Long,
        offlineMode: Boolean
    ) {
        var radarCacheContext = neteaseRadarCacheContext(cookieRepo.getCookiesOnce())
        val requestStartedAtMs = System.currentTimeMillis()
        val cached = readCompatiblePlaylistCache(playlist.id)
        if (offlineMode) {
            if (!isCurrentPlaylistLoad(playlist, loadGeneration, radarCacheContext)) return
            if (cached != null) {
                publishCachedPlaylist(cached, playlist)
            } else {
                NPLogger.w(TAG_PD, "offline without cached NetEase playlist: playlistId=${playlist.id}")
                uiState.value = uiState.value.copy(loading = false, error = PlaylistLoadFailure.Offline)
            }
            return
        }
        if (
            !forceRefresh &&
            cached != null &&
            isCurrentPlaylistLoad(
                playlist = playlist,
                loadGeneration = loadGeneration,
                radarCacheContext = cached.radarCacheContext ?: radarCacheContext
            )
        ) {
            publishCachedPlaylist(cached, playlist, loading = true)
        }

        try {
            radarCacheContext = preparePlaylistRequest(playlist.id)
            if (!isCurrentPlaylistLoad(playlist, loadGeneration, radarCacheContext)) return
            val (raw, radarHeader) = coroutineScope {
                val detailRequest = async { client.getPlaylistDetailCancellable(playlist.id) }
                val radarHeaderRequest = async { loadRadarPlaylistHeader(playlist) }
                detailRequest.await() to radarHeaderRequest.await()
            }
            if (!isCurrentPlaylistLoad(playlist, loadGeneration, radarCacheContext)) return
            if (isNeteaseRadarPlaylist(playlist.id)) {
                withContext(Dispatchers.IO) {
                    persistNeteaseSessionCookies(radarCacheContext)
                }
            }
            NPLogger.d(TAG_PD, "NetEase playlist detail received: playlistId=${playlist.id}, length=${raw.length}, head=${raw.take(200)}")

            // 首次详情就可能包含整张歌单的曲目和编号
            val parsed = withContext(Dispatchers.Default) {
                parseNeteasePlaylistDetailResponse(raw, responseErrors)
            }
            require(parsed.header.id == playlist.id) { "Unexpected NetEase playlist id" }
            if (!isCurrentPlaylistLoad(playlist, loadGeneration, radarCacheContext)) return
            val displayHeader = resolveNeteasePlaylistDisplayHeader(
                playlist = playlist,
                detailHeader = parsed.header,
                freshRadarHeader = radarHeader,
                cachedRadarHeader = matchingNeteaseRadarCacheHeader(
                    cached = cached,
                    playlistId = playlist.id,
                    expectedRadarCacheContext = radarCacheContext
                )
            )
            val compatibleCache = cached?.takeIf {
                isNeteasePlaylistCacheCompatible(it, playlist.id, radarCacheContext)
            }
            val reusable = if (forceRefresh) null else reusablePlaylist(compatibleCache, parsed)
            if (reusable != null) {
                if (!isCurrentPlaylistLoad(playlist, loadGeneration, radarCacheContext)) return
                val reusableCache = if (isNeteaseRadarPlaylist(playlist.id)) {
                    refreshNeteasePlaylistCachedHeader(reusable, displayHeader)
                } else {
                    reusable
                }
                val headerFallback = radarHeader ?: playlist
                publishCachedPlaylist(reusableCache, headerFallback, likedSongsOf = displayHeader.likedSongsOf)
                if (reusableCache != compatibleCache) {
                    withContext(Dispatchers.IO) {
                        if (isCurrentPlaylistLoad(playlist, loadGeneration, radarCacheContext)) {
                            playlistCacheRepo.saveIfNewer(reusableCache)
                        }
                    }
                }
                NPLogger.d(
                    TAG_PD,
                    "reuse NetEase playlist cache: playlistId=${playlist.id}, count=${reusableCache.tracks.size}"
                )
                return
            }

            val (tracks, worthSaving) = resolvePlaylistTracks(parsed, compatibleCache)
            NPLogger.d(TAG_PD, "NetEase playlist loaded: playlistId=${playlist.id}, tracks=${tracks.size}/${parsed.trackIds.size}")
            if (!isCurrentPlaylistLoad(playlist, loadGeneration, radarCacheContext)) return
            visibleRadarCacheContext = radarCacheContext.takeIf {
                isNeteaseRadarPlaylist(playlist.id)
            }
            uiState.value = NeteaseCollectionDetailUiState(
                loading = false,
                error = null,
                header = displayHeader,
                tracks = tracks
            )
            withContext(Dispatchers.IO) {
                if (!isCurrentPlaylistLoad(playlist, loadGeneration, radarCacheContext)) {
                    return@withContext
                }
                if (client.hasLogin()) {
                    persistNeteaseSessionCookies(radarCacheContext)
                }
                if (!worthSaving || losesSavedSongs(parsed, tracks) ||
                    !isCurrentPlaylistLoad(playlist, loadGeneration, radarCacheContext)
                ) {
                    return@withContext
                }
                playlistCacheRepo.saveIfNewer(
                    parsed.toCache(
                        tracks = tracks,
                        displayHeader = displayHeader,
                        radarCacheContext = radarCacheContext,
                        savedAtMs = requestStartedAtMs
                    )
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            if (!isCurrentPlaylistLoad(playlist, loadGeneration, radarCacheContext)) return
            val fallback = readCompatiblePlaylistCache(playlist.id)
            if (fallback != null) {
                if (!isCurrentPlaylistLoad(playlist, loadGeneration, radarCacheContext)) return
                NPLogger.w(TAG_PD, "NetEase playlist detail failed, fallback to cache: playlistId=${playlist.id}", e)
                publishCachedPlaylist(fallback, playlist, error = playlistLoadFailure(e))
                return
            }
            NPLogger.e(TAG_PD, "NetEase playlist detail failed without cache: playlistId=${playlist.id}, force=$forceRefresh", e)
            uiState.value = uiState.value.copy(
                loading = false,
                error = playlistLoadFailure(e)
            )
        } catch (e: Exception) {
            if (!isCurrentPlaylistLoad(playlist, loadGeneration, radarCacheContext)) return
            val fallback = readCompatiblePlaylistCache(playlist.id)
            if (fallback != null) {
                if (!isCurrentPlaylistLoad(playlist, loadGeneration, radarCacheContext)) return
                NPLogger.w(TAG_PD, "NetEase playlist detail parse failed, fallback to cache: playlistId=${playlist.id}", e)
                publishCachedPlaylist(fallback, playlist, error = playlistLoadFailure(e))
                return
            }
            NPLogger.e(TAG_PD, "NetEase playlist detail parse failed without cache: playlistId=${playlist.id}, force=$forceRefresh", e)
            uiState.value = uiState.value.copy(
                loading = false,
                error = playlistLoadFailure(e)
            )
        }
    }

    private fun isCurrentPlaylistLoad(
        playlist: PlaylistSummary,
        loadGeneration: Long,
        radarCacheContext: String
    ): Boolean {
        if (
            !shouldAcceptNeteaseCollectionLoadResult(
                requestedCollectionId = playlist.id,
                activeCollectionId = playlistId,
                requestGeneration = loadGeneration,
                activeGeneration = playlistLoadGeneration
            )
        ) {
            return false
        }
        return shouldAcceptNeteasePlaylistLoadResult(
            requestedPlaylistId = playlist.id,
            activePlaylistId = playlistId,
            requestRadarCacheContext = radarCacheContext,
            currentRadarCacheContext = neteaseRadarCacheContext(cookieRepo.getCookiesOnce())
        )
    }

    private suspend fun preparePlaylistRequest(playlistId: Long): String {
        return withContext(Dispatchers.IO) {
            val cookies = syncNeteaseClientCookies()
            val radarCacheContext = neteaseRadarCacheContext(cookies)
            if (
                !isNeteaseRadarPlaylist(playlistId) ||
                cookies["MUSIC_U"].isNullOrBlank()
            ) {
                return@withContext radarCacheContext
            }
            try {
                client.ensurePersonalizedSession()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                NPLogger.w(TAG_PD, "radar session preheat failed: playlistId=$playlistId", error)
            }
            radarCacheContext
        }
    }

    private fun syncNeteaseClientCookies(): Map<String, String> {
        return cookieRepo.withCurrentCookies { cookies ->
            client.setPersistedCookies(cookies)
            cookies
        }
    }

    private suspend fun readCompatiblePlaylistCache(
        playlistId: Long
    ): CachedNeteasePlaylistDetail? {
        return withContext(Dispatchers.IO) {
            val radarCacheContext = neteaseRadarCacheContext(cookieRepo.getCookiesOnce())
            val requestedRadarCacheContext = radarCacheContext.takeIf {
                isNeteaseRadarPlaylist(playlistId)
            }
            playlistCacheRepo.read(playlistId, requestedRadarCacheContext)?.takeIf { cached ->
                isNeteasePlaylistCacheCompatible(
                    cached = cached,
                    requestedPlaylistId = playlistId,
                    expectedRadarCacheContext = radarCacheContext
                )
            }?.let { cached ->
                // 旧版本可能把同一首歌存了两次，列表里同一首只能有一行
                cached.copy(tracks = cached.tracks.distinctBy { it.id })
            }
        }
    }

    private suspend fun loadRadarPlaylistHeader(playlist: PlaylistSummary): PlaylistSummary? {
        if (!isNeteaseRadarPlaylist(playlist.id)) return null
        return try {
            val raw = client.getRadarPlaylistMetadataCancellable(playlist.id)
            withContext(Dispatchers.Default) {
                parseNeteasePlaylistDetailSummaryOrNull(raw)
            }?.takeIf { header -> header.id == playlist.id }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            NPLogger.w(TAG_PD, "radar metadata failed: playlistId=${playlist.id}", error)
            null
        }
    }

    private fun persistNeteaseSessionCookies(expectedRadarCacheContext: String? = null) {
        val persisted = cookieRepo.getCookiesOnce()
        if (
            expectedRadarCacheContext != null &&
            neteaseRadarCacheContext(persisted) != expectedRadarCacheContext
        ) {
            return
        }
        val updated = mergeNeteaseSessionCookies(
            persistedCookies = persisted,
            runtimeCookies = client.getNeteaseRequestCookies()
        )
        if (updated != persisted) {
            cookieRepo.saveCookiesIfCurrent(
                expectedCookies = persisted,
                cookies = updated
            )
        }
    }

    private suspend fun publishCachedPlaylist(
        cached: CachedNeteasePlaylistDetail,
        fallback: PlaylistSummary,
        loading: Boolean = false,
        error: PlaylistLoadFailure? = null,
        likedSongsOf: Long? = null
    ) {
        visibleRadarCacheContext = cached.radarCacheContext.takeIf {
            isNeteaseRadarPlaylist(cached.playlistId)
        }
        uiState.value = withContext(Dispatchers.Default) {
            NeteaseCollectionDetailUiState(
                loading = loading,
                error = error,
                header = cached.header.toNeteaseCollectionHeader(fallback).copy(likedSongsOf = likedSongsOf),
                tracks = cached.tracks.map { it.toSongItem() }
            )
        }
    }

    private suspend fun reusablePlaylist(
        cached: CachedNeteasePlaylistDetail?,
        parsed: ParsedNeteaseCollectionDetail
    ): CachedNeteasePlaylistDetail? = withContext(Dispatchers.Default) {
        if (cached == null || !parsed.completeTrackList) return@withContext null
        val matches = shouldReuseNeteasePlaylistCache(
            cached = cached,
            expectedTrackCount = parsed.expectedTrackCount(),
            recentTrackSignature = parsed.recentTrackSignature(),
            requireHeaderTrackCountMatch = !isNeteaseRadarPlaylist(parsed.header.id)
        )
        if (!matches || parsed.displayTrackIds() != cached.tracks.map { it.id }) return@withContext null
        cached.withFreshSubtitles(parsed.tracks)
    }

    private data class PlaylistTracks(val songs: List<SongItem>, val worthSaving: Boolean)

    private suspend fun resolvePlaylistTracks(
        parsed: ParsedNeteaseCollectionDetail,
        cached: CachedNeteasePlaylistDetail?
    ): PlaylistTracks = withContext(Dispatchers.Default) {
        val ids = parsed.displayTrackIds()
        if (ids.isEmpty() && !parsed.completeTrackList) {
            return@withContext PlaylistTracks(cached?.tracks.orEmpty().map { it.toSongItem() }, worthSaving = false)
        }
        val fresh = fetchFullPlaylistTracks(ids, parsed.tracks)
        val fallback = cached?.tracks.orEmpty().associateBy { it.id }
        val received = fresh.associate { it.id to it.withCachedNeteaseSubtitle(fallback[it.id]?.subtitle) }
        // 接口成功也可能缺歌，有的歌单永远缺几首，所以用缓存补上仍在歌单里的，补完照样存下来
        val songs = ids.mapNotNull { received[it] ?: fallback[it]?.toSongItem() }
        PlaylistTracks(songs, worthSaving = songs.isNotEmpty() || ids.isEmpty())
    }

    /**
     * 曲目编号本身不全时，少掉的歌不一定是被删了，不能拿它盖掉更全的缓存。
     * 请求期间自动同步可能刚存了新的一份，所以存之前再读一次
     */
    private suspend fun losesSavedSongs(parsed: ParsedNeteaseCollectionDetail, songs: List<SongItem>): Boolean {
        if (parsed.completeTrackList) return false
        val kept = songs.mapTo(HashSet()) { it.id }
        return readCompatiblePlaylistCache(parsed.header.id)?.tracks.orEmpty().any { it.id !in kept }
    }

    private fun ParsedNeteaseCollectionDetail.recentTrackSignature(): String {
        val ids = trackIds.ifEmpty { tracks.map { it.id } }
        return buildString {
            append(NETEASE_TRACK_CACHE_PREFIX)
            append(expectedTrackCount())
            append('#')
            ids.take(NETEASE_PLAYLIST_SIGNATURE_TRACK_LIMIT).forEachIndexed { index, id ->
                append(index)
                append(':')
                append(id)
                append('|')
            }
        }
    }

    private fun ParsedNeteaseCollectionDetail.toCache(
        tracks: List<SongItem>,
        displayHeader: NeteaseCollectionHeader = header,
        radarCacheContext: String,
        savedAtMs: Long = System.currentTimeMillis()
    ): CachedNeteasePlaylistDetail {
        return CachedNeteasePlaylistDetail(
            playlistId = header.id,
            header = displayHeader.toCachedHeader(),
            recentTrackSignature = recentTrackSignature(),
            tracks = tracks.map { it.toCachedTrack() },
            radarCacheContext = radarCacheContext.takeIf {
                isNeteaseRadarPlaylist(header.id)
            },
            savedAtMs = savedAtMs
        )
    }

    private fun NeteaseCollectionHeader.toCachedHeader(): CachedNeteasePlaylistHeader {
        return CachedNeteasePlaylistHeader(
            id = id,
            name = name,
            coverUrl = coverUrl,
            playCount = playCount,
            trackCount = trackCount
        )
    }

    private fun SongItem.toCachedTrack(): CachedNeteasePlaylistTrack {
        return CachedNeteasePlaylistTrack(
            id = id,
            name = name,
            subtitle = subtitle,
            artist = artist,
            album = album,
            albumId = albumId,
            durationMs = durationMs,
            coverUrl = coverUrl,
            audioId = audioId,
            artists = neteaseArtists.orEmpty().map {
                CachedNeteaseArtist(id = it.id, name = it.name)
            },
            addedAt = addedAt
        )
    }

    private fun CachedNeteasePlaylistTrack.toSongItem(): SongItem {
        return SongItem(
            id = id,
            name = name,
            subtitle = subtitle,
            artist = artist,
            album = album,
            albumId = albumId,
            durationMs = durationMs,
            coverUrl = coverUrl,
            originalCoverUrl = coverUrl,
            channelId = "netease",
            audioId = audioId ?: id.toString(),
            neteaseArtists = artists.map {
                NeteaseArtistSummary(id = it.id, name = it.name)
            },
            addedAt = addedAt
        )
    }

    fun startAlbum(album: AlbumSummary, offlineMode: Boolean = false, owner: Any? = null) {
        // 专辑依然每次刷新，避免和歌单缓存混用
        playlistLoadJob?.cancel()
        playlistLoadGeneration += 1L
        val loadGeneration = playlistLoadGeneration
        val albumId = album.id
        currentPlaylist = null
        currentOfflineMode = offlineMode
        currentOwner = owner
        playlistId = albumId
        visibleRadarCacheContext = null

        // 用入口数据把 header 预填
        uiState.value = NeteaseCollectionDetailUiState(
            loading = true,
            header = NeteaseCollectionHeader(
                id = album.id,
                isAlbum = true,
                name = album.name,
                coverUrl = toHttps(album.picUrl) ?: "",
                playCount = 0,
                trackCount = album.size
            ),
            tracks = emptyList()
        )

        if (offlineMode) {
            uiState.value = uiState.value.copy(
                loading = false,
                error = PlaylistLoadFailure.Offline
            )
            return
        }

        playlistLoadJob = viewModelScope.launch {
            try {
                val raw = withContext(Dispatchers.IO) {
                    syncNeteaseClientCookies()
                    client.getAlbumDetail(albumId)
                }
                if (!isCurrentCollectionLoad(albumId, loadGeneration)) return@launch
                NPLogger.d(TAG_PD, "NetEase album detail received: albumId=$albumId, length=${raw.length}, head=${raw.take(200)}")

                val (header, tracks) = withContext(Dispatchers.Default) {
                    parseNeteaseAlbumDetailResponse(
                        raw = raw,
                        coverFallback = album.picUrl,
                        errors = responseErrors
                    )
                }
                if (!isCurrentCollectionLoad(albumId, loadGeneration)) return@launch

                uiState.value = NeteaseCollectionDetailUiState(
                    loading = false,
                    error = null,
                    header = header,
                    tracks = tracks
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                if (!isCurrentCollectionLoad(albumId, loadGeneration)) return@launch
                NPLogger.e(TAG_PD, "NetEase album detail failed: albumId=$albumId", e)
                uiState.value = uiState.value.copy(
                    loading = false,
                    error = playlistLoadFailure(e)
                )
            } catch (e: Exception) {
                if (!isCurrentCollectionLoad(albumId, loadGeneration)) return@launch
                NPLogger.e(TAG_PD, "NetEase album detail parse failed: albumId=$albumId", e)
                uiState.value = uiState.value.copy(
                    loading = false,
                    error = playlistLoadFailure(e)
                )
            }
        }
    }

    private fun isCurrentCollectionLoad(
        collectionId: Long,
        loadGeneration: Long
    ): Boolean {
        return shouldAcceptNeteaseCollectionLoadResult(
            requestedCollectionId = collectionId,
            activeCollectionId = playlistId,
            requestGeneration = loadGeneration,
            activeGeneration = playlistLoadGeneration
        )
    }

    fun updateOfflineMode(owner: Any, offlineMode: Boolean) {
        if (currentOwner !== owner || currentOfflineMode == offlineMode) return
        currentOfflineMode = offlineMode
        if (offlineMode) retry(offlineMode = true, owner = owner)
    }

    fun stop(owner: Any) {
        if (currentOwner !== owner) return
        playlistLoadGeneration += 1L
        playlistLoadJob?.cancel()
        currentOwner = null
        currentPlaylist = null
        uiState.value = uiState.value.copy(loading = false)
    }

    fun retry(offlineMode: Boolean = currentOfflineMode, owner: Any? = currentOwner) {
        if (currentOwner !== owner) return
        val h = uiState.value.header ?: return
        if (h.isAlbum) {
            startAlbum(
                AlbumSummary(
                    id = h.id,
                    name = h.name,
                    picUrl = h.coverUrl,
                    size = h.trackCount
                ),
                offlineMode = offlineMode,
                owner = owner
            )
        } else {
            val current = currentPlaylist?.takeIf { it.id == h.id }
            startPlaylist(
                current?.copy(
                    name = h.name,
                    picUrl = h.coverUrl,
                    playCount = h.playCount,
                    trackCount = h.trackCount
                ) ?: PlaylistSummary(
                    id = h.id,
                    name = h.name,
                    picUrl = h.coverUrl,
                    playCount = h.playCount,
                    trackCount = h.trackCount
                ),
                forceRefresh = true,
                offlineMode = offlineMode,
                owner = owner
            )
        }
    }

    private fun toHttps(url: String?): String? =
        url?.replaceFirst(Regex("^http://"), "https://")

    private suspend fun fetchFullPlaylistTracks(
        trackIds: List<Long>,
        existing: List<SongItem>
    ): List<SongItem> = coroutineScope {
        val existingMap = existing.associateBy { it.id }
        val missingIds = trackIds.filterNot { existingMap.containsKey(it) }
        if (missingIds.isEmpty()) {
            return@coroutineScope trackIds.mapNotNull { existingMap[it] }
        }

        val pageSize = 300
        val pages = missingIds.chunked(pageSize)
        val deferred = pages.mapIndexed { index, ids ->
            async {
                index to client.getSongDetailCancellable(ids)
            }
        }
        val responses = deferred.awaitAll()
        // 按原页序在后台解析，切换歌单时不用继续处理剩余的页
        withContext(Dispatchers.Default) {
            val fetchedMap = mutableMapOf<Long, SongItem>()
            responses.sortedBy { it.first }.forEach { (_, raw) ->
                ensureActive()
                parseNeteaseSongDetailResponse(raw, responseErrors).forEach { song ->
                    fetchedMap[song.id] = song
                }
            }
            val merged = existingMap + fetchedMap
            trackIds.mapNotNull { merged[it] }
        }
    }
}
