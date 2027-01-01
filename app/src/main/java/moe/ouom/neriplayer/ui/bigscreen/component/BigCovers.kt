package moe.ouom.neriplayer.ui.bigscreen.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import moe.ouom.neriplayer.data.local.media.displayArtist
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.component.song.songTitleText
import moe.ouom.neriplayer.util.format.formatDuration
import moe.ouom.neriplayer.util.media.offlineCachedImageRequest

/** 按实际显示大小解码；没有封面或加载失败时露出下面的图标 */
@Composable
internal fun BigCover(
    url: String?,
    size: Dp,
    modifier: Modifier = Modifier,
    shape: Shape = BigMetrics.coverShape,
    icon: ImageVector = Icons.Rounded.MusicNote
) {
    val context = LocalContext.current
    val sizePx = with(LocalDensity.current) { size.roundToPx() }
    Box(
        modifier = modifier.clip(shape).background(MaterialTheme.colorScheme.surfaceContainerHighest),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            icon, contentDescription = null, modifier = Modifier.fillMaxSize(0.36f),
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
        )
        if (!url.isNullOrBlank()) {
            AsyncImage(
                model = remember(context, url, sizePx) { offlineCachedImageRequest(context, url, sizePx) },
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

private const val CardTitleLines = 2

/** 首页和媒体库里的封面卡片 */
@Composable
internal fun BigCoverCard(
    title: String,
    coverUrl: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    focusKey: String? = null,
    onLongClick: (() -> Unit)? = null,
    icon: ImageVector = Icons.Rounded.MusicNote,
    width: Dp = BigMetrics.cardWidth,
    songSubtitle: String? = null
) = BigSurface(
    onClick = onClick,
    onLongClick = onLongClick,
    shape = BigMetrics.cardShape,
    modifier = modifier.width(width),
    focusKey = focusKey,
    colors = BigSurfaceDefaults.card(),
    focusedScale = 1.08f,
    contentAlignment = Alignment.TopStart
) { focused ->
    val ambience = LocalBigAmbience.current
    val textHeight = with(LocalDensity.current) { (BigText.body.lineHeight.toPx() * CardTitleLines + BigText.label.lineHeight.toPx()).toDp() }
    LaunchedEffect(focused, coverUrl, ambience) { if (focused) ambience?.show(coverUrl) }
    Column(Modifier.padding(6.dp)) {
        BigCover(coverUrl, width, Modifier.fillMaxWidth().aspectRatio(1f), icon = icon)
        // 名字有长有短，都占一样的高度，同一排的卡片才整齐
        Column(Modifier.padding(start = 3.dp, end = 3.dp, top = 6.dp, bottom = 3.dp).heightIn(min = textHeight)) {
            Text(
                songTitleText(title, songSubtitle, LocalContentColor.current),
                style = BigText.body, color = LocalContentColor.current,
                maxLines = CardTitleLines, overflow = TextOverflow.Ellipsis
            )
            if (!subtitle.isNullOrBlank()) BigLine(subtitle, BigText.label, scrolling = focused, alpha = 0.62f)
        }
    }
}

/** 歌曲列表的一行；[index] 从 1 开始，为空时不留序号的位置 */
@Composable
internal fun BigSongRow(
    song: SongItem,
    coverUrl: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    index: Int? = null,
    playing: Boolean = false,
    focusKey: String? = null,
    onLongClick: (() -> Unit)? = null
) = BigSurface(
    onClick = onClick,
    onLongClick = onLongClick,
    shape = BigMetrics.rowShape,
    modifier = modifier.fillMaxWidth(),
    focusKey = focusKey,
    colors = if (playing) BigSurfaceDefaults.selected() else BigSurfaceDefaults.quiet(),
    focusedScale = 1.02f,
    contentAlignment = Alignment.CenterStart
) { focused ->
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 62.dp).padding(start = 10.dp, end = 16.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (index != null) BigSongIndex(index, playing, focused)
        BigCover(coverUrl, 48.dp, Modifier.size(48.dp))
        Column(Modifier.weight(1f)) {
            BigLine(song.displayName(), BigText.title, scrolling = focused, songSubtitle = song.subtitle)
            BigLine(song.displayArtist(), BigText.label, scrolling = focused, alpha = 0.7f)
        }
        if (song.durationMs > 0L) BigLine(formatDuration(song.durationMs), BigText.label, alpha = 0.7f)
    }
}

@Composable
private fun BigSongIndex(index: Int, playing: Boolean, focused: Boolean) =
    Box(Modifier.width(32.dp), contentAlignment = Alignment.Center) {
        if (playing) {
            Icon(
                Icons.Rounded.GraphicEq, contentDescription = null, modifier = Modifier.size(20.dp),
                tint = if (focused) LocalContentColor.current else MaterialTheme.colorScheme.primary
            )
        } else {
            BigLine(index.toString(), BigText.label, alpha = 0.6f, textAlign = TextAlign.Center)
        }
    }
