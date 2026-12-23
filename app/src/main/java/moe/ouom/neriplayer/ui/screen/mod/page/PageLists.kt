package moe.ouom.neriplayer.ui.screen.mod.page

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.luminance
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
import moe.ouom.neriplayer.mod.page.ListBlock
import moe.ouom.neriplayer.mod.page.ModPagedBlock
import moe.ouom.neriplayer.mod.page.PageCover
import moe.ouom.neriplayer.mod.page.PageCoverShape
import moe.ouom.neriplayer.mod.page.PageRow
import moe.ouom.neriplayer.mod.page.SongsBlock
import moe.ouom.neriplayer.ui.component.control.CircularProgressIndicator
import moe.ouom.neriplayer.ui.playback.visual.mod.usableIconArt
import moe.ouom.neriplayer.ui.screen.mod.ModAvatar
import moe.ouom.neriplayer.ui.screen.mod.ModAvatarFace
import moe.ouom.neriplayer.ui.screen.mod.ModChevron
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
import moe.ouom.neriplayer.ui.theme.NeriDesign

/** 一页里的每一块。长列表的每一行都是单独的一项，滚动时只画看得见的 */
internal fun LazyListScope.pageBlocks(slots: List<PageSlot>, scene: PageScene) = slots.forEach { slot ->
    when (val block = slot.block) {
        is ListBlock -> pageRows(slot, block, scene)
        is SongsBlock -> pageSongs(slot, block, scene)
        is CoversBlock -> if (block.grid) coverGrid(slot, block, scene) else coverRow(slot, block, scene)
        else -> item(key = blockKey(block.key), contentType = block.type) {
            Box(Modifier.animateItem().fillMaxWidth().padding(top = slot.gap)) { PageBlock(slot, scene) }
        }
    }
    (slot.block as? ModPagedBlock)?.let { if (it !is CoversBlock || it.grid) pageFooter(it, scene) }
}

/** 脚本给的编号可以是任何文字，带上长度就不会和别的一项撞在一起 */
private fun blockKey(key: String): String = "b:$key"
private fun itemKey(block: String, item: String): String = "i:${block.length}:$block:$item"
private fun footerKey(block: String): String = "f:$block"

private fun LazyListScope.pageRows(slot: PageSlot, block: ListBlock, scene: PageScene) = itemsIndexed(
    block.items, key = { _, row -> itemKey(block.key, row.key) }, contentType = { _, _ -> "row" }
) { index, row ->
    val first = index == 0
    Box(Modifier.animateItem().padding(top = if (first) slot.gap else 0.dp)) {
        PagePanel(first && !slot.joinsPrevious, index == block.items.lastIndex && !slot.joinsNext && block.paging == null) {
            PageRowItem(row, scene)
        }
    }
}

@Composable
private fun PageRowItem(row: PageRow, scene: PageScene) {
    val action = row.action?.takeIf { row.enabled }
    ModRow(
        row.title, Modifier.dimmedUnless(row.enabled), row.detail, descriptionLines = 4, warning = row.danger,
        leading = {
            if (row.cover != null) PageThumbnail(row, scene) else PageIconTile(row.icon, row.danger)
        },
        onClick = action?.let { { scene.page.act(it) } }
    ) {
        if (row.value.isNotEmpty()) Text(
            row.value, Modifier.widthIn(max = 140.dp), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis
        )
        if (rememberSlow(scene.isBusy(action))) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        else if (action != null && !row.danger) ModChevron()
    }
}

@Composable
private fun PageThumbnail(row: PageRow, scene: PageScene) = PagePicture(
    row.cover, THUMBNAIL_PIXELS, scene.offlineMode, NeriDesign.tokens.coverSmallShape, Modifier.size(48.dp)
) { ModAvatar(row.key, row.title, 48.dp) }

private fun LazyListScope.pageSongs(slot: PageSlot, block: SongsBlock, scene: PageScene) {
    if (scene.songs == null) return
    itemsIndexed(
        block.items, key = { index, song -> itemKey(block.key, "$index:${song.stableKey()}") }, contentType = { _, _ -> "song" }
    ) { index, _ -> Box(Modifier.padding(top = if (index == 0) slot.gap else 0.dp)) { PageSongRow(block, index, scene.songs, scene) } }
}

@Composable
private fun PageSongRow(block: SongsBlock, index: Int, rows: ModSongRows, scene: PageScene) {
    val song = block.items[index]
    val actions = rows.actions(song, block.items, index)
    SongRow(
        ExploreSongRowState(
            index + 1, song, rows.isFavorite(song), rows.favoriteEnabled, scene.offlineMode, reserveCoverSlot = true, numbered = block.numbered
        ),
        block.action?.let { action -> actions.withClick { scene.page.act(action, ModSongs.describe(song)) } } ?: actions
    )
}

private fun ExploreSongRowActions.withClick(click: () -> Unit) =
    ExploreSongRowActions(click, onPlayNow, onPlayNext, onAddToQueueEnd, onDownload, onToggleFavorite, onCopyInfo)

private fun LazyListScope.coverRow(slot: PageSlot, block: CoversBlock, scene: PageScene) = item(key = blockKey(block.key), contentType = "covers") {
    val width = if (block.shape == PageCoverShape.Wide) 236.dp else if (block.shape == PageCoverShape.Round) 112.dp else 148.dp
    LazyRow(
        Modifier.animateItem().padding(top = slot.gap), contentPadding = PaddingValues(horizontal = PageInset),
        horizontalArrangement = Arrangement.spacedBy(CoverGap)
    ) {
        itemsIndexed(block.items, key = { _, cover -> cover.key }, contentType = { _, _ -> "cover" }) { _, cover ->
            PageCoverCard(cover, block, scene, Modifier.width(width))
        }
        val paging = block.paging
        if (paging != null) item(contentType = "more") {
            Box(Modifier.width(width).aspectRatio(coverRatio(block.shape)), Alignment.Center) { PageMore(block, scene) }
        }
    }
}

private fun LazyListScope.coverGrid(slot: PageSlot, block: CoversBlock, scene: PageScene) {
    val columns = coverColumns(scene.width, block)
    val lines = (block.items.size + columns - 1) / columns
    items(lines, key = { itemKey(block.key, block.items[it * columns].key) }, contentType = { "cover line $columns" }) { line ->
        Row(
            Modifier.animateItem().padding(top = if (line == 0) slot.gap else 12.dp).padding(horizontal = PageInset),
            horizontalArrangement = Arrangement.spacedBy(CoverGap)
        ) {
            for (column in 0 until columns) {
                val cover = block.items.getOrNull(line * columns + column)
                if (cover == null) Spacer(Modifier.weight(1f)) else PageCoverCard(cover, block, scene, Modifier.weight(1f))
            }
        }
    }
}

private fun coverRatio(shape: PageCoverShape): Float = if (shape == PageCoverShape.Wide) 16f / 9f else 1f

@Composable
private fun PageCoverCard(cover: PageCover, block: CoversBlock, scene: PageScene, modifier: Modifier) {
    val round = block.shape == PageCoverShape.Round
    val action = cover.action
    Column(
        modifier.clip(RoundedCornerShape(16.dp)).then(if (action == null) Modifier else Modifier.clickable { scene.page.act(action) }),
        horizontalAlignment = if (round) Alignment.CenterHorizontally else Alignment.Start
    ) {
        PagePicture(
            cover.cover, COVER_PIXELS, scene.offlineMode, if (round) CircleShape else NeriDesign.tokens.coverLargeShape,
            Modifier.fillMaxWidth().aspectRatio(coverRatio(block.shape))
        ) { PageCoverFace(cover) }
        Column(Modifier.padding(start = 4.dp, end = 4.dp, top = 8.dp, bottom = 6.dp)) {
            val align = if (round) TextAlign.Center else TextAlign.Start
            Text(
                cover.title, Modifier.fillMaxWidth(), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = align
            )
            val detail = cover.detail.ifEmpty { cover.count?.let { pluralStringResource(AppR.plurals.explore_song_count, it, it) }.orEmpty() }
            if (detail.isNotEmpty()) Text(
                detail, Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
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
private fun LazyListScope.pageFooter(block: ModPagedBlock, scene: PageScene) {
    if (block.paging == null) return
    item(key = footerKey(block.key), contentType = "more") {
        if (block is ListBlock) PagePanel(first = false, last = true) { PageMore(block, scene) } else PageMore(block, scene)
    }
}

@Composable
private fun PageMore(block: ModPagedBlock, scene: PageScene) {
    val paging = block.paging ?: return
    if (paging.failed) return SearchLoadMoreErrorRow(stringResource(CoreCommonR.string.mod_page_more_failed)) { scene.page.more(block.key) }
    LaunchedEffect(paging) { scene.page.more(block.key) }
    SearchLoadingMoreRow()
}

private val FaceSize: Dp = 88.dp
private const val THUMBNAIL_PIXELS = 160
private const val COVER_PIXELS = 448
