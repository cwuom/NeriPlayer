package moe.ouom.neriplayer.ui.screen.tab.explore

import moe.ouom.neriplayer.ui.theme.neriRoundedShape
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.automirrored.outlined.PlaylistAdd
import androidx.compose.material.icons.automirrored.outlined.PlaylistPlay
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.SmartDisplay
import androidx.compose.material.icons.outlined.Subtitles
import androidx.compose.material3.HorizontalDivider
import moe.ouom.neriplayer.ui.component.control.CircularProgressIndicator
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenu
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.local.media.displayAlbum
import moe.ouom.neriplayer.data.local.media.displayArtist
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.platform.bilibili.api.image.buildBiliThumbnailUrl
import moe.ouom.neriplayer.ui.viewmodel.tab.BiliSearchVideoMeta
import moe.ouom.neriplayer.data.model.SongSourceTags
import moe.ouom.neriplayer.data.model.extension.ModBadge
import moe.ouom.neriplayer.ui.viewmodel.tab.ExploreSearchResult
import moe.ouom.neriplayer.mod.audio.ModAlbum
import moe.ouom.neriplayer.mod.audio.ModArtist
import moe.ouom.neriplayer.mod.audio.ModPlaylist
import moe.ouom.neriplayer.ui.viewmodel.tab.BiliPlaylist
import moe.ouom.neriplayer.ui.viewmodel.tab.NeteaseSearchArtistResult
import moe.ouom.neriplayer.ui.viewmodel.tab.PlaylistSummary
import moe.ouom.neriplayer.ui.viewmodel.tab.YouTubeMusicPlaylist
import moe.ouom.neriplayer.ui.util.rememberSongDisplayCoverUrl
import moe.ouom.neriplayer.ui.util.ClipboardCopyResult
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.haptic.HapticTextButton
import moe.ouom.neriplayer.util.media.fastScrollableImageRequest
import moe.ouom.neriplayer.util.format.formatDuration
import moe.ouom.neriplayer.util.format.formatDurationSec
import moe.ouom.neriplayer.util.format.formatPlayCount
import moe.ouom.neriplayer.ui.haptic.performHapticFeedback
import moe.ouom.neriplayer.ui.screen.mod.ModMenuItems
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.mod.manifest.ModSubject
import moe.ouom.neriplayer.ui.screen.mod.place.modClickable
import moe.ouom.neriplayer.ui.screen.mod.place.modSubject
import moe.ouom.neriplayer.ui.component.song.SongTitle
import moe.ouom.neriplayer.ui.component.song.dimmedWhenDisabled
import moe.ouom.neriplayer.ui.component.song.disabledReason

@Composable
internal fun NeteasePlaylistSearchRow(
    playlist: PlaylistSummary,
    offlineMode: Boolean,
    onClick: () -> Unit
) {
    val context = LocalContext.current
    LinkedCollectionRow(
        title = playlist.name,
        subtitle = stringResource(
            CoreCommonR.string.playlist_play_count_format,
            formatPlayCount(context, playlist.playCount),
            playlist.trackCount
        ),
        coverUrl = playlist.picUrl,
        offlineMode = offlineMode,
        fallbackIcon = {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.QueueMusic,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(26.dp)
            )
        },
        subject = { playlist.modSubject() },
        onClick = onClick
    )
}

@Composable
internal fun BiliPlaylistSearchRow(
    playlist: BiliPlaylist,
    offlineMode: Boolean,
    onClick: () -> Unit
) {
    LinkedCollectionRow(
        title = playlist.title,
        subtitle = biliCollectionSubtitle(
            playlist.subtitle,
            pluralStringResource(AppR.plurals.bili_content_count, playlist.count, playlist.count)
        ),
        coverUrl = playlist.coverUrl,
        offlineMode = offlineMode,
        fallbackIcon = {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.QueueMusic,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(26.dp)
            )
        },
        subject = { playlist.modSubject() },
        onClick = onClick
    )
}

@Composable
internal fun YouTubePlaylistSearchRow(
    playlist: YouTubeMusicPlaylist,
    offlineMode: Boolean,
    onClick: () -> Unit
) {
    LinkedCollectionRow(
        title = playlist.title,
        subtitle = youtubeCollectionSubtitle(
            playlist.subtitle,
            playlist.trackCount,
            pluralStringResource(
                AppR.plurals.count_songs_format,
                playlist.trackCount,
                playlist.trackCount
            )
        ),
        coverUrl = playlist.coverUrl,
        offlineMode = offlineMode,
        fallbackIcon = {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.QueueMusic,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(26.dp)
            )
        },
        subject = { playlist.modSubject() },
        onClick = onClick
    )
}

internal fun biliCollectionSubtitle(subtitle: String, countLabel: String): String =
    listOfNotNull(subtitle.takeIf { it.isNotBlank() }, countLabel).joinToString(" · ")

internal fun modPlaylistSubtitle(countLabel: String?, description: String): String =
    listOfNotNull(countLabel, description.ifBlank { null }).joinToString(" · ")

internal fun youtubeCollectionSubtitle(
    subtitle: String,
    trackCount: Int,
    countLabel: String
): String = listOfNotNull(
    subtitle.takeIf { it.isNotBlank() },
    countLabel.takeIf { trackCount > 0 }
).joinToString(" · ")

private val NeteaseSearchArtistResult.subject: () -> ModSubject? get() = { artist.modSubject(picUrl) }

@Composable
internal fun NeteaseArtistSearchRow(result: NeteaseSearchArtistResult, offlineMode: Boolean, onClick: () -> Unit) = CreatorSearchRow(
    title = result.artist.name,
    subtitle = listOf(
        pluralStringResource(AppR.plurals.artist_song_count, result.musicSize, result.musicSize),
        pluralStringResource(AppR.plurals.artist_album_count, result.albumSize, result.albumSize)
    ).joinToString(" · "),
    coverUrl = result.picUrl, offlineMode = offlineMode, subject = result.subject, onClick = onClick
)

/** 不知道是哪位歌手时用的，长按没有模组的菜单 */
@Composable
internal fun CreatorSearchRow(title: String, subtitle: String, coverUrl: String?, offlineMode: Boolean, onClick: () -> Unit) =
    CreatorSearchRow(title, subtitle, coverUrl, offlineMode, { null }, onClick)

@Composable
internal fun CreatorSearchRow(
    title: String,
    subtitle: String,
    coverUrl: String?,
    offlineMode: Boolean,
    subject: () -> ModSubject?,
    onClick: () -> Unit
) {
    LinkedCollectionRow(
        title = title,
        subtitle = subtitle,
        coverUrl = coverUrl,
        offlineMode = offlineMode,
        fallbackIcon = {
            Icon(
                imageVector = Icons.Filled.AccountCircle,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(34.dp)
            )
        },
        subject = subject,
        onClick = onClick
    )
}

@Composable
internal fun ModPlaylistRow(playlist: ModPlaylist, offlineMode: Boolean, onClick: () -> Unit) {
    val count = songCountText(playlist.songCount)
    LinkedCollectionRow(
        title = playlist.title,
        subtitle = modPlaylistSubtitle(count, playlist.description),
        coverUrl = playlist.coverUrl,
        offlineMode = offlineMode,
        fallbackIcon = {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.QueueMusic,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(26.dp)
            )
        },
        subject = { playlist.modSubject() },
        onClick = onClick
    )
}

@Composable
internal fun ModArtistRow(artist: ModArtist, offlineMode: Boolean, onClick: () -> Unit) =
    CreatorSearchRow(artist.name, artist.detail, artist.coverUrl, offlineMode, { artist.modSubject() }, onClick)

@Composable
private fun songCountText(count: Int?): String? = count?.let { pluralStringResource(AppR.plurals.explore_song_count, it, it) }

internal fun modAlbumSubtitle(album: ModAlbum, count: String?): String =
    listOfNotNull(album.artist.ifBlank { null }, album.date.ifBlank { null }, count).joinToString(" · ")

@Composable
internal fun ModAlbumRow(album: ModAlbum, offlineMode: Boolean, onClick: () -> Unit) {
    val count = songCountText(album.songCount)
    LinkedCollectionRow(
        title = album.title,
        subtitle = modAlbumSubtitle(album, count),
        coverUrl = album.coverUrl,
        offlineMode = offlineMode,
        fallbackIcon = { Icon(Icons.Filled.Album, null, Modifier.size(30.dp), MaterialTheme.colorScheme.onSurfaceVariant) },
        badges = album.badges,
        subject = { album.modSubject() },
        onClick = onClick
    )
}

@Composable
private fun LinkedCollectionRow(
    title: String,
    subtitle: String,
    coverUrl: String?,
    offlineMode: Boolean,
    fallbackIcon: @Composable () -> Unit,
    badges: List<ModBadge> = emptyList(),
    subject: () -> ModSubject?,
    onClick: () -> Unit
) {
    val context = LocalContext.current
    val look = collectionRowLook
    val click = Modifier.modClickable(subject) {
        context.performHapticFeedback()
        onClick()
    }
    CollectionRow(
        look, subtitle, click, leading = { LinkedCollectionCover(title, coverUrl, offlineMode, look.coverShape, fallbackIcon) },
        title = { SongTitle(title, badges, look.title) }, trailing = {}
    )
}

@Composable
private fun LinkedCollectionCover(
    title: String,
    coverUrl: String?,
    offlineMode: Boolean,
    shape: Shape,
    fallbackIcon: @Composable () -> Unit
) {
    val context = LocalContext.current
    val visibleCoverUrl = exploreVisibleCoverUrl(coverUrl)
    Box(
        modifier = Modifier.size(56.dp).clip(shape).background(MaterialTheme.colorScheme.surfaceContainerHighest),
        contentAlignment = Alignment.Center
    ) {
        if (visibleCoverUrl != null) {
            AsyncImage(
                model = fastScrollableImageRequest(
                    context = context,
                    data = visibleCoverUrl,
                    sizePx = 144,
                    offlineMode = offlineMode
                ),
                contentDescription = title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            fallbackIcon()
        }
    }
}

internal fun exploreVisibleCoverUrl(coverUrl: String?): String? {
    if (coverUrl == null || coverUrl.isBlank()) return null
    return coverUrl
}

@Composable
internal fun ExploreSearchNoticeRow(item: ExploreSearchResult.Notice) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            text = item.title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
        Text(
            text = item.message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
internal fun SearchLoadingMoreRow() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 18.dp),
        contentAlignment = Alignment.Center
    ) {
        CircularProgressIndicator(modifier = Modifier.size(28.dp))
    }
}

@Composable
internal fun SearchLoadMoreErrorRow(
    error: String,
    onRetry: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = error,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            textAlign = TextAlign.Center
        )
        HapticTextButton(onClick = onRetry) {
            Text(stringResource(CoreCommonR.string.action_retry))
        }
    }
}

/** [inset] 是左右的边距。装在卡片里时外面已经留过了，写 0 才不会缩进两次 */
@Composable
internal fun SongRow(
    state: ExploreSongRowState,
    actions: ExploreSongRowActions,
    inset: Dp = 16.dp
) {
    val context = LocalContext.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (inset > 0.dp) Modifier else Modifier.clip(neriRoundedShape(12.dp)))
            .clickable {
                context.performHapticFeedback()
                actions.onClick()
            }
            .padding(horizontal = inset, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (state.numbered) SongRowIndex(state.index)
        SongRowCover(state.song, state.offlineMode, state.reserveCoverSlot)
        SongRowIdentity(state.song, Modifier.weight(1f).padding(end = 8.dp).dimmedWhenDisabled(state.song))
        SongRowDuration(state.song.durationMs)
        Spacer(Modifier.width(8.dp))
        SongRowMoreButton(state, actions)
    }
}

internal class ExploreSongRowState(
    val index: Int,
    val song: SongItem,
    val isFavorite: Boolean,
    val favoriteActionEnabled: Boolean,
    val offlineMode: Boolean,
    /** 自建曲库常有缺封面的歌，保留封面位才不会让同一列表里的标题左右错位 */
    val reserveCoverSlot: Boolean = false,
    val numbered: Boolean = true
)

internal class ExploreSongRowActions(
    val onClick: () -> Unit,
    val onPlayNow: () -> Unit,
    val onPlayNext: () -> Unit,
    val onAddToQueueEnd: () -> Unit,
    val onDownload: () -> Unit,
    val onToggleFavorite: () -> Unit,
    val onCopyInfo: () -> Unit
)

@Composable
private fun SongRowMoreButton(state: ExploreSongRowState, actions: ExploreSongRowActions) {
    var showMoreMenu by remember { mutableStateOf(false) }
    Box {
        HapticIconButton(onClick = { showMoreMenu = true }) {
            Icon(
                imageVector = Icons.Filled.MoreVert,
                contentDescription = stringResource(CoreCommonR.string.cd_more_actions),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        ExploreSongActionMenu(
            expanded = showMoreMenu,
            isFavorite = state.isFavorite,
            favoriteActionEnabled = state.favoriteActionEnabled,
            onDismiss = { showMoreMenu = false },
            onPlayNow = actions.onPlayNow,
            onPlayNext = actions.onPlayNext,
            onAddToQueueEnd = actions.onAddToQueueEnd,
            onDownload = actions.onDownload,
            onToggleFavorite = actions.onToggleFavorite,
            onCopyInfo = actions.onCopyInfo
        ) { ModMenuItems(state.song) { showMoreMenu = false } }
    }
}

@Composable
private fun SongRowIndex(index: Int) {
    Box(modifier = Modifier.width(48.dp), contentAlignment = Alignment.Center) {
        Text(
            text = index.toString(),
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Clip,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun SongRowCover(song: SongItem, offlineMode: Boolean, reserveSlot: Boolean) {
    val coverUrl = exploreVisibleCoverUrl(rememberSongDisplayCoverUrl(song))
    when {
        coverUrl != null -> SongRowCoverImage(coverUrl, song.displayName(), offlineMode)
        reserveSlot -> SongRowCoverPlaceholder()
    }
    Spacer(Modifier.width(12.dp))
}

@Composable
private fun SongRowCoverImage(coverUrl: String, description: String, offlineMode: Boolean) {
    AsyncImage(
        model = fastScrollableImageRequest(
            context = LocalContext.current,
            data = coverUrl,
            sizePx = 128,
            offlineMode = offlineMode
        ),
        contentDescription = description,
        contentScale = ContentScale.Crop,
        modifier = Modifier.size(48.dp).clip(neriRoundedShape(10.dp))
    )
}

@Composable
private fun SongRowCoverPlaceholder() {
    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(neriRoundedShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = Icons.Outlined.MusicNote,
            contentDescription = null,
            modifier = Modifier.size(22.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
        )
    }
}

@Composable
private fun SongRowIdentity(song: SongItem, modifier: Modifier) {
    val context = LocalContext.current
    Column(modifier) {
        SongTitle(song.displayName(), song.modInfo?.badges, MaterialTheme.typography.titleMedium)
        Text(
            text = song.disabledReason ?: exploreSongSubtitle(song.displayArtist(), song.displayAlbum(context)),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/** 网易云歌曲的专辑名前面带着来源标记，那是给应用自己认的，不写出来 */
internal fun exploreSongSubtitle(artist: String, album: String): String =
    listOf(artist, album.removePrefix(SongSourceTags.NETEASE)).filter(String::isNotBlank).joinToString(" · ")

@Composable
private fun SongRowDuration(durationMs: Long) {
    if (durationMs <= 0L) return
    Text(
        text = formatDuration(durationMs),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
private fun ExploreSongActionMenu(
    expanded: Boolean,
    isFavorite: Boolean,
    favoriteActionEnabled: Boolean,
    onDismiss: () -> Unit,
    onPlayNow: () -> Unit,
    onPlayNext: () -> Unit,
    onAddToQueueEnd: () -> Unit,
    onDownload: () -> Unit,
    onToggleFavorite: () -> Unit,
    onCopyInfo: () -> Unit,
    more: @Composable () -> Unit
) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        SongMenuAction(
            textRes = CoreCommonR.string.search_result_play_keep_queue,
            icon = Icons.Filled.PlayCircle,
            enabled = true,
            onClick = { onPlayNow(); onDismiss() }
        )
        SongMenuAction(
            textRes = CoreCommonR.string.local_playlist_play_next,
            icon = Icons.AutoMirrored.Outlined.PlaylistPlay,
            enabled = true,
            onClick = { onPlayNext(); onDismiss() }
        )
        SongMenuAction(
            textRes = CoreCommonR.string.search_result_add_to_current_queue,
            icon = Icons.AutoMirrored.Outlined.PlaylistAdd,
            enabled = true,
            onClick = { onAddToQueueEnd(); onDismiss() }
        )
        SongMenuAction(
            textRes = favoriteActionLabel(isFavorite),
            icon = favoriteActionIcon(isFavorite),
            enabled = favoriteActionEnabled,
            onClick = { onToggleFavorite(); onDismiss() }
        )
        SongMenuAction(
            textRes = CoreCommonR.string.download_to_local,
            icon = Icons.Outlined.Download,
            enabled = true,
            onClick = { onDownload(); onDismiss() }
        )
        SongInfoCopyMenuItem(onClick = { onCopyInfo(); onDismiss() })
        more()
    }
}

@StringRes
private fun favoriteActionLabel(isFavorite: Boolean): Int =
    if (isFavorite) CoreCommonR.string.favorite_remove else CoreCommonR.string.favorite_add

private fun favoriteActionIcon(isFavorite: Boolean): ImageVector =
    if (isFavorite) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder

@Composable
private fun SongMenuAction(
    @StringRes textRes: Int,
    icon: ImageVector,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val context = LocalContext.current
    DropdownMenuItem(
        text = { Text(stringResource(textRes)) },
        leadingIcon = { Icon(imageVector = icon, contentDescription = null) },
        enabled = enabled,
        onClick = {
            context.performHapticFeedback()
            onClick()
        }
    )
}

@Composable
private fun SongInfoCopyMenuItem(onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(stringResource(CoreCommonR.string.action_copy_song_info)) },
        leadingIcon = {
            Icon(imageVector = Icons.Outlined.ContentCopy, contentDescription = null)
        },
        onClick = onClick
    )
}

@StringRes
internal fun exploreClipboardMessageRes(result: ClipboardCopyResult): Int =
    when (result) {
        is ClipboardCopyResult.Copied ->
            if (result.wasTruncated) CoreCommonR.string.toast_copy_truncated else CoreCommonR.string.toast_copied
        ClipboardCopyResult.TransactionTooLarge -> CoreCommonR.string.toast_copy_failed
    }

internal fun buildExploreSongInfo(song: SongItem): String {
    return "${song.displayName()}-${song.displayArtist()}"
}

private val BILI_SEARCH_THUMBNAIL_WIDTH = 144.dp
private val BILI_SEARCH_THUMBNAIL_HEIGHT = 81.dp
private val BILI_EM_TAG_REGEX = Regex("""(?is)<em\b[^>]*>(.*?)</em>""")
private val BILI_ANY_EM_TAG_REGEX = Regex("""(?i)</?em\b[^>]*>""")

internal data class BiliTitleSegment(
    val text: String,
    val highlighted: Boolean
)

internal fun parseBiliTitleSegments(titleHtml: String, fallback: String): List<BiliTitleSegment> {
    if (titleHtml.isBlank()) return fallbackBiliTitleSegments(fallback)
    val segments = mutableListOf<BiliTitleSegment>()
    var cursor = 0
    for (match in BILI_EM_TAG_REGEX.findAll(titleHtml)) {
        appendBiliTitleSegment(segments, titleHtml.substring(cursor, match.range.first), highlighted = false)
        appendBiliTitleSegment(segments, match.groupValues[1], highlighted = true)
        cursor = match.range.last + 1
    }
    appendBiliTitleSegment(segments, titleHtml.substring(cursor), highlighted = false)
    return segments.takeIf { parsed -> parsed.any { it.text.isNotBlank() } }
        ?: fallbackBiliTitleSegments(fallback)
}

private fun appendBiliTitleSegment(
    segments: MutableList<BiliTitleSegment>,
    raw: String,
    highlighted: Boolean
) {
    val text = decodeBiliHtmlEntities(raw.replace(BILI_ANY_EM_TAG_REGEX, ""))
    if (text.isNotEmpty()) segments += BiliTitleSegment(text, highlighted = highlighted)
}

private fun fallbackBiliTitleSegments(fallback: String): List<BiliTitleSegment> =
    listOf(BiliTitleSegment(fallback, highlighted = false))

private fun decodeBiliHtmlEntities(raw: String): String = raw
    .replace("&lt;", "<")
    .replace("&gt;", ">")
    .replace("&quot;", "\"")
    .replace("&apos;", "'")
    .replace("&#39;", "'")
    .replace("&#x27;", "'", ignoreCase = true)
    .replace("&nbsp;", "\u00a0")
    .replace("&amp;", "&")

@Composable
internal fun ExploreSearchSongRow(
    isBilibili: Boolean,
    biliMeta: BiliSearchVideoMeta?,
    state: ExploreSongRowState,
    actions: ExploreSongRowActions
) {
    if (isBilibili) {
        BilibiliVideoSearchRow(state = state, biliMeta = biliMeta, actions = actions)
    } else {
        SongRow(state = state, actions = actions)
    }
}

internal fun buildBiliSearchTitle(
    song: SongItem,
    biliMeta: BiliSearchVideoMeta?,
    highlightColor: Color
): AnnotatedString {
    val segments = parseBiliTitleSegments(
        titleHtml = biliMeta?.titleHtml.orEmpty(),
        fallback = song.displayName()
    )
    return buildAnnotatedString {
        segments.forEach { segment ->
            if (segment.highlighted) {
                withStyle(SpanStyle(color = highlightColor)) {
                    append(segment.text)
                }
            } else {
                append(segment.text)
            }
        }
    }
}

@Composable
internal fun BilibiliVideoSearchRow(
    state: ExploreSongRowState,
    biliMeta: BiliSearchVideoMeta?,
    actions: ExploreSongRowActions
) {
    val context = LocalContext.current
    val highlightColor = MaterialTheme.colorScheme.primary
    val titleText = remember(state.song.name, biliMeta?.titleHtml, highlightColor) {
        buildBiliSearchTitle(state.song, biliMeta, highlightColor)
    }
    val artist = state.song.displayArtist()
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable {
                    context.performHapticFeedback()
                    actions.onClick()
                }
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.Top
        ) {
            BiliSearchVideoThumbnail(
                song = state.song,
                offlineMode = state.offlineMode
            )
            Spacer(Modifier.width(12.dp))
            Column(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = BILI_SEARCH_THUMBNAIL_HEIGHT),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = titleText,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontSize = 14.sp,
                        lineHeight = 19.sp
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.size(4.dp))
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    if (artist.isNotBlank()) {
                        BiliSearchUploaderRow(artist)
                    }
                    BiliSearchStatsAndMoreRow(
                        playCount = biliMeta?.playCount,
                        danmakuCount = biliMeta?.danmakuCount,
                        state = state,
                        actions = actions
                    )
                }
            }
        }
        HorizontalDivider(
            modifier = Modifier.padding(horizontal = 16.dp),
            thickness = 0.5.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
        )
    }
}

@Composable
private fun BiliSearchVideoThumbnail(
    song: SongItem,
    offlineMode: Boolean
) {
    val context = LocalContext.current
    val rawCoverUrl = exploreVisibleCoverUrl(rememberSongDisplayCoverUrl(song))
    val thumbnailUrl = remember(rawCoverUrl) {
        rawCoverUrl?.let { buildBiliThumbnailUrl(imageUrl = it, width = 320, height = 180) }
    }
    Box(
        modifier = Modifier
            .width(BILI_SEARCH_THUMBNAIL_WIDTH)
            .aspectRatio(16f / 9f)
            .clip(neriRoundedShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center
    ) {
        if (thumbnailUrl != null) {
            AsyncImage(
                model = fastScrollableImageRequest(
                    context = context,
                    data = thumbnailUrl,
                    sizePx = 320,
                    offlineMode = offlineMode
                ),
                contentDescription = song.displayName(),
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Icon(
                imageVector = Icons.Filled.PlayCircle,
                contentDescription = null,
                modifier = Modifier.size(28.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
            )
        }
        if (song.durationMs > 0L) {
            val durationSec = (song.durationMs / 1000L).coerceAtLeast(0L).toInt()
            Text(
                text = formatDurationSec(durationSec),
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 11.sp,
                    lineHeight = 13.sp,
                    fontWeight = FontWeight.Medium
                ),
                color = Color.White,
                maxLines = 1,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(4.dp)
                    .background(
                        color = Color.Black.copy(alpha = 0.65f),
                        shape = RoundedCornerShape(4.dp)
                    )
                    .padding(horizontal = 4.dp, vertical = 1.dp)
            )
        }
    }
}

@Composable
private fun BiliSearchUploaderRow(uploader: String) {
    val mutedColor = MaterialTheme.colorScheme.onSurfaceVariant
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .border(
                    border = BorderStroke(0.9.dp, mutedColor.copy(alpha = 0.8f)),
                    shape = RoundedCornerShape(3.dp)
                )
                .padding(horizontal = 2.5.dp, vertical = 0.5.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "UP",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 8.sp,
                    lineHeight = 9.sp,
                    fontWeight = FontWeight.Bold
                ),
                color = mutedColor,
                maxLines = 1
            )
        }
        Spacer(Modifier.width(5.dp))
        Text(
            text = uploader,
            style = MaterialTheme.typography.bodySmall.copy(
                fontSize = 12.sp,
                lineHeight = 16.sp
            ),
            color = mutedColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun BiliSearchStatsAndMoreRow(
    playCount: Long?,
    danmakuCount: Long?,
    state: ExploreSongRowState,
    actions: ExploreSongRowActions
) {
    val context = LocalContext.current
    var showMoreMenu by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (playCount != null && playCount >= 0L) {
                BiliSearchStatItem(
                    icon = Icons.Outlined.SmartDisplay,
                    text = formatPlayCount(context, playCount)
                )
            }
            if (danmakuCount != null && danmakuCount >= 0L) {
                BiliSearchStatItem(
                    icon = Icons.Outlined.Subtitles,
                    text = formatPlayCount(context, danmakuCount)
                )
            }
        }
        Box {
            Box(
                modifier = Modifier
                    .size(24.dp)
                    .clip(CircleShape)
                    .clickable {
                        context.performHapticFeedback()
                        showMoreMenu = true
                    },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Filled.MoreVert,
                    contentDescription = stringResource(CoreCommonR.string.cd_more_actions),
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            ExploreSongActionMenu(
                expanded = showMoreMenu,
                isFavorite = state.isFavorite,
                favoriteActionEnabled = state.favoriteActionEnabled,
                onDismiss = { showMoreMenu = false },
                onPlayNow = actions.onPlayNow,
                onPlayNext = actions.onPlayNext,
                onAddToQueueEnd = actions.onAddToQueueEnd,
                onDownload = actions.onDownload,
                onToggleFavorite = actions.onToggleFavorite,
                onCopyInfo = actions.onCopyInfo
            ) { ModMenuItems(state.song) { showMoreMenu = false } }
        }
    }
}

@Composable
private fun BiliSearchStatItem(
    icon: ImageVector,
    text: String
) {
    val mutedColor = MaterialTheme.colorScheme.onSurfaceVariant
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(14.dp),
            tint = mutedColor
        )
        Spacer(Modifier.width(3.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall.copy(
                fontSize = 12.sp,
                lineHeight = 16.sp
            ),
            color = mutedColor,
            maxLines = 1,
            overflow = TextOverflow.Clip
        )
    }
}
