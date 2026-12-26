package moe.ouom.neriplayer.ui.screen.server.album

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PlaybackCommand
import moe.ouom.neriplayer.ui.screen.server.userChoices

/** “播放全部”和“随机播放”。[busy] 时正在取后面几页，用户改点了这里别的歌就 [cancel]，取完以后不会再抢过去 */
internal class CollectionPlayAll(val busy: Boolean, val start: (shuffled: Boolean) -> Unit, val cancel: () -> Unit)

/** 点了以后等着播的那一次，[queued] 是当时队列里有哪些歌 */
private class PendingPlay(val shuffled: Boolean, private val queued: Set<Long>) {
    /** 漫游电台会往后补歌，用户也可能加几首，原来的都还在就不算换了队列 */
    fun replacedBy(songs: Set<Long>): Boolean = if (queued.isEmpty()) songs.isNotEmpty() else !songs.containsAll(queued)
}

/**
 * [RemoteSongCollection.playsWhole] 的列表还没翻到底时，先把后面几页取完再 [play]，队列里才是整个列表。
 *
 * [ready] 为 false 时，取到的歌还没整理成要播的样子。取不到时放已经有的，再用 [onFailed] 说明原因。
 * 等的时候用户在别处点了歌，这次就不放了：平时看 [commands]，从队列里点歌也算；
 * 投屏时点歌不发命令，看 [queue] 有没有换成别的歌
 */
@Composable
internal fun rememberCollectionPlayAll(
    collection: RemoteSongCollection,
    ready: Boolean,
    queue: List<SongItem>,
    commands: Flow<PlaybackCommand>,
    onFailed: (String) -> Unit,
    play: (shuffled: Boolean) -> Unit
): CollectionPlayAll {
    var waiting by remember(collection.key) { mutableStateOf<PendingPlay?>(null) }
    val pending = waiting
    val loading = collection.loading
    val loadMore = collection.onLoadMore
    // 只看有哪些歌，播放中补全歌曲信息或打乱顺序都不算换了队列
    val queued = remember(queue) { queue.mapTo(HashSet()) { it.id } }
    LaunchedEffect(queued) { if (waiting?.replacedBy(queued) == true) waiting = null }
    LaunchedEffect(pending, commands) {
        if (pending != null) {
            commands.userChoices().first()
            waiting = null
        }
    }
    val incomplete = collection.playsWhole && (loading || loadMore != null)
    LaunchedEffect(pending, collection.songs.size, loading, incomplete, ready) {
        when {
            pending == null -> Unit
            incomplete -> if (!loading) loadMore?.invoke()
            ready -> {
                waiting = null
                play(pending.shuffled)
                collection.error?.let(onFailed)
            }
        }
    }
    return CollectionPlayAll(
        busy = pending != null,
        start = { if (incomplete || (collection.playsWhole && !ready)) waiting = PendingPlay(it, queued) else { waiting = null; play(it) } },
        cancel = { waiting = null }
    )
}
