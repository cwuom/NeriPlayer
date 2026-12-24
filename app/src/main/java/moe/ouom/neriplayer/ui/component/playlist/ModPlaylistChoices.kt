package moe.ouom.neriplayer.ui.component.playlist

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.io.IOException
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.mod.AppMods
import moe.ouom.neriplayer.mod.audio.ModPlaylist
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.ui.component.common.NeriSegmentedTabs
import moe.ouom.neriplayer.ui.component.overlay.SheetTitleInset
import moe.ouom.neriplayer.ui.i18n.asString
import moe.ouom.neriplayer.ui.playback.visual.mod.LocalSongMenuMods
import moe.ouom.neriplayer.ui.screen.artist.ErrorBlock
import moe.ouom.neriplayer.ui.screen.artist.LoadingBlock
import moe.ouom.neriplayer.ui.screen.mod.modPlaylistTargets
import moe.ouom.neriplayer.ui.screen.mod.source.ModChip
import moe.ouom.neriplayer.ui.screen.mod.source.ModChipRow
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryCoverPlaceholder
import moe.ouom.neriplayer.ui.viewmodel.mod.modFailureText

/** 有几组时等分成一排放得下，再多就改成能横滑的 */
private const val MAX_EVEN_GROUPS = 3

/** 能往歌单里加歌的模组音源，在“添加到歌单”里各占一组 */
@Composable
internal fun rememberModPlaylistSources(owner: AppMods? = LocalSongMenuMods.current): List<InstalledMod> {
    if (owner == null) return emptyList()
    val mods by owner.manager.mods.collectAsStateWithLifecycle()
    return remember(mods) { modPlaylistTargets(mods) }
}

/** 本机歌单和每个音源各一组。[selected] 是 null 时看的是本机歌单 */
@Composable
internal fun PlaylistGroupTabs(sources: List<InstalledMod>, selected: InstalledMod?, onSelect: (InstalledMod?) -> Unit) {
    val groups = listOf(null) + sources
    val local = stringResource(CoreCommonR.string.server_playlist_local_section)
    val names = groups.map { it?.contributions?.source?.name ?: local }
    val place = Modifier.padding(horizontal = SheetTitleInset).padding(bottom = 8.dp)
    if (groups.size <= MAX_EVEN_GROUPS) NeriSegmentedTabs(names, groups.indexOf(selected), { onSelect(groups[it]) }, place)
    else ModChipRow(place) {
        items(groups.size, key = { groups[it]?.id.orEmpty() }) { ModChip(names[it], groups[it] == selected) { onSelect(groups[it]) } }
    }
}

/** 一个音源里能加歌的歌单，点开它那一组时才去读 */
internal class ModPlaylistChoices(private val read: suspend () -> List<ModPlaylist>) {
    var playlists by mutableStateOf<List<ModPlaylist>?>(null)
        private set
    var error by mutableStateOf<IOException?>(null)
        private set
    var attempt by mutableIntStateOf(0)
        private set

    fun retry() {
        error = null
        attempt++
    }

    suspend fun load() {
        try {
            playlists = read()
        } catch (failure: IOException) {
            error = failure
        }
    }
}

@Composable
internal fun rememberModPlaylistChoices(owner: AppMods, modId: String): ModPlaylistChoices {
    val choices = remember(owner, modId) { ModPlaylistChoices { owner.playlists.open(modId) } }
    LaunchedEffect(choices, choices.attempt) { choices.load() }
    return choices
}

/** [onPick] 收到要做的事，先关掉窗口再去做，新建歌单时才看得到起名字的弹窗 */
internal fun LazyListScope.modPlaylistChoices(
    choices: ModPlaylistChoices, canCreate: Boolean, onCreate: () -> Unit, onPick: (ModPlaylist) -> Unit
) {
    if (canCreate) item(key = "create", contentType = "playlist") {
        PlaylistChoiceRow(
            name = stringResource(CoreCommonR.string.playlist_create), summary = "",
            modifier = Modifier.clickable(role = Role.Button, onClick = onCreate)
        ) { LibraryCoverPlaceholder(icon = Icons.Rounded.Add, size = ChoiceCoverSize) }
    }
    val error = choices.error
    val playlists = choices.playlists
    when {
        error != null -> item(key = "failed") { ErrorBlock(modFailureText(error, CoreCommonR.string.mod_browse_failed).asString(), choices::retry) }
        playlists == null -> item(key = "loading") { LoadingBlock() }
        playlists.isEmpty() -> item(key = "empty") { NoPlaylists() }
        else -> items(playlists, key = { "playlist:${it.id}" }, contentType = { "playlist" }) { playlist ->
            PlaylistChoiceRow(
                name = playlist.title,
                summary = playlist.songCount?.let { pluralStringResource(AppR.plurals.nowplaying_song_count_format, it, it) }.orEmpty(),
                modifier = Modifier.clickable(role = Role.Button) { onPick(playlist) }
            ) { RemotePlaylistChoiceCover(playlist.coverUrl) }
        }
    }
}

@Composable
private fun NoPlaylists() = Text(
    stringResource(CoreCommonR.string.mod_browse_empty), Modifier.fillMaxWidth().padding(28.dp),
    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center
)
