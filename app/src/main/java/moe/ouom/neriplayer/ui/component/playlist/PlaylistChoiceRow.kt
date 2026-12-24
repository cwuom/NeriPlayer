package moe.ouom.neriplayer.ui.component.playlist

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.local.playlist.system.SystemLocalPlaylists
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.traffic.isOfflineModeNow
import moe.ouom.neriplayer.ui.component.overlay.SheetTitleInset
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryCoverPlaceholder
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryCoverTone
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryPlaylistCoverImage
import moe.ouom.neriplayer.ui.util.rememberPlaylistDisplayCoverUrl

internal val ChoiceCoverSize = 52.dp

/** 选歌单时的一行：封面、名称和歌曲数，点按区域由 [modifier] 给出，铺满整行。 */
@Composable
internal fun PlaylistChoiceRow(
    name: String,
    summary: String,
    modifier: Modifier = Modifier,
    inset: Dp = SheetTitleInset,
    trailing: @Composable () -> Unit = {},
    cover: @Composable () -> Unit
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 68.dp)
            .padding(horizontal = inset, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        cover()
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = name,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (summary.isNotEmpty()) Text(
                text = summary,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        trailing()
    }
}

/** 本地歌单的封面，和音乐库里看到的一致；没有封面时用占位图，「我喜欢的音乐」用红心。 */
@Composable
internal fun LocalPlaylistChoiceCover(playlist: LocalPlaylist) {
    val context = LocalContext.current
    val cover = rememberPlaylistDisplayCoverUrl(playlist)
    if (!cover.isNullOrEmpty()) {
        RemotePlaylistChoiceCover(cover)
    } else if (FavoritesPlaylist.isSystemPlaylist(playlist, context)) {
        LibraryCoverPlaceholder(icon = Icons.Rounded.Favorite, tone = LibraryCoverTone.Favorite, size = ChoiceCoverSize)
    } else {
        LibraryCoverPlaceholder(size = ChoiceCoverSize)
    }
}

@Composable
internal fun RemotePlaylistChoiceCover(cover: String?) {
    if (cover.isNullOrBlank()) {
        LibraryCoverPlaceholder(size = ChoiceCoverSize)
        return
    }
    val context = LocalContext.current
    val offlineMode = remember(context) { context.isOfflineModeNow() }
    LibraryPlaylistCoverImage(cover, offlineMode, ChoiceCoverSize)
}

/** 系统歌单跟随界面语言，其余用保存的名字。 */
@Composable
internal fun localPlaylistDisplayName(playlist: LocalPlaylist): String =
    SystemLocalPlaylists.displayName(playlist.id, playlist.name, LocalContext.current) ?: playlist.name
