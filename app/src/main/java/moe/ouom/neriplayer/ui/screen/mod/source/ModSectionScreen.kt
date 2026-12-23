package moe.ouom.neriplayer.ui.screen.mod.source

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.mod.AppMods
import moe.ouom.neriplayer.mod.audio.ModExploreSection
import moe.ouom.neriplayer.ui.feedback.NeriSnackbarHost
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.navigation.LocalMiniPlayerHeight
import moe.ouom.neriplayer.ui.navigation.scrollToTopForReselect
import moe.ouom.neriplayer.ui.navigation.scrollToTopOnTitleBarTap
import moe.ouom.neriplayer.ui.screen.tab.explore.ExploreSearchContentMaxWidth
import moe.ouom.neriplayer.ui.screen.tab.explore.exploreCenteredMaxWidth
import moe.ouom.neriplayer.ui.viewmodel.mod.ModBrowseRequest

/** 探索页或首页一个分区完整的内容 */
@Composable
internal fun ModSectionScreen(
    modId: String, section: ModExploreSection, onBack: () -> Unit, rows: @Composable (SnackbarHostState) -> ModSongRows,
    mods: AppMods = AppContainer.mods
) {
    val vm = rememberModBrowse("mod-section:$modId:${section.id}", mods)
    val owner = rememberModContentOwner(modId, mods)
    LaunchedEffect(vm, owner) { vm.show(ModBrowseRequest.Section(modId, section), owner) }
    val state by vm.state.collectAsStateWithLifecycle()
    val opener = rememberModOpener(mods)
    val listState = rememberLazyListState()
    ModListScaffold(section.title, listState, onBack) { snackbar ->
        val songRows = rows(snackbar)
        LazyColumn(
            Modifier.fillMaxSize().exploreCenteredMaxWidth(ExploreSearchContentMaxWidth), listState,
            contentPadding = PaddingValues(top = 4.dp, bottom = LocalMiniPlayerHeight.current + 24.dp)
        ) {
            modItems(state.items, songRows, opener)
            modFooter(state, vm, CoreCommonR.string.mod_browse_empty)
        }
    }
}

/** 单独打开的一页列表：标题栏、内容和底部提示，和内置平台的歌手页一样 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ModListScaffold(
    title: String, listState: LazyListState, onBack: () -> Unit, actions: @Composable RowScope.() -> Unit = {},
    content: @Composable (SnackbarHostState) -> Unit
) {
    val snackbar = remember { SnackbarHostState() }
    Box(Modifier.fillMaxSize()) {
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
            Column(Modifier.fillMaxSize()) {
                TopAppBar(
                    title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    navigationIcon = {
                        HapticIconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(CoreCommonR.string.cd_back)) }
                    },
                    actions = actions,
                    modifier = Modifier.scrollToTopOnTitleBarTap { listState.scrollToTopForReselect() },
                    windowInsets = WindowInsets.statusBars,
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent)
                )
                content(snackbar)
            }
        }
        NeriSnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter), bottomPadding = LocalMiniPlayerHeight.current)
    }
}
