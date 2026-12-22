package moe.ouom.neriplayer.core.player.persistence.metadata

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.core.player.persistence.PlaybackLyricOverrideProjection
import moe.ouom.neriplayer.core.player.persistence.playbackLyricIdentityKeys
import moe.ouom.neriplayer.core.player.queue.state.PlayerQueueStateStore
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner
import moe.ouom.neriplayer.data.identity.sameIdentityAs
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.songinfo.OnlineSongInfoStore
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.sync.SyncSong
import moe.ouom.neriplayer.platform.completion.SongCompletion
import moe.ouom.neriplayer.platform.completion.completedBy

/** 把补全好的歌名、歌手、封面和歌词一次写进一首在线歌曲 */
class SongCompletionWriter internal constructor(
    private val nowPlaying: NowPlayingStateOwner,
    private val queueStore: PlayerQueueStateStore,
    private val publication: SongMetadataPublication,
    private val mutations: SongMetadataMutations,
    private val localRepo: () -> LocalPlaylistRepository,
    private val savedInfo: () -> OnlineSongInfoStore?,
    private val savedLyrics: suspend (Set<String>) -> List<SyncSong>
) {
    /** 平台歌单给的是原始信息；补上这台设备记着的名字、封面和歌词，才知道每首歌还缺什么 */
    suspend fun withSaved(songs: List<SongItem>): List<SongItem> = withContext(Dispatchers.IO) {
        val named = savedInfo()?.applyTo(songs) ?: songs
        PlaybackLyricOverrideProjection(savedLyrics(playbackLyricIdentityKeys(null, named, null))).playlist(named)
    }

    suspend fun complete(song: SongItem, completion: SongCompletion) = mutations.runSongMetadataMutation {
        val latest = queueStore.snapshot().playlist.firstOrNull { it.sameIdentityAs(song) }
            ?: nowPlaying.currentSong.value?.takeIf { it.sameIdentityAs(song) }
            ?: song
        // 只补歌词时，以前改过的名字也要带上，否则会被当成还原
        val current = savedInfo()?.applyTo(latest) ?: latest
        val revision = if (completion.lyrics == null) current.lyricSyncRevision else localRepo().nextUserLyricSyncRevision(current)
        publication.updateSongInAllPlaces(
            originalSong = song,
            updatedSong = current.completedBy(completion, revision),
            triggerSync = true,
            fastLocalUsageSync = true
        )
    }
}
