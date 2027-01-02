package moe.ouom.neriplayer.ui.screen.tab.library.roaming

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.PlaylistAdd
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.roaming.LocalRoaming
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.roaming.RoamingChoice
import moe.ouom.neriplayer.ui.component.control.CircularProgressIndicator
import moe.ouom.neriplayer.ui.component.download.rememberSongDownloaded
import moe.ouom.neriplayer.ui.component.playlist.PlaylistSelectionActions
import moe.ouom.neriplayer.ui.component.playlist.playlistSongCount
import moe.ouom.neriplayer.ui.component.playlist.selection.SelectionTools
import moe.ouom.neriplayer.ui.component.playlist.selection.SelectionTrayScaffold
import moe.ouom.neriplayer.ui.component.playlist.selection.aboveSelectionTray
import moe.ouom.neriplayer.ui.feedback.NeriSnackbarHost
import moe.ouom.neriplayer.ui.haptic.HapticFilledTonalButton
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.navigation.LocalMiniPlayerHeight
import moe.ouom.neriplayer.ui.screen.artist.CreatorDetailProfileCard
import moe.ouom.neriplayer.ui.screen.playlist.LocalArtistSongRow
import moe.ouom.neriplayer.ui.screen.playlist.selectedSongsInSourceOrder

/** 自动歌单的详情。打开期间歌单不跟着新分析的歌变，免得点歌时列表在动 */
@Composable
internal fun LocalRoamingMixScreen(
    choice: RoamingChoice,
    onBack: () -> Unit,
    onSongClick: (List<SongItem>, Int) -> Unit,
    offlineMode: Boolean
) {
    val snackbar = remember { SnackbarHostState() }
    val name = roamingChoiceLabel(choice)
    val page by rememberRoamingMixPage(choice)
    val station by LocalRoaming.station.state.collectAsStateWithLifecycle()
    val playing by PlayerManager.isPlayingFlow.collectAsStateWithLifecycle()
    val saver = rememberRoamingMixSaver(snackbar)
    LocalRoamingMixContent(
        choice = choice,
        page = page,
        saving = saver.saving,
        offlineMode = offlineMode,
        snackbar = snackbar,
        actions = RoamingMixActions(
            onBack = onBack,
            onSongClick = { index -> page?.let { onSongClick(it.songs, index) } },
            onRoam = { LocalRoaming.station.start(choice) },
            onStop = LocalRoaming.station::stop,
            onSave = { page?.let { saver.save(listOf(NamedSongs(name, it.songs))) } }
        ),
        playback = (station.mode == choice).let { RoamingMixPlayback(it, it && station.starting, playing) }
    )
}

@Immutable
internal class RoamingMixActions(
    val onBack: () -> Unit, val onSongClick: (Int) -> Unit, val onRoam: () -> Unit, val onStop: () -> Unit, val onSave: () -> Unit
)

/** 正在漫游的是不是这张歌单 */
@Immutable
internal data class RoamingMixPlayback(val active: Boolean = false, val starting: Boolean = false, val playing: Boolean = false)

/** 和其他歌单一样，长按一首歌开始多选 */
@Composable
internal fun LocalRoamingMixContent(
    choice: RoamingChoice,
    page: RoamingMixPage?,
    saving: Boolean,
    offlineMode: Boolean,
    snackbar: SnackbarHostState,
    actions: RoamingMixActions,
    playback: RoamingMixPlayback = RoamingMixPlayback()
) {
    val listState = rememberLazyListState()
    val headerGone by remember { derivedStateOf { listState.firstVisibleItemIndex > 0 } }
    val selection = rememberRoamingSelection<String>(choice)
    val selected by remember(page, selection) { derivedStateOf { selectedSongsInSourceOrder(page?.songs.orEmpty(), selection.keys) } }
    val downloads by GlobalDownloadManager.downloadPresenceVersion.collectAsStateWithLifecycle()
    SelectionTrayScaffold(
        selecting = selection.active,
        songs = { selected },
        onDone = selection::exit,
        tools = SelectionTools(),
        snackbarHost = { NeriSnackbarHost(hostState = snackbar, bottomPadding = LocalMiniPlayerHeight.current) },
        topBar = {
            // 名字在下面的大标题里，滚出去以后才换到这里
            if (!selection.active) MixTopBar(if (headerGone) roamingChoiceLabel(choice) else "", actions.onBack)
            else MixSelectionBar(selection, page?.songs.orEmpty()) { selected }
        }
    ) { padding ->
        if (page == null) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            return@SelectionTrayScaffold
        }
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(start = 8.dp, end = 8.dp, top = 8.dp, bottom = 8.dp + LocalMiniPlayerHeight.current).aboveSelectionTray(listState)
        ) {
            item(key = "roaming_mix_header") { MixHeader(choice, page, saving, offlineMode, playback, actions) }
            itemsIndexed(page.songs, key = { _, song -> song.stableKey() }, contentType = { _, _ -> "song" }) { index, song ->
                val key = song.stableKey()
                LocalArtistSongRow(
                    index = index + 1,
                    song = song,
                    selectionMode = selection.active,
                    selected = key in selection.keys,
                    downloaded = rememberSongDownloaded(song, downloads),
                    onClick = { if (selection.active) selection.toggle(key) else actions.onSongClick(index) },
                    onLongClick = { selection.hold(key) },
                    onToggleSelect = { selection.toggle(key) },
                    offlineMode = offlineMode
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MixTopBar(title: String, onBack: () -> Unit) = TopAppBar(
    title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
    navigationIcon = {
        HapticIconButton(onClick = onBack) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(CoreCommonR.string.action_back))
        }
    },
    colors = mixTopBarColors()
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MixSelectionBar(selection: RoamingSelection<String>, songs: List<SongItem>, selected: () -> List<SongItem>) = TopAppBar(
    title = { Text(pluralStringResource(AppR.plurals.common_selected_count, selection.keys.size, selection.keys.size)) },
    navigationIcon = {
        HapticIconButton(onClick = selection::exit) {
            Icon(Icons.Filled.Close, contentDescription = stringResource(CoreCommonR.string.cd_exit_select))
        }
    },
    actions = {
        PlaylistSelectionActions(
            allSelected = selection.keys.size == songs.size,
            onToggleSelectAll = { selection.toggleAll(songs.map { it.stableKey() }) },
            selectedSongs = selected
        )
    },
    colors = mixTopBarColors()
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun mixTopBarColors() = TopAppBarDefaults.topAppBarColors(
    containerColor = Color.Transparent, scrolledContainerColor = MaterialTheme.colorScheme.surface
)

/** 和歌手、合集的页头是同一种资料卡，下面左边开始漫游，右边存歌单 */
@Composable
private fun MixHeader(
    choice: RoamingChoice, page: RoamingMixPage, saving: Boolean, offlineMode: Boolean, playback: RoamingMixPlayback, actions: RoamingMixActions
) {
    val count = page.songs.size
    Column(Modifier.padding(start = 8.dp, end = 8.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        CreatorDetailProfileCard(
            title = roamingChoiceLabel(choice), coverUrl = page.cover, subtitle = playlistSongCount(count), offlineMode = offlineMode,
            artwork = if (page.cover == null) { modifier -> CoverPlaceholder(modifier) } else null
        )
        val save = stringResource(CoreCommonR.string.local_roaming_save)
        val toggles = listOf(stringResource(CoreCommonR.string.roaming_start), stringResource(CoreCommonR.string.roaming_stop))
        RoamingButtonPair(toggles + save, first = { modifier ->
            RoamingButton(playback.active, playback.starting, count > 0, actions.onRoam, actions.onStop, modifier)
        }, second = { modifier ->
            HapticFilledTonalButton(actions.onSave, modifier.heightIn(min = RoamingButtonHeight), count > 0 && !saving) {
                ButtonContent(Icons.AutoMirrored.Outlined.PlaylistAdd, save)
            }
        })
    }
}

@Composable
private fun CoverPlaceholder(modifier: Modifier) = Box(
    modifier.background(MaterialTheme.colorScheme.surfaceContainerHighest), contentAlignment = Alignment.Center
) { Icon(Icons.Outlined.LibraryMusic, contentDescription = null, Modifier.size(40.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant) }

/** 一张自动歌单此刻的歌和封面，封面和列表里那张一样 */
@Immutable
internal class RoamingMixPage(val songs: List<SongItem>, val cover: String?)

@Composable
private fun rememberRoamingMixPage(choice: RoamingChoice): State<RoamingMixPage?> = produceState<RoamingMixPage?>(null, choice) {
    value = null
    value = withContext(Dispatchers.Default) {
        val library = LocalRoaming.library
        val catalog = library.latest(choice.sources) ?: library.catalog(choice.sources).first()
        RoamingMixPage(catalog.mix(choice).songs, catalog.coverOf(choice))
    }
}
