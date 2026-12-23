package moe.ouom.neriplayer.ui.screen.mod.page

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.mod.page.ModBlock
import moe.ouom.neriplayer.mod.page.SongsBlock
import moe.ouom.neriplayer.mod.page.everyBlock
import moe.ouom.neriplayer.ui.viewmodel.mod.ModPageViewModel

/**
 * 在自己不能滚动的地方画内容块：应用页面里的一块、弹窗和底部面板。整页的用 [ModPagePane]
 *
 * 两边不留空，由外面决定留多少。长列表在这里没法边滚边画，只画前面的几十项
 */
@Composable
internal fun ModBlockColumn(
    blocks: List<ModBlock>, page: ModPageViewModel, offlineMode: Boolean, modifier: Modifier = Modifier,
    snackbar: SnackbarHostState = remember { SnackbarHostState() }
) = BoxWithConstraints(modifier.fillMaxWidth().modContent(page.link.modId)) {
    val scene = rememberPageScene(page, blocks, maxWidth, snackbar, offlineMode)
    val groups = remember(blocks) { joinedSlots(blocks) }
    CompositionLocalProvider(LocalPageInset provides 0.dp) {
        Column(Modifier.fillMaxWidth()) {
            groups.forEachIndexed { index, group ->
                val lead = group.first()
                key(lead.block.key) {
                    Column(Modifier.fillMaxWidth().padding(top = if (index == 0) 0.dp else lead.gap)) {
                        group.forEach { slot -> key(slot.block.key) { PageChild(slot.block, scene, Modifier.fillMaxWidth(), slot) } }
                    }
                }
            }
        }
    }
}

/** 只有真的变了才换一个，不然脚本每更新一次进度，看得见的每一块都要重画 */
@Composable
internal fun rememberPageScene(
    page: ModPageViewModel, blocks: List<ModBlock>, width: Dp, snackbar: SnackbarHostState, offlineMode: Boolean, list: LazyListState? = null,
    inset: Dp = PageInset
): PageScene {
    val state by page.state.collectAsStateWithLifecycle()
    val hasSongs = remember(blocks) { blocks.everyBlock().any { it is SongsBlock } }
    val songs = if (hasSongs) rememberPageSongs(page.link, snackbar, offlineMode) else null
    val scope = rememberCoroutineScope()
    val turns = remember(page) { PageTurns(scope) }
    return remember(page, state.running, offlineMode, width, songs, list, inset) {
        PageScene(page, state.running, offlineMode, width, songs, turns, list, inset)
    }
}
