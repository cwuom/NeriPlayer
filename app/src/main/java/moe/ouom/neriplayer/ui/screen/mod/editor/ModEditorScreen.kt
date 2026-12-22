package moe.ouom.neriplayer.ui.screen.mod.editor

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Redo
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.screen.mod.ModInstallSheet
import moe.ouom.neriplayer.ui.screen.server.MusicServerDialogSystemBars
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsButton
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsDialog
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton
import moe.ouom.neriplayer.ui.viewmodel.mod.ModEditorNotice
import moe.ouom.neriplayer.ui.viewmodel.mod.ModEditorSession
import moe.ouom.neriplayer.ui.viewmodel.mod.ModEditorViewModel

/** 有源码在编辑时，全屏盖在设置页上面 */
@Composable
internal fun ModEditorHost(viewModel: ModEditorViewModel) {
    val session by viewModel.session.collectAsStateWithLifecycle()
    val dirty by viewModel.dirty.collectAsStateWithLifecycle()
    val consent by viewModel.consent.collectAsStateWithLifecycle()
    val editing = session ?: return
    var confirming by remember { mutableStateOf(false) }
    val leave = { if (dirty) confirming = true else viewModel.close() }
    Dialog(leave, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        MusicServerDialogSystemBars()
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            ModEditorPage(editing, viewModel, dirty, leave)
        }
        consent?.let { ModInstallSheet(it, viewModel::dismissConsent) { grants -> viewModel.confirm(it, grants) } }
        if (confirming) DiscardDialog(onKeep = { confirming = false }, onDiscard = viewModel::close)
    }
}

@Composable
private fun ModEditorPage(session: ModEditorSession, viewModel: ModEditorViewModel, dirty: Boolean, onLeave: () -> Unit) {
    val notice by viewModel.notice.collectAsStateWithLifecycle()
    val saving by viewModel.saving.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var editor by remember { mutableStateOf<ModCodeView?>(null) }
    val colors = rememberCodeColors()
    LaunchedEffect(notice) { notice?.line?.let { editor?.showProblem(it) } }
    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
        ModEditorBar(
            title = session.name.ifEmpty { stringResource(CoreCommonR.string.mod_editor_new) }, dirty = dirty,
            canSave = !saving && (dirty || session.modId == null),
            onLeave = onLeave, onUndo = { editor?.undo() }, onRedo = { editor?.redo() },
            onSave = { editor?.let { viewModel.save(it.source) } }
        )
        ModEditorNoticeBar(notice) { line -> editor?.showProblem(line) }
        AndroidView(
            factory = { context ->
                ModCodeView(context, scope, viewModel::edited).apply { load(viewModel.draft ?: session.source) }.also { editor = it }
            },
            update = { it.applyColors(colors) },
            onRelease = { if (viewModel.dirty.value) viewModel.draft = it.source },
            // 滚动容器在这里不会自己裁剪，不加这一句代码会从上下两条工具栏后面透出来
            modifier = Modifier.weight(1f).fillMaxWidth().clipToBounds()
        )
        ModSymbolBar { editor?.insert(it) }
    }
}

@Composable
private fun ModEditorBar(
    title: String, dirty: Boolean, canSave: Boolean, onLeave: () -> Unit, onUndo: () -> Unit, onRedo: () -> Unit, onSave: () -> Unit
) = Row(
    Modifier.fillMaxWidth().padding(start = 4.dp, end = 12.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically
) {
    ModEditorIcon(Icons.Outlined.Close, CoreCommonR.string.action_close, onLeave)
    Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (dirty) Text(
            stringResource(CoreCommonR.string.mod_editor_unsaved), style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary
        )
    }
    ModEditorIcon(Icons.AutoMirrored.Outlined.Undo, CoreCommonR.string.mod_editor_undo, onUndo)
    ModEditorIcon(Icons.AutoMirrored.Outlined.Redo, CoreCommonR.string.mod_editor_redo, onRedo)
    MiuixSettingsButton(onSave, Modifier.padding(start = 8.dp), enabled = canSave) {
        Text(stringResource(CoreCommonR.string.mod_editor_save))
    }
}

@Composable
private fun ModEditorIcon(icon: ImageVector, description: Int, onClick: () -> Unit) =
    HapticIconButton(onClick = onClick) { Icon(icon, stringResource(description)) }

/** 保存的结果和报错。报错带着行号时点一下就跳过去 */
@Composable
private fun ModEditorNoticeBar(notice: ModEditorNotice?, onShowLine: (Int) -> Unit) {
    var shown by remember { mutableStateOf(notice) }
    if (notice != null) shown = notice
    AnimatedVisibility(notice != null) {
        val current = shown ?: return@AnimatedVisibility
        val colors = MaterialTheme.colorScheme
        val jump = current.line?.let { line -> Modifier.clickable { onShowLine(line) } } ?: Modifier
        Row(
            Modifier.fillMaxWidth().background(if (current.isError) colors.errorContainer else colors.secondaryContainer).then(jump)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically
        ) {
            val color = if (current.isError) colors.onErrorContainer else colors.onSecondaryContainer
            Text(
                current.text.resolve(LocalResources.current), Modifier.weight(1f), color = color,
                style = MaterialTheme.typography.bodySmall, maxLines = 4, overflow = TextOverflow.Ellipsis
            )
            current.line?.let { Text(":$it", color = color, style = MaterialTheme.typography.labelLarge, fontFamily = FontFamily.Monospace) }
        }
    }
}

/** 手机键盘上这些符号要切换两三次才能找到 */
@Composable
private fun ModSymbolBar(onInsert: (String) -> Unit) = Row(
    Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer).horizontalScroll(rememberScrollState())
        .padding(horizontal = 8.dp, vertical = 6.dp),
    horizontalArrangement = Arrangement.spacedBy(6.dp)
) {
    SYMBOLS.forEach { (label, text) ->
        Box(
            Modifier.height(38.dp).widthIn(min = 38.dp).clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.07f)).clickable { onInsert(text) }.padding(horizontal = 10.dp),
            contentAlignment = Alignment.Center
        ) { Text(label, style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace) }
    }
}

@Composable
private fun DiscardDialog(onKeep: () -> Unit, onDiscard: () -> Unit) = MiuixSettingsDialog(
    onDismissRequest = onKeep,
    title = { Text(stringResource(CoreCommonR.string.mod_editor_discard_title)) },
    text = { Text(stringResource(CoreCommonR.string.mod_editor_discard_message)) },
    confirmButton = { MiuixSettingsButton(onKeep) { Text(stringResource(CoreCommonR.string.mod_editor_keep)) } },
    dismissButton = { MiuixSettingsTextButton(onDiscard) { Text(stringResource(CoreCommonR.string.mod_editor_discard)) } }
)

@Composable
private fun rememberCodeColors(): ModCodeColors {
    val scheme = MaterialTheme.colorScheme
    return remember(scheme) {
        val dark = scheme.background.luminance() < 0.5f
        val styles = mapOf(
            ModCodeStyle.Comment to scheme.onSurfaceVariant.copy(alpha = 0.72f),
            ModCodeStyle.Tag to scheme.primary,
            ModCodeStyle.Text to if (dark) Color(0xFFA9CF8E) else Color(0xFF3C7A33),
            ModCodeStyle.Number to if (dark) Color(0xFFE0B070) else Color(0xFFA35A0A),
            ModCodeStyle.Keyword to if (dark) Color(0xFFC9A5E8) else Color(0xFF7A3FA0)
        )
        ModCodeColors(
            text = scheme.onBackground.toArgb(),
            gutter = scheme.onSurfaceVariant.copy(alpha = 0.5f).toArgb(),
            currentLine = scheme.onBackground.copy(alpha = 0.05f).toArgb(),
            problemLine = scheme.error.copy(alpha = 0.16f).toArgb(),
            selection = scheme.primary.copy(alpha = 0.28f).toArgb(),
            cursor = scheme.primary.toArgb(),
            styles = ModCodeStyle.entries.map { styles.getValue(it).toArgb() }.toIntArray()
        )
    }
}

private val SYMBOLS = listOf("⇥" to "  ") + "{ } ( ) [ ] = => ; : , . ' \" ` / * + - ! & | ? < > $ _ @ #".split(' ').map { it to it }
