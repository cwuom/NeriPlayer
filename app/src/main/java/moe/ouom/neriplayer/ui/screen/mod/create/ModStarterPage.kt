package moe.ouom.neriplayer.ui.screen.mod.create

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Cable
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.mod.authoring.ModStarter
import moe.ouom.neriplayer.mod.authoring.ModStarterGroup
import moe.ouom.neriplayer.mod.pack.ModPackage
import moe.ouom.neriplayer.ui.component.mcp.ListeningMcpDialog
import moe.ouom.neriplayer.ui.component.overlay.DialogMessage
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.screen.mod.ModAvatar
import moe.ouom.neriplayer.ui.screen.mod.ModIconTile
import moe.ouom.neriplayer.ui.screen.mod.ModRow
import moe.ouom.neriplayer.ui.screen.mod.editor.ModAssistantDialog
import moe.ouom.neriplayer.ui.screen.mod.editor.packageOf
import moe.ouom.neriplayer.ui.screen.mod.editor.rememberAnswerPaster
import moe.ouom.neriplayer.ui.screen.mod.icon.wide
import moe.ouom.neriplayer.ui.screen.mod.modPermissionIcon
import moe.ouom.neriplayer.ui.screen.mod.reference.ModReferenceHost
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsButton
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsDialog
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton
import moe.ouom.neriplayer.ui.viewmodel.mod.ModCreateViewModel
import moe.ouom.neriplayer.ui.viewmodel.mod.ModEditorViewModel
import moe.ouom.neriplayer.ui.viewmodel.mod.ModUnfinished
import moe.ouom.neriplayer.ui.viewmodel.mod.nameOf

/** 滚动位置和入场动画跟着新建页走，从后面几步返回时还在原来的地方 */
internal class ModStarterPageState(val grid: LazyGridState, val entrance: ModEntrance)

/** 选一个起点：写了一半的排最前，然后按想做的事分组，最后是不用自己写的办法 */
@Composable
internal fun ModStarterPage(create: ModCreateViewModel, editor: ModEditorViewModel, state: ModStarterPageState, onStart: (String, ModPackage) -> Unit) {
    val unfinished by editor.unfinished.collectAsStateWithLifecycle()
    ModStarterGrid(create.starters, state, create::choose, unfinished = {
        if (unfinished.isNotEmpty()) wide("resume") { ModGroupTitle(CoreCommonR.string.mod_create_resume) }
        items(unfinished, key = ModUnfinished::draft) { draft ->
            ModUnfinishedCard(draft, { editor.deleteUnfinished(draft) }) {
                create.close()
                editor.resume(draft)
            }
        }
    }) { others(editor, onStart) }
}

@Composable
internal fun ModStarterGrid(
    starters: List<ModStarter>, state: ModStarterPageState, onChoose: (ModStarter) -> Unit, unfinished: LazyGridScope.() -> Unit = {},
    others: LazyGridScope.() -> Unit = {}
) {
    val groups = remember(starters) { starters.withIndex().groupBy { it.value.group } }
    LazyVerticalGrid(
        GridCells.Adaptive(300.dp), Modifier.fillMaxSize(), state.grid, PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        unfinished()
        wide("intro") { ModCreateNote(CoreCommonR.string.mod_create_intro) }
        for ((group, found) in groups) {
            wide("group:$group") { ModGroupTitle(groupTitle(group), Modifier.rise(state.entrance, found.first().index)) }
            itemsIndexed(found, key = { _, item -> item.value.key }) { _, item ->
                ModStarterCard(item.value, Modifier.rise(state.entrance, item.index)) { onChoose(item.value) }
            }
        }
        others()
    }
}

private fun groupTitle(group: ModStarterGroup): Int = when (group) {
    ModStarterGroup.Music -> CoreCommonR.string.mod_create_group_music
    ModStarterGroup.Behaviour -> CoreCommonR.string.mod_create_group_behaviour
    ModStarterGroup.Looks -> CoreCommonR.string.mod_create_group_looks
    ModStarterGroup.Empty -> CoreCommonR.string.mod_create_group_empty
}

private fun LazyGridScope.others(editor: ModEditorViewModel, onStart: (String, ModPackage) -> Unit) {
    wide("others") { ModGroupTitle(CoreCommonR.string.mod_create_other) }
    item(key = "reference") {
        var reading by rememberSaveable { mutableStateOf(false) }
        ModShortcutCard(Icons.AutoMirrored.Outlined.MenuBook, CoreCommonR.string.mod_reference, CoreCommonR.string.mod_reference_desc) { reading = true }
        if (reading) ModReferenceHost(editor, onStart) { reading = false }
    }
    item(key = "assistant") {
        var asking by remember { mutableStateOf(false) }
        ModShortcutCard(Icons.Outlined.Forum, CoreCommonR.string.mod_create_assistant, CoreCommonR.string.mod_create_assistant_desc) { asking = true }
        if (asking) ModAssistantDialog(context = null, onAnswer = { startWith(it, onStart) }) { asking = false }
    }
    item(key = "mcp") {
        var connecting by remember { mutableStateOf(false) }
        ModShortcutCard(Icons.Outlined.Cable, CoreCommonR.string.mod_create_mcp, CoreCommonR.string.mod_create_mcp_desc) { connecting = true }
        if (connecting) ListeningMcpDialog(AppContainer.settingsRepo) { connecting = false }
    }
    item(key = "paste") {
        val paste = rememberAnswerPaster { startWith(it, onStart) }
        ModShortcutCard(Icons.Outlined.ContentPaste, CoreCommonR.string.mod_create_paste, CoreCommonR.string.mod_create_paste_desc, paste)
    }
}

/** AI 的回答里没有代码时返回 false */
private fun startWith(answer: String, onStart: (String, ModPackage) -> Unit): Boolean {
    val code = packageOf(answer) ?: return false
    onStart(nameOf(code.script), code)
    return true
}

@Composable
internal fun ModCreateNote(text: Int, modifier: Modifier = Modifier) = Text(
    stringResource(text), modifier.padding(horizontal = 4.dp, vertical = 6.dp), style = MaterialTheme.typography.bodyMedium,
    color = MaterialTheme.colorScheme.onSurfaceVariant
)

@Composable
internal fun ModGroupTitle(text: Int, modifier: Modifier = Modifier) = Text(
    stringResource(text), modifier.padding(start = 4.dp, top = 10.dp), style = MaterialTheme.typography.titleMedium
)

@Composable
private fun ModShortcutCard(icon: ImageVector, title: Int, description: Int, onClick: () -> Unit) = Surface(
    Modifier.fillMaxWidth().pressable(CARD, onClick = onClick), CARD, MaterialTheme.colorScheme.surfaceContainerLow
) { ModRow(stringResource(title), description = stringResource(description), leading = { ModIconTile(icon, 44.dp) }) }

@Composable
private fun ModUnfinishedCard(draft: ModUnfinished, onDelete: () -> Unit, onOpen: () -> Unit) {
    var deleting by remember { mutableStateOf(false) }
    Surface(Modifier.fillMaxWidth().pressable(CARD, onClick = onOpen), CARD, MaterialTheme.colorScheme.surfaceContainerLow) {
        ModRow(draft.name.ifBlank { stringResource(CoreCommonR.string.mod_editor_new) }, leading = { ModIconTile(Icons.Outlined.EditNote, 44.dp) }) {
            HapticIconButton({ deleting = true }) { Icon(Icons.Outlined.DeleteOutline, stringResource(CoreCommonR.string.mod_create_delete_draft)) }
        }
    }
    if (deleting) MiuixSettingsDialog(
        onDismissRequest = { deleting = false },
        title = { Text(stringResource(CoreCommonR.string.mod_create_delete_draft)) },
        text = { DialogMessage(stringResource(CoreCommonR.string.mod_editor_discard_message)) },
        confirmButton = { MiuixSettingsButton(onDelete) { Text(stringResource(CoreCommonR.string.mod_editor_discard)) } },
        dismissButton = { MiuixSettingsTextButton({ deleting = false }) { Text(stringResource(CoreCommonR.string.action_cancel)) } }
    )
}

/** 图标、说明和需要的权限，让人在动手之前就知道做出来是什么样 */
@Composable
private fun ModStarterCard(starter: ModStarter, modifier: Modifier, onClick: () -> Unit) = Surface(
    modifier.fillMaxWidth().pressable(CARD, onClick = onClick), CARD, MaterialTheme.colorScheme.surfaceContainerLow
) {
    Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        ModAvatar(starter.manifest, 48.dp, Modifier.avatarFlight(starter.key))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(starter.manifest.name, style = MaterialTheme.typography.titleMedium)
            Text(
                starter.manifest.description, minLines = if (LocalConfiguration.current.screenWidthDp < TWO_COLUMNS_DP) 1 else 2, maxLines = 3,
                overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(Modifier.padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                starter.permissions.forEach {
                    Icon(modPermissionIcon(it), null, Modifier.size(15.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f))
                }
            }
        }
    }
}

/** 并排放时说明都占两行，同一行的卡片才一样高 */
private const val TWO_COLUMNS_DP = 644
internal val CARD = RoundedCornerShape(20.dp)
