package moe.ouom.neriplayer.ui.bigscreen.collection

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.heartbeat.playAllStartIndex
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.bigscreen.component.BigPaging
import moe.ouom.neriplayer.ui.bigscreen.component.rememberBigPaging
import moe.ouom.neriplayer.ui.bigscreen.shell.BigEnvironment

private const val MorePagesMillis = 8_000L

internal enum class CollectionStart { Loading, Ready, Failed }

/** 后面的页取不到或等得太久时，先放已经取到的歌 */
internal fun collectionStartOf(content: BigCollectionContent, morePages: Boolean, late: Boolean): CollectionStart = when {
    content.songs.isEmpty() -> if (content.loading || morePages) CollectionStart.Loading else CollectionStart.Failed
    late -> CollectionStart.Ready
    morePages || content.loading && content.songs.size < content.total -> CollectionStart.Loading
    else -> CollectionStart.Ready
}

@Composable
internal fun rememberCollectionStart(
    request: Any,
    source: BigCollectionSource,
    paging: BigPaging = rememberBigPaging(request, source.content.songs.size, source.more) { true }
): CollectionStart {
    // 取后面的页时，有的平台说整个歌单还在加载，所以只看有没有歌
    val arrived = source.content.songs.isNotEmpty()
    var late by remember(request, arrived) { mutableStateOf(false) }
    LaunchedEffect(request, arrived) {
        if (!arrived) return@LaunchedEffect
        delay(MorePagesMillis)
        late = true
    }
    val morePages = source.awaitingFullList || (source.more.available && !paging.waiting)
    return collectionStartOf(source.content, morePages, late)
}

internal class BigCollectionPlayback(val paging: BigPaging, val playAll: (Boolean) -> Unit, val playSong: (Int) -> Unit)

internal class CollectionPlayRequest(private val screen: BigEnvironment, val shuffle: Boolean = false) {
    private val choiceBefore = PlayerManager.shuffleChoice
    private val number = screen.requestPlay()
    private val control = PlayerManager.localControlVersion.value

    // 控制命令和分页结果可能在同一帧到达，提交前还要同步核对
    fun isCurrent() = number == screen.playRequest && control == PlayerManager.localControlVersion.value

    /** 等的时候又改过随机播放，就用后来选的 */
    fun shuffleMode(): Boolean = PlayerManager.shuffleChoice?.takeIf { it !== choiceBefore }?.enabled ?: shuffle

    @Composable
    fun CancelOnControl(cancel: () -> Unit) {
        LaunchedEffect(this) {
            PlayerManager.localControlVersion.first { it != control }
            cancel()
        }
    }
}

@Composable
internal fun rememberCollectionPlayback(
    collection: BigCollection,
    source: BigCollectionSource,
    screen: BigEnvironment,
    nearEnd: () -> Boolean,
    startIndex: (List<SongItem>, Boolean) -> Int = ::playAllStartIndex
): BigCollectionPlayback {
    val content = source.content
    val pending = remember(collection.key, screen) { mutableStateOf<CollectionPlayRequest?>(null) }
    var wanted by pending
    // 滚动和整单播放共用一次翻页，离开页面时也不会恢复之前的播放请求
    val paging = rememberBigPaging(pending, content.songs.size, source.more) {
        wanted?.isCurrent() == true || nearEnd()
    }
    val request = wanted?.takeIf { it.isCurrent() }
    if (request != null) {
        request.CancelOnControl { if (wanted === request) wanted = null }
        val start = rememberCollectionStart(request, source, paging)
        LaunchedEffect(request, start) {
            if (start == CollectionStart.Loading || wanted !== request || !request.isCurrent()) return@LaunchedEffect
            wanted = null
            if (start == CollectionStart.Ready) {
                val first = startIndex(content.songs, request.shuffle)
                PlayerManager.setShuffle(request.shuffleMode())
                if (!request.isCurrent()) return@LaunchedEffect
                screen.playCollection(collection, content, first, askForPart = false)
            }
        }
    }
    return BigCollectionPlayback(paging, playAll = { shuffle ->
        if (wanted?.isCurrent() != true || wanted?.shuffle != shuffle) {
            wanted = CollectionPlayRequest(screen, shuffle)
            if (paging.waiting && source.more.available && !source.more.loading) {
                paging.ask(content.songs.size, source.more.load)
            }
        }
    }, playSong = { index ->
        wanted = null
        screen.playCollection(collection, content, index, askForPart = true)
    })
}
