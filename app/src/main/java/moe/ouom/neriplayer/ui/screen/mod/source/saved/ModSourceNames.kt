package moe.ouom.neriplayer.ui.screen.mod.source.saved

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.mod.source.SavedSource
import moe.ouom.neriplayer.mod.source.ModTargetKind
import moe.ouom.neriplayer.mod.store.InstalledMod

/** 音源的名字，模组已经卸载时返回 null */
internal fun modSourceName(modId: String, mods: List<InstalledMod> = AppContainer.mods.manager.mods.value): String? =
    mods.firstOrNull { it.id == modId }?.let { it.contributions.source?.name ?: it.manifest.name }

/** 收藏列表里写在歌单下面的来源，专辑另外说明 */
@Composable
internal fun modSourceLabel(saved: SavedSource): String {
    val mods by AppContainer.mods.manager.mods.collectAsStateWithLifecycle()
    val name = remember(mods, saved.modId) { modSourceName(saved.modId, mods) } ?: stringResource(CoreCommonR.string.mod_source)
    return if (saved.kind == ModTargetKind.Album) "$name · ${stringResource(CoreCommonR.string.local_song_detail_album)}" else name
}
