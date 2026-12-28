package moe.ouom.neriplayer.ui.screen.local

import android.content.res.Resources
import androidx.annotation.StringRes
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.playlist.sort.PlaylistOrderMatch
import moe.ouom.neriplayer.data.local.playlist.system.LocalFilesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylistSortField
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylistSortOrder
import moe.ouom.neriplayer.data.playlist.sort.LocalLibrarySort
import moe.ouom.neriplayer.data.playlist.sort.LocalLibrarySortRepository
import moe.ouom.neriplayer.ui.feedback.showNeriSnackbar
import moe.ouom.neriplayer.ui.screen.playlist.insert.PlaylistInsertPreview
import moe.ouom.neriplayer.ui.screen.playlist.insert.isPlaylistInsertPreviewCurrent
import moe.ouom.neriplayer.ui.screen.playlist.sort.LocalPlaylistSortBinding
import moe.ouom.neriplayer.ui.screen.playlist.sort.localPlaylistSortHint
import moe.ouom.neriplayer.ui.screen.playlist.sort.rememberLocalPlaylistSortStats
import moe.ouom.neriplayer.ui.screen.playlist.sort.rememberSortAlbumOf
import moe.ouom.neriplayer.ui.screen.playlist.sort.rememberSortedLocalPlaylistSongs
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope

/** 文件夹页和专辑页当前的排序；[binding] 交给和歌单共用的排序面板 */
internal class LocalCollectionSort(
    /** 已经按当前排序排好的页面内容 */
    val collection: LocalSongCollection,
    customSongs: Lazy<List<SongItem>>,
    val profile: LocalCollectionSortProfile,
    val binding: LocalPlaylistSortBinding,
    /** 在自定义顺序和页面默认顺序下都能拖，后者拖完自动切到自定义顺序 */
    val canReorder: Boolean
) {
    private val isDefault: Boolean get() = binding.order == profile.default

    /** 自定义顺序下的歌曲；导入顺序时拿它对照，没写进文件的歌保持这里的先后 */
    val customSongs: List<SongItem> by customSongs

    /** 歌曲旁标出排序依据；默认顺序不用解释 */
    @Composable
    fun hintFor(song: SongItem): String? {
        if (isDefault) return null
        val context = LocalContext.current
        val stats = binding.statsByKey?.get(song.stableKey())
        return remember(song, binding.order.field, stats) {
            localPlaylistSortHint(context, song, binding.order.field, stats, binding.albumOf)
        }
    }
}

@Composable
internal fun rememberLocalCollectionOrderEditor(
    pageKey: String?,
    snackbar: SnackbarHostState,
    repository: LocalLibrarySortRepository = AppContainer.localLibrarySortRepo
): LocalCollectionOrderEditor {
    val scope = rememberStorageSafeScope()
    val resources = LocalResources.current
    return remember(pageKey, snackbar, repository, resources) {
        LocalCollectionOrderEditor(repository, scope, snackbar, resources)
    }
}

/** 没有可排序的歌时返回 null，页面按原样显示 */
@Composable
internal fun rememberLocalCollectionSort(
    source: LocalSongCollection,
    playlists: List<LocalPlaylist>,
    editor: LocalCollectionOrderEditor
): LocalCollectionSort? {
    val profile = source.sort ?: return null
    val sortFlow = remember(editor, profile.key) { editor.repository.sortFlow(profile.key) }
    val saved by sortFlow.collectAsState(initial = editor.repository.cachedSort(profile.key))
    val order = saved.order ?: profile.default
    val listed = source.listedSongs
    val customSongs = remember(listed, saved.customKeys, playlists) {
        lazy { localCollectionCustomOrder(listed, saved.customKeys, playlists) }
    }
    val base = if (order.field == LocalPlaylistSortField.CUSTOM) customSongs.value else listed
    // 默认字段的正序就是页面原来的先后，不用再算一遍
    val effective = if (order.field == profile.default.field) {
        LocalPlaylistSortOrder(LocalPlaylistSortField.CUSTOM, order.descending)
    } else {
        order
    }
    val fullAlbumOf = rememberSortAlbumOf()
    val albumOf: (SongItem) -> String = if (profile.singleAlbum) NoAlbum else fullAlbumOf
    val stats = rememberLocalPlaylistSortStats(order.field, listed) { keys ->
        AppContainer.playbackStatsRepo.getStatsForTracks(keys)
    }
    val sorted = rememberSortedLocalPlaylistSongs(base, effective, stats.byKey, albumOf)
    val pendingKeys = editor.pendingKeys
    val defaultOrder = order == profile.default
    val page = remember(source, defaultOrder, sorted.songs) {
        if (defaultOrder) source else source.sortedAs(sorted.songs)
    }
    val appliedKeys = pendingKeys?.takeIf { order.isCustomOrder && saved.customKeys == it }
    val collection = if (pendingKeys == null || appliedKeys != null) page else remember(page, pendingKeys) {
        page.reordered(pendingKeys)
    }
    val canReorder = order.isCustomOrder || (order == profile.default && !source.grouped)
    val saveReady = pendingKeys == null && stats.current && sorted.canSaveAs(effective, base)
    SideEffect { editor.update(LocalCollectionPage(profile, saved, collection, canReorder), appliedKeys) }
    return LocalCollectionSort(
        collection = collection,
        customSongs = customSongs,
        profile = profile,
        binding = LocalPlaylistSortBinding(
            order = order,
            statsByKey = stats.byKey,
            albumOf = albumOf,
            canOrganize = true,
            saveReady = saveReady,
            onOrderChange = editor::setOrder,
            onSaveAsCustomOrder = { if (saveReady) editor.saveShownOrder() },
            onImportOrder = { match -> editor.importOrder(match, customSongs.value) }
        ),
        canReorder = canReorder
    )
}

private val NoAlbum: (SongItem) -> String = { "" }

/**
 * 自定义顺序下的先后
 *
 * 还没在这一页排过时，沿用这些歌以前在“手动添加”列表里的先后，升级前手动排好的顺序不会丢；
 * 排好之后新出现的歌接在最后
 */
internal fun localCollectionCustomOrder(
    songs: List<SongItem>,
    customKeys: List<String>?,
    playlists: List<LocalPlaylist>
): List<SongItem> {
    val keys = customKeys
        ?: playlists.firstOrNull { it.id == LocalFilesPlaylist.SYSTEM_ID }?.songs?.map { it.stableKey() }
        ?: return songs
    return songs.inKeyOrder(keys)
}

/** 不在 [keys] 里的歌保持原来的先后，排在最后 */
internal fun List<SongItem>.inKeyOrder(keys: List<String>): List<SongItem> {
    val ranks = HashMap<String, Int>(keys.size)
    keys.forEachIndexed { index, key -> ranks.putIfAbsent(key, index) }
    return map { song -> (ranks[song.stableKey()] ?: Int.MAX_VALUE) to song }
        .sortedBy { (rank, _) -> rank }
        .map { (_, song) -> song }
}

/** 编辑顺序时对照的页面状态，每次组合后更新 */
internal class LocalCollectionPage(
    val profile: LocalCollectionSortProfile,
    val saved: LocalLibrarySort,
    val collection: LocalSongCollection,
    val canReorder: Boolean
)

/** 拖动、移动到指定位置、永久应用和导入顺序都从这里写入，写完可以撤销 */
internal class LocalCollectionOrderEditor(
    val repository: LocalLibrarySortRepository,
    private val scope: CoroutineScope,
    private val snackbar: SnackbarHostState,
    private val resources: Resources
) {
    /** 正在拖动，或者已经提交但还没读回来时屏幕上的先后 */
    var pendingKeys: List<String>? by mutableStateOf(null)
        private set

    private var page: LocalCollectionPage? = null
    private var keysBeforeDrag: List<String>? = null

    fun update(page: LocalCollectionPage, appliedKeys: List<String>?) {
        this.page = page
        // 组合期间如果又拖了一次，不能清掉后来的顺序
        if (appliedKeys != null && pendingKeys === appliedKeys) pendingKeys = null
    }

    fun canDragOver(key: Any?): Boolean = page?.let { it.canReorder && key in it.collection.listedKeys } == true

    fun move(from: Any?, to: Any?) {
        val page = page?.takeIf { it.canReorder } ?: return
        val before = pendingKeys ?: page.collection.shownKeys()
        val fromIndex = before.indexOf(from)
        val toIndex = before.indexOf(to)
        if (fromIndex < 0 || toIndex < 0 || fromIndex == toIndex) return
        if (keysBeforeDrag == null) keysBeforeDrag = before
        pendingKeys = before.toMutableList().apply { add(toIndex, removeAt(fromIndex)) }
    }

    fun endDrag() {
        val page = page ?: return
        val before = keysBeforeDrag ?: return
        keysBeforeDrag = null
        val keys = pendingKeys ?: return
        if (keys == before) {
            // 拖回了原处，不算改过顺序
            pendingKeys = null
            return
        }
        // 从默认顺序拖出来的会换成自定义顺序，说明一下并且能退回去；本来就是自定义顺序时和歌单一样不打扰
        val switched = page.saved.order?.isCustomOrder != true
        save(page, keys, if (switched) resources.getString(AppR.string.local_library_sort_switched) else null)
    }

    fun setOrder(order: LocalPlaylistSortOrder) {
        val page = page ?: return
        pendingKeys = null
        scope.launch {
            val written = write { repository.setOrder(page.profile.key, order.takeIf { it != page.profile.default }) }
            if (written == null) show(AppR.string.local_library_sort_save_failed)
        }
    }

    fun saveShownOrder() {
        val page = page ?: return
        save(page, page.collection.shownKeys(), resources.getString(AppR.string.playlist_sort_saved))
    }

    /** [songs] 要和预览时的列表一致，之后又变过就放弃 */
    fun importOrder(match: PlaylistOrderMatch, songs: List<SongItem>) {
        val page = page ?: return
        scope.launch {
            val keys = withContext(Dispatchers.Default) { match.orderFor(songs)?.map { it.stableKey() } }
            if (keys == null) show(AppR.string.playlist_sort_save_failed)
            else save(page, keys, resources.getString(AppR.string.playlist_sort_saved))
        }
    }

    /** 返回 false 表示预览之后列表又变了，没有移动 */
    fun insert(preview: PlaylistInsertPreview, selectedKeys: Set<String>): Boolean {
        val page = page ?: return false
        if (!page.canReorder || !isPlaylistInsertPreviewCurrent(preview, pendingKeys ?: page.collection.shownKeys(), selectedKeys)) {
            scope.launch { show(AppR.string.playlist_insert_stale) }
            return false
        }
        save(
            page, preview.orderedKeys,
            resources.getString(AppR.string.playlist_insert_success, preview.startPosition),
            undone = AppR.string.playlist_insert_undone,
            undoStale = AppR.string.playlist_insert_undo_stale
        )
        return true
    }

    private fun save(
        page: LocalCollectionPage,
        keys: List<String>,
        message: String?,
        @StringRes undone: Int = AppR.string.playlist_sort_undone,
        @StringRes undoStale: Int = AppR.string.playlist_sort_save_failed
    ) {
        pendingKeys = keys
        scope.launch {
            val previous = write { repository.saveCustomOrder(page.profile.key, keys) }
            if (previous == null) {
                if (pendingKeys === keys) pendingKeys = null
                show(AppR.string.local_library_sort_save_failed)
                return@launch
            }
            if (message == null) return@launch
            snackbar.currentSnackbarData?.dismiss()
            val action = snackbar.showSnackbar(
                message = message,
                actionLabel = resources.getString(CoreCommonR.string.playlist_batch_export_undo),
                withDismissAction = true,
                duration = SnackbarDuration.Long
            )
            if (action != SnackbarResult.ActionPerformed) return@launch
            pendingKeys = null
            val restored = write { repository.restore(page.profile.key, keys, previous) } == true
            show(if (restored) undone else undoStale)
        }
    }

    private suspend fun show(@StringRes message: Int) {
        snackbar.showNeriSnackbar(resources.getString(message))
    }

    /** 磁盘写满之类的失败只影响记住顺序，不能让异常冒出去；失败时返回 null */
    private suspend fun <T> write(block: suspend () -> T): T? = try {
        block()
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        NPLogger.w("LocalLibrarySort", "save library order failed", error)
        null
    }
}
