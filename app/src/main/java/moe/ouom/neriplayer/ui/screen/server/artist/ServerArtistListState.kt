package moe.ouom.neriplayer.ui.screen.server.artist

import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import kotlinx.coroutines.flow.filterIsInstance

internal data class ServerArtistListPosition(val index: Int, val offset: Int, val itemKey: String?)

internal class ServerArtistListState(restored: ServerArtistListPosition? = null) {
    val listState = LazyListState(restored?.index ?: 0, restored?.offset ?: 0)
    private var pendingPosition = restored
    private var placed = false

    fun savedPosition(): ServerArtistListPosition {
        pendingPosition?.let { return it }
        val index = listState.firstVisibleItemIndex
        return ServerArtistListPosition(index, listState.firstVisibleItemScrollOffset,
            listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }?.key as? String)
    }

    /** 相似歌手比专辑晚到：保存的那一行还没出现时先停在差不多的位置，等它出现再对准 */
    suspend fun restorePosition(itemKeys: List<String>) {
        val pending = pendingPosition ?: return
        val found = pending.itemKey?.let(itemKeys::indexOf)?.takeIf { it >= 0 }
        if (found == null && placed) return
        listState.scrollToItem((found ?: pending.index).coerceIn(0, itemKeys.lastIndex.coerceAtLeast(0)), pending.offset)
        placed = true
        if (found != null || pending.itemKey == null) pendingPosition = null
    }

    fun cancelPendingRestore() { pendingPosition = null }

    /** 用户自己滚动之后，晚到的内容不能再把列表拉走 */
    suspend fun cancelRestoreOnDrag() =
        listState.interactionSource.interactions.filterIsInstance<DragInteraction.Start>().collect { cancelPendingRestore() }
}

private val serverArtistListStateSaver = listSaver<ServerArtistListState, Any?>(
    save = { state -> state.savedPosition().let { listOf(it.index, it.offset, it.itemKey) } },
    restore = { saved ->
        val index = (saved.getOrNull(0) as? Number)?.toInt()?.coerceAtLeast(0) ?: 0
        val offset = (saved.getOrNull(1) as? Number)?.toInt()?.coerceAtLeast(0) ?: 0
        ServerArtistListState(ServerArtistListPosition(index, offset, saved.getOrNull(2) as? String))
    }
)

@Composable
internal fun rememberServerArtistListState(location: String): ServerArtistListState =
    rememberSaveable(location, saver = serverArtistListStateSaver) { ServerArtistListState() }
