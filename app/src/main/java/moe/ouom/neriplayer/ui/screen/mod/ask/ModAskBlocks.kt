package moe.ouom.neriplayer.ui.screen.mod.ask

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.mod.dialog.ModDialogStyle
import moe.ouom.neriplayer.mod.page.ModPageState
import moe.ouom.neriplayer.ui.component.control.CircularProgressIndicator
import moe.ouom.neriplayer.ui.feedback.NeriSnackbarHost
import moe.ouom.neriplayer.ui.i18n.asString
import moe.ouom.neriplayer.ui.network.rememberOfflineModeState
import moe.ouom.neriplayer.ui.screen.mod.page.LocalPageSongPlayer
import moe.ouom.neriplayer.ui.screen.mod.page.PageInset
import moe.ouom.neriplayer.ui.screen.mod.page.PageMessage
import moe.ouom.neriplayer.ui.screen.mod.page.PageScene
import moe.ouom.neriplayer.ui.screen.mod.page.PageSlot
import moe.ouom.neriplayer.ui.screen.mod.page.modContent
import moe.ouom.neriplayer.ui.screen.mod.page.pageBlocks
import moe.ouom.neriplayer.ui.screen.mod.page.pageSlots
import moe.ouom.neriplayer.ui.screen.mod.page.rememberPageScene
import moe.ouom.neriplayer.ui.screen.mod.page.rememberSlow
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsInlineMessage
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton
import moe.ouom.neriplayer.ui.theme.LocalHasCustomBackground
import moe.ouom.neriplayer.ui.theme.NeriMotion
import moe.ouom.neriplayer.ui.viewmodel.mod.ModPageViewModel
import moe.ouom.neriplayer.ui.viewmodel.mod.modFailureText

/** 弹窗里的内容块现在是什么情况 */
internal enum class ModAskPhase {
    Gone, Waiting, Failed, Ready;

    companion object {
        /** 已经画出来的内容，后来没能更新时也留着 */
        fun of(available: Boolean, state: ModPageState): ModAskPhase = when {
            !available -> Gone
            state.ready -> Ready
            state.error != null -> Failed
            else -> Waiting
        }
    }
}

/** 画这些内容块要用到的东西 */
internal class ModAskScene(val view: ModPageViewModel, val state: ModPageState, val slots: List<PageSlot>, val scene: PageScene)

/** [width] 是内容能用的宽度，歌曲的菜单要说的话交给 [snackbar] */
@Composable
internal fun rememberAskScene(page: ModAskPage, width: Dp, snackbar: SnackbarHostState, list: LazyListState): ModAskScene {
    val view = page.view
    val state by view.state.collectAsStateWithLifecycle()
    val offlineMode by rememberOfflineModeState()
    val slots = remember(state.blocks) { pageSlots(state.blocks) }
    return ModAskScene(view, state, slots, rememberPageScene(view, state.blocks, width, snackbar, offlineMode, list))
}

/** 和表单、列表放在同一个列表里滚动，所以几百行也只画看得见的，快翻到底时接着取 */
internal fun LazyListScope.askBlocks(shown: ModAskScene) {
    val phase = ModAskPhase.of(shown.view.available, shown.state)
    if (phase != ModAskPhase.Ready) {
        item(key = "blocks:$phase", contentType = "phase") { ModAskPhaseMessage(phase, shown.view, shown.state) }
        return
    }
    shown.state.error?.let { error ->
        item(key = "blocks:error", contentType = "error") {
            MiuixSettingsInlineMessage(
                modFailureText(error, CoreCommonR.string.mod_browse_failed).asString(), isSuccess = false,
                modifier = Modifier.padding(horizontal = PageInset, vertical = 8.dp), onClose = shown.view::dismissError
            )
        }
    }
    pageBlocks(shown.slots, shown.scene)
    item(key = "blocks:end", contentType = "end") { Box(Modifier.padding(bottom = 12.dp)) }
}

@Composable
private fun ModAskPhaseMessage(phase: ModAskPhase, view: ModPageViewModel, state: ModPageState) = when (phase) {
    ModAskPhase.Failed -> PageMessage(
        stringResource(CoreCommonR.string.mod_page_failed),
        state.error?.let { modFailureText(it, CoreCommonR.string.mod_browse_failed).asString() }.orEmpty(), Icons.Outlined.CloudOff, padding = 20.dp
    ) { MiuixSettingsTextButton(view::retry) { Text(stringResource(CoreCommonR.string.server_retry)) } }
    ModAskPhase.Gone -> PageMessage(stringResource(CoreCommonR.string.mod_page_gone), "", Icons.Outlined.Extension, padding = 20.dp)
    else -> ModAskWaiting()
}

/**
 * 量好宽度再画内容块，放歌的提示盖在最下面。面板变高变矮时有过渡
 *
 * 居中的弹窗没有：它的窗口跟着内容的大小走，系统会照着正在变的高度再量一遍，过渡的终点一直在变，永远停不下来
 */
@Composable
internal fun ModAskPageBox(state: ModAskState, page: ModAskPage, list: LazyListState, content: @Composable (ModAskScene) -> Unit) = BoxWithConstraints(
    Modifier.modContent(page.view.link.modId).fillMaxWidth().then(if (state.dialog.style == ModDialogStyle.Sheet) Modifier.animateContentSize(NeriMotion.smooth()) else Modifier),
    contentAlignment = Alignment.BottomCenter
) {
    val snackbar = remember { SnackbarHostState() }
    val player = LocalPageSongPlayer.current
    val width = maxWidth
    val colors = MaterialTheme.colorScheme
    MaterialTheme(remember(colors, state) { askColors(colors, state.dialog.style) }) {
        CompositionLocalProvider(
            LocalPageSongPlayer provides remember(page, player) { player?.let(page::player) }, LocalContentColor provides colors.onSurface,
            LocalHasCustomBackground provides false
        ) {
            // 要在里面准备，歌曲才会用上面那个先收起弹窗再放的入口
            val shown = rememberAskScene(page, width, snackbar, list)
            SideEffect { state.blocksReady = shown.view.available && shown.state.ready }
            content(shown)
        }
    }
    NeriSnackbarHost(snackbar, applyNavigationBarsPadding = false, applyImePadding = false)
}

/** 内容块的底色是照着页面的背景选的，弹窗的底色不一样，照搬过来卡片就看不出来了 */
internal fun askColors(colors: ColorScheme, style: ModDialogStyle): ColorScheme {
    if (style == ModDialogStyle.Sheet) return colors.copy(background = colors.surface)
    val ground = colors.surfaceContainerHigh
    val card = colors.onSurface.copy(alpha = 0.05f).compositeOver(ground)
    return colors.copy(background = ground, surfaceContainerLow = card, surfaceContainer = card)
}

/** 先占好一块地方，内容来了以后再长到该有的高度 */
@Composable
private fun ModAskWaiting() = Box(Modifier.fillMaxWidth().heightIn(min = 120.dp), Alignment.Center) {
    if (rememberSlow(busy = true)) CircularProgressIndicator()
}

/** 内容块自己离两边有 [PageInset]，弹窗的正文已经留过一次了，所以往两边放宽 */
internal fun Modifier.outset(by: Dp): Modifier = layout { measurable, constraints ->
    val extra = by.roundToPx() * 2
    val placeable = measurable.measure(constraints.offset(horizontal = extra))
    layout((placeable.width - extra).coerceAtLeast(constraints.minWidth), placeable.height) { placeable.place(-extra / 2, 0) }
}
