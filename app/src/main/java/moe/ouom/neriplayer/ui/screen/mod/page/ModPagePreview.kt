package moe.ouom.neriplayer.ui.screen.mod.page

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import kotlin.random.Random
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.mod.ModPageLink
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.audio.ModAlbum
import moe.ouom.neriplayer.mod.audio.ModArtist
import moe.ouom.neriplayer.mod.audio.ModCatalog
import moe.ouom.neriplayer.mod.audio.ModExploreSection
import moe.ouom.neriplayer.mod.audio.ModPlaylist
import moe.ouom.neriplayer.mod.source.ModTarget
import moe.ouom.neriplayer.ui.component.song.playFrom
import moe.ouom.neriplayer.ui.navigation.LocalMiniPlayerHeight
import moe.ouom.neriplayer.ui.navigation.modPageSourceRoute
import moe.ouom.neriplayer.ui.network.rememberOfflineModeState
import moe.ouom.neriplayer.ui.screen.mod.place.ModSubjectActions
import moe.ouom.neriplayer.ui.screen.mod.place.modSubject
import moe.ouom.neriplayer.ui.screen.mod.source.ModAlbumDetailScreen
import moe.ouom.neriplayer.ui.screen.mod.source.ModArtistActions
import moe.ouom.neriplayer.ui.screen.mod.source.ModArtistScreen
import moe.ouom.neriplayer.ui.screen.mod.source.ModListScaffold
import moe.ouom.neriplayer.ui.screen.mod.source.ModPlaylistDetailScreen
import moe.ouom.neriplayer.ui.screen.mod.source.ModSectionScreen
import moe.ouom.neriplayer.ui.screen.mod.source.ModShareButton
import moe.ouom.neriplayer.ui.screen.mod.source.ModSongRows
import moe.ouom.neriplayer.ui.screen.mod.source.rememberSignIn
import moe.ouom.neriplayer.ui.screen.mod.source.saved.ModFollowButton
import moe.ouom.neriplayer.ui.screen.server.MusicServerDialogSystemBars

/** 一个地址对应的界面：模组自己的页面，或者模组音源里的歌单、专辑、歌手和分区 */
@Composable
internal fun ModLinkScreen(link: ModPageLink, onBack: () -> Unit, offlineMode: Boolean) {
    if (!link.target.isNative) return ModPageScreen(link, onBack, offlineMode)
    val mods by AppContainer.mods.manager.mods.collectAsStateWithLifecycle()
    // 应用刚恢复时模组还没读出来，读出来再打开
    val installed = mods.any { it.id == link.modId }
    val opened = remember(link, installed) { openedInSource(link, AppContainer.mods.catalog) }
    val seenBy = rememberSignIn(link.modId, link.encode(), link.seenBy)
    val player = LocalPageSongPlayer.current
    val play = { songs: List<SongItem>, index: Int -> player?.play?.invoke(songs, index, modPageSourceRoute(link.seenBy(seenBy))) ?: Unit }
    val rows: @Composable (SnackbarHostState) -> ModSongRows = { rememberPageSongs(link, it, offlineMode) }
    when (opened) {
        null -> ModListScaffold("", rememberLazyListState(), onBack) {
            PageMessage(stringResource(CoreCommonR.string.mod_page_gone), "", Icons.Outlined.Extension, padding = 72.dp)
        }
        is OpenedInSource.Playlist -> ModPlaylistDetailScreen(opened.playlist, onBack, play, offlineMode, seenBy = seenBy)
        is OpenedInSource.Album -> ModAlbumDetailScreen(opened.album, onBack, play, offlineMode)
        is OpenedInSource.Artist -> ModArtistScreen(
            opened.artist,
            ModArtistActions(
                onBack, rows, play = { songs, shuffled -> playAll(songs, shuffled, play) },
                follow = { page -> ModFollowButton(remember(page.artist) { ModTarget.of(page.artist) }) },
                bar = { artist ->
                    ModShareButton(remember(artist) { ModTarget.of(artist) })
                    ModSubjectActions(artist.modSubject())
                }
            )
        )
        is OpenedInSource.Section -> ModSectionScreen(link.modId, opened.section, onBack, rows)
    }
}

private fun playAll(songs: List<SongItem>, shuffled: Boolean, play: (List<SongItem>, Int) -> Unit) {
    if (songs.isEmpty()) return
    PlayerManager.setShuffle(shuffled)
    playFrom(songs, if (shuffled) Random.nextInt(songs.size) else 0, play = play)
}

/** 地址里写的是音源里的哪一个 */
internal sealed interface OpenedInSource {
    data class Playlist(val playlist: ModPlaylist) : OpenedInSource
    data class Album(val album: ModAlbum) : OpenedInSource
    data class Artist(val artist: ModArtist) : OpenedInSource
    data class Section(val section: ModExploreSection) : OpenedInSource
}

internal fun openedInSource(link: ModPageLink, catalog: ModCatalog): OpenedInSource? {
    val target = link.target
    return target.playlist?.let { catalog.playlistOf(link.modId, it) }?.let(OpenedInSource::Playlist)
        ?: target.album?.let { catalog.albumOf(link.modId, it) }?.let(OpenedInSource::Album)
        ?: target.artist?.let { catalog.artistOf(link.modId, it) }?.let(OpenedInSource::Artist)
        ?: target.section?.let(ModExploreSection::of)?.let(OpenedInSource::Section)
}

/** 试看时打开的一层。各自保管内容，返回时上一层还是原来的样子 */
private class PreviewLevel(val number: Int, val link: ModPageLink) : ViewModelStoreOwner {
    override val viewModelStore = ViewModelStore()
}

/** 编辑器里打开真正的页面，从里面打开的下一页也留在这里，不会跑到编辑器后面 */
@Composable
internal fun ModPagePreview(first: ModPageLink, onClose: () -> Unit) {
    val levels = remember(first) { mutableStateListOf(PreviewLevel(0, first)) }
    DisposableEffect(levels) { onDispose { levels.forEach { it.viewModelStore.clear() } } }
    ModPageOpener { link -> if (levels.last().link != link) levels += PreviewLevel(levels.last().number + 1, link) }
    val kept = rememberSaveableStateHolder()
    val back = {
        if (levels.size == 1) onClose()
        else levels.removeAt(levels.lastIndex).let { left ->
            left.viewModelStore.clear()
            kept.removeState(left.number)
        }
    }
    val offlineMode by rememberOfflineModeState()
    Dialog(back, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        MusicServerDialogSystemBars()
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            val level = levels.last()
            kept.SaveableStateProvider(level.number) {
                CompositionLocalProvider(LocalViewModelStoreOwner provides level, LocalMiniPlayerHeight provides 0.dp) {
                    ModLinkScreen(level.link, back, offlineMode)
                }
            }
        }
    }
}
