package moe.ouom.neriplayer.ui.screen.mod.editor

import android.content.pm.ActivityInfo
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.activity.TemporaryOrientationHost
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.ui.screen.mod.ModInstallSheet
import moe.ouom.neriplayer.ui.screen.mod.page.ModPagePreview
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
    val editing = session ?: return
    val page = remember(viewModel) { ModEditorPageState(viewModel) }
    AllowRotation()
    Dialog(page::back, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        MusicServerDialogSystemBars()
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { ModEditorPage(editing, page) }
        ModEditorDialogs(page)
    }
}

/** 手机上其他页面锁定竖屏，写代码时可以横过来看长的行。系统的旋转锁定仍然有效 */
@Composable
private fun AllowRotation() {
    val host = LocalActivity.current as? TemporaryOrientationHost ?: return
    DisposableEffect(host) {
        host.setTemporaryOrientation(ActivityInfo.SCREEN_ORIENTATION_FULL_USER)
        onDispose { host.setTemporaryOrientation(null) }
    }
}

@Composable
private fun ModEditorDialogs(page: ModEditorPageState) {
    val viewModel = page.viewModel
    val consent by viewModel.consent.collectAsStateWithLifecycle()
    consent?.let { ModInstallSheet(it, viewModel::dismissConsent) { grants -> viewModel.confirm(it, grants) } }
    page.preview?.let { ModPagePreview(it) { page.preview = null } }
    val dismiss = { page.dialog = null }
    when (page.dialog) {
        ModEditorDialog.Leave -> LeaveDialog(viewModel, dismiss)
        ModEditorDialog.Revert -> RevertDialog(viewModel, dismiss)
        ModEditorDialog.Assistant -> ModAssistantDialog(page, dismiss)
        null -> Unit
    }
}

/** 编辑页当前能用多大的地方，决定各部分怎么摆 */
internal class ModEditorLayout(width: Dp, height: Dp, val keyboardOpen: Boolean, hardwareKeyboard: Boolean) {
    /** 手机横屏又弹出了键盘，只剩几行的高度，全部留给代码 */
    val cramped = height < 260.dp

    /** 旁边放得下一整列面板 */
    val wide = width >= 720.dp && !cramped

    /** 补全列表跟着光标走。手机上会挡住代码，放在键盘上方 */
    val popup = !cramped && (width >= 600.dp || hardwareKeyboard)
    val panelWidth = if (width >= 1000.dp) 380.dp else 300.dp
}

@Composable
private fun rememberEditorLayout(width: Dp, height: Dp): ModEditorLayout {
    val configuration = LocalConfiguration.current
    val keyboardOpen = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val hardware = configuration.hasKeyboard()
    return remember(width, height, keyboardOpen, hardware) { ModEditorLayout(width, height, keyboardOpen, hardware) }
}

@Composable
internal fun ModEditorPage(session: ModEditorSession, page: ModEditorPageState) = BoxWithConstraints(
    Modifier.fillMaxSize().safeDrawingPadding()
) {
    val layout = rememberEditorLayout(maxWidth, maxHeight)
    SideEffect { page.popup = layout.popup }
    // 第一次写模组时先看引导
    LaunchedEffect(session.guided, session.load) { if (session.guided && page.panel == null) page.panel = ModPanel.Guide }
    val typing = page.focused && layout.keyboardOpen
    // 键盘占掉一半高度时，剩下的地方要用来看查找结果
    val busy = typing || page.find.focused && layout.keyboardOpen
    Row(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).fillMaxHeight()) {
            if (!layout.cramped) {
                ModEditorBar(session, page)
                ModEditorNoticeBar(page)
            }
            ModFindBar(page)
            ModCodeArea(session, page, Modifier.weight(1f).fillMaxWidth())
            if (!layout.wide && !busy) ModPanelSheet(session, page, fill = layout.keyboardOpen)
            // 旁边那一列打开以后，标签在那一列的上面
            ModEditorFooter(page, layout, typing, showTabs = !busy && !(layout.wide && page.panel != null))
        }
        if (layout.wide && page.panel != null) {
            VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            ModPanelColumn(session, page, Modifier.width(layout.panelWidth).fillMaxHeight())
        }
    }
}

@Composable
private fun ModCodeArea(session: ModEditorSession, page: ModEditorPageState, modifier: Modifier) = Box(modifier) {
    val colors = rememberCodeColors()
    val code = page.viewModel.code
    val problems = remember(code.problems) { problemMarks(code.problems) }
    // 界面重建时内容已经在 ViewModel 里，只有换了一份源码才重新装入
    var loaded by remember { mutableStateOf(-1) }
    AndroidView(
        factory = { context ->
            ModCodeView(context, page).also { view ->
                page.attach(view)
                val kept = page.viewModel.kept
                view.load(kept?.source ?: session.source, kept?.let { ModCodePosition(it.caret, it.scroll) })
                loaded = session.load
            }
        },
        update = { view ->
            view.applyColors(colors)
            if (loaded != session.load) {
                loaded = session.load
                view.load(session.source)
            }
            code.glance?.let { view.show(it.result, it.revision) }
            view.showProblems(problems)
        },
        onRelease = page::detach,
        // 滚动容器在这里不会自己裁剪，不加这一句代码会从上下两条工具栏后面透出来
        modifier = Modifier.fillMaxSize().clipToBounds()
    )
    if (page.popup) ModSuggestionPopup(page)
}

/** 面板占下半部分。面板里的输入框弹出键盘时，把地方让给面板 */
@Composable
private fun ColumnScope.ModPanelSheet(session: ModEditorSession, page: ModEditorPageState, fill: Boolean) {
    val panel = page.panel ?: return
    Surface(Modifier.fillMaxWidth().weight(if (fill) 6f else 0.9f), color = MaterialTheme.colorScheme.surfaceContainerLow) {
        ModPanelContent(panel, session, page)
    }
}

@Composable
private fun ModPanelColumn(session: ModEditorSession, page: ModEditorPageState, modifier: Modifier) = Surface(
    modifier, color = MaterialTheme.colorScheme.surfaceContainerLow
) {
    Column {
        ModPanelTabs(page, Modifier.fillMaxWidth().padding(vertical = 6.dp))
        page.panel?.let { ModPanelContent(it, session, page) }
    }
}

/** 保存的结果和报错。报错带着行号时点一下就跳过去 */
@Composable
private fun ModEditorNoticeBar(page: ModEditorPageState) {
    val notice by page.viewModel.notice.collectAsStateWithLifecycle()
    var shown by remember { mutableStateOf<ModEditorNotice?>(null) }
    val showing = notice
    LaunchedEffect(showing) { showing?.line?.let { page.showLine(it, isProblem = true) } }
    if (showing != null) shown = showing
    AnimatedVisibility(showing != null) { shown?.let { ModEditorNoticeRow(it) { line -> page.showLine(line, isProblem = true) } } }
}

@Composable
private fun ModEditorNoticeRow(notice: ModEditorNotice, onShowLine: (Int) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val jump = notice.line?.let { line -> Modifier.clickable { onShowLine(line) } } ?: Modifier
    val color = if (notice.isError) colors.onErrorContainer else colors.onSecondaryContainer
    Row(
        Modifier.fillMaxWidth().background(if (notice.isError) colors.errorContainer else colors.secondaryContainer).then(jump)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            notice.text.resolve(LocalResources.current), Modifier.weight(1f), color = color,
            style = MaterialTheme.typography.bodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis
        )
        notice.line?.let { Text(":$it", color = color, style = MaterialTheme.typography.labelLarge, fontFamily = FontFamily.Monospace) }
    }
}

@Composable
private fun LeaveDialog(viewModel: ModEditorViewModel, onDismiss: () -> Unit) = MiuixSettingsDialog(
    onDismissRequest = onDismiss,
    title = { Text(stringResource(CoreCommonR.string.mod_editor_leave_title)) },
    text = { Text(stringResource(CoreCommonR.string.mod_editor_leave_message)) },
    confirmButton = {
        MiuixSettingsButton({
            onDismiss()
            viewModel.close(keepDraft = true)
        }) { Text(stringResource(CoreCommonR.string.mod_editor_keep_draft)) }
    },
    dismissButton = {
        MiuixSettingsTextButton({
            onDismiss()
            viewModel.close(keepDraft = false)
        }) { Text(stringResource(CoreCommonR.string.mod_editor_discard)) }
    }
)

@Composable
private fun RevertDialog(viewModel: ModEditorViewModel, onDismiss: () -> Unit) = MiuixSettingsDialog(
    onDismissRequest = onDismiss,
    title = { Text(stringResource(CoreCommonR.string.mod_editor_discard_title)) },
    text = { Text(stringResource(CoreCommonR.string.mod_editor_discard_message)) },
    confirmButton = { MiuixSettingsButton(onDismiss) { Text(stringResource(CoreCommonR.string.mod_editor_keep)) } },
    dismissButton = {
        MiuixSettingsTextButton({
            onDismiss()
            viewModel.revert()
        }) { Text(stringResource(CoreCommonR.string.mod_editor_discard)) }
    }
)
