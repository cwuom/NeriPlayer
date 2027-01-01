package moe.ouom.neriplayer.ui.screen.tab.library.lyrics

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.QueueMusic
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.lyrics.LyricHit
import moe.ouom.neriplayer.data.local.lyrics.LyricPlace
import moe.ouom.neriplayer.data.local.media.displayArtist
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenu
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenuItem
import moe.ouom.neriplayer.ui.component.song.songTitleText
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.screen.playlist.lyrics.LocalLyricLocator
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryCoverPlaceholder
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryPlaylistCoverImage
import moe.ouom.neriplayer.ui.util.rememberSongDisplayCoverUrl

/** 歌单下面的歌词结果：对上的歌，最后一行说明进度或者可以联网 */
internal fun LazyListScope.lyricSearchItems(search: LibraryLyricSearch) {
    val view = search.view
    if (view.step == LyricSearchStep.IDLE || view.foundNothing) return
    if (view.hits.isNotEmpty()) {
        item(key = "local_lyric_header") { LyricSectionHeader() }
        itemsIndexed(view.hits, key = { _, hit -> "local_lyric_${hit.song.stableKey()}" }) { index, hit ->
            val play = LocalPlayLyricHits.current
            LyricHitRow(hit, !search.online) { play?.invoke(view.hits.map { it.song }, index) }
        }
    }
    item(key = "local_lyric_status") { LyricSearchStatus(view, libraryLyricLook(), search::askOnline) }
}

@Composable
private fun LyricSectionHeader() {
    Text(
        text = stringResource(AppR.string.library_lyric_section),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 4.dp).semantics { heading() }
    )
}

@Composable
private fun LyricHitRow(hit: LyricHit, offlineMode: Boolean, onClick: () -> Unit) {
    val song = hit.song
    val cover = rememberSongDisplayCoverUrl(song)
    ListItem(
        headlineContent = { Text(songTitleText(song), maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = {
            Column {
                Text(
                    listOfNotNull(song.displayArtist(), hit.playlist).filter { it.isNotBlank() }.joinToString(" · "),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                LyricHitReason(hit, libraryLyricLook())
            }
        },
        leadingContent = {
            if (cover.isNullOrEmpty()) LibraryCoverPlaceholder(icon = Icons.Rounded.MusicNote)
            else LibraryPlaylistCoverImage(cover, offlineMode)
        },
        trailingContent = { LyricPlaceButton(hit) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.lyricRow().clickable(onClick = onClick)
    )
}

/** 打开歌所在的歌单并定位到这首歌。在几个歌单里都有时先选一个，都打不开就不显示 */
@Composable
private fun LyricPlaceButton(hit: LyricHit) {
    val opener = LocalLyricPlaceOpener.current ?: return
    val locator = LocalLyricLocator.current
    val pages = remember(hit, opener) { hit.places.mapNotNull { place -> opener(place)?.let { place to it } } }
    if (pages.isEmpty()) return
    var choosing by remember { mutableStateOf(false) }
    fun show(page: Pair<LyricPlace, () -> Unit>) {
        locator.locate(page.first, hit)
        page.second()
    }
    Box {
        HapticIconButton(onClick = { pages.singleOrNull()?.let(::show) ?: run { choosing = true } }) {
            Icon(
                Icons.AutoMirrored.Outlined.QueueMusic,
                contentDescription = stringResource(AppR.string.library_lyric_show_in_playlist),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        DropdownMenu(expanded = choosing, onDismissRequest = { choosing = false }) {
            pages.forEach { page ->
                DropdownMenuItem(
                    text = { Text(page.first.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    onClick = { choosing = false; show(page) }
                )
            }
        }
    }
}

@Composable
private fun libraryLyricLook() = LyricSearchLook(
    accent = MaterialTheme.colorScheme.primary,
    plain = MaterialTheme.colorScheme.onSurfaceVariant,
    notice = MaterialTheme.colorScheme.tertiary,
    elsewhere = AppR.string.library_lyric_elsewhere,
    noMore = AppR.string.library_lyric_no_more
)
