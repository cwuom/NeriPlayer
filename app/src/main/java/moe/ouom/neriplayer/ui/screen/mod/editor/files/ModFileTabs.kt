package moe.ouom.neriplayer.ui.screen.mod.editor.files

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.screen.mod.editor.ModEditorPageState
import moe.ouom.neriplayer.ui.theme.NeriMotion

/** 宽的窗口里，打开过的文件排成一行标签 */
@Composable
internal fun ModFileTabs(page: ModEditorPageState) {
    val desk = page.viewModel.files
    val problems = remember(page.viewModel.code.problems) { problemCounts(page.viewModel.code.problems) }
    val list = rememberLazyListState()
    LaunchedEffect(desk.open, desk.recent) { list.animateScrollToItem(desk.recent.indexOf(desk.open).coerceAtLeast(0)) }
    LazyRow(
        Modifier.fillMaxWidth().padding(vertical = 4.dp), list, horizontalArrangement = Arrangement.spacedBy(4.dp),
        contentPadding = PaddingValues(horizontal = 10.dp)
    ) {
        items(desk.recent, { it }) { path ->
            ModFileTab(
                tabTitle(path, desk.recent), ModFileLook(path == desk.open, path in desk.changed, problems[path]), fileRowMotion(),
                { page.files.open(path) }, { page.files.closeTab(path) }.takeIf { desk.recent.size > 1 }
            )
        }
    }
}

/** 名字一样的几个文件带上文件夹，才分得出谁是谁 */
internal fun tabTitle(path: String, open: List<String>): String {
    val name = path.substringAfterLast('/')
    val isAlone = open.count { it.substringAfterLast('/') == name } == 1
    return if (isAlone) name else path.split('/').takeLast(2).joinToString("/")
}

@Composable
private fun ModFileTab(title: String, look: ModFileLook, modifier: Modifier, onOpen: () -> Unit, onClose: (() -> Unit)?) {
    val colors = MaterialTheme.colorScheme
    val background by animateColorAsState(if (look.isOpen) colors.secondaryContainer else Color.Transparent, NeriMotion.smooth(), label = "tab")
    Row(
        modifier.height(36.dp).clip(CircleShape).background(background).semantics { selected = look.isOpen }
            .clickable(role = Role.Tab, onClick = onOpen).padding(start = 14.dp, end = if (onClose == null) 14.dp else 2.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        Text(
            title, Modifier.widthIn(max = 200.dp), style = MaterialTheme.typography.labelLarge, fontFamily = FontFamily.Monospace, maxLines = 1,
            overflow = TextOverflow.MiddleEllipsis, color = if (look.isOpen) colors.onSecondaryContainer else colors.onSurfaceVariant
        )
        ModFileMarks(look)
        if (onClose != null) HapticIconButton(onClose, Modifier.size(32.dp)) {
            Icon(Icons.Outlined.Close, stringResource(CoreCommonR.string.mod_file_close_tab, title), Modifier.size(15.dp), tint = colors.onSurfaceVariant)
        }
    }
}
