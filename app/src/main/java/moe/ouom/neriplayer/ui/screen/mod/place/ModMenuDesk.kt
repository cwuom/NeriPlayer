package moe.ouom.neriplayer.ui.screen.mod.place

import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.IntOffset
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.mod.AppMods
import moe.ouom.neriplayer.mod.manifest.ModMenuItem
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.manifest.ModSubject
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenu
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.screen.mod.ModMenuItems
import moe.ouom.neriplayer.ui.screen.mod.modPlaylistTargets

/** 模组加在一首歌以外的菜单里的操作。[takesSongs] 是选中的歌能加进某个模组的歌单 */
internal data class ModMenuTable(val items: List<ModMenuItem>, val takesSongs: Boolean) {
    val wantsSongs: Boolean get() = takesSongs || items.any { ModSubject.SONGS in it.targets }

    fun wants(subject: ModSubject?): Boolean = when (subject) {
        null -> false
        is ModSubject.Songs -> subject.songs.isNotEmpty() && (takesSongs || items.any { it.appliesTo(subject) })
        else -> items.any { it.appliesTo(subject) }
    }
}

/** 没有模组要用时返回 null。单独一首歌的菜单一直都在，不用先知道有没有 */
internal fun modMenuTable(mods: List<InstalledMod>): ModMenuTable? {
    val items = mods.filter { it.running && it.isGranted(ModPermission.Menu) }.flatMap { it.contributions.menu }
        .filter { item -> item.targets.any { it != ModSubject.SONG } }
    val takesSongs = modPlaylistTargets(mods).isNotEmpty()
    return if (items.isEmpty() && !takesSongs) null else ModMenuTable(items, takesSongs)
}

/**
 * 长按歌单、专辑和歌手弹出来的菜单，整个应用同时只有一个
 *
 * 没有模组要用时读到的是 null，列表里一行行的点击还和原来完全一样，也不跟着模组列表刷新
 */
@Stable
internal class ModMenuDesk(private val table: ModMenuTable) {
    var subject by mutableStateOf<ModSubject?>(null)
        private set

    /** 按的那一行在屏幕上的位置，菜单挨着它展开 */
    var anchor by mutableStateOf(Rect.Zero)
        private set
    var expanded by mutableStateOf(false)
        private set

    val wantsSongs: Boolean get() = table.wantsSongs

    fun wants(subject: ModSubject?): Boolean = table.wants(subject)

    fun open(subject: ModSubject?, anchor: Rect) {
        this.subject = subject ?: return
        this.anchor = anchor
        expanded = true
    }

    /** 说的是哪一个先留着，菜单收起来的那一小会儿还要画 */
    fun close() {
        expanded = false
    }
}

internal val LocalModMenu = compositionLocalOf<ModMenuDesk?> { null }

@Composable
internal fun rememberModMenu(mods: AppMods): ModMenuDesk? {
    val table by remember(mods) { mods.manager.mods.map(::modMenuTable).distinctUntilChanged() }.collectAsStateWithLifecycle(null)
    return remember(table) { table?.let(::ModMenuDesk) }
}

private class PlacedRow {
    var at: LayoutCoordinates? = null
    fun bounds(): Rect = at?.takeIf(LayoutCoordinates::isAttached)?.boundsInRoot() ?: Rect.Zero
}

/** 和 `clickable` 一样，有模组往这一种东西的菜单里加了操作时，长按才会弹出菜单 */
@Composable
internal fun Modifier.modClickable(subject: () -> ModSubject?, role: Role? = null, onClick: () -> Unit): Modifier {
    val desk = LocalModMenu.current
    if (desk == null || !desk.wants(subject())) return clickable(role = role, onClick = onClick)
    val row = remember { PlacedRow() }
    return onPlaced { row.at = it }.combinedClickable(
        role = role, onLongClickLabel = stringResource(CoreCommonR.string.cd_more_actions), onLongClick = { desk.open(subject(), row.bounds()) },
        onClick = onClick
    )
}

/** 放在应用主题里、所有页面之上 */
@Composable
internal fun ModMenuOverlay() {
    val desk = LocalModMenu.current ?: return
    val subject = desk.subject ?: return
    val anchor = desk.anchor
    val (width, height) = with(LocalDensity.current) { anchor.width.toDp() to anchor.height.toDp() }
    Box(Modifier.offset { IntOffset(anchor.left.roundToInt(), anchor.top.roundToInt()) }.size(width, height)) {
        DropdownMenu(desk.expanded, onDismissRequest = desk::close) { ModMenuItems(subject, desk::close) }
    }
}

/** 长按已经有别的用处的地方改用三个点，没有模组要用就不画 */
@Composable
internal fun ModMoreButton(subject: () -> ModSubject?) {
    val desk = LocalModMenu.current ?: return
    val about = subject()?.takeIf(desk::wants) ?: return
    Box {
        var open by remember { mutableStateOf(false) }
        HapticIconButton({ open = true }) { Icon(Icons.Filled.MoreVert, stringResource(CoreCommonR.string.cd_more_actions)) }
        DropdownMenu(open, onDismissRequest = { open = false }) { ModMenuItems(about) { open = false } }
    }
}
