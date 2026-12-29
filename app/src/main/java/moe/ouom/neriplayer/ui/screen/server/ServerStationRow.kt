package moe.ouom.neriplayer.ui.screen.server

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Radio
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.dlna.session.DlnaCastManager
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.platform.subsonic.repository.ServerLibraryCategory
import moe.ouom.neriplayer.ui.component.song.playingRowAccentColor
import moe.ouom.neriplayer.ui.component.song.playingRowHighlight
import moe.ouom.neriplayer.ui.component.song.playingRowTitleColor
import moe.ouom.neriplayer.ui.feedback.showNeriSnackbar
import moe.ouom.neriplayer.ui.screen.playlist.PlayingIndicator
import moe.ouom.neriplayer.ui.theme.LocalNeriTargetColorScheme
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.viewmodel.server.MusicServerState
import moe.ouom.neriplayer.util.media.offlineCachedImageRequest

/** 播放电台。电台不能投送，投送别的歌时点它只会把那首停掉，所以只给提示 */
@Composable
internal fun rememberServerStationPlayer(snackbar: SnackbarHostState): (List<SongItem>, Int) -> Unit {
    val scope = rememberCoroutineScope()
    val resources = LocalResources.current
    return remember(scope, resources, snackbar) {
        { stations, index ->
            if (DlnaCastManager.isCastingActive()) {
                scope.launch { snackbar.showNeriSnackbar(resources.getString(CoreCommonR.string.dlna_err_radio)) }
            } else PlayerManager.playPlaylist(stations, index)
        }
    }
}

/** 电台没有时长、下载和收藏，只显示名称和网站 */
@Composable
internal fun ServerStationRow(
    station: SongItem,
    current: Boolean,
    playing: Boolean,
    offlineMode: Boolean = false,
    onClick: () -> Unit
) {
    val accent = LocalNeriTargetColorScheme.current.primary
    Row(
        Modifier.fillMaxWidth().clip(NeriDesign.tokens.cardShape).semantics { selected = current }.clickable(onClick = onClick)
            .playingRowHighlight(current, accent, inset = 0.dp).padding(horizontal = 8.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Surface(Modifier.size(60.dp), shape = NeriDesign.tokens.coverSmallShape, color = MaterialTheme.colorScheme.surfaceVariant) {
            if (station.coverUrl.isNullOrBlank()) Box(contentAlignment = Alignment.Center) { Icon(Icons.Outlined.Radio, null) }
            else AsyncImage(offlineCachedImageRequest(LocalContext.current, station.coverUrl, offlineMode = offlineMode),
                contentDescription = null, contentScale = ContentScale.Crop)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(station.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurface.let { if (current) playingRowTitleColor(accent, it) else it })
            if (station.artist.isNotBlank()) Text(station.artist, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (current) PlayingIndicator(color = playingRowAccentColor(accent), animate = playing)
    }
}

/** 电台要由服务器管理员添加，没有电台时说明去哪里加 */
internal fun serverEmptyMessage(state: MusicServerState): Int =
    if (state.category == ServerLibraryCategory.RADIO && state.query.isBlank()) CoreCommonR.string.server_radio_empty
    else CoreCommonR.string.server_no_results
