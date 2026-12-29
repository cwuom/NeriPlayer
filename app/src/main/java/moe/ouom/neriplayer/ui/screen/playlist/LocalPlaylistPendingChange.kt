package moe.ouom.neriplayer.ui.screen.playlist

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.setValue
import moe.ouom.neriplayer.data.identity.identity
import moe.ouom.neriplayer.data.model.SongIdentity
import moe.ouom.neriplayer.data.model.SongItem

/**
 * 本地歌单页先显示改动后的样子，等保存好的列表 [shown] 跟上了再重新同步
 *
 * 删除期间后台可能又加了歌，列表不会和预期的 [wanted] 一模一样，所以 [removed] 里的歌都不在了也算跟上
 */
internal fun isLocalPlaylistChangeShown(shown: List<SongIdentity>, wanted: List<SongIdentity>?, removed: Set<SongIdentity>): Boolean =
    shown == wanted || removed.isNotEmpty() && shown.none(removed::contains)

/**
 * 拖动时后台可能加了歌、删了歌，也可能没保存成功，保存的顺序就等不到和预期的一模一样
 *
 * 所以 [wanted] 写完（[written]）以后，页面拿到的 [shown] 已经是最新的 [latest] 就算跟上了
 */
internal fun isLocalPlaylistReorderSettled(
    wanted: List<SongIdentity>?,
    written: List<SongIdentity>?,
    shown: List<SongItem>,
    latest: List<SongItem>?
): Boolean = wanted != null && wanted === written && shown == latest

/** 本地歌单页上先显示出来、还没保存好的改动 */
@Stable
internal class LocalPlaylistPendingChange {
    /** 有改动在等结果，这时页面不跟着保存的列表变 */
    var blocksSync by mutableStateOf(false)

    /** 改动后该有的顺序。连着两次拖成一样的顺序也是两次改动，不能按内容当成同一次 */
    var wanted by mutableStateOf<List<SongIdentity>?>(null, referentialEqualityPolicy())
    var removed by mutableStateOf<Set<SongIdentity>>(emptySet())

    /** 每写完一次都换一个新的，顺序和上次一样时页面也得再看一眼 */
    var written by mutableStateOf<WrittenOrder?>(null)
        private set

    fun orderWritten(order: List<SongIdentity>) {
        written = WrittenOrder(order)
    }

    fun isShown(shown: List<SongItem>, latest: List<SongItem>?): Boolean =
        isLocalPlaylistChangeShown(shown.map { it.identity() }, wanted, removed) ||
            isLocalPlaylistReorderSettled(wanted, written?.order, shown, latest)

    fun clear() {
        wanted = null
        removed = emptySet()
        blocksSync = false
    }

    /** 不能写成 data class，那样两次一样的顺序又会相等 */
    class WrittenOrder(val order: List<SongIdentity>)
}

/** 让页面上的 [songs] 跟着保存好的 [saved] 走，有改动在等结果时先不动。[latest] 是此刻最新的列表 */
@Composable
internal fun SyncLocalPlaylistSongs(
    saved: List<SongItem>,
    latest: () -> List<SongItem>?,
    change: LocalPlaylistPendingChange,
    songs: MutableList<SongItem>,
    onSynced: () -> Unit
) {
    LaunchedEffect(saved, change.blocksSync, change.wanted, change.removed, change.written) {
        if (!change.blocksSync) {
            if (songs.toList() != saved) {
                songs.clear()
                songs.addAll(saved)
            }
        } else if (change.isShown(saved, latest())) {
            songs.clear()
            songs.addAll(saved)
            change.clear()
        } else return@LaunchedEffect
        onSynced()
    }
}
