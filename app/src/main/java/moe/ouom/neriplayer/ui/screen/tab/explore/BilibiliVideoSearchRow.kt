package moe.ouom.neriplayer.ui.screen.tab.explore

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.SmartDisplay
import androidx.compose.material.icons.outlined.Subtitles
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.local.media.displayArtist
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.platform.bilibili.api.image.buildBiliThumbnailUrl
import moe.ouom.neriplayer.platform.bilibili.api.search.plainBiliSearchText
import moe.ouom.neriplayer.ui.haptic.HapticFeedbackEffect
import moe.ouom.neriplayer.ui.haptic.hapticClick
import moe.ouom.neriplayer.ui.theme.neriRoundedShape
import moe.ouom.neriplayer.ui.util.rememberSongDisplayCoverUrl
import moe.ouom.neriplayer.ui.viewmodel.tab.BiliSearchVideoMeta
import moe.ouom.neriplayer.util.format.formatDurationSec
import moe.ouom.neriplayer.util.format.formatPlayCount
import moe.ouom.neriplayer.util.media.fastScrollableImageRequest

private val COVER_WIDTH = 144.dp
private val COVER_HEIGHT = 81.dp

/** 3 倍屏上封面有 432 像素宽，再小就要放大，看着发糊 */
private const val COVER_WIDTH_PX = 480
private const val COVER_HEIGHT_PX = 270
private val MATCHED_WORDS = Regex("""(?is)<em\b[^>]*>(.*?)</em>""")

/** 带着视频信息的是哔哩哔哩的结果，用视频卡片，其余来源用普通的歌曲行 */
@Composable
internal fun ExploreSearchSongRow(biliMeta: BiliSearchVideoMeta?, state: ExploreSongRowState, actions: ExploreSongRowActions) {
    if (biliMeta == null) SongRow(state, actions) else BilibiliVideoSearchRow(state, biliMeta, actions)
}

/** 命中搜索词的部分换成 [highlight] 的颜色。[name] 被模组改过时就和原标题对不上，照改过的写 */
internal fun biliSearchTitle(name: String, titleHtml: String, highlight: Color): AnnotatedString {
    val title = buildAnnotatedString {
        var rest = 0
        for (match in MATCHED_WORDS.findAll(titleHtml)) {
            append(plainBiliSearchText(titleHtml.substring(rest, match.range.first)))
            withStyle(SpanStyle(color = highlight)) { append(plainBiliSearchText(match.groupValues[1])) }
            rest = match.range.last + 1
        }
        append(plainBiliSearchText(titleHtml.substring(rest)))
    }
    return if (title.text == name) title else AnnotatedString(name)
}

@Composable
internal fun BilibiliVideoSearchRow(state: ExploreSongRowState, biliMeta: BiliSearchVideoMeta, actions: ExploreSongRowActions) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = hapticClick(LocalContext.current, HapticFeedbackEffect.Click, actions.onClick))
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        BiliVideoCover(state.song, state.offlineMode)
        Column(
            modifier = Modifier.weight(1f).heightIn(min = COVER_HEIGHT),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            BiliVideoTitle(state.song.displayName(), biliMeta.titleHtml)
            Column(Modifier.padding(top = 4.dp), Arrangement.spacedBy(2.dp)) {
                BiliUploaderName(state.song.displayArtist())
                Row(verticalAlignment = Alignment.CenterVertically) {
                    BiliVideoCounts(biliMeta, Modifier.weight(1f))
                    // 按钮照常有 48dp 可点，只是不把这一行撑高
                    SongRowMoreButton(state, actions, Modifier.size(16.dp).wrapContentSize(unbounded = true))
                }
            }
        }
    }
}

@Composable
private fun BiliVideoTitle(name: String, titleHtml: String) {
    val highlight = MaterialTheme.colorScheme.primary
    Text(
        text = remember(name, titleHtml, highlight) { biliSearchTitle(name, titleHtml, highlight) },
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurface,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis
    )
}

@Composable
private fun BiliVideoCover(song: SongItem, offlineMode: Boolean) {
    val coverUrl = exploreVisibleCoverUrl(rememberSongDisplayCoverUrl(song))
    Box(
        modifier = Modifier
            .size(COVER_WIDTH, COVER_HEIGHT)
            .clip(neriRoundedShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
    ) {
        if (coverUrl == null) {
            Icon(
                imageVector = Icons.Outlined.SmartDisplay,
                contentDescription = null,
                modifier = Modifier.align(Alignment.Center).size(28.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
            )
        } else {
            AsyncImage(
                model = fastScrollableImageRequest(
                    context = LocalContext.current,
                    data = remember(coverUrl) { buildBiliThumbnailUrl(coverUrl, COVER_WIDTH_PX, COVER_HEIGHT_PX) },
                    sizePx = COVER_WIDTH_PX,
                    offlineMode = offlineMode
                ),
                contentDescription = song.displayName(),
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }
        if (song.durationMs > 0L) BiliVideoDuration(song.durationMs, Modifier.align(Alignment.BottomEnd))
    }
}

/** 底色固定用黑，封面是什么颜色、界面是深是浅都看得清 */
@Composable
private fun BiliVideoDuration(durationMs: Long, modifier: Modifier) {
    Text(
        text = formatDurationSec((durationMs / 1000L).toInt()),
        modifier = modifier
            .padding(4.dp)
            .background(Color.Black.copy(alpha = 0.65f), neriRoundedShape(4.dp))
            .padding(horizontal = 4.dp),
        color = Color.White,
        maxLines = 1,
        style = MaterialTheme.typography.labelSmall
    )
}

@Composable
private fun BiliUploaderName(uploader: String) {
    if (uploader.isBlank()) return
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = "UP",
            modifier = Modifier
                .border(1.dp, color.copy(alpha = 0.7f), neriRoundedShape(2.dp))
                .padding(horizontal = 3.dp),
            color = color,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 8.sp, lineHeight = 11.sp, fontWeight = FontWeight.Bold)
        )
        Text(
            text = uploader,
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodySmall
        )
    }
}

@Composable
private fun BiliVideoCounts(meta: BiliSearchVideoMeta, modifier: Modifier) {
    Row(modifier, Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        BiliVideoCount(meta.playCount, Icons.Outlined.SmartDisplay, CoreCommonR.string.playlist_meta_play_count)
        BiliVideoCount(meta.danmakuCount, Icons.Outlined.Subtitles, CoreCommonR.string.bili_danmaku_count)
    }
}

/** 图标不会被念出来，读屏时换成 [spoken] 那句完整的话 */
@Composable
private fun BiliVideoCount(count: Long?, icon: ImageVector, @StringRes spoken: Int) {
    if (count == null || count < 0L) return
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    val text = formatPlayCount(LocalContext.current, count)
    val description = stringResource(spoken, text)
    Row(horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(14.dp), tint = color)
        Text(
            text = text,
            modifier = Modifier.semantics { contentDescription = description },
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodySmall
        )
    }
}
