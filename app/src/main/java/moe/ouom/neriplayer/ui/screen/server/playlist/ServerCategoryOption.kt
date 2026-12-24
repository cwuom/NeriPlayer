package moe.ouom.neriplayer.ui.screen.server.playlist

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.platform.subsonic.repository.ServerLibraryCategory
import moe.ouom.neriplayer.ui.component.control.FilterChip
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryCoverPlaceholder
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryCoverTone
import moe.ouom.neriplayer.ui.screen.tab.settings.auth.ServerFavoriteSyncSwitch
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.viewmodel.server.MusicServerState

/** 列表顶部的分类操作：歌单页新建歌单，喜欢页在单曲、专辑、歌手之间切换并开关收藏同步 */
@Composable
internal fun ServerCategoryOption(
    state: MusicServerState,
    actions: ServerLibraryActions,
    onSelect: (ServerLibraryCategory) -> Unit
) {
    val profileId = state.profileId ?: return
    if (state.category.tab != ServerLibraryCategory.FAVORITES) {
        ServerPlaylistCreateRow(profileId, actions)
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ServerLibraryCategory.favorites.forEach { type ->
                FilterChip(selected = state.category == type, onClick = { onSelect(type) },
                    label = { Text(stringResource(serverFavoriteTypeLabel(type))) })
            }
        }
        // 只有单曲能和音理的收藏互相同步
        if (state.category == ServerLibraryCategory.FAVORITES) ServerFavoriteSyncSwitch(enabled = true)
    }
}

private fun serverFavoriteTypeLabel(type: ServerLibraryCategory): Int = when (type) {
    ServerLibraryCategory.FAVORITE_ALBUMS -> CoreCommonR.string.server_tab_albums
    ServerLibraryCategory.FAVORITE_ARTISTS -> CoreCommonR.string.server_tab_artists
    else -> CoreCommonR.string.server_tab_songs
}

@Composable
private fun ServerPlaylistCreateRow(profileId: String, actions: ServerLibraryActions) {
    var naming by rememberSaveable(profileId) { mutableStateOf(false) }
    Row(
        modifier = Modifier.fillMaxWidth().testTag("serverPlaylistCreate").clip(NeriDesign.tokens.cardShape)
            .clickable { naming = true }.padding(horizontal = 8.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        LibraryCoverPlaceholder(icon = Icons.Rounded.Add, tone = LibraryCoverTone.Accent, size = 60.dp)
        Text(stringResource(CoreCommonR.string.playlist_create), style = MaterialTheme.typography.titleMedium)
    }
    if (naming) ServerPlaylistNameDialog(
        initialName = "",
        onConfirm = { name -> naming = false; actions.create(profileId, name) },
        onDismiss = { naming = false }
    )
}
