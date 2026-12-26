package moe.ouom.neriplayer.ui.bigscreen.mod

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.manifest.ModSubject
import moe.ouom.neriplayer.ui.bigscreen.component.BigOptionRow
import moe.ouom.neriplayer.ui.screen.mod.WithModMenu

/** 模组给一首歌加的操作，写明来自哪个模组 */
@Composable
internal fun BigModMenuRows(song: SongItem, onPicked: () -> Unit) = WithModMenu(remember(song) { ModSubject.Song(song) }) { entries, run ->
    entries.forEach { entry ->
        BigOptionRow(entry.title, summary = entry.modName, icon = entry.icon ?: Icons.Rounded.Extension, onClick = {
            onPicked()
            run(entry)
        })
    }
}
