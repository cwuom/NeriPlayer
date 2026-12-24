package moe.ouom.neriplayer.ui.screen.mod.page

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.mod.audio.ModSongs
import moe.ouom.neriplayer.mod.page.CoversBlock
import moe.ouom.neriplayer.mod.page.GridBlock
import moe.ouom.neriplayer.mod.page.ListBlock
import moe.ouom.neriplayer.mod.page.ModPagedBlock
import moe.ouom.neriplayer.mod.page.PageCover
import moe.ouom.neriplayer.mod.page.PageCoverShape
import moe.ouom.neriplayer.mod.page.SongsBlock
import moe.ouom.neriplayer.ui.component.control.CircularProgressIndicator
import moe.ouom.neriplayer.ui.screen.mod.rememberModIcon
import moe.ouom.neriplayer.ui.screen.mod.source.ModSongRows
import moe.ouom.neriplayer.ui.screen.tab.home.ResponsiveSongPagerList

/** 几首一列地横着排，露出下一列的一点边，看得出还能往旁边滑 */
@Composable
private fun PageSongShelf(block: SongsBlock, rows: ModSongRows, scene: PageScene) {
    val columns = remember(block.items, block.rows) { block.items.indices.chunked(block.rows.coerceAtLeast(1)) }
    val width = shelfWidth(scene.width)
    LazyRow(contentPadding = PaddingValues(horizontal = LocalPageInset.current), horizontalArrangement = Arrangement.spacedBy(CoverGap)) {
        items(columns, key = { it.first() }, contentType = { "songs" }) { column ->
            // 边距由整排留，封面才和上面的标题、旁边的封面排对齐
            CompositionLocalProvider(LocalPageInset provides 0.dp) {
                Column(Modifier.width(width)) { column.forEach { PageSongRow(block, it, rows, scene) } }
            }
        }
        shelfEnd(block, width, scene)
    }
}

/** 横着排的歌：分页的，或者几首一列的 */
@Composable
internal fun PageSongGroup(block: SongsBlock, rows: ModSongRows, scene: PageScene) =
    if (block.paged) PageSongPages(block, rows, scene) else PageSongShelf(block, rows, scene)

/** 四首一页，和应用首页的榜单是同一个。只放得下前面的几页，点了还是从那一首开始放整组 */
@Composable
private fun PageSongPages(block: SongsBlock, rows: ModSongRows, scene: PageScene) {
    val pages = rows.pages ?: return
    val downloads by GlobalDownloadManager.downloadPresenceVersion.collectAsStateWithLifecycle()
    BoxWithConstraints(Modifier.padding(horizontal = LocalPageInset.current)) {
        // 只有窄窄一条时先保证看得见歌名
        val numbered = block.numbered && maxWidth >= NarrowSongs
        ResponsiveSongPagerList(
            block.items, { songs, index -> clickOf(block, index, scene) { rows.actions(songs[index], songs, index).onClick() } },
            pages.favorites, downloads, { song, _ -> pages.onFavorite(song) }, pages.onMessage, scene.offlineMode,
            SongsBlock.MAX_PAGED, songPageColumns(maxWidth), numbered
        )
    }
}

private val NarrowSongs = 220.dp

/** 一页并排放几列四首的歌。内容块可能只占屏幕的一小块，所以按它自己的宽度算，占满屏幕时和首页的榜单一样 */
internal fun songPageColumns(width: Dp): Int = ((width + 12.dp) / 237.dp).toInt().coerceIn(1, 3)

private fun clickOf(block: SongsBlock, index: Int, scene: PageScene, play: () -> Unit) {
    val action = block.action ?: return play()
    scene.page.act(action, ModSongs.describe(block.items[index]))
}

/** 手机上一屏一列多一点，平板上两三列 */
internal fun shelfWidth(width: Dp): Dp = if (width < 520.dp) width * 0.88f else (width / (width / 340.dp).toInt()) * 0.96f

private fun LazyListScope.shelfEnd(block: ModPagedBlock, width: Dp, scene: PageScene) {
    if (block.paging != null) item(contentType = "more") { Box(Modifier.width(width).heightIn(min = 72.dp), Alignment.Center) { PageMore(block, scene) } }
}

/** 封面横着排，[CoversBlock.rows] 大于 1 时上下叠几行 */
@Composable
internal fun PageCoverShelf(block: CoversBlock, scene: PageScene, modifier: Modifier = Modifier) {
    val width = when (block.shape) {
        PageCoverShape.Wide -> 236.dp
        PageCoverShape.Round -> 112.dp
        PageCoverShape.Square -> 148.dp
    }
    val columns = remember(block.items, block.rows) { block.items.chunked(block.rows.coerceAtLeast(1)) }
    LazyRow(modifier, contentPadding = PaddingValues(horizontal = LocalPageInset.current), horizontalArrangement = Arrangement.spacedBy(CoverGap)) {
        items(columns, key = { it.first().key }, contentType = { "cover" }) { column ->
            Column(Modifier.width(width), Arrangement.spacedBy(12.dp)) { column.forEach { PageCoverCard(it, block, scene, Modifier.fillMaxWidth()) } }
        }
        shelfEnd(block, width, scene)
    }
}

/** 封面角上的小字，和单独点的按钮 */
@Composable
internal fun BoxScope.PageCoverExtras(cover: PageCover, scene: PageScene) {
    if (cover.badge.isNotEmpty()) Text(
        cover.badge, Modifier.align(Alignment.TopStart).padding(8.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.56f))
            .padding(horizontal = 8.dp, vertical = 3.dp),
        color = Color.White, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis
    )
    val button = cover.overlay ?: return
    val action = button.action?.takeIf { button.enabled } ?: return
    val scheme = MaterialTheme.colorScheme
    Box(
        Modifier.align(Alignment.BottomEnd).padding(6.dp).size(40.dp).clip(CircleShape).background(scheme.surface.copy(alpha = 0.88f))
            .clickable(onClickLabel = button.title, role = Role.Button) { scene.page.act(action) },
        Alignment.Center
    ) {
        if (rememberSlow(scene.isBusy(action))) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        else Icon(rememberModIcon(button.icon) ?: Icons.Rounded.PlayArrow, button.title, Modifier.size(24.dp), scheme.onSurface)
    }
}

/** 一格一格排开时放得下几列 */
internal fun gridColumns(block: GridBlock, width: Dp): Int =
    if (block.columns > 0) block.columns else ((width + block.gap.dp) / (block.minWidth.dp + block.gap.dp)).toInt().coerceIn(1, MAX_COLUMNS)

@Composable
internal fun PageGridLine(block: GridBlock, columns: Int, line: Int, scene: PageScene, modifier: Modifier = Modifier) =
    Row(modifier, Arrangement.spacedBy(block.gap.dp)) {
        CompositionLocalProvider(LocalPageInset provides 0.dp) {
            for (column in 0 until columns) {
                val child = block.inside.getOrNull(line * columns + column)
                Box(Modifier.weight(1f)) { if (child != null) key(child.key) { PageChild(child, scene, Modifier.fillMaxWidth()) } }
            }
        }
    }

internal fun linesOf(count: Int, columns: Int): Int = (count + columns - 1) / columns

// ---------- 装在别的内容块里面，不能边滚边画的几种 ----------

@Composable
internal fun ShortRows(slot: PageSlot, block: ListBlock, scene: PageScene) {
    val shown = block.items.take(MAX_SHORT)
    shown.forEachIndexed { index, row ->
        key(row.key) {
            PagePanel(index == 0 && !slot.joinsPrevious, index == shown.lastIndex && !slot.joinsNext) { PageRowItem(row, scene) }
        }
    }
}

@Composable
internal fun ShortSongs(block: SongsBlock, scene: PageScene) {
    val rows = scene.songs ?: return
    if (!block.isPlain) return PageSongGroup(block, rows, scene)
    for (index in 0 until minOf(block.items.size, MAX_SHORT)) key(index, block.items[index].stableKey()) { PageSongRow(block, index, rows, scene) }
}

@Composable
internal fun ShortCovers(block: CoversBlock, scene: PageScene) {
    if (!block.grid) return PageCoverShelf(block, scene)
    BoxWithConstraints {
        val columns = coverColumns(maxWidth, block)
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            for (line in 0 until linesOf(minOf(block.items.size, MAX_SHORT), columns)) PageCoverLine(block, columns, line, scene)
        }
    }
}

@Composable
internal fun ShortGrid(block: GridBlock, scene: PageScene) = BoxWithConstraints {
    val columns = gridColumns(block, maxWidth)
    Column(verticalArrangement = Arrangement.spacedBy(block.gap.dp)) {
        for (line in 0 until linesOf(block.inside.size, columns)) PageGridLine(block, columns, line, scene)
    }
}

private const val MAX_COLUMNS = 8

/** 再长的话滚动时会卡，整页的长列表应该直接写在页面上 */
private const val MAX_SHORT = 50
