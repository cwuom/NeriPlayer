package moe.ouom.neriplayer.ui.screen.playlist.sort

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.identity.stableKey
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
    /** 排序要用的统计已经对应当前歌曲列表；刷新中沿用的旧统计只能用来显示，不能永久写入 */
    val statsReady: Boolean,
    val onOrderChange: (LocalPlaylistSortOrder) -> Unit,
    val onSaveAsCustomOrder: () -> Unit,
    /** 从 txt / csv 匹配出来的预览；落盘前按当前歌单换算，歌单在预览之后变过就放弃 */
    val onImportOrder: (PlaylistOrderMatch) -> Unit
)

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
            NPLogger.w("LocalPlaylistSort", "read playback stats failed: ${error.message}")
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
 * 小歌单直接在组合中排序，结果与列表同一帧出现；
 * 大歌单放到后台线程，排序期间保留上一次结果，避免主线程卡顿
 */
@Composable
internal fun rememberSortedLocalPlaylistSongs(
    songs: List<SongItem>,
    order: LocalPlaylistSortOrder,
    statsByKey: Map<String, LocalPlaylistSongPlayStats>?,
    albumOf: (SongItem) -> String
): List<SongItem> {
    // 统计还没读到时结果必然等于自定义顺序，跳过这次无意义的排序
    val waitingForStats = order.waitingForStats(statsByKey)
    if (order.field == LocalPlaylistSortField.CUSTOM || waitingForStats || songs.size <= LOCAL_PLAYLIST_SYNC_SORT_LIMIT) {
        return remember(songs, order, statsByKey, waitingForStats) {
            if (waitingForStats) songs else sortSongs(songs, order, statsByKey, albumOf)
        }
    }
    val sorted: State<List<SongItem>> = produceState(songs, songs, order, statsByKey) {
        value = withContext(Dispatchers.Default) { sortSongs(songs, order, statsByKey, albumOf) }
    }
    return sorted.value
}

/** 按播放统计排序但统计还在读取中；这时排序结果只是原顺序，不能当真 */
internal fun LocalPlaylistSortOrder.waitingForStats(statsByKey: Map<String, LocalPlaylistSongPlayStats>?): Boolean =
    field.usesPlaybackStats && statsByKey == null

internal fun sortSongs(
    songs: List<SongItem>,
    order: LocalPlaylistSortOrder,
    statsByKey: Map<String, LocalPlaylistSongPlayStats>?,
    albumOf: (SongItem) -> String
): List<SongItem> = sortLocalPlaylistSongs(
    songs = songs,
    order = order,
    statsFor = { song -> statsByKey?.get(song.stableKey()) },
    albumOf = albumOf
)
