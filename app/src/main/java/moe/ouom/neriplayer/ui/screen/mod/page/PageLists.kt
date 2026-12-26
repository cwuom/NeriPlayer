package moe.ouom.neriplayer.ui.screen.mod.page

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.mod.audio.ModSongs
import moe.ouom.neriplayer.mod.page.CoversBlock
import moe.ouom.neriplayer.mod.page.GridBlock
import moe.ouom.neriplayer.mod.page.ListBlock
import moe.ouom.neriplayer.mod.page.ModPagedBlock
import moe.ouom.neriplayer.mod.page.PageCover
import moe.ouom.neriplayer.mod.page.PageCoverShape
import moe.ouom.neriplayer.mod.page.PageRow
import moe.ouom.neriplayer.mod.page.PagerBlock
import moe.ouom.neriplayer.mod.page.SongsBlock
import moe.ouom.neriplayer.ui.playback.visual.mod.usableIconArt
import moe.ouom.neriplayer.ui.screen.mod.ModAvatar
import moe.ouom.neriplayer.ui.screen.mod.ModAvatarFace
import moe.ouom.neriplayer.ui.screen.mod.ModRow
import moe.ouom.neriplayer.ui.screen.mod.modHue
import moe.ouom.neriplayer.ui.screen.mod.modTileColor
import moe.ouom.neriplayer.ui.screen.mod.modTileInk
import moe.ouom.neriplayer.ui.screen.mod.source.ModSongRows
import moe.ouom.neriplayer.ui.screen.tab.explore.ExploreSongRowActions
import moe.ouom.neriplayer.ui.screen.tab.explore.ExploreSongRowState
import moe.ouom.neriplayer.ui.screen.tab.explore.SearchLoadMoreErrorRow
import moe.ouom.neriplayer.ui.screen.tab.explore.SearchLoadingMoreRow
import moe.ouom.neriplayer.ui.screen.tab.explore.SongRow
import moe.ouom.neriplayer.ui.theme.LocalHasCustomBackground
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.theme.NeriMotion

/** 一页里的每一块。长列表的每一行都是单独的一项，滚动时只画看得见的 */
internal fun LazyListScope.pageBlocks(slots: List<PageSlot>, scene: PageScene, pager: PagerBlock? = null): Unit = slots.forEach { slot ->
    when (val block = slot.block) {
        is ListBlock -> pageRows(slot, block, scene, pager)
        is SongsBlock -> if (block.isPlain) pageSongs(slot, block, scene, pager) else single(slot, scene, pager)
        is CoversBlock -> if (block.grid) coverGrid(slot, block, scene, pager) else single(slot, scene, pager)
        is GridBlock -> pageGrid(slot, block, scene, pager)
        is PagerBlock -> pagePager(slot, block, scene, pager)
        else -> single(slot, scene, pager)
    }
    (slot.block as? ModPagedBlock)?.let { if (it.isLong) pageFooter(it, scene, pager) }
}

/** 往下排的才在末尾接着取，横着排的在自己的末尾取 */
private val ModPagedBlock.isLong: Boolean
    get() = when (this) {
        is ListBlock -> true
        is SongsBlock -> isPlain
        is CoversBlock -> grid
    }

/** 占一项的内容块。写了 `sticky` 的滚到顶上就停在那里 */
private fun LazyListScope.single(slot: PageSlot, scene: PageScene, pager: PagerBlock?) {
    val key = blockKey(slot.block.key)
    if (slot.block.sticky && pager == null) stickyHeader(key, slot.block.type) {
        StickyFace(key, scene, Modifier.padding(top = slot.gap)) { PageBlock(slot, scene) }
    } else item(key, slot.block.type) {
        Box(Modifier.placed(this, pager, scene).fillMaxWidth().padding(top = slot.gap)) { PageBlock(slot, scene) }
    }
}

/** 停在顶上的时候才有底色，下面的内容从它后面滚过去 */
@Composable
private fun StickyFace(key: String, scene: PageScene, modifier: Modifier, content: @Composable () -> Unit) {
    val list = scene.list
    val stuck by remember(key, list) {
        derivedStateOf { list != null && list.layoutInfo.visibleItemsInfo.any { it.key == key && it.offset <= 0 } && list.canScrollBackward }
    }
    val fill by animateColorAsState(
        MaterialTheme.colorScheme.background.copy(alpha = if (!stuck) 0f else if (LocalHasCustomBackground.current) 0.94f else 1f), NeriMotion.smooth(), label = "sticky"
    )
    Box(Modifier.fillMaxWidth().drawBehind { drawRect(fill) }.then(modifier).padding(bottom = 6.dp)) { content() }
}

/** 普通的内容增减时有过渡。翻页时整页一起挪，各自再淡入淡出就乱了 */
@Composable
private fun Modifier.placed(item: LazyItemScope, pager: PagerBlock?, scene: PageScene): Modifier =
    if (pager == null) with(item) { animateItem() } else turned(pager, scene)

/** 标签是单独的一项，下面接着现在这一页的内容 */
private fun LazyListScope.pagePager(slot: PageSlot, block: PagerBlock, scene: PageScene, outer: PagerBlock?) {
    single(slot, scene, outer)
    val shown = block.page ?: return
    pageBlocks(pageSlots(shown.blocks), scene, block)
}

private fun LazyListScope.pageGrid(slot: PageSlot, block: GridBlock, scene: PageScene, pager: PagerBlock?) {
    if (block.inside.isEmpty()) return
    val columns = gridColumns(block, scene.inner)
    items(linesOf(block.inside.size, columns), { itemKey(block.key, block.inside[it * columns].key) }, { "grid $columns" }) { line ->
        PageGridLine(
            block, columns, line, scene,
            Modifier.placed(this, pager, scene).padding(top = if (line == 0) slot.gap else block.gap.dp).padding(horizontal = scene.inset)
        )
    }
}

/** 脚本给的编号可以是任何文字，带上长度就不会和别的一项撞在一起 */
private fun blockKey(key: String): String = "b:$key"
private fun itemKey(block: String, item: String): String = "i:${block.length}:$block:$item"
private fun footerKey(block: String): String = "f:$block"

private fun LazyListScope.pageRows(slot: PageSlot, block: ListBlock, scene: PageScene, pager: PagerBlock?) = itemsIndexed(
    block.items, key = { _, row -> itemKey(block.key, row.key) }, contentType = { _, _ -> "row" }
) { index, row ->
    val first = index == 0
    Box(Modifier.placed(this, pager, scene).padding(top = if (first) slot.gap else 0.dp)) {
        PagePanel(first && !slot.joinsPrevious, index == block.items.lastIndex && !slot.joinsNext && block.paging == null) {
            PageRowItem(row, scene)
        }
    }
}

@Composable
internal fun PageRowItem(row: PageRow, scene: PageScene) {
    // 遥控器和键盘滑不了一行，要滑出来的那两件事放进三个点里
    val keys = LocalInputModeManager.current.inputMode == InputMode.Keyboard
    PageRowFace(remember(row, keys) { if (keys) row.withSwipeInMenu() else row }, scene)
}

internal fun PageRow.withSwipeInMenu(): PageRow {
    val hidden = listOfNotNull(swipe?.start, swipe?.end).filter { button -> button.action != null && menu.none { it.title == button.title } }
    return copy(swipe = null, menu = menu + hidden)
}

@Composable
private fun PageRowFace(row: PageRow, scene: PageScene) = PageSwipeRow(row.swipe.takeIf { row.enabled }, scene) {
    val action = row.action?.takeIf { row.enabled }
    ModRow(
        row.title, Modifier.dimmedUnless(row.enabled), row.detail, descriptionLines = 4, warning = row.danger,
        leading = {
            if (row.cover != null) PageThumbnail(row, scene) else PageIconTile(row.icon, row.danger)
        },
        onClick = action?.let { { scene.page.act(it) } }
    ) { PageRowEnd(row, scene) }
}

@Composable
private fun PageThumbnail(row: PageRow, scene: PageScene) = PagePicture(
    row.cover, THUMBNAIL_PIXELS, scene.offlineMode, NeriDesign.tokens.coverSmallShape, Modifier.size(48.dp)
) { ModAvatar(row.key, row.title, 48.dp) }

private fun LazyListScope.pageSongs(slot: PageSlot, block: SongsBlock, scene: PageScene, pager: PagerBlock?) {
    if (scene.songs == null) return
    itemsIndexed(
        block.items, key = { index, song -> itemKey(block.key, "$index:${song.stableKey()}") }, contentType = { _, _ -> "song" }
    ) { index, _ -> Box(Modifier.turned(pager, scene).padding(top = if (index == 0) slot.gap else 0.dp)) { PageSongRow(block, index, scene.songs, scene) } }
}

@Composable
internal fun PageSongRow(block: SongsBlock, index: Int, rows: ModSongRows, scene: PageScene) {
    val song = block.items[index]
    val actions = rows.actions(song, block.items, index)
    SongRow(
        ExploreSongRowState(
            index + 1, song, rows.isFavorite(song), rows.favoriteEnabled, scene.offlineMode, reserveCoverSlot = true, numbered = block.numbered
        ),
        block.action?.let { action -> actions.withClick { scene.page.act(action, ModSongs.describe(song)) } } ?: actions,
        inset = LocalPageInset.current
    )
}

private fun ExploreSongRowActions.withClick(click: () -> Unit) =
    ExploreSongRowActions(click, onPlayNow, onPlayNext, onAddToQueueEnd, onDownload, onToggleFavorite, onCopyInfo)

private fun LazyListScope.coverGrid(slot: PageSlot, block: CoversBlock, scene: PageScene, pager: PagerBlock?) {
    val columns = coverColumns(scene.inner, block)
    items(linesOf(block.items.size, columns), { itemKey(block.key, block.items[it * columns].key) }, { "cover line $columns" }) { line ->
        PageCoverLine(
            block, columns, line, scene,
            Modifier.placed(this, pager, scene).padding(top = if (line == 0) slot.gap else 12.dp).padding(horizontal = scene.inset)
        )
    }
}

@Composable
internal fun PageCoverLine(block: CoversBlock, columns: Int, line: Int, scene: PageScene, modifier: Modifier = Modifier) =
    Row(modifier, Arrangement.spacedBy(CoverGap)) {
        for (column in 0 until columns) {
            val cover = block.items.getOrNull(line * columns + column)
            if (cover == null) Spacer(Modifier.weight(1f)) else PageCoverCard(cover, block, scene, Modifier.weight(1f))
        }
    }

internal fun coverRatio(shape: PageCoverShape): Float = if (shape == PageCoverShape.Wide) 16f / 9f else 1f

@Composable
internal fun PageCoverCard(cover: PageCover, block: CoversBlock, scene: PageScene, modifier: Modifier) {
    val round = block.shape == PageCoverShape.Round
    val action = cover.action
    Column(
        modifier.clip(RoundedCornerShape(16.dp)).then(if (action == null) Modifier else Modifier.clickable { scene.page.act(action) }),
        horizontalAlignment = if (round) Alignment.CenterHorizontally else Alignment.Start
    ) {
        Box {
            PagePicture(
                cover.cover, COVER_PIXELS, scene.offlineMode, if (round) CircleShape else NeriDesign.tokens.coverLargeShape,
                Modifier.fillMaxWidth().aspectRatio(coverRatio(block.shape))
            ) { PageCoverFace(cover) }
            PageCoverExtras(cover, scene)
        }
        Column(Modifier.padding(start = 4.dp, end = 4.dp, top = 8.dp, bottom = 6.dp)) {
            val align = if (round) TextAlign.Center else TextAlign.Start
            Text(
                cover.title, Modifier.fillMaxWidth(), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = align
            )
            val detail = cover.detail.ifEmpty { cover.count?.let { pluralStringResource(AppR.plurals.explore_song_count, it, it) }.orEmpty() }
            if (detail.isNotEmpty()) Text(
                detail, Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodySmall, color = quietInk,
                maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = align
            )
        }
    }
}

/** 垫在封面下面的底图：自己的图标，或者名字的第一个字 */
@Composable
private fun PageCoverFace(cover: PageCover) {
    val hue = remember(cover.key) { modHue(cover.key) }
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    Box(Modifier.fillMaxSize().background(modTileColor(hue, dark)), Alignment.Center) {
        CompositionLocalProvider(LocalContentColor provides modTileInk(hue, dark)) {
            ModAvatarFace(remember(cover.icon) { cover.icon?.let(::usableIconArt) }, cover.title, FaceSize)
        }
    }
}

/** 翻到底了自动接着取，没取到时点一下重试 */
private fun LazyListScope.pageFooter(block: ModPagedBlock, scene: PageScene, pager: PagerBlock?) {
    if (block.paging == null) return
    item(key = footerKey(block.key), contentType = "more") {
        Box(Modifier.turned(pager, scene)) {
            if (block is ListBlock) PagePanel(first = false, last = true) { PageMore(block, scene) } else PageMore(block, scene)
        }
    }
}

@Composable
internal fun PageMore(block: ModPagedBlock, scene: PageScene) {
    val paging = block.paging ?: return
    if (paging.failed) return SearchLoadMoreErrorRow(stringResource(CoreCommonR.string.mod_page_more_failed)) { scene.page.more(block.key) }
    LaunchedEffect(paging) { scene.page.more(block.key) }
    SearchLoadingMoreRow()
}

private val FaceSize: Dp = 88.dp
private const val THUMBNAIL_PIXELS = 160
private const val COVER_PIXELS = 448
