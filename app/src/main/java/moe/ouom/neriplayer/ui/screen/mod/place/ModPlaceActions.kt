package moe.ouom.neriplayer.ui.screen.mod.place

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.core.mod.AppMods
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.mod.manifest.ModMenuItem
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.manifest.ModSubject
import moe.ouom.neriplayer.mod.page.ModBars
import moe.ouom.neriplayer.mod.page.PlacedButton
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.ui.playback.visual.mod.LocalSongMenuMods
import moe.ouom.neriplayer.ui.screen.mod.page.ModIconAction
import moe.ouom.neriplayer.ui.screen.mod.page.ModIconActions
import moe.ouom.neriplayer.ui.screen.mod.page.actionOf

internal class PlacedMenuItem(val modId: String, val modName: String, val item: ModMenuItem)

/** 歌单、专辑和歌手页顶栏上要放的。菜单里的操作也在这里，不用退回列表里长按 */
internal class SubjectActions(val buttons: List<PlacedButton>, val menu: List<PlacedMenuItem>) {
    val isEmpty: Boolean get() = buttons.isEmpty() && menu.isEmpty()

    /** 顶栏上只有一格给模组。单独一个按钮直接露出来，菜单里的操作要看得见文字，所以总是收起来 */
    val shown: Int get() = if (menu.isEmpty()) 1 else 0
}

internal fun subjectActions(mods: List<InstalledMod>, subject: ModSubject.Collection): SubjectActions = SubjectActions(
    ModBars.buttons(mods, ModBars.topOf(subject.kind)),
    mods.filter { it.running && it.isGranted(ModPermission.Menu) }.flatMap { mod ->
        mod.contributions.menu.filter { it.appliesTo(subject) }.map { PlacedMenuItem(mod.id, mod.manifest.name, it) }
    }
)

@Composable
internal fun RowScope.ModSubjectActions(subject: ModSubject.Collection?) {
    val mods = LocalSongMenuMods.current ?: return
    if (subject == null) return
    val installed by mods.manager.mods.collectAsStateWithLifecycle()
    val found = remember(installed, subject) { subjectActions(installed, subject) }
    if (!found.isEmpty) ModIconActions(mods.actionsOf(found, subject), found.shown)
}

private fun AppMods.actionsOf(found: SubjectActions, subject: ModSubject.Collection): List<ModIconAction> =
    found.buttons.map { actionOf(it) { subject } } + found.menu.map {
        ModIconAction(it.item.title, it.item.icon, it.modName) { runMenuItem(it.modId, it.item.id, subject) }
    }

/** 应用自己的几个按钮大小和位置都不变，剩下的地方放得下一格才有模组的 */
internal fun hasRoomForModButton(width: Dp, buttonSize: Dp, ownButtons: Int): Boolean = width >= buttonSize * (ownButtons + 1)

/** 播放页右上角最左边的一格，有好几个时收成一个菜单。[fits] 为 false 时不画，不挤应用自己的按钮 */
@Composable
internal fun ModPlayerButton(fits: Boolean, buttonSize: Dp) {
    val mods = LocalSongMenuMods.current ?: return
    if (!fits) return
    val installed by mods.manager.mods.collectAsStateWithLifecycle()
    val buttons = remember(installed) { ModBars.buttons(installed, ModBars.PLAYER) }
    if (buttons.isEmpty()) return
    Box(Modifier.size(buttonSize), Alignment.Center) {
        Row { ModIconActions(buttons.map { mods.actionOf(it, ::playingSong) }, shown = 1) }
    }
}

internal fun playingSong(): ModSubject? = PlayerManager.currentSongFlow.value?.let(ModSubject::Song)
