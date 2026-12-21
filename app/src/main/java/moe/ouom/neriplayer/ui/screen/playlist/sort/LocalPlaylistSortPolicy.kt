package moe.ouom.neriplayer.ui.screen.playlist.sort

import java.text.CollationKey
import java.text.Collator
import java.util.Locale
import moe.ouom.neriplayer.common.search.pinyinSortText
import moe.ouom.neriplayer.data.local.library.LocalAlbumSortPosition
import moe.ouom.neriplayer.data.local.library.NaturalNameOrder
import moe.ouom.neriplayer.data.local.library.localAlbumSortPositions
import moe.ouom.neriplayer.data.local.library.localSongFileName
import moe.ouom.neriplayer.data.local.media.displayArtist
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.local.media.libraryAlbumTitle
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.library.LocalTrackTags
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylistSortField
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylistSortOrder
import moe.ouom.neriplayer.data.model.stats.TrackStat

internal data class LocalPlaylistSongPlayStats(
    val playCount: Int,
    val totalListenMs: Long,
    val lastPlayedAt: Long
) {
    companion object {
        val Empty = LocalPlaylistSongPlayStats(0, 0L, 0L)
    }
}

internal fun TrackStat.toLocalPlaylistSongPlayStats() =
    LocalPlaylistSongPlayStats(playCount.coerceAtLeast(0), totalListenMs.coerceAtLeast(0L), lastPlayedAt.coerceAtLeast(0L))

/**
 * 成员时间是真正的加入时间；旧数据没有时退回展示时间戳，
 * 已下载列表的歌不属于任何歌单，用下载完成时间（logicalCreatedAtMs）
 */
internal fun SongItem.playlistAddedAtMs(): Long =
    membershipAddedAtMs?.takeIf { it > 0L }
        ?: addedAt.takeIf { it > 0L }
        ?: logicalCreatedAtMs?.takeIf { it > 0L }
        ?: 0L

/** 中文环境下 ICU 排序器按拼音排列，忽略大小写差异 */
internal fun localPlaylistTitleCollator(locale: Locale = Locale.getDefault()): Collator =
    Collator.getInstance(locale).apply { strength = Collator.SECONDARY }

/** 超过这个数量的歌单放到后台线程排序，避免切换排序时掉帧 */
internal const val LOCAL_PLAYLIST_SYNC_SORT_LIMIT = 300

private sealed interface SortKey {
    /** 缺失值（空文本、未知时长）无论升降序都排在末尾 */
    val missing: Boolean

    // 预先生成排序键，比较时不再重复做 Unicode 归一化，几千首也只需要一次线性预处理
    // 先比拼音形式让中英文穿插，拼音相同再比原文，避免同音字顺序随机
    class Text(val key: CollationKey?, val tieBreaker: CollationKey?) : SortKey {
        override val missing: Boolean get() = key == null
    }

    /** 和文件夹页的默认顺序用同一种比较，数字段按数值排 */
    class FileName(val name: String) : SortKey {
        override val missing: Boolean get() = false
    }

    data class Number(val value: Long, override val missing: Boolean = false) : SortKey

    /** 先比专辑名，同名的再分开是哪一张，最后比碟号和曲目号；没有专辑的歌之间仍然比后两项 */
    class AlbumTrack(val album: Text, val position: LocalAlbumSortPosition) : SortKey {
        override val missing: Boolean get() = album.missing
    }
}

/**
 * 按排序方式返回新的展示顺序
 *
 * 排序是稳定的：取值相同的歌曲保持歌单里原来的自定义顺序，
 * 所以同样的数据在不同设备上得到同样的结果
 */
internal fun sortLocalPlaylistSongs(
    songs: List<SongItem>,
    order: LocalPlaylistSortOrder,
    statsFor: (SongItem) -> LocalPlaylistSongPlayStats?,
    albumOf: (SongItem) -> String = SongItem::libraryAlbumTitle,
    collator: Collator = localPlaylistTitleCollator(),
    tagsOf: (SongItem) -> LocalTrackTags? = { null }
): List<SongItem> {
    if (order.field == LocalPlaylistSortField.CUSTOM) {
        return if (order.descending) songs.asReversed().toList() else songs
    }
    if (songs.size < 2) return songs
    val keyed = if (order.field == LocalPlaylistSortField.TRACK_NUMBER) {
        songs.zip(localAlbumSortPositions(songs, tagsOf)) { song, position ->
            song to SortKey.AlbumTrack(textKey(albumOf(song), collator), position)
        }
    } else {
        songs.map { song -> song to sortKeyOf(song, order.field, statsFor, albumOf, collator) }
    }
    val comparator = Comparator<Pair<SongItem, SortKey>> { (_, left), (_, right) ->
        when {
            left.missing != right.missing -> if (left.missing) 1 else -1
            left.missing && left !is SortKey.AlbumTrack -> 0
            else -> {
                val compared = when {
                    left is SortKey.Text && right is SortKey.Text -> compareText(left, right)
                    left is SortKey.AlbumTrack && right is SortKey.AlbumTrack -> {
                        val byAlbum = if (left.missing) 0 else compareText(left.album, right.album)
                        if (byAlbum != 0) byAlbum else left.position.compareTo(right.position)
                    }
                    left is SortKey.FileName && right is SortKey.FileName -> NaturalNameOrder.compare(left.name, right.name)
                    left is SortKey.Number && right is SortKey.Number -> left.value.compareTo(right.value)
                    else -> 0
                }
                if (order.descending) -compared else compared
            }
        }
    }
    return keyed.sortedWith(comparator).map { it.first }
}

private fun compareText(left: SortKey.Text, right: SortKey.Text): Int =
    checkNotNull(left.key).compareTo(right.key).takeIf { it != 0 }
        ?: checkNotNull(left.tieBreaker).compareTo(right.tieBreaker)

private fun sortKeyOf(
    song: SongItem,
    field: LocalPlaylistSortField,
    statsFor: (SongItem) -> LocalPlaylistSongPlayStats?,
    albumOf: (SongItem) -> String,
    collator: Collator
): SortKey = when (field) {
    LocalPlaylistSortField.CUSTOM -> SortKey.Number(0L)
    LocalPlaylistSortField.TITLE -> textKey(song.displayName(), collator)
    LocalPlaylistSortField.ARTIST -> textKey(song.displayArtist(), collator)
    LocalPlaylistSortField.ALBUM, LocalPlaylistSortField.TRACK_NUMBER -> textKey(albumOf(song), collator)
    LocalPlaylistSortField.FILE_NAME -> SortKey.FileName(localSongFileName(song))
    LocalPlaylistSortField.DURATION -> SortKey.Number(song.durationMs, missing = song.durationMs <= 0L)
    LocalPlaylistSortField.DATE_ADDED -> song.playlistAddedAtMs().let { SortKey.Number(it, missing = it <= 0L) }
    // 没播放过的歌按 0 参与排序：升序时排在最前，正好用来优先听冷门歌
    LocalPlaylistSortField.PLAY_COUNT -> SortKey.Number((statsFor(song) ?: LocalPlaylistSongPlayStats.Empty).playCount.toLong())
    LocalPlaylistSortField.LISTEN_TIME -> SortKey.Number((statsFor(song) ?: LocalPlaylistSongPlayStats.Empty).totalListenMs)
    LocalPlaylistSortField.LAST_PLAYED -> SortKey.Number((statsFor(song) ?: LocalPlaylistSongPlayStats.Empty).lastPlayedAt)
}

private fun textKey(value: String, collator: Collator): SortKey.Text {
    val trimmed = value.trim()
    if (trimmed.isEmpty()) return SortKey.Text(null, null)
    return SortKey.Text(collator.getCollationKey(pinyinSortText(trimmed)), collator.getCollationKey(trimmed))
}
