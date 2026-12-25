package moe.ouom.neriplayer.ui.screen.server.album

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue

/** “播放全部”和“随机播放”。[busy] 时正在取后面几页，用户改点了别的歌就 [cancel]，取完以后不会再抢过去 */
internal class CollectionPlayAll(val busy: Boolean, val start: (shuffled: Boolean) -> Unit, val cancel: () -> Unit)

/**
 * [RemoteSongCollection.playsWhole] 的列表还没翻到底时，先把后面几页取完再 [play]，队列里才是整个列表。
 *
 * [ready] 为 false 时，取到的歌还没整理成要播的样子。取不到时放已经有的，再用 [onFailed] 说明原因
 */
@Composable
internal fun rememberCollectionPlayAll(
    collection: RemoteSongCollection,
    ready: Boolean,
    onFailed: (String) -> Unit,
    play: (shuffled: Boolean) -> Unit
): CollectionPlayAll {
    var waiting by remember(collection.key) { mutableStateOf<Boolean?>(null) }
    val shuffled = waiting
    val loading = collection.loading
    val loadMore = collection.onLoadMore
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
