package moe.ouom.neriplayer.ui.screen.mod.source

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.mod.audio.ModAlbum
import moe.ouom.neriplayer.mod.audio.ModArtist
import moe.ouom.neriplayer.mod.audio.ModItems
import moe.ouom.neriplayer.mod.audio.ModPlaylist
import moe.ouom.neriplayer.mod.manifest.ModSubject
import moe.ouom.neriplayer.ui.component.song.SongTitle
import moe.ouom.neriplayer.ui.screen.mod.ModAvatar
import moe.ouom.neriplayer.ui.screen.mod.place.modClickable
import moe.ouom.neriplayer.ui.screen.mod.place.modSubject
import moe.ouom.neriplayer.ui.screen.tab.explore.modPlaylistSubtitle
import moe.ouom.neriplayer.util.media.fastScrollableImageRequest

private val CoverSize = 148.dp
private val ArtistCoverSize = 112.dp
private const val COVER_PIXELS = 448

/** 推荐分区用横向封面，竖着排的话一屏只看得到一个分区。歌手是圆的，和别处一样 */
@Composable
internal fun ModCoverRow(items: ModItems, offlineMode: Boolean, opener: ModOpener, inset: Dp = 16.dp) = LazyRow(
    contentPadding = PaddingValues(horizontal = inset),
    horizontalArrangement = Arrangement.spacedBy(14.dp)
) {
    // 模组可能给出重复的编号，键里带上位置才不会让整个列表崩溃
    itemsIndexed(items.playlists, { index, playlist -> "playlist:$index:${playlist.id}" }, { _, _ -> "cover" }) { _, playlist ->
        ModPlaylistCard(playlist, offlineMode) { opener.playlist(playlist) }
    }
    itemsIndexed(items.albums, { index, album -> "album:$index:${album.id}" }, { _, _ -> "cover" }) { _, album ->
        ModAlbumCard(album, offlineMode) { opener.album(album) }
    }
    itemsIndexed(items.artists, { index, artist -> "artist:$index:${artist.id}" }, { _, _ -> "artist" }) { _, artist ->
        ModArtistCard(artist, offlineMode) { opener.artist(artist) }
    }
}

@Composable
private fun ModPlaylistCard(playlist: ModPlaylist, offlineMode: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    ModCoverCard(CoverSize, { playlist.modSubject() }, onClick) {
        ModCover(playlist.id, playlist.title, playlist.coverUrl, offlineMode, CoverSize, Modifier.clip(shape))
        val count = playlist.songCount?.let { pluralStringResource(AppR.plurals.explore_song_count, it, it) }
        ModCoverText(playlist.title, count ?: playlist.creator.ifBlank { playlist.description })
    }
}

@Composable
private fun ModAlbumCard(album: ModAlbum, offlineMode: Boolean, onClick: () -> Unit) = ModCoverCard(
    CoverSize, { album.modSubject() }, onClick
) {
    ModCover(album.id, album.title, album.coverUrl, offlineMode, CoverSize, Modifier.clip(RoundedCornerShape(16.dp)))
    Column(Modifier.padding(start = 4.dp, end = 4.dp, top = 8.dp, bottom = 6.dp)) {
        SongTitle(album.title, album.badges, MaterialTheme.typography.titleSmall)
        ModCoverDetail(modPlaylistSubtitle(album.artist.ifBlank { null }, album.date))
    }
}

@Composable
private fun ModArtistCard(artist: ModArtist, offlineMode: Boolean, onClick: () -> Unit) = ModCoverCard(
    ArtistCoverSize, { artist.modSubject() }, onClick
) {
    ModCover(artist.id, artist.name, artist.coverUrl, offlineMode, ArtistCoverSize, Modifier.clip(CircleShape))
    ModCoverText(artist.name, artist.detail, TextAlign.Center)
}

@Composable
private fun ModCoverCard(width: Dp, subject: () -> ModSubject?, onClick: () -> Unit, content: @Composable () -> Unit) = Column(
    Modifier.width(width).clip(RoundedCornerShape(16.dp)).modClickable(subject, onClick = onClick),
    horizontalAlignment = Alignment.CenterHorizontally
) { content() }

@Composable
private fun ModCoverText(title: String, detail: String, align: TextAlign = TextAlign.Start) = Column(
    Modifier.padding(start = 4.dp, end = 4.dp, top = 8.dp, bottom = 6.dp)
) {
    Text(
        title, Modifier.fillMaxWidth(), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = align
    )
    ModCoverDetail(detail, align)
}

@Composable
private fun ModCoverDetail(text: String, align: TextAlign = TextAlign.Start) = Text(
    text, Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = align
)

/** 文字底图垫在封面下面，没有封面、还在加载或加载失败时都不会是一个空白方块 */
@Composable
internal fun ModCover(id: String, title: String, coverUrl: String?, offlineMode: Boolean, size: Dp, modifier: Modifier) = Box(
    modifier.size(size).background(MaterialTheme.colorScheme.surfaceContainerHigh)
) {
    ModAvatar(id, title, size)
    val url = coverUrl?.ifBlank { null } ?: return@Box
    val context = LocalContext.current
    val request = remember(context, url, offlineMode) {
        fastScrollableImageRequest(context, data = url, sizePx = COVER_PIXELS, offlineMode = offlineMode)
    }
    AsyncImage(request, contentDescription = null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
}
