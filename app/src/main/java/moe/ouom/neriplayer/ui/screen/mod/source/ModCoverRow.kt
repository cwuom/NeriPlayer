package moe.ouom.neriplayer.ui.screen.mod.source

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.mod.audio.ModPlaylist
import moe.ouom.neriplayer.ui.screen.mod.ModAvatar
import moe.ouom.neriplayer.util.media.fastScrollableImageRequest

private val CoverSize = 148.dp
private const val COVER_PIXELS = 448

/** 推荐分区用横向封面，竖着排的话一屏只看得到一个分区 */
@Composable
internal fun ModCoverRow(playlists: List<ModPlaylist>, offlineMode: Boolean, onOpen: (ModPlaylist) -> Unit) = LazyRow(
    contentPadding = PaddingValues(horizontal = 16.dp),
    horizontalArrangement = Arrangement.spacedBy(14.dp)
) {
    itemsIndexed(playlists, key = { index, playlist -> "$index:${playlist.id}" }, contentType = { _, _ -> "cover" }) { _, playlist ->
        ModCoverCard(playlist, offlineMode) { onOpen(playlist) }
    }
}

@Composable
private fun ModCoverCard(playlist: ModPlaylist, offlineMode: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Column(Modifier.width(CoverSize).clip(shape).clickable(onClick = onClick)) {
        ModCover(playlist, offlineMode, Modifier.size(CoverSize).clip(shape))
        Column(Modifier.padding(start = 4.dp, end = 4.dp, top = 8.dp, bottom = 6.dp)) {
            Text(
                playlist.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis
            )
            Text(
                playlist.songCount?.let { pluralStringResource(AppR.plurals.explore_song_count, it, it) } ?: playlist.description,
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/** 文字底图垫在封面下面，没有封面、还在加载或加载失败时都不会是一个空白方块 */
@Composable
private fun ModCover(playlist: ModPlaylist, offlineMode: Boolean, modifier: Modifier) = Box(
    modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh)
) {
    ModAvatar(playlist.id, playlist.title, CoverSize)
    val url = playlist.coverUrl?.ifBlank { null } ?: return@Box
    val context = LocalContext.current
    val request = remember(context, url, offlineMode) {
        fastScrollableImageRequest(context, data = url, sizePx = COVER_PIXELS, offlineMode = offlineMode)
    }
    AsyncImage(request, contentDescription = null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
}
