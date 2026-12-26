package moe.ouom.neriplayer.ui.car.drive

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.rememberViewModelStoreOwner
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.ui.bigscreen.collection.BigCollection
import moe.ouom.neriplayer.ui.bigscreen.collection.BigCollectionContent
import moe.ouom.neriplayer.ui.bigscreen.collection.BigCollectionSource
import moe.ouom.neriplayer.ui.bigscreen.collection.playCollection
import moe.ouom.neriplayer.ui.bigscreen.collection.rememberBigCollection
import moe.ouom.neriplayer.ui.bigscreen.component.BigCover
import moe.ouom.neriplayer.ui.bigscreen.component.BigLine
import moe.ouom.neriplayer.ui.bigscreen.component.BigSurface
import moe.ouom.neriplayer.ui.bigscreen.component.BigSurfaceColors
import moe.ouom.neriplayer.ui.bigscreen.component.BigSurfaceDefaults
import moe.ouom.neriplayer.ui.bigscreen.component.BigText
import moe.ouom.neriplayer.ui.bigscreen.component.rememberBigPaging
import moe.ouom.neriplayer.ui.bigscreen.library.BigLibraryItem
import moe.ouom.neriplayer.ui.bigscreen.shell.LocalBigScreen

/** 滑两三下就到底，不用在长列表里找 */
private const val TileLimit = 12
private val TileShape = RoundedCornerShape(20.dp)
private val TileHeight = 88.dp
private val TilePicture = 64.dp

/** 刚开始取歌单的一小会儿还没有歌，不能当成“取不到” */
private const val EmptySettleMillis = 600L

/** 第一页到了以后，最多再等后面的页这么久 */
private const val MorePagesMillis = 8_000L

/** 最近听的在前，再接自己的歌单和本机专辑。只用本地音乐时不列在线的歌单，点了也放不出来 */
internal fun carDriveTiles(recent: List<BigCollection>, library: List<BigLibraryItem>, localOnly: Boolean): List<BigLibraryItem> =
    (recent.map { BigLibraryItem(it, null) } + library)
        .filter { !localOnly || it.collection.isLocal }
        // 本地歌单的封面要从里面的歌去找，两边都有时留下能找到封面的那个
        .groupBy { it.collection.key }.values.map { same -> same.firstOrNull { it.coverUrl != null } ?: same.first() }

/**
 * 已经排好的歌单在这次驾驶里不再挪位置，新来的接在后面
 *
 * 点了一个歌单，它就成了最近听的第一个；跟着重排的话整列都会动，不看屏幕再点一次就按错了
 */
internal class CarTileOrder {
    private val places = LinkedHashSet<String>()

    /** 最近听的还没读出来时 [settled] 是 false，这时的顺序不算数 */
    fun arrange(tiles: List<BigLibraryItem>, settled: Boolean): List<BigLibraryItem> {
        if (!settled) return tiles.take(TileLimit)
        tiles.mapTo(places) { it.collection.key }
        val found = tiles.associateBy { it.collection.key }
        return places.mapNotNull(found::get).take(TileLimit)
    }
}

private val BigCollection.isLocal: Boolean
    get() = when (this) {
        is BigCollection.Local, is BigCollection.LocalArtist, is BigCollection.Recent, is BigCollection.Songs -> true
        else -> false
    }

/** 一个大按钮：左边图，右边最多两行字。有 [detail] 时名字一行、说明一行 */
@Composable
internal fun CarDriveTile(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    detail: String? = null,
    focusKey: String? = null,
    busy: Boolean = false,
    colors: BigSurfaceColors = BigSurfaceDefaults.filled(),
    picture: @Composable () -> Unit
) = BigSurface(
    onClick = onClick,
    shape = TileShape,
    modifier = modifier.fillMaxWidth().height(TileHeight),
    focusKey = focusKey,
    colors = colors,
    focusedScale = 1.03f,
    contentAlignment = Alignment.CenterStart
) {
    Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Box(Modifier.size(TilePicture), contentAlignment = Alignment.Center) {
            if (busy) CircularProgressIndicator(Modifier.size(36.dp), color = LocalContentColor.current) else picture()
        }
        Column {
            val lines = if (detail.isNullOrBlank()) 2 else 1
            Text(text, style = CarDriveTitle, color = LocalContentColor.current, maxLines = lines, overflow = TextOverflow.Ellipsis)
            if (!detail.isNullOrBlank()) BigLine(detail, BigText.title, alpha = 0.72f)
        }
    }
}

@Composable
internal fun CarDriveIcon(icon: ImageVector) = Icon(icon, contentDescription = null, modifier = Modifier.size(40.dp))

@Composable
internal fun CarDriveCoverPicture(url: String?) = BigCover(url, TilePicture, Modifier.size(TilePicture))

/** 取歌单的结果 */
internal enum class CarStart { Loading, Ready, Failed }

/** 要等整个歌单取完再放，不然队列里只有前几首。取到的已经够数时不用等它说取完了。[morePages] 是后面还有要等的页 */
internal fun carStartOf(content: BigCollectionContent, morePages: Boolean): CarStart = when {
    content.songs.isEmpty() -> if (content.loading || morePages) CarStart.Loading else CarStart.Failed
    morePages || content.loading && content.songs.size < content.total -> CarStart.Loading
    else -> CarStart.Ready
}

/**
 * 有的平台一次只给一页，这里一直取到最后一页。
 * 后面的页没取到，或者取了 [MorePagesMillis] 还没完，就先放已经取到的，开车时不能让人一直等
 */
@Composable
internal fun rememberCarStart(collection: Any, source: BigCollectionSource): CarStart {
    val content = source.content
    val paging = rememberBigPaging(collection, content.songs.size, source.more) { true }
    var late by remember(collection) { mutableStateOf(false) }
    val firstPage by rememberUpdatedState(content.songs.isNotEmpty() && !content.loading)
    LaunchedEffect(collection) {
        snapshotFlow { firstPage }.first { it }
        delay(MorePagesMillis)
        late = true
    }
    return carStartOf(content, morePages = source.more.available && !paging.waiting && !late)
}

/**
 * 不进歌单页，直接把 [collection] 放起来；[onDone] 说有没有放成
 *
 * 歌单页共用的取歌程序里还留着上一个歌单的歌，所以这里每次用一份新的，放完就丢掉
 */
@Composable
internal fun CarStartCollection(collection: BigCollection, onDone: (started: Boolean) -> Unit) = CarFreshModels {
    val screen = LocalBigScreen.current
    val source = rememberBigCollection(collection, screen.offlineMode)
    val content = source.content
    val start = rememberCarStart(collection.key, source)
    LaunchedEffect(start) {
        when (start) {
            CarStart.Loading -> return@LaunchedEffect
            CarStart.Ready -> {
                val first = if (PlayerManager.shuffleModeFlow.value) content.songs.indices.random() else 0
                screen.playCollection(collection, content, first, askForPart = false)
            }
            CarStart.Failed -> delay(EmptySettleMillis)
        }
        onDone(start == CarStart.Ready)
    }
}

/** [content] 里取数据的程序都是新的，离开时一起丢掉 */
@Composable
internal fun CarFreshModels(content: @Composable () -> Unit) =
    CompositionLocalProvider(LocalViewModelStoreOwner provides rememberViewModelStoreOwner(), content = content)
