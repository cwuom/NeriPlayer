package moe.ouom.neriplayer.ui.screen.mod.source

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Shuffle
import androidx.compose.material3.Icon
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.mod.AppMods
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.audio.ModArtist
import moe.ouom.neriplayer.mod.audio.ModArtistPage
import moe.ouom.neriplayer.mod.audio.ModListType
import moe.ouom.neriplayer.mod.audio.listType
import moe.ouom.neriplayer.mod.manifest.ModListKind
import moe.ouom.neriplayer.ui.haptic.HapticFilledIconButton
import moe.ouom.neriplayer.ui.haptic.HapticOutlinedButton
import moe.ouom.neriplayer.ui.i18n.asString
import moe.ouom.neriplayer.ui.navigation.LocalMiniPlayerHeight
import moe.ouom.neriplayer.ui.navigation.miniplayer.MiniPlayerRevealOnPageChange
import moe.ouom.neriplayer.ui.screen.artist.CreatorButtonCorner
import moe.ouom.neriplayer.ui.screen.artist.CreatorButtonHeight
import moe.ouom.neriplayer.ui.screen.artist.CreatorButtonPadding
import moe.ouom.neriplayer.ui.screen.artist.CreatorDetailAdaptiveLayout
import moe.ouom.neriplayer.ui.screen.artist.CreatorDetailProfileCard
import moe.ouom.neriplayer.ui.screen.artist.CreatorExpandableText
import moe.ouom.neriplayer.ui.screen.artist.CreatorHeroBanner
import moe.ouom.neriplayer.ui.screen.artist.CreatorWorkTab
import moe.ouom.neriplayer.ui.screen.artist.CreatorWorkTabs
import moe.ouom.neriplayer.ui.screen.artist.ErrorBlock
import moe.ouom.neriplayer.ui.screen.artist.LoadingBlock
import moe.ouom.neriplayer.ui.screen.mod.place.ModSubjectCards
import moe.ouom.neriplayer.ui.screen.mod.place.modSubject
import moe.ouom.neriplayer.ui.theme.neriRoundedShape
import moe.ouom.neriplayer.ui.viewmodel.mod.ModArtistState
import moe.ouom.neriplayer.ui.viewmodel.mod.ModArtistViewModel
import moe.ouom.neriplayer.ui.viewmodel.mod.ModBrowseRequest
import moe.ouom.neriplayer.ui.viewmodel.mod.ModBrowseState
import moe.ouom.neriplayer.ui.viewmodel.mod.ModBrowseViewModel
import moe.ouom.neriplayer.util.media.offlineCachedImageRequest

private val ArtistInset = 20.dp
private val SplitInset = 16.dp

/** 歌手的热门歌曲怎么放。[songs] 还没取到时按钮先灰着 */
internal class ModArtistPlayer(val songs: List<SongItem>, val play: (shuffled: Boolean) -> Unit)

/** 这一页要外层接着做的事。[follow] 画关注按钮，[bar] 是标题栏右边的几个 */
internal class ModArtistActions(
    val onBack: () -> Unit,
    val rows: @Composable (SnackbarHostState) -> ModSongRows,
    val play: (songs: List<SongItem>, shuffled: Boolean) -> Unit,
    val follow: @Composable (ModArtistPage) -> Unit = {},
    val bar: @Composable RowScope.(ModArtist) -> Unit = {}
)

/** 模组音源的歌手页，排版和内置平台的歌手页一样 */
@Composable
internal fun ModArtistScreen(artist: ModArtist, actions: ModArtistActions, mods: AppMods = AppContainer.mods) {
    val key = "mod-artist:${artist.modId}:${artist.id}"
    val vm = viewModel(key = key) { ModArtistViewModel(artist, mods.catalog) }
    val owner = rememberModContentOwner(artist.modId, mods)
    LaunchedEffect(vm, owner) { vm.show(owner) }
    val now by vm.state.collectAsStateWithLifecycle()
    val state = vm.shownTo(owner, now)
    val tabs = state.page.tabs
    var selectedId by rememberSaveable(key) { mutableStateOf<String?>(null) }
    val selected = tabs.firstOrNull { it.id == selectedId } ?: tabs.firstOrNull()
    MiniPlayerRevealOnPageChange { selectedId }
    val lists = rememberModTabStates()
    val listState = lists.of(selected?.id.orEmpty()).list
    val player = rememberArtistPlayer(key, artist, tabs, mods, actions.play)
    ModListScaffold(state.page.artist.name, listState, actions.onBack, { actions.bar(this, state.page.artist) }) { snackbar ->
        val rows = actions.rows(snackbar)
        CreatorDetailAdaptiveLayout(
            tabletDevice = LocalConfiguration.current.smallestScreenWidthDp >= 600,
            miniPlayerHeight = LocalMiniPlayerHeight.current,
            profile = { ModArtistProfile(state.page, player, rows.offlineMode, actions.follow) }
        ) { split ->
            val works = selected?.let { rememberArtistWorks(key, artist, it, mods) }
            val opener = rememberModOpener(mods)
            Column(Modifier.widthIn(max = 1080.dp).fillMaxSize()) {
                if (split) ArtistTabs(tabs, selected, Modifier.padding(horizontal = SplitInset)) { selectedId = it }
                LazyColumn(
                    state = listState, modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(top = 4.dp, bottom = if (split) 16.dp else 40.dp + LocalMiniPlayerHeight.current)
                ) {
                    if (!split) {
                        item(key = "header") { ModArtistHeader(state.page, player, rows.offlineMode, actions.follow) }
                        item(key = "tabs") { ArtistTabs(tabs, selected, Modifier.padding(horizontal = ArtistInset)) { selectedId = it } }
                    }
                    if (works == null) artistPlaceholder(state, vm::load) else {
                        modItems(works.state.items, rows, opener)
                        modFooter(works.state, works.vm, CoreCommonR.string.mod_browse_empty)
                    }
                }
            }
        }
    }
}

private class ArtistWorks(val vm: ModBrowseViewModel, val state: ModBrowseState)

/** 一个标签里的列表。取过的留着，切回来不用再等 */
@Composable
private fun rememberArtistWorks(key: String, artist: ModArtist, tab: ModListKind, mods: AppMods): ArtistWorks {
    val vm = rememberModBrowse("$key:${tab.id}", mods)
    val owner = rememberModContentOwner(artist.modId, mods)
    LaunchedEffect(vm, owner) { vm.show(ModBrowseRequest.ArtistTab(artist, tab), owner) }
    return ArtistWorks(vm, vm.shownTo(owner))
}

/** 放的是第一个歌曲标签里的歌，没有这样的标签时不显示播放按钮。标签还没点开过也先取好，不然按钮一直是灰的 */
@Composable
private fun rememberArtistPlayer(
    key: String, artist: ModArtist, tabs: List<ModListKind>, mods: AppMods, play: (songs: List<SongItem>, shuffled: Boolean) -> Unit
): ModArtistPlayer? {
    val tab = tabs.firstOrNull { it.listType == ModListType.Songs } ?: return null
    val songs = rememberArtistWorks(key, artist, tab, mods).state.songs
    return remember(songs, play) { ModArtistPlayer(songs) { shuffled -> play(songs, shuffled) } }
}

private fun LazyListScope.artistPlaceholder(state: ModArtistState, onRetry: () -> Unit) {
    val error = state.error
    if (state.loading) item(key = "loading") { LoadingBlock() }
    else if (error != null) item(key = "failed") { ErrorBlock(error.asString(), onRetry) }
}

@Composable
private fun ArtistTabs(tabs: List<ModListKind>, selected: ModListKind?, modifier: Modifier, onSelect: (String) -> Unit) {
    if (tabs.size < 2) return
    CreatorWorkTabs(tabs.map { CreatorWorkTab(modKindLabel(it), modKindIcon(it.listType)) }, tabs.indexOf(selected), { onSelect(tabs[it].id) }, modifier)
}

/** 手机上的头部：大图上写着名字和几项数字，简介在下面 */
@Composable
private fun ModArtistHeader(page: ModArtistPage, player: ModArtistPlayer?, offlineMode: Boolean, follow: @Composable (ModArtistPage) -> Unit) =
    Column(Modifier.fillMaxWidth().padding(horizontal = ArtistInset).padding(top = 8.dp, bottom = 4.dp)) {
        val artist = page.artist
        CreatorHeroBanner(
            title = artist.name, subtitle = artist.detail.ifBlank { null }, summaryItems = page.facts,
            trailing = player?.let { { ArtistPlayButton(it) } }
        ) { ArtistBackdrop(page, offlineMode, Modifier.matchParentSize()) }
        ArtistButtons(page, player, follow, Modifier.padding(top = 14.dp))
        ArtistDescription(page.description, maxLines = 3)
        ModSubjectCards(artist.modSubject(), offlineMode = offlineMode)
    }

@Composable
private fun ArtistBackdrop(page: ModArtistPage, offlineMode: Boolean, modifier: Modifier) {
    val url = page.backdropUrl ?: page.artist.coverUrl ?: return
    val context = LocalContext.current
    val request = remember(context, url, offlineMode) { offlineCachedImageRequest(context = context, data = url, offlineMode = offlineMode) }
    AsyncImage(request, contentDescription = null, modifier, contentScale = ContentScale.Crop)
}

/** 平板左边的一栏 */
@Composable
private fun ModArtistProfile(
    page: ModArtistPage, player: ModArtistPlayer?, offlineMode: Boolean, follow: @Composable (ModArtistPage) -> Unit
) = Column {
    val artist = page.artist
    val facts = (listOf(artist.detail) + page.facts).filter(String::isNotBlank).joinToString(" · ")
    CreatorDetailProfileCard(artist.name, artist.coverUrl, facts, offlineMode, tabletProfile = true)
    Row(Modifier.padding(top = 14.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        ArtistButtons(page, player, follow, Modifier.weight(1f), narrow = true)
        if (player != null) ArtistPlayButton(player)
    }
    ArtistDescription(page.description, maxLines = 6)
    ModSubjectCards(artist.modSubject(), offlineMode = offlineMode)
}

@Composable
private fun ArtistPlayButton(player: ModArtistPlayer) = HapticFilledIconButton(
    onClick = { player.play(false) }, enabled = player.songs.isNotEmpty(), modifier = Modifier.size(56.dp), shape = CircleShape
) { Icon(Icons.Filled.PlayArrow, stringResource(CoreCommonR.string.player_play_all), Modifier.size(30.dp)) }

/** 关注按钮在最前面，和内置平台的位置一样。平板那一栏窄，[narrow] 时随机播放只画图标，字不会挤成两行 */
@Composable
private fun ArtistButtons(
    page: ModArtistPage, player: ModArtistPlayer?, follow: @Composable (ModArtistPage) -> Unit, modifier: Modifier = Modifier, narrow: Boolean = false
) = Row(modifier, Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
    follow(page)
    if (player != null) HapticOutlinedButton(
        onClick = { player.play(true) }, if (narrow) Modifier.size(CreatorButtonHeight) else Modifier.heightIn(min = CreatorButtonHeight),
        enabled = player.songs.isNotEmpty(), shape = neriRoundedShape(CreatorButtonCorner),
        contentPadding = if (narrow) PaddingValues(0.dp) else CreatorButtonPadding
    ) {
        val label = stringResource(CoreCommonR.string.player_shuffle_play)
        Icon(Icons.Outlined.Shuffle, contentDescription = label.takeIf { narrow }, Modifier.size(20.dp))
        if (!narrow) Text(label, Modifier.padding(start = 8.dp))
    }
}

@Composable
private fun ArtistDescription(text: String, maxLines: Int) {
    if (text.isNotBlank()) CreatorExpandableText(text, maxLines, Modifier.padding(top = 10.dp))
}
