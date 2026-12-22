package moe.ouom.neriplayer.ui.screen.mod.editor

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.mod.authoring.icon.ModGlyph
import moe.ouom.neriplayer.mod.authoring.icon.ModIconChoice
import moe.ouom.neriplayer.mod.manifest.ModIcon
import moe.ouom.neriplayer.navigation.Destinations
import moe.ouom.neriplayer.ui.component.common.NeriChoiceChip
import moe.ouom.neriplayer.ui.playback.visual.mod.modNavSlot
import moe.ouom.neriplayer.ui.screen.mod.icon.ModIconActions
import moe.ouom.neriplayer.ui.screen.mod.icon.ModIconChooserState
import moe.ouom.neriplayer.ui.screen.mod.icon.ModIconNote
import moe.ouom.neriplayer.ui.screen.mod.icon.ModIconOrigin
import moe.ouom.neriplayer.ui.screen.mod.icon.modIconChooser
import moe.ouom.neriplayer.ui.screen.mod.icon.wide

/** 图标放在哪里。[slot] 为空是模组自己的图标 */
internal class ModIconTarget(val slot: String?, val title: Int) {
    companion object {
        val Own = ModIconTarget(null, CoreCommonR.string.mod_icon_target_own)
        val All = listOf(Own) + listOf(Destinations.Home, Destinations.Explore, Destinations.Library, Destinations.Settings)
            .map { ModIconTarget(modNavSlot(it), it.labelResId) } + ModIconTarget(ModIcon.HOME_TITLE, CoreCommonR.string.mod_icon_target_title)
    }
}

/** 挑一个图标就写进代码，上半边马上能看到改了哪里 */
@Composable
internal fun ModIconPanel(page: ModEditorPageState) {
    val viewModel = page.viewModel
    val glyphs by produceState(emptyList<ModGlyph>(), viewModel) { value = viewModel.glyphs() }
    val chooser = remember(glyphs) { ModIconChooserState(listOf(ModIconOrigin.Library, ModIconOrigin.Own), glyphs, viewModel.chinese) }
    val picked = remember { mutableStateMapOf<ModIconTarget, String>() }
    val target = page.iconTarget
    LazyVerticalGrid(
        GridCells.Adaptive(52.dp), Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        wide("targets") { ModIconTargets(target) { page.iconTarget = it } }
        wide("hint") {
            ModIconNote(stringResource(if (page.canPlaceIcon) CoreCommonR.string.mod_icon_target_hint else CoreCommonR.string.mod_icon_no_header))
        }
        modIconChooser(chooser, { picked[target] == it.key }, ModIconActions(
            onGlyph = { if (page.placeIcon(target, it.solid, ModIconChoice(it))) picked[target] = it.key },
            onOwn = { if (page.placeIcon(target, it.manifestText, ModIconChoice(it.shapes))) picked -= target }
        ))
    }
}

@Composable
private fun ModIconTargets(selected: ModIconTarget, onSelect: (ModIconTarget) -> Unit) = Row(
    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)
) {
    ModIconTarget.All.forEach { target ->
        NeriChoiceChip(target === selected, { onSelect(target) }, stringResource(target.title))
    }
}
