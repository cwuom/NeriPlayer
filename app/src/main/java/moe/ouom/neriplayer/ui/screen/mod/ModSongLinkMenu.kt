package moe.ouom.neriplayer.ui.screen.mod

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Album
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.core.mod.AppMods
import moe.ouom.neriplayer.core.mod.ModSongLinks
import moe.ouom.neriplayer.core.mod.modSongLinks
import moe.ouom.neriplayer.core.mod.openAlbum
import moe.ouom.neriplayer.core.mod.openArtist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenuItem
import moe.ouom.neriplayer.ui.playback.visual.mod.LocalSongMenuMods
import moe.ouom.neriplayer.ui.screen.nowplaying.actions.MoreOptionsItem

/** 模组音源的歌能打开歌手和专辑时才画。别的歌没有存这些编号，什么也不用查 */
@Composable
private fun WithModLinks(song: SongItem, draw: @Composable (AppMods, ModSongLinks) -> Unit) {
    if (song.modInfo == null) return
    val owner = LocalSongMenuMods.current ?: return
    val mods by owner.manager.mods.collectAsStateWithLifecycle()
    val links = remember(mods, song) { modSongLinks(mods, song) } ?: return
    draw(owner, links)
}

/** 列表里每首歌的菜单，和本地歌曲的“查看歌手”“查看专辑”用同样的说法 */
@Composable
internal fun ModLinkItems(song: SongItem, onDismiss: () -> Unit) = WithModLinks(song) { owner, links ->
    if (links.artists.isNotEmpty()) DropdownMenuItem(
        text = { Text(stringResource(AppR.string.local_song_view_artist)) },
        leadingIcon = { Icon(Icons.Outlined.Person, contentDescription = null) },
        onClick = { onDismiss(); owner.openArtist(links) }
    )
    if (links.album != null) DropdownMenuItem(
        text = { Text(stringResource(AppR.string.local_song_view_album)) },
        leadingIcon = { Icon(Icons.Outlined.Album, contentDescription = null) },
        onClick = { onDismiss(); owner.openAlbum(links) }
    )
}

/** 播放页的更多菜单，排在内置平台“查看专辑”的位置 */
@Composable
internal fun ModLinkActions(song: SongItem, onDismissSheet: (() -> Unit) -> Unit) = WithModLinks(song) { owner, links ->
    if (links.artists.isNotEmpty()) MoreOptionsItem(
        title = stringResource(AppR.string.local_song_view_artist),
        icon = Icons.Outlined.Person,
        subtitle = links.artists.joinToString(" / ") { it.name },
        onClick = { onDismissSheet { owner.openArtist(links) } }
    )
    if (links.album != null) MoreOptionsItem(
        title = stringResource(AppR.string.local_song_view_album),
        icon = Icons.Outlined.Album,
        subtitle = links.album.title,
        onClick = { onDismissSheet { owner.openAlbum(links) } }
    )
}
