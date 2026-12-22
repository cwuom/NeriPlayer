package moe.ouom.neriplayer.ui.screen.mod

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.ui.screen.nowplaying.actions.MoreHueIndigo
import moe.ouom.neriplayer.ui.screen.nowplaying.actions.MoreOptionsGroup
import moe.ouom.neriplayer.ui.screen.nowplaying.actions.MoreOptionsItem

internal data class ModMenuEntry(val modId: String, val modName: String, val itemId: String, val title: String)

internal fun modMenuEntries(mods: List<InstalledMod>): List<ModMenuEntry> = mods
    .filter { it.running && it.isGranted(ModPermission.Menu) }
    .flatMap { mod -> mod.contributions.menu.map { ModMenuEntry(mod.id, mod.manifest.name, it.id, it.title) } }

/** 播放页更多菜单里模组添加的操作，副标题写明来自哪个模组 */
@Composable
internal fun ModMenuActions(song: SongItem, onDismissSheet: (() -> Unit) -> Unit) {
    val mods by AppContainer.mods.manager.mods.collectAsStateWithLifecycle()
    val entries = remember(mods) { modMenuEntries(mods) }
    if (entries.isEmpty()) return
    MoreOptionsGroup {
        entries.forEach { entry ->
            MoreOptionsItem(
                title = entry.title,
                icon = Icons.Outlined.Extension,
                hue = MoreHueIndigo,
                subtitle = entry.modName,
                onClick = { onDismissSheet { AppContainer.mods.runMenuItem(entry.modId, entry.itemId, song) } }
            )
        }
    }
}
