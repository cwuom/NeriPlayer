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
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.rememberViewModelStoreOwner
import kotlinx.coroutines.delay
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.heartbeat.playAllStartIndex
import moe.ouom.neriplayer.ui.bigscreen.collection.BigCollection
import moe.ouom.neriplayer.ui.bigscreen.collection.BigCollectionSource
import moe.ouom.neriplayer.ui.bigscreen.collection.CollectionPlayRequest
import moe.ouom.neriplayer.ui.bigscreen.collection.CollectionStart
import moe.ouom.neriplayer.ui.bigscreen.collection.playCollection
import moe.ouom.neriplayer.ui.bigscreen.collection.rememberCollectionStart
import moe.ouom.neriplayer.ui.bigscreen.component.BigCover
import moe.ouom.neriplayer.ui.bigscreen.component.BigLine
import moe.ouom.neriplayer.ui.bigscreen.component.BigSurface
import moe.ouom.neriplayer.ui.bigscreen.component.BigSurfaceColors
import moe.ouom.neriplayer.ui.bigscreen.component.BigSurfaceDefaults
import moe.ouom.neriplayer.ui.bigscreen.component.BigText
import moe.ouom.neriplayer.ui.bigscreen.library.BigLibraryItem
import moe.ouom.neriplayer.ui.bigscreen.shell.LocalBigScreen
import moe.ouom.neriplayer.ui.component.control.CircularProgressIndicator
import moe.ouom.neriplayer.ui.component.song.songTitleText

/** 滑两三下就到底，不用在长列表里找 */
private const val TileLimit = 12
private val TileShape = RoundedCornerShape(20.dp)
private val TileHeight = 88.dp
private val TilePicture = 64.dp

/** 刚开始取歌单的一小会儿还没有歌，不能当成“取不到” */
private const val EmptySettleMillis = 600L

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
    songSubtitle: String? = null,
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
            Text(
                songTitleText(text, songSubtitle, LocalContentColor.current),
                style = CarDriveTitle, color = LocalContentColor.current, maxLines = lines, overflow = TextOverflow.Ellipsis
            )
            if (!detail.isNullOrBlank()) BigLine(detail, BigText.title, alpha = 0.72f)
        }
    }
}

@Composable
internal fun CarDriveIcon(icon: ImageVector) = Icon(icon, contentDescription = null, modifier = Modifier.size(40.dp))

@Composable
internal fun CarDriveCoverPicture(url: String?) = BigCover(url, TilePicture, Modifier.size(TilePicture))

/**
 * 不进歌单页，直接把 [collection] 放起来；[onDone] 说有没有放成
 *
 * 歌单页共用的取歌程序里还留着上一个歌单的歌，所以这里每次用一份新的，放完就丢掉
 */
@Composable
internal fun CarStartCollection(
    collection: BigCollection,
    request: CollectionPlayRequest,
    find: @Composable (BigCollection) -> BigCollectionSource,
    onDone: (started: Boolean) -> Unit
) = CarFreshModels {
    val screen = LocalBigScreen.current
    val source = find(collection)
    val content = source.content
    val start = rememberCollectionStart(collection.key, source)
    LaunchedEffect(start) {
        when (start) {
            CollectionStart.Loading -> return@LaunchedEffect
            CollectionStart.Ready -> {
                if (!request.isCurrent()) return@LaunchedEffect
                val first = playAllStartIndex(content.songs, PlayerManager.shuffleModeFlow.value)
                screen.playCollection(collection, content, first, askForPart = false)
            }
            CollectionStart.Failed -> delay(EmptySettleMillis)
        }
        onDone(start == CollectionStart.Ready)
    }
}

/** [content] 里取数据的程序都是新的，离开时一起丢掉 */
@Composable
internal fun CarFreshModels(content: @Composable () -> Unit) =
    CompositionLocalProvider(LocalViewModelStoreOwner provides rememberViewModelStoreOwner(), content = content)
