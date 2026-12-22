package moe.ouom.neriplayer.core.player.persistence.metadata

import java.io.IOException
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
        withSavedLyrics(savedInfo()?.loaded()?.applyTo(songs) ?: songs)
    }

    private suspend fun withSavedLyrics(songs: List<SongItem>): List<SongItem> =
        PlaybackLyricOverrideProjection(savedLyrics(playbackLyricIdentityKeys(null, songs, null))).playlist(songs)

    /** 没能写进存储时抛出 [IOException]，由调用方标成失败，可以再试 */
    suspend fun complete(song: SongItem, completion: SongCompletion) = mutations.runSongMetadataMutation {
        val current = latest(song)
        val revision = if (completion.lyrics == null) current.lyricSyncRevision else localRepo().nextUserLyricSyncRevision(current)
        val stored = publication.updateSongInAllPlaces(
            originalSong = song,
            updatedSong = current.completedBy(completion, revision),
            triggerSync = true,
            fastLocalUsageSync = true
        )
        if (!stored) throw IOException("The completed song was not stored")
    }

    /**
     * 核对的时候歌曲可能又被改过，要在最新的样子上只改勾选的部分
     *
     * 只补歌词时，以前改过的名字也要带上，否则会被当成还原
     */
    private suspend fun latest(song: SongItem): SongItem {
        val info = savedInfo()?.loaded()
        val kept = copyKeptByTheApp(song)
        if (kept != null) return info?.applyTo(kept) ?: kept
        return withSavedLyrics(listOf(info?.refresh(song) ?: song)).single()
    }

    /** 队列和本地歌单里的那份跟着每次修改一起变 */
    private fun copyKeptByTheApp(song: SongItem): SongItem? = sequence {
        yieldAll(queueStore.snapshot().playlist)
        nowPlaying.currentSong.value?.let { yield(it) }
        localRepo().playlists.value.forEach { yieldAll(it.songs) }
    }.firstOrNull { it.sameIdentityAs(song) }
}
