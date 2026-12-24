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
 * File: moe.ouom.neriplayer.ui.viewmodel.playlist/LocalPlaylistDetailViewModel
 * Updated: 2026/3/23
 */

import moe.ouom.neriplayer.common.locale.LocalizedPlaceholders
import moe.ouom.neriplayer.data.identity.identity
import moe.ouom.neriplayer.data.identity.stableKey
import java.util.concurrent.atomic.AtomicInteger
import moe.ouom.neriplayer.data.model.local.LocalAudioScanPhase
import moe.ouom.neriplayer.data.model.local.LocalAudioScanProgress
import moe.ouom.neriplayer.data.local.audioimport.localSongSourceModificationComparator
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.model.SongIdentity
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.stableKey
import java.util.Locale

data class LocalScanPreviewState(
    val visible: Boolean = false,
    val isScanning: Boolean = false,
    val scanProgress: LocalAudioScanProgress = LocalAudioScanProgress(),
    val songs: List<SongItem> = emptyList(),
    val query: String = "",
    val metadataOnly: Boolean = false,
    val hideExistingLocalPlaylistSongs: Boolean = false,
    val existingLocalPlaylistKeys: Set<String> = emptySet(),
    val hideDuplicateMetadataSongs: Boolean = false,
    val duplicateMetadataKeys: Set<String> = emptySet(),
    val metadataPendingKeys: Set<String> = emptySet(),
    val selectedKeys: Set<String> = emptySet()
)

internal fun scannedSongKeysAlreadyInLocalPlaylists(
    scannedSongs: List<SongItem>,
    localPlaylists: List<LocalPlaylist>
): Set<String> {
    if (scannedSongs.isEmpty() || localPlaylists.isEmpty()) return emptySet()

    val existingAddedLocalSongs = localPlaylists
        .asSequence()
        .flatMap { it.songs.asSequence() }
        .filter { LocalSongSupport.isLocalSong(it, null) }
        .toList()
    val existingAddedLocalIndex = LocalScanDuplicateIndex(existingAddedLocalSongs)
    return scannedSongs.asSequence()
        .filter { song ->
            LocalSongSupport.isLocalSong(song, null) && existingAddedLocalIndex.contains(song)
        }
        .mapTo(LinkedHashSet()) { it.stableKey() }
}

internal fun duplicateScannedSongKeysByMetadata(scannedSongs: List<SongItem>): Set<String> {
    if (scannedSongs.size < 2) return emptySet()

    val seenMetadata = HashSet<LocalScanMetadataFingerprint>(scannedSongs.size)
    return buildSet {
        scannedSongs.forEach { song ->
            val fingerprint = song.localScanMetadataFingerprint() ?: return@forEach
            if (!seenMetadata.add(fingerprint)) {
                add(song.stableKey())
            }
        }
    }
}

internal fun remapScanPreviewKeySet(
    keys: Set<String>,
    previousSong: SongItem,
    updatedSong: SongItem
): Set<String> {
    val previousKey = previousSong.stableKey()
    val updatedKey = updatedSong.stableKey()
    if (previousKey == updatedKey || previousKey !in keys) return keys
    return keys - previousKey + updatedKey
}

internal fun mergeLocalMetadataRefreshCandidates(
    pending: Map<String, SongItem>,
    incoming: List<SongItem>
): LinkedHashMap<String, SongItem> {
    val merged = LinkedHashMap<String, SongItem>(pending.size + incoming.size)
    merged.putAll(pending)
    incoming.forEach { song ->
        merged[song.stableKey()] = song
    }
    return merged
}

internal fun applyHydratedSongsToScanPreview(
    state: LocalScanPreviewState,
    hydratedSongs: List<SongItem?>,
    progress: LocalAudioScanProgress,
    startIndex: Int = 0,
    targetKeys: List<String>? = null,
    hasMeaningfulMetadata: ((SongItem) -> Boolean)? = null
): LocalScanPreviewState {
    require(startIndex >= 0) { "startIndex must be non-negative" }
    val resolvedProgress = newerScanProgress(state.scanProgress, progress)
    if (hydratedSongs.isEmpty() || state.songs.isEmpty()) {
        return state.copy(scanProgress = resolvedProgress)
    }

    val batch = ScanPreviewHydrationBatch(state)
    hydratedSongs.forEachIndexed { index, hydratedSong ->
        val targetIndex = batch.targetIndex(
            targetKey = targetKeys?.getOrNull(index),
            fallbackIndex = startIndex + index
        )
        if (hydratedSong != null) {
            batch.replace(targetIndex, hydratedSong)
        }
    }
    val hiddenKeys = scanPreviewHiddenKeys(
        songs = batch.songs,
        pendingKeys = batch.metadataPendingKeys,
        options = state,
        existingLocalPlaylistKeys = batch.existingLocalPlaylistKeys,
        duplicateMetadataKeys = batch.duplicateMetadataKeys,
        hasMeaningfulMetadata = hasMeaningfulMetadata
    )
    return state.copy(
        scanProgress = resolvedProgress,
        songs = batch.songs,
        selectedKeys = batch.selectedKeys - hiddenKeys,
        existingLocalPlaylistKeys = batch.existingLocalPlaylistKeys,
        duplicateMetadataKeys = batch.duplicateMetadataKeys,
        metadataPendingKeys = batch.metadataPendingKeys
    )
}

private fun newerScanProgress(
    current: LocalAudioScanProgress,
    incoming: LocalAudioScanProgress
): LocalAudioScanProgress {
    return if (current.processed > incoming.processed) current else incoming
}

private class ScanPreviewHydrationBatch(state: LocalScanPreviewState) {
    val songs = state.songs.toMutableList()
    var selectedKeys = state.selectedKeys
        private set
    var existingLocalPlaylistKeys = state.existingLocalPlaylistKeys
        private set
    var duplicateMetadataKeys = state.duplicateMetadataKeys
        private set
    var metadataPendingKeys = state.metadataPendingKeys
        private set

    // 批量回填时用稳定键索引，避免每首歌都线性扫描整个预览列表
    private val songIndexByStableKey = HashMap<String, Int>(songs.size).also { index ->
        songs.forEachIndexed { position, song -> index.putIfAbsent(song.stableKey(), position) }
    }

    fun targetIndex(targetKey: String?, fallbackIndex: Int): Int {
        val indexedPosition = targetKey?.let(songIndexByStableKey::get) ?: return fallbackIndex
        return if (indexedPosition >= 0) indexedPosition else fallbackIndex
    }

    fun replace(targetIndex: Int, hydratedSong: SongItem) {
        val previousSong = songs.getOrNull(targetIndex) ?: return
        songs[targetIndex] = hydratedSong
        val previousKey = previousSong.stableKey()
        val hydratedKey = hydratedSong.stableKey()
        songIndexByStableKey.remove(previousKey, targetIndex)
        songIndexByStableKey.putIfAbsent(hydratedKey, targetIndex)
        selectedKeys = remapScanPreviewKeySet(selectedKeys, previousSong, hydratedSong)
        existingLocalPlaylistKeys = remapScanPreviewKeySet(
            existingLocalPlaylistKeys,
            previousSong,
            hydratedSong
        )
        duplicateMetadataKeys = remapScanPreviewKeySet(
            duplicateMetadataKeys,
            previousSong,
            hydratedSong
        )
        metadataPendingKeys = metadataPendingKeys - previousKey - hydratedKey
    }
}

internal fun scanPreviewHiddenKeys(
    songs: List<SongItem>,
    pendingKeys: Set<String>,
    options: LocalScanPreviewState,
    existingLocalPlaylistKeys: Set<String>,
    duplicateMetadataKeys: Set<String>,
    hasMeaningfulMetadata: ((SongItem) -> Boolean)?
): Set<String> = buildSet {
    if (options.metadataOnly && hasMeaningfulMetadata != null) {
        songs
            .asSequence()
            .filter { song ->
                song.stableKey() !in pendingKeys && !hasMeaningfulMetadata(song)
            }
            .forEach { song -> add(song.stableKey()) }
    }
    if (options.hideExistingLocalPlaylistSongs) {
        addAll(existingLocalPlaylistKeys)
    }
    if (options.hideDuplicateMetadataSongs) {
        addAll(duplicateMetadataKeys)
    }
}

internal fun buildLocalScanPreviewState(
    songs: List<SongItem>,
    localPlaylists: List<LocalPlaylist>,
    options: LocalScanPreviewState,
    metadataPendingKeys: Set<String>,
    selectedKeys: Set<String>?,
    progress: LocalAudioScanProgress,
    hasMeaningfulMetadata: (SongItem) -> Boolean
): LocalScanPreviewState {
    val preparedSongs = sortScannedSongsBySourceTime(songs)
    val preparedSongKeys = preparedSongs.mapTo(LinkedHashSet(preparedSongs.size)) {
        it.stableKey()
    }
    val pendingKeys = metadataPendingKeys.intersect(preparedSongKeys)
    val existingLocalPlaylistKeys = scannedSongKeysAlreadyInLocalPlaylists(
        scannedSongs = preparedSongs,
        localPlaylists = localPlaylists
    )
    val duplicateMetadataKeys = duplicateScannedSongKeysByMetadata(preparedSongs)
    val hiddenKeys = scanPreviewHiddenKeys(
        songs = preparedSongs,
        pendingKeys = pendingKeys,
        options = options,
        existingLocalPlaylistKeys = existingLocalPlaylistKeys,
        duplicateMetadataKeys = duplicateMetadataKeys,
        hasMeaningfulMetadata = hasMeaningfulMetadata
    )
    val initialSelection = selectedKeys ?: preparedSongKeys
    return LocalScanPreviewState(
        visible = true,
        isScanning = progress.phase != LocalAudioScanPhase.COMPLETED,
        scanProgress = progress,
        songs = preparedSongs,
        query = options.query,
        metadataOnly = options.metadataOnly,
        hideExistingLocalPlaylistSongs = options.hideExistingLocalPlaylistSongs,
        existingLocalPlaylistKeys = existingLocalPlaylistKeys,
        hideDuplicateMetadataSongs = options.hideDuplicateMetadataSongs,
        duplicateMetadataKeys = duplicateMetadataKeys,
        metadataPendingKeys = pendingKeys,
        selectedKeys = initialSelection.intersect(preparedSongKeys) - hiddenKeys
    )
}

internal fun sortScannedSongsBySourceTime(songs: List<SongItem>): List<SongItem> {
    return songs.sortedWith(localSongSourceModificationComparator())
}

private data class LocalScanMetadataFingerprint(
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long
)

private fun SongItem.localScanMetadataFingerprint(): LocalScanMetadataFingerprint? {
    val title = normalizeLocalScanMetadataText(name)
    val artist = normalizeLocalScanMetadataText(artist)
    val album = normalizeLocalScanMetadataText(album)
    if (
        title.isBlank() ||
        artist.isBlank() ||
        album.isBlank() ||
        album == LocalSongSupport.LOCAL_ALBUM_IDENTITY ||
        durationMs <= 0L
    ) {
        return null
    }
    return LocalScanMetadataFingerprint(
        title = title,
        artist = artist,
        album = album,
        durationMs = durationMs
    )
}

private fun normalizeLocalScanMetadataText(value: String): String {
    return value
        .trim()
        .lowercase(Locale.ROOT)
        .replace(LOCAL_SCAN_METADATA_WHITESPACE, " ")
}

private val LOCAL_SCAN_METADATA_WHITESPACE = Regex("\\s+")

internal fun shouldThrottleScanMetadataHydration(
    workerSlot: Int,
    playbackIntentActive: Boolean
): Boolean = playbackIntentActive && workerSlot >= SCAN_METADATA_HYDRATION_PLAYBACK_PARALLELISM

internal fun claimNextScanMetadataHydrationIndex(
    nextSongIndex: AtomicInteger,
    totalCount: Int
): Int? {
    return nextSongIndex.getAndIncrement().takeIf { it < totalCount }
}

private const val SCAN_METADATA_HYDRATION_PLAYBACK_PARALLELISM = 1

private class LocalScanDuplicateIndex(songs: List<SongItem>) {
    private val identities = HashSet<SongIdentity>(songs.size)
    private val localKeys = HashSet<String>()

    init {
        songs.forEach { song ->
            identities += song.identity()
            localKeys += LocalSongSupport.localDuplicateKeys(
                song = song,
                includeMetadataFallback = true
            )
        }
    }

    fun contains(song: SongItem): Boolean {
        return song.identity() in identities ||
            LocalSongSupport.localDuplicateKeys(
                song = song,
                includeMetadataFallback = true
            ).any(localKeys::contains)
    }
}

internal fun hasMeaningfulLocalScanMetadata(
    song: SongItem,
    unknownArtist: String,
    isLocalFilesAlbum: (String) -> Boolean
): Boolean {
    return song.hasLocalScanTitleMetadata() ||
        song.artist.isMeaningfulMetadata(unknownArtist) ||
        song.album.isMeaningfulAlbum(isLocalFilesAlbum) ||
        song.hasLocalScanCover()
}

internal fun shouldHydrateLocalScanMetadata(
    song: SongItem,
    unknownArtist: String,
    identityPending: Boolean = false
): Boolean {
    // 延后的身份仍需核对原始标签，系统提供的可读歌手也可能解码错误
    return identityPending || isPlaceholderLocalScanArtist(song.artist, unknownArtist)
}

private val LOCAL_SCAN_PLACEHOLDER_ARTISTS =
    listOf("<unknown>", "<unknown artist>") + LocalizedPlaceholders.unknownArtists

private fun isPlaceholderLocalScanArtist(artist: String, unknownArtist: String): Boolean {
    val value = artist.trim()
    if (value.isBlank() || value.equals(unknownArtist, ignoreCase = true)) return true
    for (placeholder in LOCAL_SCAN_PLACEHOLDER_ARTISTS) {
        if (value.equals(placeholder, ignoreCase = true)) return true
    }
    return false
}

private fun SongItem.localScanFileTitle(): String {
    return localFileName?.substringBeforeLast('.')?.trim().orEmpty()
}

private fun SongItem.hasLocalScanTitleMetadata(): Boolean {
    val fileTitle = localScanFileTitle()
    return name.isNotBlank() && (fileTitle.isBlank() || !name.equals(fileTitle, ignoreCase = true))
}

private fun SongItem.hasLocalScanCover(): Boolean {
    return !coverUrl.isNullOrBlank() || !originalCoverUrl.isNullOrBlank()
}

private fun String.isMeaningfulMetadata(unknownArtist: String): Boolean {
    val value = trim()
    return value.isNotBlank() && !value.equals(unknownArtist, ignoreCase = true) &&
        !LocalizedPlaceholders.isUnknownArtist(value)
}

private fun String.isMeaningfulAlbum(isLocalFilesAlbum: (String) -> Boolean): Boolean {
    val value = trim()
    if (value.isBlank()) return false
    if (value == LocalSongSupport.LOCAL_ALBUM_IDENTITY) return false
    return !isLocalFilesAlbum(value)
}
