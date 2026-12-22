package moe.ouom.neriplayer.core.player.persistence.metadata

import moe.ouom.neriplayer.core.player.persistence.PlayerStatePersistence
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.host.PlayerDownloadAccess
import moe.ouom.neriplayer.core.player.host.PlayerRepositoryDependencies
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerRuntimeSession
import moe.ouom.neriplayer.core.player.ltw.ListenTogetherPlaybackGate
import moe.ouom.neriplayer.core.player.media.PlaybackMediaItemFactory
import moe.ouom.neriplayer.core.player.playback.BiliVideoSkipPlaybackController
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackAttemptOwner
import moe.ouom.neriplayer.core.player.queue.state.PlayerQueueStateStore
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner
import moe.ouom.neriplayer.data.identity.sameIdentityAs
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.runLocalPlaylistMutationSafely
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.storage.PlayerMetadataClearRequest as RestorableMetadataClearPolicy

internal class SongMetadataPublication(
    private val runtimeSession: PlayerRuntimeSession,
    private val nowPlaying: NowPlayingStateOwner,
    private val queueStore: PlayerQueueStateStore,
    private val playbackAttempt: PlaybackAttemptOwner,
    private val listenTogetherGate: ListenTogetherPlaybackGate,
    private val persistence: PlayerStatePersistence,
    private val mutations: SongMetadataMutations,
    private val localRepo: () -> LocalPlaylistRepository,
    private val downloads: () -> PlayerDownloadAccess,
    private val repositories: () -> PlayerRepositoryDependencies,
    private val port: SongMetadataPublicationPort
) {
    internal fun hydrateSongMetadataImpl(originalSong: SongItem, updatedSong: SongItem) {
        val queuedSongAtRequest = queueStore.snapshot().playlist.firstOrNull { it.sameIdentityAs(originalSong) }
        val currentSongAtRequest = nowPlaying.currentSong.value?.takeIf { it.sameIdentityAs(originalSong) }
        if (queuedSongAtRequest?.let { it != originalSong } == true ||
            currentSongAtRequest?.let { it != originalSong } == true
        ) return
        runtimeSession.ioScope.launch {
            mutations.runSongMetadataMutation {
                // 输入可以是相等的副本，提交时仍校验实际快照是否已被后续保存替换
                if (queueStore.snapshot().playlist.firstOrNull { it.sameIdentityAs(originalSong) } !== queuedSongAtRequest ||
                    nowPlaying.currentSong.value?.takeIf { it.sameIdentityAs(originalSong) } !== currentSongAtRequest
                ) return@runSongMetadataMutation
                NPLogger.d(
                    "NERI-PlayerManager",
                    "hydrateSongMetadata: original=${originalSong.name}/${originalSong.id}, updated=${updatedSong.name}/${updatedSong.id}, stack=[${port.debugStackHint()}]"
                )
                updateSongInAllPlaces(
                    originalSong = originalSong,
                    updatedSong = updatedSong,
                    triggerSync = false,
                    syncDownloadedMetadata = shouldSyncDownloadedMetadataAfterPlaybackHydration()
                )
            }
        }
    }

    /**
     * [triggerSync] 表示这是用户改的：在线歌曲改过的名字和封面也从此记住，或者随着还原一起忘掉
     *
     * 有一处没能写进存储时返回 false：这次运行里照样有效，重启后会丢
     */
    internal suspend fun updateSongInAllPlaces(
        originalSong: SongItem,
        updatedSong: SongItem,
        triggerSync: Boolean,
        syncDownloadedMetadata: Boolean = true,
        fastLocalUsageSync: Boolean = false,
        clearRestorableOverrides: RestorableMetadataClearPolicy =
            RestorableMetadataClearPolicy()
    ): Boolean {
        localRepo().recordLyricSyncState(updatedSong)
        val infoStored = !triggerSync || repositories().onlineSongInfo?.remember(updatedSong) != false
        NPLogger.d(
            "NERI-PlayerManager",
            "updateSongInAllPlaces: original=${originalSong.name}/${originalSong.id}, updated=${updatedSong.name}/${updatedSong.id}, hasCurrentMatch=${port.isCurrentSong(originalSong)}, stack=[${port.debugStackHint()}]"
        )
        queueStore.updateSongMatching(originalSong) { updatedSong }

        if (port.isCurrentSong(originalSong)) {
            port.setCurrentSongForPlayback(updatedSong)
            if (PlaybackMediaItemFactory.isBiliSource(updatedSong) && !listenTogetherGate.isActive()) {
                BiliVideoSkipPlaybackController.prepareActiveBiliTrackTarget(
                    song = updatedSong,
                    requestToken = playbackAttempt.requestToken,
                    scope = runtimeSession.ioScope
                )
            }
        }

        val persistMetadata: suspend () -> Boolean = {
            val playlistsStored = runLocalPlaylistMutationSafely("updateSongInAllPlaces") {
                withContext(Dispatchers.IO) {
                    localRepo().updateSongMetadata(
                        originalSong = originalSong,
                        newSongInfo = updatedSong,
                        triggerSync = triggerSync
                    )
                }
            }
            if (syncDownloadedMetadata) {
                downloads().syncDownloadedSongMetadata(
                    song = updatedSong,
                    clearRestorableOverrides = clearRestorableOverrides
                )
            }
            repositories().playHistoryRepo.updateSongMetadata(
                originalSong = originalSong,
                updatedSong = updatedSong,
                triggerSync = triggerSync
            )
            repositories().playlistUsageRepo.syncLocalEntries(
                playlists = localRepo().playlists.value,
                localFilesCoverCandidates = downloads().downloadedSongs(),
                resolveLocalMetadataFallback = !fastLocalUsageSync
            )
            persistence.persistStateImpl()
            playlistsStored.isSuccess
        }
        return persistMetadata() && infoStored
    }
}

internal interface SongMetadataPublicationPort {
    fun debugStackHint(): String
    fun isCurrentSong(song: SongItem): Boolean
    fun setCurrentSongForPlayback(song: SongItem?, syncLyricon: Boolean = true)
}
