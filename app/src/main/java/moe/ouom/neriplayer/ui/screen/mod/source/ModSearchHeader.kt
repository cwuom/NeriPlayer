package moe.ouom.neriplayer.ui.screen.mod.source

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.QueueMusic
import androidx.compose.material.icons.automirrored.outlined.TrendingUp
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.outlined.Album
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.mod.audio.ModListType
import moe.ouom.neriplayer.mod.audio.listType
import moe.ouom.neriplayer.mod.manifest.ModListKind
import moe.ouom.neriplayer.ui.screen.tab.explore.exploreHorizontalEdgeFade
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.theme.NeriMotion
import moe.ouom.neriplayer.ui.viewmodel.mod.ModSuggestViewModel

/** 现在搜的是什么，[focused] 是搜索框正在输入 */
internal class ModSearchInput(val query: String, val focused: Boolean)

/** 搜索框下面给模组标签的两排：搜哪一类，还有大家在搜什么或猜你想搜什么。选中的不是模组标签时 [tab] 为空 */
@Composable
internal fun ModSearchHeader(tab: String?, states: ModTabStates, input: ModSearchInput, onWord: (String) -> Unit) {
    if (tab == null) return
    val source = rememberModTab(tab, *ModExploreMethods)?.singleOrNull() ?: return
    val state = remember(states, tab) { states.of(tab) }
    Column(Modifier.fillMaxWidth()) {
        if (source.supports("suggest")) ModSuggestRow(source.id, input, onWord)
        UnfoldingRow(source.kinds.size > 1 && (input.focused || input.query.isNotEmpty())) {
            ModKindBar(source.kinds, state.kindOf(source)) { state.kind = it.id }
        }
    }
}

/** 下面的内容跟着这一排一起挪，不会跳 */
@Composable
private fun UnfoldingRow(visible: Boolean, row: @Composable () -> Unit) = AnimatedVisibility(
    visible, enter = expandVertically(NeriMotion.smooth()) + fadeIn(NeriMotion.smooth()), exit = shrinkVertically(NeriMotion.smooth()) + fadeOut(NeriMotion.smooth())
) { row() }

@Composable
private fun ModKindBar(kinds: List<ModListKind>, selected: ModListKind?, onSelect: (ModListKind) -> Unit) =
    ModChipRow(Modifier.fillMaxWidth().padding(top = 8.dp).testTag("mod_search_kinds")) {
        items(kinds, key = { it.id }) { kind ->
            // 只露出一半的那一个点了以后要整个露出来
            val place = remember { BringIntoViewRequester() }
            LaunchedEffect(kind == selected) { if (kind == selected) place.bringIntoView() }
            Box(Modifier.bringIntoViewRequester(place)) {
                ModChip(modKindLabel(kind), kind == selected, modKindIcon(kind.listType).takeUnless { NeriDesign.isClean }) { onSelect(kind) }
            }
        }
    }

/** 一排放不下时可以左右滑，还有没露出来的那一边慢慢变淡，不会把字切成一半 */
@Composable
internal fun ModChipRow(modifier: Modifier, content: LazyListScope.() -> Unit) {
    val state = rememberLazyListState()
    LazyRow(
        modifier.exploreHorizontalEdgeFade(state.canScrollBackward, state.canScrollForward), state,
        horizontalArrangement = Arrangement.spacedBy(8.dp), content = content
    )
}

/** 只在输入时问模组。点一个词就去搜它，搜索框失去焦点后这一排收起来 */
@Composable
private fun ModSuggestRow(
    modId: String, input: ModSearchInput, onWord: (String) -> Unit, vm: ModSuggestViewModel = viewModel(key = "mod-suggest") { ModSuggestViewModel() }
) {
    LaunchedEffect(modId, input.focused, input.query) { if (input.focused) vm.show(modId, input.query) }
    val found by vm.state.collectAsStateWithLifecycle()
    UnfoldingRow(input.focused && found.modId == modId && found.words.isNotEmpty()) {
        ModChipRow(Modifier.fillMaxWidth().padding(top = 8.dp).testTag("mod_search_words")) {
            val icon = if (found.query.isEmpty()) Icons.AutoMirrored.Outlined.TrendingUp else Icons.Outlined.Search
            items(found.words, key = { it }) { word -> ModChip(word, selected = false, icon) { onWord(word) } }
        }
    }
}

/** 模组没给名字的种类用应用自己的叫法 */
@Composable
internal fun modKindLabel(kind: ModListKind): String = kind.title ?: stringResource(modKindName(kind.listType))

internal fun modKindName(type: ModListType): Int = when (type) {
    ModListType.Songs -> CoreCommonR.string.explore_search_type_song
    ModListType.Albums -> CoreCommonR.string.artist_tab_albums
    ModListType.Artists -> CoreCommonR.string.explore_search_type_artist
    ModListType.Playlists -> CoreCommonR.string.explore_search_type_playlist
}

internal fun modKindIcon(type: ModListType): ImageVector = when (type) {
    ModListType.Songs -> Icons.Outlined.MusicNote
    ModListType.Albums -> Icons.Outlined.Album
    ModListType.Artists -> Icons.Filled.AccountCircle
    ModListType.Playlists -> Icons.AutoMirrored.Outlined.QueueMusic
}
