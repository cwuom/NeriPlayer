package moe.ouom.neriplayer.ui.screen.nowplaying

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicCreatorSummary
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.mod.AppMods
import moe.ouom.neriplayer.core.mod.modSongLinks
import moe.ouom.neriplayer.core.mod.openArtist
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.local.media.isLocalSong
import moe.ouom.neriplayer.data.model.NeteaseArtistSummary
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.platform.youtube.media.isYouTubeMusicSong
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledModalBottomSheet as ModalBottomSheet
import moe.ouom.neriplayer.ui.component.sheet.bottomSheetScrollGuard

internal fun isNeteaseArtistNavigationSource(song: SongItem): Boolean {
    if (shouldRejectNeteaseArtistSource(song)) return false
    if (hasExplicitNeteaseArtistSource(song)) return true
    return !song.isLocalSong() && hasNeteaseArtistHints(song)
}

private fun shouldRejectNeteaseArtistSource(song: SongItem): Boolean {
    return hasForeignArtistChannel(song.channelId) ||
        song.album.startsWith(PlayerManager.BILI_SOURCE_TAG, ignoreCase = true) ||
        isYouTubeMusicSong(song)
}

private fun hasForeignArtistChannel(channelId: String?): Boolean =
    channelId?.trim()?.takeIf(String::isNotBlank)?.equals("netease", ignoreCase = true) == false

private fun hasExplicitNeteaseArtistSource(song: SongItem): Boolean =
    song.channelId.equals("netease", ignoreCase = true) ||
        song.album.startsWith(PlayerManager.NETEASE_SOURCE_TAG, ignoreCase = true) ||
        song.mediaUri?.contains("music.163.com", ignoreCase = true) == true ||
        isManagedNeteaseSong(song)

private fun isManagedNeteaseSong(song: SongItem): Boolean =
    song.id > 0L && listOfNotNull(song.localFileName, song.localFilePath, song.mediaUri)
        .any(::containsManagedNeteaseFilename)

private fun containsManagedNeteaseFilename(reference: String): Boolean =
    reference.contains("netease -", ignoreCase = true) ||
        reference.contains("netease%20-", ignoreCase = true)

private fun hasNeteaseArtistHints(song: SongItem): Boolean =
    hasNamedNeteaseArtist(song) || hasNeteaseCoverHost(song)

private fun hasNamedNeteaseArtist(song: SongItem): Boolean =
    song.neteaseArtists.orEmpty().any(::isNamedNeteaseArtist)

private fun isNamedNeteaseArtist(artist: NeteaseArtistSummary): Boolean =
    artist.id > 0L && artist.name.isNotBlank()

private fun hasNeteaseCoverHost(song: SongItem): Boolean =
    listOfNotNull(song.coverUrl, song.originalCoverUrl, song.customCoverUrl)
        .any { it.contains("music.126.net", ignoreCase = true) }

internal fun isBiliUploaderNavigationSource(song: SongItem): Boolean {
    return song.id > 0L && song.album.startsWith(
        PlayerManager.BILI_SOURCE_TAG,
        ignoreCase = true
    )
}

/** 模组音源的歌由模组自己的歌手页接着，打不开时返回 false */
internal fun openModArtist(song: SongItem, mods: AppMods = AppContainer.mods): Boolean {
    val links = modSongLinks(mods.manager.mods.value, song)?.takeIf { it.artists.isNotEmpty() } ?: return false
    mods.openArtist(links)
    return true
}

private fun isYouTubeMusicSource(song: SongItem): Boolean =
    song.channelId.equals("youtubeMusic", ignoreCase = true) || isYouTubeMusicSong(song)

internal fun isYouTubeMusicArtistNavigationSource(song: SongItem): Boolean {
    return song.artist.isNotBlank() && isYouTubeMusicSource(song)
}

/**
 * 「心动模式」「不喜欢这首歌」「歌曲百科」都依赖网易云的数据，B 站与 YouTube 音源下没有意义。
 *
 * 判定只看歌曲自身的来源，不看实际播放地址：网易云歌曲因版权回落到 B 站音源播放时，
 * 歌曲对象仍是网易云的，这三个入口照常显示。
 */
internal fun isNeteaseExclusiveFeatureAvailable(song: SongItem?): Boolean {
    if (song == null) return true
    return isNeteaseExclusiveSource(song)
}

/** 确认是网易云音源才显示：本地文件、服务器歌曲、B 站、YouTube 都没有网易云数据可查。 */
private fun isNeteaseExclusiveSource(song: SongItem): Boolean = song.isNeteaseSource()

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NeteaseArtistPickerSheet(
    artists: List<NeteaseArtistSummary>,
    onDismiss: () -> Unit,
    onSelect: (NeteaseArtistSummary) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .bottomSheetScrollGuard()
                .verticalScroll(rememberScrollState())
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(bottom = 16.dp)
        ) {
            Text(
                text = stringResource(CoreCommonR.string.artist_choose_title),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp)
            )
            artists.forEach { artist ->
                NeteaseArtistPickerRow(artist, onSelect)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun YouTubeMusicCreatorPickerSheet(
    creators: List<YouTubeMusicCreatorSummary>,
    onDismiss: () -> Unit,
    onSelect: (YouTubeMusicCreatorSummary) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .bottomSheetScrollGuard()
                .verticalScroll(rememberScrollState())
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(bottom = 16.dp)
        ) {
            Text(
                text = stringResource(CoreCommonR.string.youtube_creator_choose_title),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp)
            )
            creators.forEach { creator ->
                YouTubeCreatorPickerRow(creator, onSelect)
            }
        }
    }
}

@Composable
private fun NeteaseArtistPickerRow(
    artist: NeteaseArtistSummary,
    onSelect: (NeteaseArtistSummary) -> Unit
) {
    ArtistPickerListItem(artist.name, null, Modifier.artistSelectionModifier(artist, onSelect))
}

@Composable
private fun YouTubeCreatorPickerRow(
    creator: YouTubeMusicCreatorSummary,
    onSelect: (YouTubeMusicCreatorSummary) -> Unit
) {
    ArtistPickerListItem(
        creator.title,
        creatorSupportingContent(creator.subtitle),
        Modifier.artistSelectionModifier(creator, onSelect)
    )
}

private fun <T> Modifier.artistSelectionModifier(value: T, onSelect: (T) -> Unit): Modifier =
    clickable { onSelect(value) }

private fun creatorSupportingContent(subtitle: String): (@Composable () -> Unit)? =
    if (subtitle.isBlank()) null else { { Text(subtitle) } }

@Composable
private fun ArtistPickerListItem(
    title: String,
    supportingContent: (@Composable () -> Unit)?,
    modifier: Modifier
) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = supportingContent,
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = modifier
    )
}
