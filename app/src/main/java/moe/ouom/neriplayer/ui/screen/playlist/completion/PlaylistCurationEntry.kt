package moe.ouom.neriplayer.ui.screen.playlist.completion

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudQueue
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.data.local.media.isLocalSong
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.screen.playlist.curation.CurationSheetFrame
import moe.ouom.neriplayer.ui.screen.playlist.curation.CurationSheetHeader
import moe.ouom.neriplayer.ui.screen.playlist.curation.LocalCurationEntryAction
import moe.ouom.neriplayer.ui.screen.playlist.curation.LocalCurationSheet
import moe.ouom.neriplayer.ui.theme.neriRoundedShape
import moe.ouom.neriplayer.R as AppR

/** 本地歌曲改文件，在线歌曲改应用里保存的信息，是两件事 */
internal enum class PlaylistCurationKind { LOCAL_FILES, ONLINE_SONGS }

internal class PlaylistCurationSongs(songs: List<SongItem>) {
    val local: List<SongItem> = songs.filter { it.isLocalSong() }
    val online: List<SongItem> = songs.completable()
    val isEmpty: Boolean get() = local.isEmpty() && online.isEmpty()

    /** 两种都有时为空，要问用户处理哪一种 */
    val onlyKind: PlaylistCurationKind?
        get() = when {
            online.isEmpty() -> PlaylistCurationKind.LOCAL_FILES
            local.isEmpty() -> PlaylistCurationKind.ONLINE_SONGS
            else -> null
        }
}

/** 每个歌单顶栏共用的入口；没有能处理的歌时不显示 */
@Composable
internal fun PlaylistCurationEntry(songs: List<SongItem>, tint: Color = Color.Unspecified) {
    val sorted = remember(songs) { PlaylistCurationSongs(songs) }
    var open by rememberSaveable { mutableStateOf(false) }
    if (sorted.isEmpty) return
    val completion by SongCompletionRuntime.coordinator.session.collectAsStateWithLifecycle()
    LocalCurationEntryAction(
        onClick = { open = true },
        title = stringResource(if (sorted.online.isEmpty()) AppR.string.local_curation_title else AppR.string.song_completion_title),
        otherWorkRunning = completion?.busy == true,
        tint = tint
    )
    if (open) PlaylistCurationSheet(songs, onDismissRequest = { open = false })
}

@Composable
internal fun PlaylistCurationSheet(songs: List<SongItem>, onDismissRequest: () -> Unit) {
    val sorted = remember(songs) { PlaylistCurationSongs(songs) }
    var chosen by rememberSaveable { mutableStateOf(sorted.onlyKind) }
    when (chosen) {
        PlaylistCurationKind.LOCAL_FILES -> LocalCurationSheet(sorted.local, onDismissRequest)
        PlaylistCurationKind.ONLINE_SONGS -> SongCompletionSheet(sorted.online, onDismissRequest)
        null -> PlaylistCurationChooser(sorted, onDismissRequest) { chosen = it }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlaylistCurationChooser(
    songs: PlaylistCurationSongs,
    onDismissRequest: () -> Unit,
    onChoose: (PlaylistCurationKind) -> Unit
) {
    CurationSheetFrame(rememberModalBottomSheetState(skipPartiallyExpanded = true), onDismissRequest) {
        CurationSheetHeader(
            title = stringResource(AppR.string.song_completion_choose_title),
            subtitle = pluralStringResource(
                AppR.plurals.song_completion_song_count, songs.local.size + songs.online.size, songs.local.size + songs.online.size
            ),
            onClose = onDismissRequest
        )
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            CurationKindCard(
                icon = Icons.Outlined.CloudQueue,
                title = "${stringResource(AppR.string.song_completion_title)} · ${songs.online.size}",
                description = stringResource(AppR.string.song_completion_choose_online),
                onClick = { onChoose(PlaylistCurationKind.ONLINE_SONGS) }
            )
            CurationKindCard(
                icon = Icons.Outlined.PhoneAndroid,
                title = "${stringResource(AppR.string.local_curation_title)} · ${songs.local.size}",
                description = stringResource(AppR.string.song_completion_choose_local),
                onClick = { onChoose(PlaylistCurationKind.LOCAL_FILES) }
            )
        }
    }
}

@Composable
private fun CurationKindCard(icon: ImageVector, title: String, description: String, onClick: () -> Unit) {
    Surface(
        shape = neriRoundedShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .clickable(onClick = onClick)
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
