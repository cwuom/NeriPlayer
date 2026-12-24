package moe.ouom.neriplayer.ui.component.playlist

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.server.ServerSongRef
import moe.ouom.neriplayer.platform.subsonic.repository.ServerAlbum
import moe.ouom.neriplayer.platform.subsonic.repository.ServerLibraryCategory
import moe.ouom.neriplayer.platform.subsonic.repository.SubsonicRepository
import moe.ouom.neriplayer.ui.component.overlay.SheetTitleInset

/** 选中的歌所在的服务器，以及当前账号能往里加歌的歌单 */
internal data class ServerPlaylistTargets(
    val profileId: String,
    val serverName: String,
    val playlists: List<ServerAlbum>
)

/** 歌曲来自同一台服务器时给出它的歌单；含有别处的歌曲时为空，因为服务器只认自己曲库里的歌 */
@Composable
internal fun rememberServerPlaylistTargets(
    songs: List<SongItem>,
    repository: SubsonicRepository = remember { AppContainer.subsonicRepository }
): ServerPlaylistTargets? {
    val profileId = remember(songs) { commonServerProfile(songs) }
    val targets by produceState<ServerPlaylistTargets?>(null, profileId, repository) {
        value = profileId?.let { loadServerPlaylistTargets(it, repository) }
    }
    return targets?.takeIf { it.profileId == profileId }
}

internal fun commonServerProfile(songs: List<SongItem>): String? =
    songs.map { ServerSongRef.from(it)?.profileId }.distinct().singleOrNull()

internal suspend fun loadServerPlaylistTargets(
    profileId: String,
    repository: SubsonicRepository
): ServerPlaylistTargets? = try {
    repository.accounts.load()
    repository.accounts.profile(profileId)?.let { profile ->
        suspend fun read(force: Boolean) = repository.catalog(profileId, ServerLibraryCategory.PLAYLISTS, force).albums
        val saved = read(force = false)
        // 权限只在联网读取时得到；目录来自上次运行的缓存就重新读一次
        val playlists = if (saved.all { repository.playlistAccess(it) != null }) saved else read(force = true)
        ServerPlaylistTargets(profileId, profile.label, playlists.filter { repository.playlistAccess(it)?.editable == true })
    }
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (error: Exception) {
    NPLogger.w("ServerPlaylistTargets", "Server playlists unavailable: profile=$profileId", error)
    null
}

internal fun LazyListScope.serverPlaylistChoices(
    targets: ServerPlaylistTargets,
    rowModifier: (ServerAlbum) -> Modifier,
    trailing: @Composable (ServerAlbum) -> Unit = {}
) {
    if (targets.playlists.isNotEmpty()) {
        item(key = "server-playlists-title") {
            PlaylistChoiceSection(stringResource(CoreCommonR.string.server_playlist_section, targets.serverName))
        }
        items(targets.playlists, key = { "server:${it.id}" }, contentType = { "playlist" }) { playlist ->
            PlaylistChoiceRow(
                name = playlist.name,
                summary = playlistSongCount(playlist.songCount),
                modifier = rowModifier(playlist),
                trailing = { trailing(playlist) }
            ) { RemotePlaylistChoiceCover(playlist.coverUrl) }
        }
    }
    item(key = "local-playlists-title") {
        PlaylistChoiceSection(stringResource(CoreCommonR.string.server_playlist_local_section))
    }
}

@Composable
private fun PlaylistChoiceSection(title: String) {
    Text(
        text = title,
        modifier = Modifier.padding(start = SheetTitleInset, end = SheetTitleInset, top = 12.dp, bottom = 4.dp),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}
