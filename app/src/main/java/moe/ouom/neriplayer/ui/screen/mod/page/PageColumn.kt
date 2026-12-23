package moe.ouom.neriplayer.ui.screen.mod.page

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.mod.page.ModBlock
import moe.ouom.neriplayer.mod.page.SongsBlock
import moe.ouom.neriplayer.ui.viewmodel.mod.ModPageViewModel

/** 在自己不能滚动的地方画内容块。只给几块短内容用，整页的用 [ModPagePane] */
@Composable
internal fun ModBlockColumn(
    blocks: List<ModBlock>, page: ModPageViewModel, offlineMode: Boolean, modifier: Modifier = Modifier,
    snackbar: SnackbarHostState = remember { SnackbarHostState() }
) = BoxWithConstraints(modifier.fillMaxWidth()) {
    val state by page.state.collectAsStateWithLifecycle()
    val slots = remember(blocks) { pageSlots(blocks) }
    val songs = if (blocks.any { it is SongsBlock }) rememberPageSongs(page.link, snackbar, offlineMode) else null
    val width = maxWidth
    val scene = remember(page, state.running, offlineMode, width, songs) { PageScene(page, state.running, offlineMode, width, songs) }
    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 2_000.dp), userScrollEnabled = false) { pageBlocks(slots, scene) }
}
