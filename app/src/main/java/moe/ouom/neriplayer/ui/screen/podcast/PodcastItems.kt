package moe.ouom.neriplayer.ui.screen.podcast

import android.content.Context
import android.text.format.DateUtils
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Badge
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastProgram
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastRadio
import moe.ouom.neriplayer.platform.netease.mapping.toSongItem
import moe.ouom.neriplayer.ui.screen.tab.home.HomeFeaturedArtwork
import moe.ouom.neriplayer.ui.screen.tab.home.homeFeaturedLabelBackdropRequest
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.theme.neriRoundedShape
import moe.ouom.neriplayer.util.format.formatDuration
import moe.ouom.neriplayer.util.format.formatPlayCount
import moe.ouom.neriplayer.util.media.fastScrollableImageRequest
import moe.ouom.neriplayer.util.media.offlineCachedImageRequest

/** 方形封面的播客卡片，首页横排、完整列表和发现页的推荐都用它 */
@Composable
internal fun PodcastCard(radio: NeteasePodcastRadio, offlineMode: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val clean = NeriDesign.isClean
    val shape = if (clean) NeriDesign.tokens.cardShape else neriRoundedShape(8.dp)
    val cover = remember(context, radio.coverUrl, offlineMode) {
        fastScrollableImageRequest(context, radio.coverUrl, sizePx = null, offlineMode = offlineMode)
    }
    val subtitle = radio.creatorName.ifBlank { radio.category }
    Column(modifier.clip(shape).clickable(onClick = onClick)) {
        if (clean) {
            val backdrop = remember(context, radio.coverUrl, offlineMode) {
                radio.coverUrl?.let { homeFeaturedLabelBackdropRequest(context, it, offlineMode) }
            }
            HomeFeaturedArtwork(cover, radio.name, subtitle, backdropModel = backdrop, clipToCardShape = false)
        } else {
            AsyncImage(
                model = cover,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxWidth().aspectRatio(1f).clip(shape)
            )
            Column(Modifier.padding(horizontal = 4.dp, vertical = 6.dp)) {
                Text(radio.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                Text(
                    subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/** 一档播客占一行。[unread] 大于 0 时在右边写上有几期没看过 */
@Composable
internal fun PodcastRadioRow(radio: NeteasePodcastRadio, offlineMode: Boolean, onClick: () -> Unit, unread: Int = 0) = PodcastRow(
    title = radio.name,
    subtitle = listOf(radio.creatorName, podcastEpisodeCount(radio.programCount)).filter(String::isNotBlank).joinToString(" · "),
    coverUrl = radio.coverUrl,
    offlineMode = offlineMode,
    onClick = onClick,
    trailing = if (unread <= 0) null else ({
        Badge(containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary) {
            Text(pluralStringResource(CoreCommonR.plurals.podcast_new_episodes, unread, unread), Modifier.padding(horizontal = 4.dp))
        }
    })
)

/** 搜到的一期，点了直接播放 */
@Composable
internal fun PodcastProgramRow(program: NeteasePodcastProgram, offlineMode: Boolean, onClick: () -> Unit) = PodcastRow(
    title = program.name,
    subtitle = listOf(program.radioName, formatDuration(program.durationMs)).filter(String::isNotBlank).joinToString(" · "),
    // 原图可能有好几 MB，用和播放时一样的小图
    coverUrl = remember(program) { program.toSongItem().coverUrl },
    offlineMode = offlineMode,
    onClick = onClick
)

@Composable
private fun PodcastRow(
    title: String,
    subtitle: String,
    coverUrl: String?,
    offlineMode: Boolean,
    onClick: () -> Unit,
    trailing: (@Composable () -> Unit)? = null
) {
    val context = LocalContext.current
    ListItem(
        headlineContent = { Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        supportingContent = {
            Text(subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
        },
        leadingContent = {
            AsyncImage(
                model = remember(context, coverUrl, offlineMode) {
                    offlineCachedImageRequest(context, coverUrl, sizePx = 192, offlineMode = offlineMode)
                },
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(56.dp).clip(neriRoundedShape(8.dp))
            )
        },
        trailingContent = trailing,
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.padding(horizontal = 8.dp).clip(neriRoundedShape(12.dp)).clickable(onClick = onClick)
    )
}

@Composable
internal fun podcastEpisodeCount(count: Int): String =
    if (count <= 0) "" else pluralStringResource(CoreCommonR.plurals.podcast_episode_count, count, count)

/**
 * 发布日期和播放次数，写在每期节目的标题下面，按歌曲编号取
 *
 * 滑到哪一期才写哪一期。日期要按系统的语言排版，几百期一起写的话，每翻一页列表都会卡一下
 */
@Composable
internal fun rememberPodcastCaptions(
    programs: List<NeteasePodcastProgram>,
    write: (Context, String, NeteasePodcastProgram) -> String = ::podcastCaption
): (Long) -> String? {
    val context = LocalContext.current
    val plays = stringResource(CoreCommonR.string.playlist_meta_play_count)
    // 翻页以后前面的几期没有变，写过的留着
    val written = remember(context, plays) { HashMap<NeteasePodcastProgram, String>() }
    return remember(programs, written) {
        val bySong = programs.associateBy { it.songId }
        val captionOf: (Long) -> String? = { songId ->
            bySong[songId]?.let { program -> written.getOrPut(program) { write(context, plays, program) } }?.takeIf(String::isNotEmpty)
        }
        captionOf
    }
}

private fun podcastCaption(context: Context, plays: String, program: NeteasePodcastProgram): String {
    val published = program.publishTimeMs.takeIf { it > 0L }
        ?.let { DateUtils.formatDateTime(context, it, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH) }
    val played = program.listenerCount.takeIf { it > 0L }?.let { plays.format(formatPlayCount(context, it)) }
    return listOfNotNull(published, played).joinToString(" · ")
}
