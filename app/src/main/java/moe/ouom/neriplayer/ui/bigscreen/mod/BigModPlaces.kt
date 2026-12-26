package moe.ouom.neriplayer.ui.bigscreen.mod

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.mod.manifest.ModSubject
import moe.ouom.neriplayer.mod.page.ModBars
import moe.ouom.neriplayer.mod.page.PlacedButton
import moe.ouom.neriplayer.ui.bigscreen.component.BigButton
import moe.ouom.neriplayer.ui.bigscreen.component.BigOptionRow
import moe.ouom.neriplayer.ui.playback.visual.mod.LocalSongMenuMods
import moe.ouom.neriplayer.ui.screen.mod.page.ModIconAction
import moe.ouom.neriplayer.ui.screen.mod.page.actionOf
import moe.ouom.neriplayer.ui.screen.mod.place.playingSong
import moe.ouom.neriplayer.ui.screen.mod.rememberModIcon

/** 模组放在 [place] 顶栏上的按钮。只读快照，画它们不会启动脚本 */
@Composable
internal fun rememberBigModButtons(place: String): List<PlacedButton> {
    val mods = LocalSongMenuMods.current ?: return emptyList()
    val installed by mods.manager.mods.collectAsStateWithLifecycle()
    return remember(installed, place) { ModBars.buttons(installed, place) }
}

@Composable
private fun actionsOf(buttons: List<PlacedButton>, subject: () -> ModSubject? = { null }): List<ModIconAction> {
    val mods = LocalSongMenuMods.current ?: return emptyList()
    return remember(buttons, mods) { buttons.map { mods.actionOf(it, subject) } }
}

/** 手机上的角标是图标上的一个小圆，大屏幕上按钮本来就有字，写在后面 */
private val ModIconAction.label: String get() = if (badge.isNullOrEmpty()) title else "$title · $badge"

/** 大屏幕没有顶栏，模组的按钮排成一行放在那一页里 */
@Composable
internal fun BigModButtons(buttons: List<PlacedButton>, modifier: Modifier = Modifier) = FlowRow(
    modifier.fillMaxWidth().focusGroup(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)
) {
    actionsOf(buttons).forEachIndexed { index, action ->
        val button = buttons[index]
        BigButton(
            action.label, action.onClick, Modifier.widthIn(max = 320.dp), icon = rememberModIcon(action.icon) ?: Icons.Rounded.Extension,
            focusKey = "mod/${button.modId}/${button.button.id}"
        )
    }
}

/** 同样的按钮，在面板和分类里一行一个，写明来自哪个模组 */
@Composable
internal fun BigModButtonRows(buttons: List<PlacedButton>, subject: () -> ModSubject? = { null }, onPicked: () -> Unit = {}) =
    actionsOf(buttons, subject).forEach { action ->
        BigOptionRow(action.label, summary = action.owner, icon = rememberModIcon(action.icon) ?: Icons.Rounded.Extension, onClick = {
            onPicked()
            action.onClick()
        })
    }

/** 播放页的更多选项里，模组放在播放页顶栏上的按钮 */
@Composable
internal fun BigModPlayerRows(onPicked: () -> Unit) = BigModButtonRows(rememberBigModButtons(ModBars.PLAYER), ::playingSong, onPicked)
