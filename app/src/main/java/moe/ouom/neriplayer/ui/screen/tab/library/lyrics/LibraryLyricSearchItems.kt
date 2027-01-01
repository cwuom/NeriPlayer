package moe.ouom.neriplayer.ui.screen.tab.library.lyrics

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lyrics
import androidx.compose.material.icons.outlined.TravelExplore
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.lyrics.LyricHit
import moe.ouom.neriplayer.data.local.media.displayArtist
import moe.ouom.neriplayer.ui.component.song.songTitleText
import moe.ouom.neriplayer.lyrics.search.LyricExcerpt
import moe.ouom.neriplayer.ui.component.control.CircularProgressIndicator
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryCoverPlaceholder
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryPlaylistCoverImage
import moe.ouom.neriplayer.ui.theme.neriRoundedShape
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
    item(key = "local_lyric_status") { LyricSearchStatus(view, search::askOnline) }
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
                LyricHitReason(hit)
            }
        },
        leadingContent = {
            if (cover.isNullOrEmpty()) LibraryCoverPlaceholder(icon = Icons.Rounded.MusicNote)
            else LibraryPlaylistCoverImage(cover, offlineMode)
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.lyricRow().clickable(onClick = onClick)
    )
}

/** 为什么搜到这首歌：对上的那句歌词；没对上的要说明白，免得以为歌词里真有这一句 */
@Composable
private fun LyricHitReason(hit: LyricHit) {
    val excerpt = hit.excerpt
    if (excerpt == null || !hit.sameSong) {
        val reason = if (hit.sameSong) AppR.string.library_lyric_unchecked else AppR.string.library_lyric_same_title
        Text(stringResource(reason), color = MaterialTheme.colorScheme.tertiary)
        return
    }
    val accent = MaterialTheme.colorScheme.primary
    Text(remember(excerpt, accent) { excerpt.marked(accent) }, maxLines = 2, overflow = TextOverflow.Ellipsis)
}

internal fun LyricExcerpt.marked(accent: Color): AnnotatedString = buildAnnotatedString {
    append(text.substring(0, start))
    withStyle(SpanStyle(color = accent, fontWeight = FontWeight.SemiBold)) { append(text.substring(start, end)) }
    append(text.substring(end))
}

@Composable
private fun LyricSearchStatus(view: LyricSearchView, onAskOnline: () -> Unit) {
    when (view.step) {
        LyricSearchStep.IDLE -> Unit
        LyricSearchStep.READING -> LyricStatusRow(AppR.string.library_lyric_reading, icon = null)
        LyricSearchStep.OFFERING -> LyricStatusRow(AppR.string.library_lyric_ask_online, Icons.Outlined.TravelExplore, onAskOnline)
        LyricSearchStep.ASKING -> LyricStatusRow(AppR.string.library_lyric_asking, icon = null)
        LyricSearchStep.FAILED -> LyricStatusRow(AppR.string.library_lyric_failed, Icons.Outlined.TravelExplore, onAskOnline)
        LyricSearchStep.DONE -> LyricAnswerRow(view)
    }
}

/** 联网问过才有话可说：是别的歌，或者没有更多了 */
@Composable
private fun LyricAnswerRow(view: LyricSearchView) {
    val song = view.elsewhere
    if (song != null) {
        LyricStatusRow(stringResource(AppR.string.library_lyric_elsewhere, song.title, song.artist), Icons.Outlined.Lyrics)
    } else if (view.nothingMore) {
        LyricStatusRow(AppR.string.library_lyric_no_more, Icons.Outlined.Lyrics)
    }
}

@Composable
private fun LyricStatusRow(@StringRes text: Int, icon: ImageVector?, onClick: (() -> Unit)? = null) =
    LyricStatusRow(stringResource(text), icon, onClick)

/** 没有图标时转圈，表示还在找 */
@Composable
private fun LyricStatusRow(text: String, icon: ImageVector?, onClick: (() -> Unit)? = null) {
    val color = if (onClick == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary
    ListItem(
        headlineContent = { Text(text, style = MaterialTheme.typography.bodyMedium, color = color) },
        leadingContent = {
            if (icon == null) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
            else Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(22.dp))
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.lyricRow().then(if (onClick == null) Modifier else Modifier.clickable(onClick = onClick))
    )
}

@Composable
private fun Modifier.lyricRow(): Modifier = padding(horizontal = 8.dp).clip(neriRoundedShape(12.dp))
