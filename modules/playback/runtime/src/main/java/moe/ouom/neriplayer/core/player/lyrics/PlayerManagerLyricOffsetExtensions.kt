package moe.ouom.neriplayer.core.player.lyrics

import moe.ouom.neriplayer.data.identity.sameIdentityAs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.data.local.playlist.runLocalPlaylistMutationSafely
import moe.ouom.neriplayer.data.model.music.MusicPlatform
import moe.ouom.neriplayer.core.player.host.PlayerDependencies
import moe.ouom.neriplayer.data.model.playback.storage.PlayerMetadataClearRequest as RestorableMetadataClearPolicy
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.lyrics.offset.rebaseLyricUserOffsetMs
import moe.ouom.neriplayer.lyrics.offset.saturatingAddLyricOffsetMs
import moe.ouom.neriplayer.lyrics.offset.shouldRebaseLyricOffsetForSource
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.persistence.runSongMetadataMutation
import moe.ouom.neriplayer.core.player.persistence.downloadedLocalFilesCoverCandidates

internal suspend fun PlayerManager.updateUserLyricOffsetImpl(
    songToUpdate: SongItem,
    newOffset: Long
) = runSongMetadataMutation {
    NPLogger.d(
        "NERI-PlayerManager",
        "updateUserLyricOffset: song=${songToUpdate.name}, id=${songToUpdate.id}, newOffset=$newOffset"
    )
    updateQueuedSong(songToUpdate) { it.copy(userLyricOffsetMs = newOffset) }

    if (isCurrentSong(songToUpdate)) {
        setCurrentSongForPlayback(currentSongFlow.value?.copy(userLyricOffsetMs = newOffset))
    }

    val latestSong = currentPlaylist.firstOrNull { it.sameIdentityAs(songToUpdate) }
        ?: currentSongFlow.value?.takeIf { it.sameIdentityAs(songToUpdate) }
    if (latestSong != null) {
        runLocalPlaylistMutationSafely("updateUserLyricOffset") {
            withContext(Dispatchers.IO) {
                localRepo.updateSongMetadata(
                    originalSong = songToUpdate,
                    newSongInfo = latestSong,
                    triggerSync = true
                )
            }
        }
        PlayerDependencies.downloads.syncDownloadedSongMetadataNow(
            song = latestSong,
            clearRestorableOverrides = RestorableMetadataClearPolicy(
                userLyricOffset = true
            )
        )
    }

    persistState()
}

internal suspend fun PlayerManager.rebaseUserLyricOffsetsForSourceImpl(
    targetSource: MusicPlatform,
    previousDefaultOffsetMs: Long,
    newDefaultOffsetMs: Long
) = runSongMetadataMutation {
    if (previousDefaultOffsetMs == newDefaultOffsetMs) {
        return@runSongMetadataMutation
    }
    NPLogger.d(
        "NERI-PlayerManager",
        "rebaseUserLyricOffsetsForSource: source=$targetSource old=$previousDefaultOffsetMs new=$newDefaultOffsetMs"
    )
    val queueChanged = updateCurrentQueueSongs { playlist ->
        var changed = false
        val rebasedPlaylist = playlist.map { song ->
            if (
                !shouldRebaseLyricOffsetForSource(
                    lyricSource = song.matchedLyricSource,
                    targetSource = targetSource,
                    userOffsetMs = song.userLyricOffsetMs
                )
            ) {
                return@map song
            }
            changed = true
            song.copy(
                userLyricOffsetMs = rebaseLyricUserOffsetMs(
                    userOffsetMs = song.userLyricOffsetMs,
                    previousDefaultOffsetMs = previousDefaultOffsetMs,
                    newDefaultOffsetMs = newDefaultOffsetMs
                )
            )
        }
        rebasedPlaylist.takeIf { changed }
    } != null

    val currentSong = currentSongFlow.value
    val currentSongForRebase = currentSong
        ?.takeIf {
            shouldRebaseLyricOffsetForSource(
                lyricSource = it.matchedLyricSource,
                targetSource = targetSource,
                userOffsetMs = it.userLyricOffsetMs
            )
        }
    val rebasedCurrentSong = currentSongForRebase
        ?.let { song ->
            song.copy(
                userLyricOffsetMs = rebaseLyricUserOffsetMs(
                    userOffsetMs = song.userLyricOffsetMs,
                    previousDefaultOffsetMs = previousDefaultOffsetMs,
                    newDefaultOffsetMs = newDefaultOffsetMs
                )
            )
        }
    if (currentSongForRebase != null && rebasedCurrentSong != null) {
        val hasPendingLyriconUpdate = externalLyricOutput.hasPendingLyriconUpdate()
        setCurrentSongForPlayback(rebasedCurrentSong, syncLyricon = false)
        if (hasPendingLyriconUpdate) {
            externalLyricOutput.syncLyriconSong(
                song = rebasedCurrentSong,
                lyricOffsetOverrideMs = saturatingAddLyricOffsetMs(
                    value = previousDefaultOffsetMs,
                    delta = currentSongForRebase.userLyricOffsetMs
                )
            )
        }
    }

    val localUpdateSucceeded = runLocalPlaylistMutationSafely("rebaseLyricOffsetsForSource") {
        withContext(Dispatchers.IO) {
            localRepo.rebaseLyricOffsetsForSource(
                targetSource = targetSource,
                previousDefaultOffsetMs = previousDefaultOffsetMs,
                newDefaultOffsetMs = newDefaultOffsetMs
            )
        }
    }
    if (localUpdateSucceeded.isSuccess) {
        PlayerDependencies.repositories.playlistUsageRepo.syncLocalEntries(
            playlists = localRepo.playlists.value,
            localFilesCoverCandidates = downloadedLocalFilesCoverCandidates()
        )
    }

    if (queueChanged || rebasedCurrentSong != null) {
        persistState()
    }
}
