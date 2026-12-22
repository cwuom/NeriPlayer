package moe.ouom.neriplayer.core.player.persistence.metadata

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.core.player.persistence.PlaybackLyricOverrideProjection
import moe.ouom.neriplayer.core.player.persistence.playbackLyricIdentityKeys
import moe.ouom.neriplayer.core.player.queue.state.PlayerQueueStateStore
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner
import moe.ouom.neriplayer.data.identity.identity
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.songinfo.OnlineSongInfoStore
import moe.ouom.neriplayer.data.model.SongIdentity
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.sync.SyncSong
import moe.ouom.neriplayer.platform.completion.SongCompletion
import moe.ouom.neriplayer.platform.completion.completedBy

/** 把补全好的歌名、歌手、封面和歌词写进在线歌曲 */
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

    /**
     * 一批歌一起写，按顺序返回每一首有没有存好；没存好的可以再试
     *
     * 核对的时候歌曲可能又被改过，所以都在最新的样子上只改勾选的部分
     */
    suspend fun complete(songs: List<Pair<SongItem, SongCompletion>>): List<Boolean> = mutations.runSongMetadataMutation {
        val current = latest(songs.map { it.first })
        val timed = songs.indices.filter { songs[it].second.lyrics != null }
        val revisions = if (timed.isEmpty()) emptyMap() else timed.zip(localRepo().nextUserLyricSyncRevisions(timed.map(current::get))).toMap()
        publication.updateSongsInAllPlaces(
            changes = songs.mapIndexed { index, (song, completion) ->
                song to current[index].completedBy(completion, revisions[index] ?: current[index].lyricSyncRevision)
            },
            triggerSync = true,
            fastLocalUsageSync = true
        )
    }

    /** 只补歌词时，以前改过的名字也要带上，否则会被当成还原 */
    private suspend fun latest(songs: List<SongItem>): List<SongItem> {
        val info = savedInfo()?.loaded()
        val kept = copiesKeptByTheApp(songs.mapTo(HashSet()) { it.identity() }).mapValues { (_, song) -> info?.applyTo(song) ?: song }
        val known = kept + refreshed(songs.filter { it.identity() !in kept }, info)
        return songs.map { known.getValue(it.identity()) }
    }

    /** 队列和本地歌单里都没有的歌，只能从记下来的内容里拼出最新的样子 */
    private suspend fun refreshed(songs: List<SongItem>, info: OnlineSongInfoStore?): Map<SongIdentity, SongItem> =
        if (songs.isEmpty()) emptyMap() else withSavedLyrics(songs.map { info?.refresh(it) ?: it }).associateBy { it.identity() }

    /** 队列和本地歌单里的那份跟着每次修改一起变 */
    private fun copiesKeptByTheApp(wanted: Set<SongIdentity>): Map<SongIdentity, SongItem> {
        val found = HashMap<SongIdentity, SongItem>()
        sequence {
            yieldAll(queueStore.snapshot().playlist)
            nowPlaying.currentSong.value?.let { yield(it) }
            localRepo().playlists.value.forEach { yieldAll(it.songs) }
        }.forEach { song -> song.identity().let { if (it in wanted) found.putIfAbsent(it, song) } }
        return found
    }
}
