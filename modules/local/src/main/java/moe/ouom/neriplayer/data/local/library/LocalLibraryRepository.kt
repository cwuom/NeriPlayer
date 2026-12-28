package moe.ouom.neriplayer.data.local.library

import android.content.Context
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.local.playlist.system.LocalFilesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.library.LocalLibrarySnapshot
import moe.ouom.neriplayer.data.model.library.LocalTagIndexProgress
import moe.ouom.neriplayer.data.model.library.LocalTrackTags
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist

/**
 * 本地曲库按专辑、按文件夹的视图
 *
 * 数据来源是本地歌单里指向本地文件的歌曲，和“歌手”分类保持同一个范围，这里只做聚合，不另存一份歌曲；
 * 没有界面订阅时不计算，标签在后台读到一批就重新聚合一次
 */
class LocalLibraryRepository(
    context: Context,
    playlists: StateFlow<List<LocalPlaylist>>,
    playlistsReady: StateFlow<Boolean>,
    scope: CoroutineScope,
    private val tagStore: LocalTrackTagStore = LocalTrackTagStore(File(context.filesDir, TAG_STORE_FILE_NAME)),
    readRecord: (SongItem) -> LocalTrackTagRecord? = { readLocalTrackTagRecord(context.applicationContext, it) },
    albumPlacements: AlbumPlacementLookup? = null
) {
    private val appContext = context.applicationContext
    private val indexer = LocalTrackTagIndexer(
        store = tagStore,
        scope = scope,
        readRecord = readRecord,
        catalog = albumPlacements?.let { LocalTrackCatalogFiller(tagStore, it) }
    )

    val indexProgress: StateFlow<LocalTagIndexProgress> = indexer.progress

    /** 标签缓存本身；歌单按曲目号排序时直接查它，不必等整个曲库聚合完 */
    val tagRecords: StateFlow<Map<String, LocalTrackTagRecord>> = tagStore.records

    private val librarySongs: Flow<List<SongItem>?> = combine(playlists, playlistsReady) { currentPlaylists, ready ->
        // 歌单还没从数据库读完时曲库看起来是空的，这时不能当成“没有本地音乐”
        if (ready) collectLocalLibrarySongs(currentPlaylists) else null
    }.distinctUntilChanged()

    private class TagRequest(val songs: List<SongItem>)

    private val extraTagRequests = MutableStateFlow<List<TagRequest>>(emptyList())

    private val indexedLibrarySongs: Flow<List<SongItem>?> = combine(librarySongs, extraTagRequests) { songs, _ ->
        // 用户正等着看的排在前面。直接取最新的请求：曲库和请求前后脚变时，这里可能还拿着刚撤回的那一份
        if (songs != null) indexer.request(tagIndexTargets(extraTagRequests.value.map { it.songs }, songs))
        songs
    }.distinctUntilChanged()

    val snapshot: StateFlow<LocalLibrarySnapshot?> = combine(
        indexedLibrarySongs,
        tagStore.records
    ) { songs, records -> songs to records }
        .conflate()
        .map { (songs, records) -> songs?.let { buildSnapshot(it, records) } }
        .flowOn(Dispatchers.Default)
        .stateIn(scope, SharingStarted.WhileSubscribed(SNAPSHOT_KEEP_ALIVE_MS), null)

    fun tagsFor(song: SongItem): LocalTrackTags? = tagStore.tagsFor(song)

    /** 让调用方提前把标签缓存读进内存，之后 [tagsFor] 才有结果 */
    suspend fun ensureTagsLoaded() = tagStore.ensureLoaded()

    /**
     * 把 [songs] 里的本地文件也纳入标签索引，直到调用方取消
     *
     * 曲库只含歌单里的歌，“已下载”列表里的歌不一定在任何歌单里，按曲目号排序时得单独要它们的标签；
     * 索引跟着 [snapshot] 的订阅走，调用方要同时订阅它
     */
    suspend fun keepTagsIndexed(songs: List<SongItem>): Nothing {
        val request = TagRequest(songs)
        extraTagRequests.update { it + request }
        try {
            awaitCancellation()
        } finally {
            extraTagRequests.update { it - request }
        }
    }

    private fun buildSnapshot(
        songs: List<SongItem>,
        records: Map<String, LocalTrackTagRecord>
    ): LocalLibrarySnapshot {
        if (songs.isEmpty()) return LocalLibrarySnapshot.Empty
        val tagsOf: (SongItem) -> LocalTrackTags? = { song -> localTrackTagKey(song)?.let { records[it]?.tagsFor(song) } }
        val directories = HashMap<SongItem, String?>(songs.size)
        val directoryOf: (SongItem) -> String? = { song ->
            directories.getOrPut(song) { localSongDirectory(song, tagsOf(song)) }
        }
        return LocalLibrarySnapshot(
            songs = songs,
            albums = buildLocalAlbums(
                songs = songs,
                tagsOf = tagsOf,
                directoryOf = directoryOf,
                unknownArtist = appContext.getString(CoreCommonR.string.music_unknown_artist)
            ),
            folders = buildLocalFolderTree(songs, directoryOf)
        )
    }

    private companion object {
        const val TAG_STORE_FILE_NAME = "local_track_tags_v1.json"
        const val SNAPSHOT_KEEP_ALIVE_MS = 5_000L
    }
}

/** 在线歌曲没有文件可读；同一个文件重复出现由索引器按标识去重 */
internal fun tagIndexTargets(extra: List<List<SongItem>>, librarySongs: List<SongItem>): List<SongItem> =
    extra.flatMap { songs -> songs.filter { LocalSongSupport.isLocalSong(it) } } + librarySongs

/**
 * 曲库里的歌曲：本地歌单里所有指向本地文件的歌，同一个文件只留一份
 *
 * “本地文件”歌单排在最前面，同一个文件在几个歌单里的信息不一致时以它为准
 */
internal fun collectLocalLibrarySongs(playlists: List<LocalPlaylist>): List<SongItem> {
    val seenKeys = HashSet<String>()
    val result = ArrayList<SongItem>()
    fun offer(song: SongItem) {
        if (!LocalSongSupport.isLocalSong(song) || localTrackTagKey(song) == null) return
        val keys = LocalSongSupport.localDuplicateKeys(song)
        if (keys.isEmpty() || keys.any(seenKeys::contains)) return
        seenKeys += keys
        result += song
    }
    playlists.sortedByDescending { it.id == LocalFilesPlaylist.SYSTEM_ID }
        .forEach { playlist -> playlist.songs.forEach(::offer) }
    return result
}
