package moe.ouom.neriplayer.ui.component.playlist

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import moe.ouom.neriplayer.ui.component.control.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.data.model.netease.playlist.NeteaseRemotePlaylist
import moe.ouom.neriplayer.ui.component.overlay.dialogEdgeFade
import moe.ouom.neriplayer.ui.haptic.HapticTextButton
import moe.ouom.neriplayer.ui.i18n.UiText
import moe.ouom.neriplayer.ui.i18n.asString
import moe.ouom.neriplayer.ui.theme.neriRoundedShape
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledAlertDialog as AlertDialog
import moe.ouom.neriplayer.common.R as CoreCommonR

/** 展示远端歌单、加载状态和可重试的访问错误。 */
@Composable
internal fun NeteaseRemotePlaylistPickerDialog(
    playlists: List<NeteaseRemotePlaylist>,
    loading: Boolean,
    errorMessage: UiText?,
    onPlaylistClick: (NeteaseRemotePlaylist) -> Unit,
    onDismissRequest: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = {
            Text(stringResource(CoreCommonR.string.local_playlist_sync_netease_picker_title))
        },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                if (loading) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp
                        )
                        Text(stringResource(CoreCommonR.string.local_playlist_sync_netease_loading_playlists))
                    }
                }
                errorMessage?.let { message ->
                    Text(
                        text = message.asString(),
                        color = MaterialTheme.colorScheme.error
                    )
                }
                if (playlists.isNotEmpty()) {
                    val listState = rememberLazyListState()
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .heightIn(max = 384.dp)
                            .dialogEdgeFade(
                                hiddenAbove = { listState.canScrollBackward },
                                hiddenBelow = { listState.canScrollForward }
                            )
                    ) {
                        items(
                            items = playlists,
                            key = { playlist -> playlist.id }
                        ) { playlist ->
                            PlaylistChoiceRow(
                                name = playlist.name,
                                summary = playlistSongCount(playlist.trackCount),
                                modifier = Modifier
                                    .clip(neriRoundedShape(12.dp))
                                    .clickable(enabled = !loading) { onPlaylistClick(playlist) },
                                inset = 0.dp
                            ) { RemotePlaylistChoiceCover(playlist.coverUrl) }
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            HapticTextButton(
                onClick = onDismissRequest
            ) {
                Text(stringResource(CoreCommonR.string.action_cancel))
            }
        }
    )
}
