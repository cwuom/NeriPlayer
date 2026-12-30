package moe.ouom.neriplayer.data.playlist.history

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.sync.model.SyncCausalToken

/** 记录里展示给用户的操作类型；未显式标注时由前后差异推断 */
enum class LocalPlaylistHistoryAction {
    CREATE,
    DELETE,
    RENAME,
    ADD_SONGS,
    REMOVE_SONGS,
    REORDER,
    INSERT,
    APPLY_SORT,
    // 早期版本的"随机打乱"写入过这一类，保留以便旧记录仍能显示和撤销
    SHUFFLE,
    IMPORT_SCAN,
    IMPORT_BACKUP,
    SYNC_SOURCES,
    EDIT,
    UNDO,
    ROLLBACK
}

/** 只保存撤销所需的最少信息：新增歌曲只存身份和展示名，删除的歌曲才存完整数据 */
data class LocalPlaylistHistorySongRef(
    val key: String,
    val name: String,
    val artist: String,
    val index: Int,
    /** 那一次加歌写上的成员标识，撤销时靠它区分后来重新加的同一首歌；旧记录没有 */
    val tokens: List<SyncCausalToken>? = null
)

data class LocalPlaylistHistoryRemovedSong(
    val song: SongItem,
    val key: String,
    val index: Int
)

/**
 * 顺序变化只记录被移动的歌及其原前驱
 *
 * 未移动的歌（最长递增子序列）相对顺序本来就和原来一致，
 * 拖动一首歌只产生一条记录，排序和打乱才会接近整张歌单
 */
data class LocalPlaylistHistoryMove(
    val key: String,
    val previousKey: String?,
    val beforeIndex: Int
)

data class LocalPlaylistHistoryChange(
    val playlistId: Long,
    val nameBefore: String?,
    val nameAfter: String?,
    val created: Boolean = false,
    val deleted: Boolean = false,
    val deletedIndex: Int = -1,
    val deletedPlaylist: LocalPlaylist? = null,
    val added: List<LocalPlaylistHistorySongRef> = emptyList(),
    val removed: List<LocalPlaylistHistoryRemovedSong> = emptyList(),
    val moves: List<LocalPlaylistHistoryMove> = emptyList(),
    val movedCount: Int = 0,
    /**
     * 批次合并后这条变更属于第几次提交；撤销时按提交从新到旧逐组反向应用，
     * 分开提交的删除不会被当成同一次删除一起恢复。旧记录缺字段时为 0
     */
    val commit: Int = 0
) {
    val renamed: Boolean get() = !created && !deleted && nameBefore != nameAfter
    val displayName: String get() = nameAfter ?: nameBefore.orEmpty()
}

data class LocalPlaylistHistoryEntry(
    val id: Long,
    val time: Long,
    val action: LocalPlaylistHistoryAction,
    val changes: List<LocalPlaylistHistoryChange>,
    val revertOf: List<Long> = emptyList(),
    /** 来自云同步合并而不是本机操作；旧记录缺这个字段时按本机处理 */
    val fromSync: Boolean = false,
    /** 只撤销了被撤销记录里某一个歌单的部分时记下该歌单，用来区分整条撤销和单歌单撤销 */
    val revertScope: Long? = null
)

/** 索引里的轻量摘要，列表页只读这一份，详情按需解压 */
data class LocalPlaylistHistorySummary(
    val id: Long,
    val time: Long,
    val action: LocalPlaylistHistoryAction,
    val playlistIds: List<Long>,
    val playlistNames: List<String>,
    val renamedFrom: String? = null,
    val renamedTo: String? = null,
    val addedCount: Int = 0,
    val removedCount: Int = 0,
    val movedCount: Int = 0,
    val sampleSongs: List<String> = emptyList(),
    val revertOf: List<Long> = emptyList(),
    val revertedBy: Long? = null,
    val sizeBytes: Long = 0L,
    val fromSync: Boolean = false,
    /** 这条记录里新出现的歌单；撤销它会删除这些歌单，界面据此先确认。旧索引缺字段时为 null */
    val createdPlaylistIds: List<Long>? = null,
    /**
     * 共享记录（一次同步或导入改了多个歌单）只在某个歌单里被撤销时，按歌单记下撤销它的记录；
     * 键是歌单 id 的字符串，避免 JSON 数字键的类型歧义
     */
    val partiallyRevertedBy: Map<String, Long>? = null
) {
    fun normalized(): LocalPlaylistHistorySummary = copy(
        createdPlaylistIds = createdPlaylistIds ?: emptyList(),
        partiallyRevertedBy = partiallyRevertedBy ?: emptyMap()
    )

    /**
     * 在指定歌单的视图里，这条记录是被哪条记录撤销的；全局视图只认整条撤销
     *
     * 整条撤销后又在某个歌单里重做、再撤销时，单歌单的撤销更新，取 id 较大（较新）的那条
     */
    fun revertingEntryFor(playlistId: Long?): Long? {
        val scoped = playlistId?.let { partiallyRevertedBy?.get(it.toString()) }
        return if (revertedBy != null && scoped != null) maxOf(revertedBy, scoped) else revertedBy ?: scoped
    }
}

/** 撤销记录指向的目标：只撤销了其中一个歌单时记为部分撤销，否则整条标记为已撤销 */
internal fun LocalPlaylistHistorySummary.markRevertedBy(reverter: Long, scope: Long?): LocalPlaylistHistorySummary =
    if (scope == null || playlistIds.all { it == scope }) {
        copy(revertedBy = reverter)
    } else {
        copy(partiallyRevertedBy = partiallyRevertedBy.orEmpty() + (scope.toString() to reverter))
    }

/** 调用方在提交前标注的操作语义，随协程上下文传到仓库提交点 */
class LocalPlaylistHistoryHint(
    val action: LocalPlaylistHistoryAction?,
    val revertOf: List<Long> = emptyList(),
    val batchId: Long? = null,
    val fromSync: Boolean = false,
    val revertScope: Long? = null
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<LocalPlaylistHistoryHint>
}

suspend fun <T> withLocalPlaylistHistoryAction(
    action: LocalPlaylistHistoryAction,
    block: suspend () -> T
): T = withContext(LocalPlaylistHistoryHint(action)) { block() }
