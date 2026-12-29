package moe.ouom.neriplayer.core.player.lyrics

import moe.ouom.neriplayer.core.player.persistence.metadata.SongMetadataMutations
import moe.ouom.neriplayer.data.identity.sameIdentityAs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.data.local.playlist.runLocalPlaylistMutationSafely
import moe.ouom.neriplayer.data.model.music.MusicPlatform
import moe.ouom.neriplayer.data.model.playback.storage.PlayerMetadataClearRequest as RestorableMetadataClearPolicy
import moe.ouom.neriplayer.lyrics.offset.rebaseLyricUserOffsetMs
import moe.ouom.neriplayer.lyrics.offset.saturatingAddLyricOffsetMs
import moe.ouom.neriplayer.lyrics.offset.shouldRebaseLyricOffsetForSource
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.persistence.metadata.copyToEdit
import moe.ouom.neriplayer.core.player.queue.state.PlayerQueueStateStore
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner
import moe.ouom.neriplayer.core.player.lyrics.output.ExternalLyricOutputOwner
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.core.player.host.PlayerDownloadAccess
import moe.ouom.neriplayer.data.playlist.usage.PlaylistUsageRepository

internal class LyricOffsetEditor(
    private val queueStore: PlayerQueueStateStore,
    private val nowPlaying: NowPlayingStateOwner,
    private val externalLyricOutput: ExternalLyricOutputOwner,
    private val localRepo: () -> LocalPlaylistRepository,
    private val downloads: () -> PlayerDownloadAccess,
    private val playlistUsageRepo: () -> PlaylistUsageRepository,
    private val mutations: SongMetadataMutations,
    private val port: LyricOffsetEditorPort
) {
    suspend fun updateUserLyricOffset(
        songToUpdate: SongItem,
        newOffset: Long
    ) = mutations.runSongMetadataMutation {
        NPLogger.d(
            "NERI-PlayerManager",
            "updateUserLyricOffset: song=${songToUpdate.name}, id=${songToUpdate.id}, newOffset=$newOffset"
        )
        queueStore.updateSongMatching(songToUpdate) { it.copy(userLyricOffsetMs = newOffset) }

        if (nowPlaying.currentSong.value?.sameIdentityAs(songToUpdate) == true) {
            port.setCurrentSongForPlayback(nowPlaying.currentSong.value?.copy(userLyricOffsetMs = newOffset), syncLyricon = true)
        }

        val shown = queueStore.songMatching(songToUpdate)
            ?: nowPlaying.currentSong.value?.takeIf { it.sameIdentityAs(songToUpdate) }
        val latestSong = shown?.let { copyToEdit(songToUpdate, it) }?.copy(userLyricOffsetMs = newOffset)
        if (latestSong != null) {
            runLocalPlaylistMutationSafely("updateUserLyricOffset") {
                withContext(Dispatchers.IO) {
                    localRepo().updateSongMetadata(
                        originalSong = songToUpdate,
                        newSongInfo = latestSong,
                        triggerSync = true
                    )
                }
            }
            downloads().syncDownloadedSongMetadataNow(
                song = latestSong,
                clearRestorableOverrides = RestorableMetadataClearPolicy(
                    userLyricOffset = true
                )
            )
        }

        port.persistState()
    }

    suspend fun rebaseUserLyricOffsetsForSource(
        targetSource: MusicPlatform,
        previousDefaultOffsetMs: Long,
        newDefaultOffsetMs: Long
    ) = mutations.runSongMetadataMutation {
        if (previousDefaultOffsetMs == newDefaultOffsetMs) {
            return@runSongMetadataMutation
        }
        NPLogger.d(
            "NERI-PlayerManager",
            "rebaseUserLyricOffsetsForSource: source=$targetSource old=$previousDefaultOffsetMs new=$newDefaultOffsetMs"
        )
        val queueChanged = queueStore.updatePlaylist { playlist ->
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

        val currentSong = nowPlaying.currentSong.value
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
            port.setCurrentSongForPlayback(rebasedCurrentSong, syncLyricon = false)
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
                localRepo().rebaseLyricOffsetsForSource(
                    targetSource = targetSource,
                    previousDefaultOffsetMs = previousDefaultOffsetMs,
                    newDefaultOffsetMs = newDefaultOffsetMs
                )
            }
        }
        if (localUpdateSucceeded.isSuccess) {
            playlistUsageRepo().syncLocalEntries(
                playlists = localRepo().playlists.value,
                localFilesCoverCandidates = downloads().downloadedSongs()
            )
        }

        if (queueChanged || rebasedCurrentSong != null) {
            port.persistState()
        }
    }
}

internal interface LyricOffsetEditorPort {
    fun setCurrentSongForPlayback(song: SongItem?, syncLyricon: Boolean)
    suspend fun persistState()
}
