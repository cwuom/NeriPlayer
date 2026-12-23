package moe.ouom.neriplayer.ui.screen.mod

import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.PlaylistAdd
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.manifest.ModSubject
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenuItem
import moe.ouom.neriplayer.ui.playback.visual.mod.LocalSongMenuMods
import moe.ouom.neriplayer.ui.playback.visual.mod.modIconVector
import moe.ouom.neriplayer.ui.screen.nowplaying.actions.MoreOptionsGroup
import moe.ouom.neriplayer.ui.screen.nowplaying.actions.MoreOptionsItem

/** [itemId] 为空的是应用替模组音源加的“添加到歌单” */
internal data class ModMenuEntry(
    val modId: String, val modName: String, val itemId: String?, val title: String, val icon: ImageVector? = null
)

/** [subject] 是说哪首歌、哪几首歌或者哪个歌单。模组可以只在某几种东西、某些平台的内容上加菜单 */
internal fun modMenuEntries(mods: List<InstalledMod>, subject: ModSubject): List<ModMenuEntry> = mods
    .filter { it.running && it.isGranted(ModPermission.Menu) }
    .flatMap { mod ->
        mod.contributions.menu.filter { it.appliesTo(subject) }.map { item ->
            ModMenuEntry(mod.id, mod.manifest.name, item.id, item.title, item.icon?.let(::modIconVector))
        }
    }

/** 能往歌单里加歌的模组音源。要登录的先登录好，不然点了也加不进去 */
internal fun modPlaylistTargets(mods: List<InstalledMod>): List<InstalledMod> = mods.filter { mod ->
    val source = mod.contributions.source
    mod.running && mod.isGranted(ModPermission.Source) && source != null && source.supports("add") && source.supports("playlists") &&
        (source.login == null || mod.accountName != null && !mod.accountExpired)
}

/** 能加进模组歌单里的歌。歌单、专辑和歌手不是歌，没有这一项 */
private fun songsOf(subject: ModSubject): List<SongItem> = when (subject) {
    is ModSubject.Song -> listOf(subject.song)
    is ModSubject.Songs -> subject.songs
    is ModSubject.Collection -> emptyList()
}

/** 模组给 [subject] 加的操作，点了以后做什么由 [draw] 接到各自的菜单上 */
@Composable
private fun WithModMenu(subject: ModSubject, draw: @Composable (List<ModMenuEntry>, run: (ModMenuEntry) -> Unit) -> Unit) {
    val owner = LocalSongMenuMods.current ?: return
    val mods by owner.manager.mods.collectAsStateWithLifecycle()
    val resources = LocalResources.current
    val songs = songsOf(subject)
    val entries = remember(mods, subject, resources) {
        modMenuEntries(mods, subject) + modPlaylistTargets(mods).filter { songs.isNotEmpty() }.map {
            val title = resources.getString(CoreCommonR.string.mod_playlist_add, it.contributions.source?.name.orEmpty())
            ModMenuEntry(it.id, it.manifest.name, itemId = null, title, Icons.AutoMirrored.Outlined.PlaylistAdd)
        }
    }
    if (entries.isNotEmpty()) draw(entries) { entry ->
        if (entry.itemId == null) owner.editPlaylists(entry.modId) { add(entry.modId, songs) }
        else owner.runMenuItem(entry.modId, entry.itemId, subject)
    }
}

/** 播放页更多菜单里模组添加的操作，副标题写明来自哪个模组 */
@Composable
internal fun ModMenuActions(song: SongItem, onDismissSheet: (() -> Unit) -> Unit) = WithModMenu(ModSubject.Song(song)) { entries, run ->
    MoreOptionsGroup {
        entries.forEach { entry ->
            MoreOptionsItem(
                title = entry.title,
                icon = entry.icon ?: Icons.Outlined.Extension,
                subtitle = entry.modName,
                onClick = { onDismissSheet { run(entry) } }
            )
        }
    }
}

/** 列表里每首歌的下拉菜单也有同样的操作，放在应用自己的后面 */
@Composable
internal fun ModMenuItems(song: SongItem, onDismiss: () -> Unit) {
    ModLinkItems(song, onDismiss)
    ModContributedItems(ModSubject.Song(song), onDismiss)
}

/** 选中的几首歌，或者歌单、专辑和歌手的下拉菜单 */
@Composable
internal fun ModMenuItems(subject: ModSubject?, onDismiss: () -> Unit) {
    if (subject != null) ModContributedItems(subject, onDismiss)
}

@Composable
private fun ModContributedItems(subject: ModSubject, onDismiss: () -> Unit) = WithModMenu(subject) { entries, run ->
    entries.forEach { entry -> DropdownMenuItem(
        text = {
            Column {
                Text(entry.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    entry.modName, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        leadingIcon = { Icon(entry.icon ?: Icons.Outlined.Extension, contentDescription = null) },
        onClick = {
            onDismiss()
            run(entry)
        }
    ) }
}
