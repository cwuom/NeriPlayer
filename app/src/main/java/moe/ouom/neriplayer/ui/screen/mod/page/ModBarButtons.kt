package moe.ouom.neriplayer.ui.screen.mod.page

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.mod.AppMods
import moe.ouom.neriplayer.core.mod.ModPageLink
import moe.ouom.neriplayer.mod.manifest.ModIcon
import moe.ouom.neriplayer.mod.manifest.ModSubject
import moe.ouom.neriplayer.mod.page.ModBars
import moe.ouom.neriplayer.mod.page.PlacedButton
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenu
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenuItem
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.haptic.HapticTextButton
import moe.ouom.neriplayer.ui.playback.visual.mod.LocalSongMenuMods
import moe.ouom.neriplayer.ui.screen.mod.rememberModIcon

/** 顶栏上的一个动作。[owner] 是哪个模组加的，页面自己的动作不用写；[badge] 为空文字时只是一个点 */
internal class ModIconAction(
    val title: String, val icon: ModIcon?, val owner: String = "", val badge: String? = null, val enabled: Boolean = true, val onClick: () -> Unit
)

/** 模组放在首页、媒体库和探索页顶栏上的按钮。只读快照，画它们不会启动脚本 */
@Composable
internal fun RowScope.ModBarButtons(place: String) {
    val mods = LocalSongMenuMods.current ?: return
    val installed by mods.manager.mods.collectAsStateWithLifecycle()
    val buttons = remember(installed, place) { ModBars.buttons(installed, place) }
    if (buttons.isNotEmpty()) ModIconActions(buttons.map { mods.actionOf(it) { null } }, shown = 2)
}

/** 点了以后打开页面或者交给脚本。[subject] 到点的时候才取，说的是按钮在哪个歌单、专辑、歌手或哪首歌的页面上 */
internal fun AppMods.actionOf(placed: PlacedButton, subject: () -> ModSubject?): ModIconAction = with(placed.button) {
    ModIconAction(title, icon, placed.modName, badge) {
        page?.let { openPage(placed.modId, it, subject()) } ?: pressBar(placed.modId, id, subject())
    }
}

/** 最多露出 [shown] 个，再多就把后面的收进菜单，应用自己的按钮不会被挤走 */
@Composable
internal fun RowScope.ModIconActions(actions: List<ModIconAction>, shown: Int) {
    val visible = if (actions.size <= shown) actions else actions.take((shown - 1).coerceAtLeast(0))
    visible.forEach { ModActionButton(it) }
    if (visible.size < actions.size) ModActionMenu(actions.drop(visible.size))
}

@Composable
private fun ModActionButton(action: ModIconAction) {
    val icon = rememberModIcon(action.icon)
    // 页面自己的动作没有图标时直接写字；别的页面上的按钮要小，用统一的图标代替
    if (icon == null && action.owner.isEmpty()) {
        HapticTextButton(onClick = action.onClick, enabled = action.enabled) { Text(action.title, maxLines = 1) }
        return
    }
    BadgedIconButton(action.onClick, action.badge, action.enabled) { spoken ->
        Icon(icon ?: Icons.Outlined.Extension, contentDescription = action.title, spoken.size(24.dp))
    }
}

/** 角标画在按钮外面：Material 的图标按钮把里面的东西裁成圆的，角标宽一点就缺一角。读屏时数字仍然跟着按钮念 */
@Composable
private fun BadgedIconButton(onClick: () -> Unit, badge: String?, enabled: Boolean = true, icon: @Composable (Modifier) -> Unit) =
    Box(contentAlignment = Alignment.Center) {
        val spoken = if (badge.isNullOrEmpty()) Modifier else Modifier.semantics { text = AnnotatedString(badge) }
        HapticIconButton(onClick, enabled = enabled) { icon(spoken) }
        if (badge != null) BadgedBox({ ModBadge(badge) }, Modifier.clearAndSetSemantics { }) { Spacer(Modifier.size(24.dp)) }
    }

/** 至少和自己一样高一样宽，字调大以后一个数字的角标还是圆的 */
@Composable
private fun ModBadge(text: String) {
    val side = with(LocalDensity.current) { MaterialTheme.typography.labelSmall.lineHeight.toDp() }
    if (text.isEmpty()) Badge() else Badge(Modifier.defaultMinSize(minWidth = side, minHeight = side)) { Text(text.take(MAX_BADGE_CHARS), maxLines = 1) }
}

@Composable
private fun ModActionMenu(actions: List<ModIconAction>) = Box {
    var open by remember { mutableStateOf(false) }
    // 应用自己的页面上往往已经有三个点了，挨着放两个一样的分不出哪个是哪个
    val placed = actions.all { it.owner.isNotEmpty() }
    // 收进菜单以后只留一个点，说明里面有东西
    BadgedIconButton({ open = true }, badge = "".takeIf { actions.any { it.badge != null } }) { spoken ->
        Icon(
            if (placed) Icons.Outlined.Extension else Icons.Filled.MoreVert,
            stringResource(if (placed) CoreCommonR.string.mod_page_title else CoreCommonR.string.cd_more_actions), spoken
        )
    }
    DropdownMenu(open, onDismissRequest = { open = false }) {
        actions.forEach { action ->
            DropdownMenuItem(
                text = { ModMenuTitle(action) },
                leadingIcon = { Icon(rememberModIcon(action.icon) ?: Icons.Outlined.Extension, contentDescription = null, Modifier.size(24.dp)) },
                enabled = action.enabled,
                onClick = {
                    open = false
                    action.onClick()
                }
            )
        }
    }
}

@Composable
private fun ModMenuTitle(action: ModIconAction) = Column(Modifier.padding(vertical = 6.dp)) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(action.title, Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis)
        action.badge?.let { ModBadge(it) }
    }
    if (action.owner.isNotEmpty()) Text(
        action.owner, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

/** 脚本要打开页面时由 [open] 来做。同时有几层时，后出现的优先 */
@Composable
internal fun ModPageOpener(open: (ModPageLink) -> Unit) {
    val screen = LocalSongMenuMods.current?.screen ?: return
    val latest by rememberUpdatedState(open)
    DisposableEffect(screen) {
        val opener = screen.onOpenPage { latest(it) }
        onDispose { opener.close() }
    }
}

private const val MAX_BADGE_CHARS = 4
