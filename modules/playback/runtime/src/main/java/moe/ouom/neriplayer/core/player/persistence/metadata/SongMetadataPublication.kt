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
import moe.ouom.neriplayer.data.identity.isSameCopyAs
import moe.ouom.neriplayer.data.identity.sameIdentityAs
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.editing.withInfoFrom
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
        val queuedSongAtRequest = queuedCopyOf(originalSong)
        val currentSongAtRequest = nowPlaying.currentSong.value?.takeIf { it.sameIdentityAs(originalSong) }
        if (queuedSongAtRequest?.let { it != originalSong } == true ||
            currentSongAtRequest?.let { it != originalSong } == true
        ) return
        runtimeSession.ioScope.launch {
            mutations.runSongMetadataMutation {
                // 输入可以是相等的副本，提交时仍校验实际快照是否已被后续保存替换
                if (queuedCopyOf(originalSong) !== queuedSongAtRequest ||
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

    /** 队列里只有同一首歌的另一份时就是那一份，它和 [song] 不同，读出来的信息不会写到它身上 */
    private fun queuedCopyOf(song: SongItem): SongItem? =
        queueStore.songMatching(song) ?: queueStore.snapshot().playlist.firstOrNull { it.sameIdentityAs(song) }

    /** 有一处没能写进存储时返回 false：这次运行里照样有效，重启后会丢 */
    internal suspend fun updateSongInAllPlaces(
        originalSong: SongItem,
        updatedSong: SongItem,
        triggerSync: Boolean,
        syncDownloadedMetadata: Boolean = true,
        fastLocalUsageSync: Boolean = false,
        clearRestorableOverrides: RestorableMetadataClearPolicy =
            RestorableMetadataClearPolicy()
    ): Boolean = updateSongsInAllPlaces(
        listOf(originalSong to updatedSong), triggerSync, syncDownloadedMetadata, fastLocalUsageSync, clearRestorableOverrides
    ).single()

    /**
     * 每一对是改之前和改之后的样子。歌单、播放记录、统计和播放现场整批只写一次：每写一次都要过一遍全部内容，一首一首写会越存越慢
     *
     * [triggerSync] 表示这是用户改的：在线歌曲改过的名字和封面也从此记住，或者随着还原一起忘掉
     *
     * 按顺序返回每一首有没有都写进存储
     */
    internal suspend fun updateSongsInAllPlaces(
        changes: List<Pair<SongItem, SongItem>>,
        triggerSync: Boolean,
        syncDownloadedMetadata: Boolean = true,
        fastLocalUsageSync: Boolean = false,
        clearRestorableOverrides: RestorableMetadataClearPolicy =
            RestorableMetadataClearPolicy()
    ): List<Boolean> {
        localRepo().recordLyricSyncStates(changes.map { it.second })
        val infoStored = changes.map { (originalSong, updatedSong) ->
            !triggerSync || rememberForOnlineCopy(originalSong, updatedSong)
        }
        changes.forEach { (originalSong, updatedSong) -> showInPlayer(originalSong, updatedSong, edited = triggerSync) }

        val playlistsStored = runLocalPlaylistMutationSafely("updateSongsInAllPlaces") {
            withContext(Dispatchers.IO) { localRepo().updateSongsMetadata(changes, triggerSync) }
        }
        if (syncDownloadedMetadata) {
            changes.forEach { (_, updatedSong) ->
                downloads().syncDownloadedSongMetadata(song = updatedSong, clearRestorableOverrides = clearRestorableOverrides)
            }
        }
        repositories().playHistoryRepo.updateSongsMetadata(changes, triggerSync)
        repositories().playlistUsageRepo.syncLocalEntries(
            playlists = localRepo().playlists.value,
            localFilesCoverCandidates = downloads().downloadedSongs(),
            resolveLocalMetadataFallback = !fastLocalUsageSync
        )
        persistence.persistStateImpl()
        return infoStored.map { it && playlistsStored.isSuccess }
    }

    /** 改的是下载好的那一份时，队列里的在线版也跟着变。它的名字和封面也要记住，否则重新打开平台歌单又是旧的 */
    private suspend fun rememberForOnlineCopy(before: SongItem, after: SongItem): Boolean {
        val info = repositories().onlineSongInfo ?: return true
        if (!LocalSongSupport.isLocalSong(after, null)) return info.remember(after)
        val online = queueStore.snapshot().playlist.firstOrNull { it.sameIdentityAs(before) && !LocalSongSupport.isLocalSong(it, null) } ?: return true
        val known = info.refresh(online)
        return info.remember(
            online.copy(
                customName = rememberedDetail(before.customName, after.customName, known.customName),
                customArtist = rememberedDetail(before.customArtist, after.customArtist, known.customArtist),
                customCoverUrl = rememberedDetail(before.customCoverUrl, after.customCoverUrl, known.customCoverUrl)
            )
        )
    }

    /** 下载的那一份本来就没改过的不算还原，在线版自己改过的要留着 */
    private fun rememberedDetail(before: String?, after: String?, known: String?): String? = after ?: known.takeIf { before == null }

    /** 队列和正在播放的这首马上换成新的样子 */
    private fun showInPlayer(originalSong: SongItem, updatedSong: SongItem, edited: Boolean) {
        NPLogger.d(
            "NERI-PlayerManager",
            "updateSongInAllPlaces: original=${originalSong.name}/${originalSong.id}, updated=${updatedSong.name}/${updatedSong.id}, hasCurrentMatch=${port.isCurrentSong(originalSong)}, stack=[${port.debugStackHint()}]"
        )
        val queued = queueStore.updateSongMatching(originalSong) { copy -> updatedCopy(copy, originalSong, updatedSong, edited) }
        val playing = nowPlaying.currentSong.value?.takeIf { port.isCurrentSong(originalSong) } ?: return
        showAsCurrent(queued ?: updatedCopy(playing, originalSong, updatedSong, edited))
    }

    /**
     * 同一首歌排了几次时，用户改的样子是照着其中一份算出来的，别的份可能是下载好的文件，也可能是在线的，各自的来源要留着。
     * 补全信息时 [updatedSong] 就是 [originalSong] 读出来的结果，和它一样的那几份整个换掉，从别处放的那几份不归它管
     */
    private fun updatedCopy(copy: SongItem, originalSong: SongItem, updatedSong: SongItem, edited: Boolean): SongItem = when {
        !edited && copy == originalSong -> updatedSong.copy()
        edited || copy.isSameCopyAs(originalSong) -> copy.withInfoFrom(updatedSong)
        else -> copy
    }

    private fun showAsCurrent(song: SongItem) {
        port.setCurrentSongForPlayback(song)
        if (PlaybackMediaItemFactory.isBiliSource(song) && !listenTogetherGate.isActive()) {
            BiliVideoSkipPlaybackController.prepareActiveBiliTrackTarget(
                song = song,
                requestToken = playbackAttempt.requestToken,
                scope = runtimeSession.ioScope
            )
        }
    }
}

internal interface SongMetadataPublicationPort {
    fun debugStackHint(): String
    fun isCurrentSong(song: SongItem): Boolean
    fun setCurrentSongForPlayback(song: SongItem?, syncLyricon: Boolean = true)
}
