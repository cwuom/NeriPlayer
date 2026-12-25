package moe.ouom.neriplayer.ui.screen.server.album

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import moe.ouom.neriplayer.data.model.SongItem

/** “播放全部”和“随机播放”。[busy] 时正在取后面几页，用户改点了这里别的歌就 [cancel]，取完以后不会再抢过去 */
internal class CollectionPlayAll(val busy: Boolean, val start: (shuffled: Boolean) -> Unit, val cancel: () -> Unit)

/**
 * [RemoteSongCollection.playsWhole] 的列表还没翻到底时，先把后面几页取完再 [play]，队列里才是整个列表。
 *
 * [ready] 为 false 时，取到的歌还没整理成要播的样子。取不到时放已经有的，再用 [onFailed] 说明原因。
 * 等的时候 [queue] 换成了别的歌，说明用户在别处放了别的，这次就不放了
 */
@Composable
internal fun rememberCollectionPlayAll(
    collection: RemoteSongCollection,
    ready: Boolean,
    queue: List<SongItem>,
    onFailed: (String) -> Unit,
    play: (shuffled: Boolean) -> Unit
): CollectionPlayAll {
    var waiting by remember(collection.key) { mutableStateOf<Boolean?>(null) }
    val shuffled = waiting
    val loading = collection.loading
    val loadMore = collection.onLoadMore
    // 只看有哪些歌，播放中补全歌曲信息或打乱顺序都不算换了队列
    val queued = remember(queue) { queue.mapTo(HashSet()) { it.id } }
    LaunchedEffect(queued) { waiting = null }
    val incomplete = collection.playsWhole && (loading || loadMore != null)
    LaunchedEffect(shuffled, collection.songs.size, loading, incomplete, ready) {
        when {
            shuffled == null -> Unit
            incomplete -> if (!loading) loadMore?.invoke()
            ready -> {
                waiting = null
                play(shuffled)
                collection.error?.let(onFailed)
            }
        }
    }
    return CollectionPlayAll(
        busy = shuffled != null,
        start = { if (incomplete || (collection.playsWhole && !ready)) waiting = it else { waiting = null; play(it) } },
        cancel = { waiting = null }
    )
}
