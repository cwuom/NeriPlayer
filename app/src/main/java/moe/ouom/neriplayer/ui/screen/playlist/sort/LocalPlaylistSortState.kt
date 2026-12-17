package moe.ouom.neriplayer.ui.screen.playlist.sort

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.local.library.LocalTrackTagRecord
import moe.ouom.neriplayer.data.local.library.localTrackTagKey
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.media.displayAlbum
import moe.ouom.neriplayer.data.local.playlist.sort.PlaylistOrderMatch
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylistSortField
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylistSortOrder
import moe.ouom.neriplayer.data.model.stats.TrackStat

/** 详情页内容层需要的排序状态与操作，打包传递避免继续拉长内容作用域的参数表 */
internal class LocalPlaylistSortBinding(
    val order: LocalPlaylistSortOrder,
    val statsByKey: Map<String, LocalPlaylistSongPlayStats>?,
    val albumOf: (SongItem) -> String,
    val canOrganize: Boolean,
    /** 屏幕上的顺序已经是按当前排序和歌曲列表算出来的；刷新中沿用的旧结果只能用来显示，不能永久写入 */
    val saveReady: Boolean,
    val onOrderChange: (LocalPlaylistSortOrder) -> Unit,
    val onSaveAsCustomOrder: () -> Unit,
    /** 从 txt / csv 匹配出来的预览；落盘前按当前歌单换算，歌单在预览之后变过就放弃 */
    val onImportOrder: (PlaylistOrderMatch) -> Unit
)

/** 排序用的专辑名：本地文件的占位专辑名不是真实专辑，按缺失处理排到末尾 */
@Composable
internal fun rememberSortAlbumOf(): (SongItem) -> String {
    val context = LocalContext.current
    val placeholder = stringResource(CoreCommonR.string.local_files)
    return remember(context, placeholder) {
        { song: SongItem -> song.displayAlbum(context).takeUnless { it == placeholder }.orEmpty() }
    }
}

/**
 * 只在按统计排序时读取播放统计，并且只读一次快照
 *
 * 不跟随统计实时刷新：正在播放的歌计数一变整张列表就会跳动，
 * 重新进入页面或切换排序时再取最新数据
 */
@Composable
internal fun rememberLocalPlaylistSortStats(
    field: LocalPlaylistSortField,
    songs: List<SongItem>,
    readStats: suspend (Collection<String>) -> Map<String, TrackStat>
): LocalPlaylistSortStats {
    val needsStats = field.usesPlaybackStats
    // 键里带上字段：在几种统计排序之间切换时也重新读取，拿到最新的播放数据
    val query by produceState<LocalPlaylistSortStatsQuery?>(null, needsStats, field, songs) {
        if (!needsStats) {
            value = null
            return@produceState
        }
        val stats = try {
            withContext(Dispatchers.IO) {
                // 身份键要拼接字符串，长歌单放到后台线程生成
                val keys = songs.mapTo(LinkedHashSet(songs.size)) { it.stableKey() }
                readStats(keys).mapValues { (_, stat) -> stat.toLocalPlaylistSongPlayStats() }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            // 统计不可用时按全部未播放处理，排序退化为自定义顺序而不是整页报错
            NPLogger.w("LocalPlaylistSort", "read playback stats failed", error)
            emptyMap()
        }
        value = LocalPlaylistSortStatsQuery(field, songs, stats)
    }
    // produceState 换键重查时保留旧值：显示上沿用避免列表跳动，但要标记为不是当前列表的统计
    val current = remember(query, field, songs) { query?.matches(field, songs) == true }
    return when {
        !needsStats -> LocalPlaylistSortStats(byKey = null, current = true)
        else -> LocalPlaylistSortStats(byKey = query?.stats, current = current)
    }
}

internal class LocalPlaylistSortStatsQuery(
    val field: LocalPlaylistSortField,
    val songs: List<SongItem>,
    val stats: Map<String, LocalPlaylistSongPlayStats>
) {
    fun matches(field: LocalPlaylistSortField, songs: List<SongItem>): Boolean = this.field == field && this.songs == songs
}

/** [byKey] 可能是上一次查询留下的；[current] 为 true 时才对应当前字段和歌曲列表 */
internal class LocalPlaylistSortStats(
    val byKey: Map<String, LocalPlaylistSongPlayStats>?,
    val current: Boolean
)

/**
 * 屏幕上正在显示的顺序，连同算出它的歌曲列表、排序方式和数据（[sort] 里带着当时的统计和标签）
 *
 * 大歌单在后台排序，标签也会一批批到达，屏幕上的结果可能落后于当前状态；
 * 永久写入必须和这一份对得上，写进去的才是用户看到的顺序
 */
internal class DisplayedLocalPlaylistSongs(
    val songs: List<SongItem>,
    private val source: List<SongItem>,
    private val order: LocalPlaylistSortOrder,
    private val sort: (List<SongItem>) -> List<SongItem>
) {
    /** 刚切换排序或者歌单刚变过，后台还没排完时，屏幕上是旧结果，没有可以保存的顺序 */
    fun canSaveAs(order: LocalPlaylistSortOrder, songs: List<SongItem>): Boolean =
        this.order == order && source == songs

    /**
     * 给整张歌单 [all] 排出和屏幕上一致的顺序
     *
     * [visible] 是其中会显示出来的部分；点了保存之后歌单又变了的话它就和预览对不上，返回 null 表示放弃
     */
    fun orderFor(all: List<SongItem>, visible: List<SongItem>): List<SongItem>? = if (visible == source) sort(all) else null
}

/**
 * 小歌单直接在组合中排序，结果与列表同一帧出现；
 * 大歌单放到后台线程，排序期间保留上一次结果，避免主线程卡顿
 */
@Composable
internal fun rememberSortedLocalPlaylistSongs(
    songs: List<SongItem>,
    order: LocalPlaylistSortOrder,
    statsByKey: Map<String, LocalPlaylistSongPlayStats>?,
    albumOf: (SongItem) -> String
): DisplayedLocalPlaylistSongs {
    // 统计还没读到时结果必然等于自定义顺序，跳过这次无意义的排序
    val waitingForStats = order.waitingForStats(statsByKey)
    val trackTags = rememberTrackTagsForSort(order.field, songs)
    val sort = remember(order, statsByKey, albumOf, trackTags) {
        { unsorted: List<SongItem> -> sortSongs(unsorted, order, statsByKey, albumOf, trackTags) }
    }
    if (order.field == LocalPlaylistSortField.CUSTOM || waitingForStats || songs.size <= LOCAL_PLAYLIST_SYNC_SORT_LIMIT) {
        return remember(songs, order, waitingForStats, sort) {
            DisplayedLocalPlaylistSongs(if (waitingForStats) songs else sort(songs), songs, order, sort)
        }
    }
    val unsorted = DisplayedLocalPlaylistSongs(songs, songs, LocalPlaylistSortOrder.Default) { it }
    val displayed: State<DisplayedLocalPlaylistSongs> = produceState(unsorted, songs, order, sort) {
        val sorted = withContext(Dispatchers.Default) { sort(songs) }
        value = DisplayedLocalPlaylistSongs(sorted, songs, order, sort)
    }
    return displayed.value
}

/**
 * 曲目号只在文件标签里，按它排序时才去订阅标签缓存
 *
 * 订阅曲库快照是为了让后台把还没读过的文件补上，标签读到一批列表就跟着重排一次
 */
@Composable
private fun rememberTrackTagsForSort(
    field: LocalPlaylistSortField,
    songs: List<SongItem>
): Map<String, LocalTrackTagRecord> {
    if (field != LocalPlaylistSortField.TRACK_NUMBER) return emptyMap()
    val repository = AppContainer.localLibraryRepo
    repository.snapshot.collectAsStateWithLifecycle()
    LaunchedEffect(repository, songs) { repository.keepTagsIndexed(songs) }
    val records by repository.tagRecords.collectAsStateWithLifecycle()
    return records
}

/** 按播放统计排序但统计还在读取中；这时排序结果只是原顺序，不能当真 */
internal fun LocalPlaylistSortOrder.waitingForStats(statsByKey: Map<String, LocalPlaylistSongPlayStats>?): Boolean =
    field.usesPlaybackStats && statsByKey == null

internal fun sortSongs(
    songs: List<SongItem>,
    order: LocalPlaylistSortOrder,
    statsByKey: Map<String, LocalPlaylistSongPlayStats>?,
    albumOf: (SongItem) -> String,
    trackTags: Map<String, LocalTrackTagRecord>
): List<SongItem> = sortLocalPlaylistSongs(
    songs = songs,
    order = order,
    statsFor = { song -> statsByKey?.get(song.stableKey()) },
    albumOf = albumOf,
    tagsOf = { song -> localTrackTagKey(song)?.let { trackTags[it]?.tags } }
)
