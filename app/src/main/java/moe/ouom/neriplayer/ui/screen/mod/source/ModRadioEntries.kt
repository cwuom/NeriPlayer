package moe.ouom.neriplayer.ui.screen.mod.source

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Radio
import androidx.compose.material.icons.outlined.StopCircle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.mod.AppMods
import moe.ouom.neriplayer.core.mod.source.ModRadioMode
import moe.ouom.neriplayer.core.mod.source.ModRadioStation
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModSongRef
import moe.ouom.neriplayer.ui.component.control.CircularProgressIndicator
import moe.ouom.neriplayer.ui.playback.visual.mod.LocalSongMenuMods
import moe.ouom.neriplayer.ui.screen.mod.ModIconTile
import moe.ouom.neriplayer.ui.screen.nowplaying.actions.MoreOptionsItem
import moe.ouom.neriplayer.ui.screen.tab.explore.CollectionRow
import moe.ouom.neriplayer.ui.screen.tab.explore.collectionRowLook

/** 播放页菜单里，模组平台的歌能从这首开始一直放相近的 */
@Composable
internal fun ModRadioAction(song: SongItem, offlineMode: Boolean) {
    val mods = LocalSongMenuMods.current ?: return
    val modId = remember(song) { ModSongRef.from(song)?.modId } ?: return
    ModRadioEntry(mods, ModRadioMode(modId, song), offlineMode) { playing, toggle ->
        MoreOptionsItem(
            title = stringResource(if (playing) CoreCommonR.string.roaming_stop else CoreCommonR.string.mod_play_similar),
            icon = if (playing) Icons.Outlined.StopCircle else Icons.Outlined.Radio, opensPage = false, onClick = toggle
        )
    }
}

/** 媒体库里音源自己的那一页，由平台挑歌 */
@Composable
internal fun ModRadioRow(mods: AppMods, modId: String, offlineMode: Boolean) =
    ModRadioEntry(mods, ModRadioMode(modId), offlineMode) { playing, toggle ->
        val starting = mods.sources.station.state.collectAsStateWithLifecycle().value.starting
        val look = collectionRowLook
        CollectionRow(
            look, stringResource(CoreCommonR.string.mod_play_similar_about), Modifier.clickable(role = Role.Button, onClick = toggle),
            leading = { ModIconTile(if (playing) Icons.Outlined.StopCircle else Icons.Outlined.Radio, CoverSlot, slot = look.coverShape) },
            title = { Text(stringResource(if (playing) CoreCommonR.string.roaming_stop else CoreCommonR.string.roaming_start), style = look.title) }
        ) { if (playing && starting) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) }
    }

@Composable
private fun ModRadioEntry(
    mods: AppMods, mode: ModRadioMode, offlineMode: Boolean, content: @Composable (playing: Boolean, toggle: () -> Unit) -> Unit
) {
    val installed by mods.manager.mods.collectAsStateWithLifecycle()
    val offered = remember(installed, mode) { mods.sources.radio.canStart(mode.modId, mode.seed) }
    if (!offered) return
    val station = mods.sources.station
    val state by station.state.collectAsStateWithLifecycle()
    val playing = state.mode?.modId == mode.modId
    // 离线时不开新的，已经在放的留着入口方便结束
    if (offlineMode && !playing) return
    content(playing) { station.toggle(mode, playing) }
}

internal fun ModRadioStation.toggle(mode: ModRadioMode, playing: Boolean) = if (playing) stop() else start(mode)

/** 和下面歌单的封面一样大，两边的字才对得齐 */
private val CoverSlot = 56.dp
