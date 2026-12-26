package moe.ouom.neriplayer.core.download.manager.catalog

import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.catalog.matchesDownloadedSong
import moe.ouom.neriplayer.core.download.manager.state.DownloadedSongCatalogState
import moe.ouom.neriplayer.core.player.download.DownloadedSidecarReferences
import moe.ouom.neriplayer.data.identity.identity
import moe.ouom.neriplayer.data.identity.remoteDownloadIdentityOrNull
import moe.ouom.neriplayer.data.identity.remoteSourceIdentityOrNull
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadedSong
import moe.ouom.neriplayer.data.model.stableKey

internal class DownloadOptimisticCatalogEntry(
    private val downloadedSongCatalog: DownloadedSongCatalogState
) {
    internal fun buildOptimisticDownloadedSongImpl(
        song: SongItem,
        storedAudio: StoredEntry,
        sidecarReferences: DownloadedSidecarReferences? = null
    ): DownloadedSong {
        val remoteSource = song.remoteDownloadIdentityOrNull()
            ?: song.remoteSourceIdentityOrNull()
            ?: song.takeUnless { LocalSongSupport.isLocalSong(it, null) }?.identity()
        val rawSourceChannel = song.channelId
            ?.trim()
            ?.takeIf { it.isNotBlank() && !it.equals("local", ignoreCase = true) }
        val sourceChannel = rawSourceChannel ?: remoteSource?.album
        val sourceAudioId = song.audioId
            ?.trim()
            ?.takeIf { rawSourceChannel != null && it.isNotBlank() }
            ?: remoteSource
                ?.takeIf { sourceChannel.equals("netease", ignoreCase = true) }
                ?.id
                ?.toString()
        val sourceSubAudioId = song.subAudioId
            ?.trim()
            ?.takeIf { rawSourceChannel != null && it.isNotBlank() }
        val previousSong = findCatalogEntry(song, storedAudio)
        val resolvedDownloadTime = previousSong?.downloadTime
            ?: storedAudio.lastModifiedMs.takeIf { it > 0L }
            ?: System.currentTimeMillis()

        return DownloadedSong(
            id = song.id,
            name = song.name,
            artist = song.artist,
            album = song.album,
            filePath = storedAudio.reference,
            fileSize = storedAudio.sizeBytes.coerceAtLeast(0L),
            downloadTime = resolvedDownloadTime,
            coverPath = sidecarReferences?.coverReference ?: previousSong?.coverPath,
            coverUrl = song.coverUrl,
            matchedLyric = song.matchedLyric,
            matchedTranslatedLyric = song.matchedTranslatedLyric,
            matchedRomanizedLyric = song.matchedRomanizedLyric,
            matchedLyricSource = song.matchedLyricSource?.name,
            matchedSongId = song.matchedSongId,
            userLyricOffsetMs = song.userLyricOffsetMs,
            customCoverUrl = song.customCoverUrl,
            customName = song.customName,
            customArtist = song.customArtist,
            originalName = song.originalName,
            originalArtist = song.originalArtist,
            originalCoverUrl = song.originalCoverUrl,
            originalLyric = song.originalLyric,
            originalTranslatedLyric = song.originalTranslatedLyric,
            originalRomanizedLyric = song.originalRomanizedLyric,
            mediaUri = storedAudio.mediaUri,
            durationMs = song.durationMs.coerceAtLeast(0L),
            stableKey = remoteSource?.stableKey() ?: song.stableKey(),
            sourceIdentityAlbum = remoteSource?.album,
            sourceMediaUri = remoteSource?.mediaUri,
            sourceChannelId = sourceChannel,
            sourceAudioId = sourceAudioId,
            sourceSubAudioId = sourceSubAudioId,
            youtubeContentLabel = song.youtubeContentLabel
                ?: previousSong?.takeIf { it.stableKey == song.stableKey() }?.youtubeContentLabel,
            sourcePlaylistContextId = song.playlistContextId?.takeIf { remoteSource != null },
            localFileName = storedAudio.logicalName
        )
    }

    // 启动时会对整个曲库逐首调用，每次都遍历目录的话，几千首歌就是上千万次比对
    private fun findCatalogEntry(song: SongItem, storedAudio: StoredEntry): DownloadedSong? {
        val index = downloadedSongCatalog.index
        return index.songsByLocalReference[storedAudio.reference]
            ?: index.find(song)?.takeIf { downloadedSong -> matchesDownloadedSong(song, downloadedSong) }
    }
}
