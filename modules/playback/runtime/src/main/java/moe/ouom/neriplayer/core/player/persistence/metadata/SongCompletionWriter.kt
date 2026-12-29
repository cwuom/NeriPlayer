package moe.ouom.neriplayer.core.player.persistence.metadata

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.core.player.persistence.PlaybackLyricOverrideProjection
import moe.ouom.neriplayer.core.player.persistence.playbackLyricIdentityKeys
import moe.ouom.neriplayer.core.player.queue.state.PlayerQueueStateStore
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner
import moe.ouom.neriplayer.data.identity.identity
import moe.ouom.neriplayer.data.identity.samePlaybackSourceAs
import moe.ouom.neriplayer.data.local.media.isLocalSong
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.editing.withDetailsOf
import moe.ouom.neriplayer.data.local.songinfo.OnlineSongInfoStore
import moe.ouom.neriplayer.data.model.SongIdentity
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.SongLabels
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
        val stored = publication.updateSongsInAllPlaces(
            changes = songs.mapIndexed { index, (song, completion) ->
                val filled = current[index].filledBy(completion, revisions[index] ?: current[index].lyricSyncRevision)
                song.withDetailsOf(current[index]).beforeFilling(completion, filled) to filled
            },
            triggerSync = true,
            fastLocalUsageSync = true
        )
        stored.zip(rememberDownloaded(songs, current)) { all, online -> all && online }
    }

    /**
     * 手上那份是下载好的文件时，文件里的歌名可能本来就对，同一首在别的歌单里却还是视频标题，
     * 所以勾选的部分总是明着写上
     */
    private fun SongItem.filledBy(completion: SongCompletion, revision: Long): SongItem {
        val filled = completedAsShown(completion, revision)
        return if (!isLocalSong()) filled else filled.copy(
            customName = completion.title ?: filled.customName,
            customArtist = completion.artist ?: filled.customArtist,
            customCoverUrl = completion.coverUrl ?: filled.customCoverUrl
        )
    }

    /** 别处的另一份只跟着改这次变了的信息。勾选的内容和这一份原有的一样时，也要当作变了 */
    private fun SongItem.beforeFilling(completion: SongCompletion, filled: SongItem): SongItem = copy(
        customName = customName.unlessTicked(completion.title, filled.customName),
        customArtist = customArtist.unlessTicked(completion.artist, filled.customArtist),
        customCoverUrl = customCoverUrl.unlessTicked(completion.coverUrl, filled.customCoverUrl),
        // 换了歌词，以前给旧歌词调的偏移在哪一份上都不再适用
        userLyricOffsetMs = if (completion.lyrics == null) userLyricOffsetMs else filled.userLyricOffsetMs - 1L
    )

    private fun String?.unlessTicked(ticked: String?, filled: String?): String? = takeIf { ticked == null || it != filled }

    /** 模组可能正把这首歌显示成别的名字。有没有换上要和原来的比，没有补的那几样仍照模组的样子显示 */
    private fun SongItem.completedAsShown(completion: SongCompletion, revision: Long): SongItem =
        SongLabels.original(this).completedBy(completion, revision).copy(name = name, artist = artist, coverUrl = coverUrl)

    /** 下载好的文件由歌单和文件标签管，平台歌单里的这一首要另外记，否则下次打开还是原来的样子；不用另外记的算存好 */
    private suspend fun rememberDownloaded(songs: List<Pair<SongItem, SongCompletion>>, current: List<SongItem>): List<Boolean> {
        val info = savedInfo()?.loaded()
        return songs.zip(current) { (song, completion), kept ->
            info == null || !kept.isLocalSong() || info.remember(info.refresh(song).completedAsShown(completion, song.lyricSyncRevision))
        }
    }

    /** 只补歌词时，以前改过的名字也要带上，否则会被当成还原 */
    private suspend fun latest(songs: List<SongItem>): List<SongItem> {
        val info = savedInfo()?.loaded()
        val kept = copiesKeptByTheApp(songs)
        val known = refreshed(songs.filterIndexed { index, _ -> kept[index] == null }, info)
        return songs.mapIndexed { index, song -> kept[index]?.let { info?.applyTo(it) ?: it } ?: known.getValue(song.identity()) }
    }

    /** 队列和本地歌单里都没有的歌，只能从记下来的内容里拼出最新的样子 */
    private suspend fun refreshed(songs: List<SongItem>, info: OnlineSongInfoStore?): Map<SongIdentity, SongItem> =
        if (songs.isEmpty()) emptyMap() else withSavedLyrics(songs.map { info?.refresh(it) ?: it }).associateBy { it.identity() }

    /** 队列和本地歌单里的那份跟着每次修改一起变。队列里在线版和下载版都有时各认各的，两边都没有的是 null */
    private fun copiesKeptByTheApp(songs: List<SongItem>): List<SongItem?> {
        val wanted = songs.mapTo(HashSet()) { it.identity() }
        val queued = queueStore.snapshot().playlist.groupBy { it.identity() }
        val found = HashMap<SongIdentity, SongItem>()
        sequence {
            nowPlaying.currentSong.value?.let { yield(it) }
            localRepo().playlists.value.forEach { yieldAll(it.songs) }
        }.forEach { song -> song.identity().let { if (it in wanted) found.putIfAbsent(it, song) } }
        return songs.map { song ->
            val copies = queued[song.identity()] ?: return@map found[song.identity()]
            copies.firstOrNull { it.samePlaybackSourceAs(song) } ?: copies.first()
        }
    }
}
