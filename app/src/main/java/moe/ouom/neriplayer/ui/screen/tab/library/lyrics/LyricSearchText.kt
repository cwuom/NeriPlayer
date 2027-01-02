package moe.ouom.neriplayer.ui.screen.tab.library.lyrics

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lyrics
import androidx.compose.material.icons.outlined.TravelExplore
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.data.local.lyrics.LyricHit
import moe.ouom.neriplayer.lyrics.search.LyricExcerpt
import moe.ouom.neriplayer.ui.component.control.CircularProgressIndicator
import moe.ouom.neriplayer.ui.theme.neriRoundedShape

/** 歌词结果在不同页面上的颜色和说法。歌单页的底色跟着封面走，不能用主题色 */
@Immutable
internal data class LyricSearchLook(
    val accent: Color,
    val plain: Color,
    val notice: Color,
    @param:StringRes val elsewhere: Int,
    @param:StringRes val noMore: Int
)

/** 为什么搜到这首歌：对上的译名或那句歌词；没对上的要说明白，免得以为歌词里真有这一句 */
@Composable
internal fun LyricHitReason(hit: LyricHit, look: LyricSearchLook, style: TextStyle = LocalTextStyle.current) {
    // 只有歌名一样的可能是另一首歌，译名不一定是它的
    val otherName = hit.otherName?.takeIf { hit.sameSong }
    if (otherName != null) {
        val reason = stringResource(AppR.string.library_other_name, otherName)
        Text(reason, color = look.plain, maxLines = 1, overflow = TextOverflow.Ellipsis, style = style)
        return
    }
    val excerpt = hit.excerpt
    if (excerpt == null || !hit.sameSong) {
        val reason = if (hit.sameSong) AppR.string.library_lyric_unchecked else AppR.string.library_lyric_same_title
        Text(stringResource(reason), color = look.notice, style = style)
        return
    }
    Text(
        remember(excerpt, look.accent) { excerpt.marked(look.accent) },
        color = look.plain, maxLines = 2, overflow = TextOverflow.Ellipsis, style = style
    )
}

internal fun LyricExcerpt.marked(accent: Color): AnnotatedString = buildAnnotatedString {
    append(text.substring(0, start))
    withStyle(SpanStyle(color = accent, fontWeight = FontWeight.SemiBold)) { append(text.substring(start, end)) }
    append(text.substring(end))
}

/** 结果后面的一行，说明进度或者可以联网 */
@Composable
internal fun LyricSearchStatus(view: LyricSearchView, look: LyricSearchLook, onAskOnline: () -> Unit) {
    when (view.step) {
        LyricSearchStep.IDLE -> Unit
        LyricSearchStep.READING -> LyricStatusRow(stringResource(AppR.string.library_lyric_reading), icon = null, look)
        LyricSearchStep.OFFERING ->
            LyricStatusRow(stringResource(AppR.string.library_lyric_ask_online), Icons.Outlined.TravelExplore, look, onAskOnline)
        LyricSearchStep.ASKING -> LyricStatusRow(stringResource(AppR.string.library_lyric_asking), icon = null, look)
        LyricSearchStep.FAILED ->
            LyricStatusRow(stringResource(AppR.string.library_lyric_failed), Icons.Outlined.TravelExplore, look, onAskOnline)
        LyricSearchStep.DONE -> LyricAnswerRow(view, look)
    }
}

/** 联网问过才有话可说：是别的歌，或者没有更多了 */
@Composable
private fun LyricAnswerRow(view: LyricSearchView, look: LyricSearchLook) {
    val song = view.elsewhere
    if (song != null) {
        LyricStatusRow(stringResource(look.elsewhere, song.title, song.artist), Icons.Outlined.Lyrics, look)
    } else if (view.nothingMore) {
        LyricStatusRow(stringResource(look.noMore), Icons.Outlined.Lyrics, look)
    }
}

/** 没有图标时转圈，表示还在找 */
@Composable
private fun LyricStatusRow(text: String, icon: ImageVector?, look: LyricSearchLook, onClick: (() -> Unit)? = null) {
    val color = if (onClick == null) look.plain else look.accent
    ListItem(
        headlineContent = { Text(text, style = MaterialTheme.typography.bodyMedium, color = color) },
        leadingContent = {
            if (icon == null) CircularProgressIndicator(Modifier.size(22.dp), color = look.accent, strokeWidth = 2.dp)
            else Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(22.dp))
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.lyricRow().then(if (onClick == null) Modifier else Modifier.clickable(onClick = onClick))
    )
}

@Composable
internal fun Modifier.lyricRow(): Modifier = padding(horizontal = 8.dp).clip(neriRoundedShape(12.dp))
