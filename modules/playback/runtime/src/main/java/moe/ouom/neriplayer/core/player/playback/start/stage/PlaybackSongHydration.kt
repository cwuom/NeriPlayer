package moe.ouom.neriplayer.core.player.playback.start.stage

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.core.player.host.PlayerDownloadAccess
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerRuntimeSession
import moe.ouom.neriplayer.core.player.media.PlaybackMediaItemFactory
import moe.ouom.neriplayer.core.player.persistence.PlayerStatePersistence
import moe.ouom.neriplayer.core.player.persistence.metadata.SongMetadataMutations
import moe.ouom.neriplayer.core.player.persistence.metadata.SongMetadataPublication
import moe.ouom.neriplayer.core.player.playback.PlaybackSongPublicationPort
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackAttemptOwner
import moe.ouom.neriplayer.core.player.queue.state.PlayerQueueStateStore
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner
import moe.ouom.neriplayer.data.identity.sameIdentityAs
import moe.ouom.neriplayer.data.local.audioimport.LocalAudioImportManager
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.runLocalPlaylistMutationSafely
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.platform.youtube.api.transport.extractYouTubeMusicVideoId
import moe.ouom.neriplayer.platform.youtube.api.transport.youtubeMusicThumbnailUrl

/**
 * 已发布下载的标题和封面来自目录索引，来源线索命中时也只补侧载文本
 *
 * 避免 TagLib 读取整段音频和内嵌歌词抢占歌词快路径
 */
private fun readLocalPlaybackSong(context: Context, song: SongItem, isManagedDownload: Boolean): SongItem =
    if (isManagedDownload) {
        LocalAudioImportManager.hydrateLocalSongTextMetadata(
            context = context,
            song = song,
            resolveCoverFallback = false,
            includeEmbeddedFallback = false
        )
    } else {
        LocalAudioImportManager.hydrateLocalSongMetadata(context, song)
    }

/** 起播时顺手补上缺的封面和本地文件里的歌曲信息，不挡着播放 */
internal class PlaybackSongHydration(
    private val engine: PlayerEngineHandles,
    private val runtimeSession: PlayerRuntimeSession,
    private val nowPlaying: NowPlayingStateOwner,
    private val queueStore: PlayerQueueStateStore,
    private val playbackAttempt: PlaybackAttemptOwner,
    private val statePersistence: PlayerStatePersistence,
    private val mutations: SongMetadataMutations,
    private val metadataPublication: SongMetadataPublication,
    private val songPublication: PlaybackSongPublicationPort,
    private val localRepo: () -> LocalPlaylistRepository,
    private val downloads: () -> PlayerDownloadAccess,
    private val readLocalSong: (Context, SongItem, Boolean) -> SongItem = ::readLocalPlaybackSong,
) {
    private val application get() = engine.application
    private val currentSongFlow get() = nowPlaying.currentSong
    private val playbackRequestToken get() = playbackAttempt.requestToken

    fun hydrate(index: Int, song: SongItem, requestToken: Long) {
        when {
            lacksYouTubeCover(song) -> addYouTubeCover(song)
            LocalSongSupport.isLocalSong(song, application) -> readLocalFile(index, song, requestToken)
        }
    }

    private fun lacksYouTubeCover(song: SongItem): Boolean =
        PlaybackMediaItemFactory.isYouTubeSource(song) && song.coverUrl.isNullOrBlank() && song.customCoverUrl.isNullOrBlank()

    private fun addYouTubeCover(song: SongItem) {
        val videoId = extractYouTubeMusicVideoId(song.mediaUri)?.ifBlank { null } ?: return
        val thumbnailUrl = youtubeMusicThumbnailUrl(videoId)
        metadataPublication.hydrateSongMetadataImpl(
            originalSong = song,
            updatedSong = song.copy(coverUrl = thumbnailUrl, originalCoverUrl = song.originalCoverUrl ?: thumbnailUrl)
        )
    }

    private fun readLocalFile(index: Int, song: SongItem, requestToken: Long) {
        val currentSongAtRequest = currentSongFlow.value?.takeIf { it.sameIdentityAs(song) }
        runtimeSession.ioScope.launch {
            val isPublishedManagedDownload = downloads().hasDownloadedSongCached(song)
            // 目录和 URI 线索只决定是否做轻量文本补全，不代表下载已经完成
            val isManagedDownloadSource = isPublishedManagedDownload ||
                downloads().isLikelyManagedDownloadSongFast(application, song)
            val hydratedSong = readLocalSong(application, song, isManagedDownloadSource)
            if (hydratedSong == song) {
                return@launch
            }

            withContext(Dispatchers.Main) {
                if (requestToken != playbackRequestToken) return@withContext
                publishHydratedLocalPlaybackSong(index, song, hydratedSong, currentSongAtRequest, requestToken)
            }
        }
    }

    private suspend fun publishHydratedLocalPlaybackSong(
        index: Int,
        originalSong: SongItem,
        hydratedSong: SongItem,
        currentSongAtRequest: SongItem?,
        requestToken: Long
    ) = mutations.runSongMetadataMutation {
        val applied = withContext(Dispatchers.Main.immediate) publish@{
            val currentSong = currentSongFlow.value?.takeIf { it.sameIdentityAs(originalSong) }
            if (requestToken != playbackRequestToken || currentSong !== currentSongAtRequest) {
                return@publish false
            }
            // 队列保留同值新快照的引用，明确保存后也不能让旧读取重新覆盖
            val updated = queueStore.updatePlaylist { playlist ->
                if (playlist.getOrNull(index) !== originalSong) return@updatePlaylist null
                playlist.toMutableList().also { it[index] = hydratedSong }
            } ?: return@publish false
            if (currentSong != null) {
                songPublication.setCurrentSongForPlayback(updated.playlist[index], syncLyricon = false)
            }
            true
        }
        if (!applied) return@runSongMetadataMutation

        runLocalPlaylistMutationSafely("hydratePlaybackSongMetadata") {
            localRepo().updateSongMetadata(originalSong, hydratedSong)
        }
        statePersistence.scheduleStatePersist()
    }
}
