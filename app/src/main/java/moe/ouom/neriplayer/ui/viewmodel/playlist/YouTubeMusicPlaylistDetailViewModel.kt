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
 * File: moe.ouom.neriplayer.ui.viewmodel.playlist/YouTubeMusicPlaylistDetailViewModel
 * Updated: 2026/3/23
 */

import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.logging.logFallback
import moe.ouom.neriplayer.data.identity.sameIdentityAs
import android.app.Application
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeContentLabel
import moe.ouom.neriplayer.platform.youtube.settings.YouTubeContentSettings
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.model.youtube.cache.CachedYouTubeMusicPlaylistDetail
import moe.ouom.neriplayer.data.model.youtube.cache.CachedYouTubeMusicPlaylistTrack
import moe.ouom.neriplayer.platform.youtube.playlist.YouTubeMusicPlaylistCacheRepository
import moe.ouom.neriplayer.platform.youtube.settings.YouTubeContentPreferences
import moe.ouom.neriplayer.platform.youtube.settings.visiblePlaylistSongs
import moe.ouom.neriplayer.platform.youtube.api.transport.buildYouTubeMusicMediaUri
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.platform.youtube.api.transport.stableYouTubeMusicId
import moe.ouom.neriplayer.platform.youtube.api.transport.youtubeMusicThumbnailUrl
import moe.ouom.neriplayer.ui.viewmodel.tab.YouTubeMusicPlaylist
import moe.ouom.neriplayer.ui.viewmodel.youtube.YouTubeMusicPlaylistDetail
import moe.ouom.neriplayer.ui.viewmodel.youtube.YouTubeMusicTrack
import moe.ouom.neriplayer.ui.viewmodel.youtube.YouTubeMusicUiDependencies
import moe.ouom.neriplayer.ui.viewmodel.youtube.YouTubeMusicLibraryGateway
import moe.ouom.neriplayer.ui.component.playlist.playlistLoadFailure
import moe.ouom.neriplayer.data.model.playlist.PlaylistLoadFailure

private const val TAG = "NERI-YTPlaylistVM"
private const val YOUTUBE_MUSIC_PLAYLIST_SIGNATURE_TRACK_LIMIT = 100
internal const val YOUTUBE_MUSIC_PLAYLIST_CACHE_FRESHNESS_MS = 6L * 60L * 60L * 1000L

internal fun isYouTubeMusicPlaylistCacheFresh(
    cache: CachedYouTubeMusicPlaylistDetail,
    nowMs: Long = System.currentTimeMillis()
): Boolean {
    return cache.containsUnfilteredTracks && cache.tracks.isNotEmpty() &&
        cache.savedAtMs > 0L &&
        nowMs - cache.savedAtMs in 0 until YOUTUBE_MUSIC_PLAYLIST_CACHE_FRESHNESS_MS
}

data class YouTubeMusicPlaylistDetailUiState(
    val loading: Boolean = true,
    val error: PlaylistLoadFailure? = null,
    val tracksUnavailable: Boolean = false,
    val filteredEmpty: Boolean = false,
    val playlist: YouTubeMusicPlaylist? = null,
    val tracks: List<SongItem> = emptyList(),
    val allTracksLoaded: Boolean = false,
    val favoriteSnapshot: YouTubeMusicFavoriteSnapshot? = null
)

data class YouTubeMusicFavoriteSnapshot(val songs: List<SongItem>, val trackCount: Int)

private fun YouTubeMusicPlaylistDetailUiState.forDisplay(
    preferences: YouTubeContentPreferences,
    containsUnfilteredTracks: Boolean
): YouTubeMusicPlaylistDetailUiState {
    val metadata = requireNotNull(playlist)
    val visible = preferences.visiblePlaylistSongs(tracks)
    val hiddenCount = tracks.size - visible.size
    val allHidden = allTracksLoaded && visible.isEmpty() && hiddenCount > 0
    val visibleCount = if (allHidden) 0 else (metadata.trackCount - hiddenCount).coerceAtLeast(visible.size)
    return copy(
        playlist = metadata.copy(trackCount = visibleCount),
        tracks = visible,
        filteredEmpty = filteredEmpty || allHidden,
        favoriteSnapshot = if (allTracksLoaded && containsUnfilteredTracks) {
            YouTubeMusicFavoriteSnapshot(tracks, metadata.trackCount)
        } else null
    )
}

internal fun shouldMarkYouTubeMusicPlaylistTracksUnavailable(
    declaredTrackCount: Int,
    hasUsableTracks: Boolean
): Boolean = declaredTrackCount > 0 && !hasUsableTracks

internal fun retainYouTubeMusicPlaylistCreatorContext(
    playlist: YouTubeMusicPlaylist,
    previousPlaylist: YouTubeMusicPlaylist?
): YouTubeMusicPlaylist {
    return playlist.copy(
        creatorName = playlist.creatorName.trim().ifBlank {
            previousPlaylist?.creatorName?.trim().orEmpty()
        }
    )
}

internal fun resolveYouTubeMusicPlaylistTrackArtist(
    trackArtist: String,
    playlistCreatorName: String
): String {
    return trackArtist.trim().ifBlank { playlistCreatorName.trim() }
}

internal fun applyYouTubeMusicPlaylistCreatorContext(
    tracks: List<SongItem>,
    creatorName: String
): List<SongItem> {
    val resolvedCreatorName = creatorName.trim()
    if (resolvedCreatorName.isBlank()) {
        return tracks
    }
    return tracks.map { track -> track.withCreatorArtistFallback(resolvedCreatorName) }
}

private fun SongItem.withCreatorArtistFallback(creatorName: String): SongItem {
    if (hasDisplayArtist()) {
        return this
    }
    return copy(
        artist = creatorName,
        originalArtist = originalArtist.orEmpty().ifBlank { creatorName }
    )
}

private fun SongItem.hasDisplayArtist(): Boolean = artist.isNotBlank() || !customArtist.isNullOrBlank()

class YouTubeMusicPlaylistDetailViewModel internal constructor(
    application: Application,
    private val localPlaylistRepo: LocalPlaylistRepository,
    private val playlistCacheRepo: YouTubeMusicPlaylistCacheRepository,
    private val libraryGateway: () -> YouTubeMusicLibraryGateway?,
    private val prefetchQueue: (List<SongItem>, Int, String) -> Unit
) : AndroidViewModel(application) {
    constructor(application: Application) : this(
        application,
        LocalPlaylistRepository.getInstance(application),
        AppContainer.youtubeMusicPlaylistCacheRepo,
        { YouTubeMusicUiDependencies.libraryGateway },
        { tracks, index, source -> PlayerManager.prefetchYouTubeQueueWindow(tracks, index, source) }
    )

    private val _uiState = MutableStateFlow(YouTubeMusicPlaylistDetailUiState())
    val uiState: StateFlow<YouTubeMusicPlaylistDetailUiState> = _uiState

    private var currentCatalogKey: String = ""
    private var currentPlaylist: YouTubeMusicPlaylist? = null
    private var currentOfflineMode: Boolean = false
    private var currentOwner: Any? = null
    private var playlistLoadJob: Job? = null

    fun start(playlist: YouTubeMusicPlaylist, forceRefresh: Boolean = false, offlineMode: Boolean = false, owner: Any? = null) {
        playlistLoadJob?.cancel()
        val catalogKey = YouTubeContentSettings.catalogKey()
        val previous = _uiState.value.takeIf {
            it.playlist?.browseId == playlist.browseId && currentCatalogKey == catalogKey
        }
        currentCatalogKey = catalogKey
        val resolvedPlaylist = retainYouTubeMusicPlaylistCreatorContext(
            playlist = playlist,
            previousPlaylist = previous?.playlist
        )
        currentPlaylist = resolvedPlaylist
        currentOfflineMode = offlineMode
        currentOwner = owner
        _uiState.value = YouTubeMusicPlaylistDetailUiState(
            loading = true,
            playlist = resolvedPlaylist,
            tracks = applyYouTubeMusicPlaylistCreatorContext(
                tracks = previous?.tracks.orEmpty(),
                creatorName = resolvedPlaylist.creatorName
            ),
            allTracksLoaded = previous?.allTracksLoaded == true,
            favoriteSnapshot = previous?.favoriteSnapshot
        )
        loadPlaylist(forceRefresh = forceRefresh)
    }

    fun updateOfflineMode(owner: Any, offlineMode: Boolean) {
        if (currentOwner !== owner || currentOfflineMode == offlineMode) return
        currentOfflineMode = offlineMode
        if (offlineMode) retry(offlineMode = true, owner = owner)
    }

    fun stop(owner: Any) {
        if (currentOwner !== owner) return
        playlistLoadJob?.cancel()
        currentOwner = null
        currentPlaylist = null
        _uiState.value = _uiState.value.copy(loading = false)
    }

    fun retry(offlineMode: Boolean = currentOfflineMode, owner: Any? = currentOwner) {
        if (currentOwner !== owner) return
        currentPlaylist?.let { start(it, forceRefresh = true, offlineMode = offlineMode, owner = owner) }
    }

    private fun loadPlaylist(forceRefresh: Boolean) {
        val playlist = currentPlaylist ?: return
        if (currentOfflineMode) {
            playlistLoadJob = viewModelScope.launch {
                val cached = withContext(Dispatchers.IO) { playlistCacheRepo.read(playlist.browseId, includeHiddenTracks = true) }
                if (cached != null) {
                    publishCachedPlaylist(cached, playlist, allowPrefetch = false)
                } else {
                    NPLogger.w(TAG, "offline without cached playlist: browseId=${playlist.browseId}")
                    _uiState.value = _uiState.value.copy(loading = false, error = PlaylistLoadFailure.Offline)
                }
            }
            return
        }
        val gateway = libraryGateway()
        if (gateway == null) {
            NPLogger.e(TAG, "library gateway missing: browseId=${playlist.browseId}")
            _uiState.value = _uiState.value.copy(loading = false, error = PlaylistLoadFailure.Unknown)
            return
        }
        playlistLoadJob = viewModelScope.launch {
            var previewPublished = false
            try {
                val cached = withContext(Dispatchers.IO) {
                    if (forceRefresh) null else playlistCacheRepo.read(playlist.browseId, includeHiddenTracks = true)
                }
                if (cached != null) {
                    val cacheFresh = isYouTubeMusicPlaylistCacheFresh(cached)
                    // 旧缓存等待远端确认后再预取，避免请求失败时继续加载内容
                    publishCachedPlaylist(cached, playlist, loading = !cacheFresh)
                    if (cacheFresh) {
                        return@launch
                    }
                    val preview = runCatching {
                        withContext(Dispatchers.IO) {
                            gateway.getPlaylistDetailPreview(playlist.browseId)
                        }
                    }.getOrElse { error ->
                        if (error is CancellationException) throw error
                        NPLogger.w(TAG, "playlist refresh failed, keeping cache: browseId=${playlist.browseId}", error)
                        publishCachedPlaylist(cached, playlist, error = playlistLoadFailure(error))
                        return@launch
                    }
                    if (preview.fullyLoaded && (preview.hasUsableTracks() || preview.filteredEmpty)) {
                        publishRemotePlaylist(
                            detail = preview,
                            fallback = playlist,
                            loading = false,
                            prefetchSource = "yt_playlist_detail_complete"
                        )
                        return@launch
                    }
                    if (cached.containsUnfilteredTracks &&
                        (!preview.hasUsableTracks() || preview.firstPageSignature() == cached.firstPageSignature)) {
                        publishCachedPlaylist(cached, playlist)
                        return@launch
                    }
                    if (preview.hasUsableTracks()) {
                        publishRemotePlaylist(
                            detail = preview,
                            fallback = playlist,
                            loading = false,
                            prefetchSource = "yt_playlist_detail_preview"
                        )
                        previewPublished = true
                    }
                } else {
                    runCatching {
                        withContext(Dispatchers.IO) {
                            gateway.getPlaylistDetailPreview(playlist.browseId)
                        }
                    }.logFallback(TAG) { "playlist preview failed: browseId=${playlist.browseId}" }.getOrNull()?.let { preview ->
                        if (preview.fullyLoaded && (preview.hasUsableTracks() || preview.filteredEmpty)) {
                            publishRemotePlaylist(
                                detail = preview,
                                fallback = playlist,
                                loading = false,
                                prefetchSource = "yt_playlist_detail_complete"
                            )
                            return@launch
                        }
                        if (preview.hasUsableTracks()) {
                            publishRemotePlaylist(
                                detail = preview,
                                fallback = playlist,
                                loading = true,
                                prefetchSource = "yt_playlist_detail_preview"
                            )
                            previewPublished = true
                        }
                    }
                }

                val detail = withContext(Dispatchers.IO) {
                    gateway.getPlaylistDetail(playlist.browseId)
                }
                val hasUsableTracks = detail.hasUsableTracks()
                if (detail.filteredEmpty || hasUsableTracks || !shouldMarkYouTubeMusicPlaylistTracksUnavailable(
                        declaredTrackCount = playlist.trackCount,
                        hasUsableTracks = hasUsableTracks
                    )
                ) {
                    publishRemotePlaylist(
                        detail = detail,
                        fallback = playlist,
                        loading = false,
                        prefetchSource = "yt_playlist_detail_load"
                    )
                } else if (cached != null) {
                    publishCachedPlaylist(cached, playlist)
                } else if (previewPublished) {
                    _uiState.value = _uiState.value.copy(
                        loading = false,
                        allTracksLoaded = false
                    )
                } else {
                    NPLogger.w(TAG, "playlist has no usable tracks: browseId=${playlist.browseId}, declared=${playlist.trackCount}")
                    _uiState.value = _uiState.value.copy(
                        loading = false,
                        error = null,
                        tracksUnavailable = true,
                        allTracksLoaded = false
                    )
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                NPLogger.w(TAG, "playlist load failed: browseId=${playlist.browseId}, previewShown=$previewPublished", error)
                val cached = withContext(Dispatchers.IO) {
                    playlistCacheRepo.read(playlist.browseId, includeHiddenTracks = true)
                }
                if (cached != null) {
                    publishCachedPlaylist(cached, playlist, error = playlistLoadFailure(error))
                    return@launch
                }
                if (previewPublished) {
                    _uiState.value = _uiState.value.copy(
                        loading = false,
                        error = playlistLoadFailure(error)
                    )
                    return@launch
                }
                _uiState.value = _uiState.value.copy(
                    loading = false,
                    error = playlistLoadFailure(error)
                )
            }
        }
    }

    private suspend fun publishCachedPlaylist(
        cached: CachedYouTubeMusicPlaylistDetail,
        fallback: YouTubeMusicPlaylist,
        loading: Boolean = false,
        error: PlaylistLoadFailure? = null,
        allowPrefetch: Boolean = true
    ) {
        val localPlaylists = localPlaylistsSnapshot()
        val cachedState = withContext(Dispatchers.Default) {
            val cachedPlaylist = cached.toYouTubeMusicPlaylist(fallback)
            val cachedTracks = cached.tracks
                .map { it.toPlaylistSongItem(cachedPlaylist) }
                .map { overlayUserEdits(it, localPlaylists) }
            YouTubeMusicPlaylistDetailUiState(
                loading = loading,
                error = error,
                playlist = cachedPlaylist,
                filteredEmpty = cached.filteredEmpty,
                tracks = cachedTracks,
                allTracksLoaded = true
            ).forDisplay(YouTubeContentSettings.preferences.value, cached.containsUnfilteredTracks)
        }
        _uiState.value = cachedState
        NPLogger.d(TAG, "published cached playlist: browseId=${cached.browseId}, tracks=${cachedState.tracks.size}, loading=$loading, error=$error")
        if (allowPrefetch && !loading && error == null && cachedState.tracks.isNotEmpty()) {
            prefetchQueue(cachedState.tracks, 0, "yt_playlist_detail_cached")
        }
    }

    private suspend fun publishRemotePlaylist(
        detail: YouTubeMusicPlaylistDetail,
        fallback: YouTubeMusicPlaylist,
        loading: Boolean,
        prefetchSource: String
    ) {
        val resolvedPlaylist = detail.toYouTubeMusicPlaylist(fallback = fallback)
        val localPlaylists = localPlaylistsSnapshot()
        val preferences = YouTubeContentSettings.preferences.value
        val locale = YouTubeContentSettings.systemLocale()
        val state = withContext(Dispatchers.Default) {
            val tracks = detail.tracks
                .map { it.toPlaylistSongItem(resolvedPlaylist) }
                .map { overlayUserEdits(it, localPlaylists) }
            YouTubeMusicPlaylistDetailUiState(
                loading = loading,
                playlist = resolvedPlaylist,
                filteredEmpty = detail.filteredEmpty,
                tracks = tracks,
                allTracksLoaded = detail.fullyLoaded
            ).forDisplay(preferences, containsUnfilteredTracks = !detail.filteredEmpty)
        }
        if (detail.fullyLoaded && detail.hasUsableTracks() && currentCatalogKey == preferences.catalogKey(locale)) {
            withContext(Dispatchers.IO) {
                cacheFullPlaylist(
                    browseId = fallback.browseId,
                    detail = detail,
                    playlist = resolvedPlaylist,
                    catalogKey = preferences.copy(hideExplicit = false, hideMusicVideos = false).catalogKey(locale)
                )
            }
        }
        _uiState.value = state
        NPLogger.d(TAG, "published remote playlist: browseId=${fallback.browseId}, tracks=${state.tracks.size}, " +
            "declared=${detail.trackCount}, complete=${detail.fullyLoaded}, source=$prefetchSource")
        if (state.tracks.isNotEmpty()) {
            prefetchQueue(state.tracks, 0, prefetchSource)
        }
    }

    private fun cacheFullPlaylist(
        browseId: String,
        detail: YouTubeMusicPlaylistDetail,
        playlist: YouTubeMusicPlaylist,
        catalogKey: String
    ) {
        playlistCacheRepo.save(
            CachedYouTubeMusicPlaylistDetail(
                browseId = browseId,
                playlistId = playlist.playlistId,
                title = playlist.title,
                subtitle = playlist.subtitle,
                creatorName = playlist.creatorName,
                coverUrl = playlist.coverUrl,
                trackCount = playlist.trackCount,
                firstPageSignature = detail.firstPageSignature(),
                catalogKey = catalogKey,
                filteredEmpty = detail.filteredEmpty,
                tracks = detail.tracks.map { it.toCachedTrack() }
            )
        )
    }

    private fun YouTubeMusicTrack.toCachedTrack(): CachedYouTubeMusicPlaylistTrack {
        return CachedYouTubeMusicPlaylistTrack(
            videoId = videoId,
            contentLabel = contentLabel,
            name = name,
            artist = artist,
            albumName = albumName,
            durationMs = durationMs,
            coverUrl = coverUrl
        )
    }

    private fun YouTubeMusicPlaylistDetail.firstPageSignature(): String {
        return buildString {
            append(playlistId)
            append('#')
            tracks.take(YOUTUBE_MUSIC_PLAYLIST_SIGNATURE_TRACK_LIMIT).forEach { track ->
                append(track.videoId)
                append('|')
            }
        }
    }

    private suspend fun localPlaylistsSnapshot(): List<LocalPlaylist> {
        return if (localPlaylistRepo.awaitInitialized()) {
            localPlaylistRepo.playlists.value.toList()
        } else {
            emptyList()
        }
    }

    private fun overlayUserEdits(
        baseSong: SongItem,
        localPlaylists: List<LocalPlaylist>
    ): SongItem {
        return overlayYouTubeMusicUserEdits(baseSong, PlayerManager.currentSongFlow.value, localPlaylists)
    }
}

internal fun YouTubeMusicPlaylistDetail.hasUsableTracks(): Boolean {
    return tracks.any { it.videoId.isNotBlank() && it.name.isNotBlank() }
}

internal fun YouTubeMusicPlaylistDetail.toYouTubeMusicPlaylist(
    fallback: YouTubeMusicPlaylist
): YouTubeMusicPlaylist {
    return fallback.withDetailMetadata(
        playlistId = playlistId,
        title = title,
        subtitle = subtitle,
        coverUrl = coverUrl,
        trackCount = resolveYouTubeMusicPlaylistTrackCount(trackCount, tracks.size, fallback.trackCount, filteredEmpty)
    )
}

internal fun CachedYouTubeMusicPlaylistDetail.toYouTubeMusicPlaylist(
    fallback: YouTubeMusicPlaylist
): YouTubeMusicPlaylist {
    return fallback.withDetailMetadata(
        playlistId = playlistId,
        title = title,
        subtitle = subtitle,
        coverUrl = coverUrl,
        trackCount = resolveYouTubeMusicPlaylistTrackCount(trackCount, tracks.size, fallback.trackCount, filteredEmpty)
    ).copy(
        creatorName = creatorName.orEmpty().trim().ifBlank { fallback.creatorName.trim() }
    )
}

private fun YouTubeMusicPlaylist.withDetailMetadata(
    playlistId: String,
    title: String,
    subtitle: String,
    coverUrl: String,
    trackCount: Int
): YouTubeMusicPlaylist {
    return copy(
        playlistId = playlistId.ifBlank { this.playlistId },
        title = title.ifBlank { this.title },
        subtitle = subtitle.ifBlank { this.subtitle },
        coverUrl = coverUrl.ifBlank { this.coverUrl },
        trackCount = trackCount
    )
}

private fun resolveYouTubeMusicPlaylistTrackCount(declared: Int, loaded: Int, fallback: Int, filteredEmpty: Boolean): Int {
    return when {
        filteredEmpty -> 0
        declared > 0 -> declared
        loaded > 0 -> loaded
        else -> fallback
    }
}

internal fun YouTubeMusicTrack.toPlaylistSongItem(playlist: YouTubeMusicPlaylist): SongItem {
    return buildYouTubeMusicPlaylistSong(playlist, videoId, name, artist, albumName, durationMs, coverUrl, contentLabel)
}

internal fun CachedYouTubeMusicPlaylistTrack.toPlaylistSongItem(playlist: YouTubeMusicPlaylist): SongItem {
    return buildYouTubeMusicPlaylistSong(playlist, videoId, name, artist, albumName, durationMs, coverUrl, contentLabel)
}

private fun buildYouTubeMusicPlaylistSong(
    playlist: YouTubeMusicPlaylist,
    videoId: String,
    name: String,
    artist: String,
    albumName: String,
    durationMs: Long,
    coverUrl: String,
    contentLabel: YouTubeContentLabel?
): SongItem {
    val resolvedArtist = resolveYouTubeMusicPlaylistTrackArtist(
        trackArtist = artist,
        playlistCreatorName = playlist.creatorName
    )
    val resolvedCoverUrl = resolveYouTubeMusicPlaylistTrackCoverUrl(playlist, videoId, coverUrl)
    val playlistContextId = playlist.playlistId.ifBlank { null }
    return SongItem(
        youtubeContentLabel = contentLabel,
        id = stableYouTubeMusicId(videoId),
        name = name,
        artist = resolvedArtist,
        album = albumName.ifBlank { playlist.title },
        albumId = stableYouTubeMusicId(playlistContextId ?: videoId),
        durationMs = durationMs,
        coverUrl = resolvedCoverUrl,
        mediaUri = buildYouTubeMusicMediaUri(videoId = videoId, playlistId = playlistContextId),
        originalName = name,
        originalArtist = resolvedArtist,
        originalCoverUrl = resolvedCoverUrl,
        channelId = "youtubeMusic",
        audioId = videoId,
        playlistContextId = playlistContextId
    )
}

/**
 * 专辑曲目行通常不带缩略图, 视频缩略图又可能是 MV 截帧, 所以专辑里优先用专辑封面
 * 普通歌单的曲目来源各异, 仍按视频缩略图兜底
 */
internal fun resolveYouTubeMusicPlaylistTrackCoverUrl(
    playlist: YouTubeMusicPlaylist,
    videoId: String,
    trackCoverUrl: String
): String {
    if (trackCoverUrl.isNotBlank()) return trackCoverUrl
    val albumCoverUrl = playlist.coverUrl.takeIf { playlist.isYouTubeMusicAlbum() }.orEmpty()
    return albumCoverUrl
        .ifBlank { youtubeMusicThumbnailUrl(videoId) }
        .ifBlank { playlist.coverUrl }
}

internal fun YouTubeMusicPlaylist.isYouTubeMusicAlbum(): Boolean {
    return browseId.startsWith(YOUTUBE_MUSIC_ALBUM_BROWSE_PREFIX) ||
        playlistId.startsWith(YOUTUBE_MUSIC_ALBUM_PLAYLIST_PREFIX) ||
        browseId.removePrefix("VL").startsWith(YOUTUBE_MUSIC_ALBUM_PLAYLIST_PREFIX)
}

private const val YOUTUBE_MUSIC_ALBUM_BROWSE_PREFIX = "MPRE"
private const val YOUTUBE_MUSIC_ALBUM_PLAYLIST_PREFIX = "OLAK5uy_"

/** 正在播放的版本优先于本地歌单里的同一首歌, 两者都没有时保持远端数据 */
internal fun overlayYouTubeMusicUserEdits(
    baseSong: SongItem,
    currentSong: SongItem?,
    localPlaylists: List<LocalPlaylist>
): SongItem {
    val editedSong = currentSong?.takeIf { it.sameIdentityAs(baseSong) }
        ?: localPlaylists
            .asSequence()
            .flatMap { it.songs.asSequence() }
            .firstOrNull { it.sameIdentityAs(baseSong) }
        ?: return baseSong
    return mergeYouTubeMusicSongEdits(baseSong, editedSong)
}

internal fun mergeYouTubeMusicSongEdits(baseSong: SongItem, editedSong: SongItem): SongItem {
    return baseSong
        .withMatchedLyricsFrom(editedSong)
        .withOriginalMetadataFrom(editedSong)
        .copy(
            userLyricOffsetMs = editedSong.userLyricOffsetMs,
            customCoverUrl = editedSong.customCoverUrl,
            customName = editedSong.customName,
            customArtist = editedSong.customArtist
        )
}

private fun SongItem.withMatchedLyricsFrom(editedSong: SongItem): SongItem {
    return copy(
        matchedLyric = editedSong.matchedLyric ?: matchedLyric,
        matchedTranslatedLyric = editedSong.matchedTranslatedLyric ?: matchedTranslatedLyric,
        matchedLyricSource = editedSong.matchedLyricSource ?: matchedLyricSource,
        matchedSongId = editedSong.matchedSongId ?: matchedSongId
    )
}

private fun SongItem.withOriginalMetadataFrom(editedSong: SongItem): SongItem {
    return copy(
        originalName = editedSong.originalName ?: originalName,
        originalArtist = editedSong.originalArtist ?: originalArtist,
        originalCoverUrl = editedSong.originalCoverUrl ?: originalCoverUrl,
        originalLyric = editedSong.originalLyric ?: originalLyric,
        originalTranslatedLyric = editedSong.originalTranslatedLyric ?: originalTranslatedLyric
    )
}
