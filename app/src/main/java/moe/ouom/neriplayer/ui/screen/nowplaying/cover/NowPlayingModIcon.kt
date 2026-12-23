package moe.ouom.neriplayer.ui.screen.nowplaying.cover

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.node.Ref
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.data.model.extension.ModSongRef
import moe.ouom.neriplayer.ui.component.playback.PlaybackSourceType
import moe.ouom.neriplayer.ui.playback.visual.mod.LocalSongMenuMods
import moe.ouom.neriplayer.ui.playback.visual.mod.modIconVector
import moe.ouom.neriplayer.ui.screen.nowplaying.LocalNowPlayingPlaybackSource

/** 封面上的来源标签用音源自己的图标，没给就用通用的。切歌时和名字一样晚一点才换 */
@Composable
internal fun nowPlayingModIcon(type: PlaybackSourceType): ImageVector? {
    if (type != PlaybackSourceType.MOD) return null
    val mods by (LocalSongMenuMods.current ?: return null).manager.mods.collectAsStateWithLifecycle()
    val song by LocalNowPlayingPlaybackSource.current.currentSongFlow.collectAsStateWithLifecycle()
    val known = remember { Ref<String>() }
    song?.let(ModSongRef::from)?.let { known.value = it.modId }
    val modId = known.value
    val icon = remember(mods, modId) { mods.firstOrNull { it.id == modId }?.contributions?.source?.icon }
    return remember(icon) { icon?.let(::modIconVector) }
}
