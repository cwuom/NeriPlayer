package moe.ouom.neriplayer.ui.screen.tab.library.roaming

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.emptyFlow
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.roaming.LocalRoaming
import moe.ouom.neriplayer.core.roaming.RoamingState
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.roaming.RoamingCatalog
import moe.ouom.neriplayer.data.roaming.RoamingChoice
import moe.ouom.neriplayer.data.roaming.RoamingMix
import moe.ouom.neriplayer.data.traffic.isOfflineModeNow
import moe.ouom.neriplayer.ui.component.control.Checkbox
import moe.ouom.neriplayer.ui.component.playlist.playlistSongCount
import moe.ouom.neriplayer.ui.component.playlist.selection.SelectionTools
import moe.ouom.neriplayer.ui.component.playlist.selection.SelectionTrayHost
import moe.ouom.neriplayer.ui.component.playlist.selection.aboveSelectionTray
import moe.ouom.neriplayer.ui.haptic.HapticFeedbackEffect
import moe.ouom.neriplayer.ui.haptic.hapticClick
import moe.ouom.neriplayer.ui.navigation.LocalMiniPlayerHeight
import moe.ouom.neriplayer.ui.screen.tab.home.ContinueCardDetails
import moe.ouom.neriplayer.ui.screen.tab.home.HomeRecordCard
import moe.ouom.neriplayer.ui.screen.tab.home.SectionHeader
import moe.ouom.neriplayer.ui.screen.tab.home.homeRecordShape
import moe.ouom.neriplayer.ui.screen.tab.library.LibrarySelectionHeader
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.theme.NeriMotion
import moe.ouom.neriplayer.ui.theme.neriRoundedShape

/** 打开一个自动歌单的详情，由媒体库的宿主提供 */
internal val LocalRoamingMixOpener = staticCompositionLocalOf<(RoamingChoice) -> Unit> { {} }

/** 媒体库的漫游分区：上面是漫游卡片，下面是按心情、场景和类型自动凑成的歌单 */
@Composable
internal fun LocalRoamingTab(listState: LazyListState) {
    val openMix = LocalRoamingMixOpener.current
    val choice by LocalRoaming.choice.collectAsStateWithLifecycle()
    val state by LocalRoaming.station.state.collectAsStateWithLifecycle()
    // 看不见时不跟着重算：切到别的主标签后这一页还在，预处理又一直有新结果
    val seen = isRoamingSeen()
    val catalog by remember(choice.sources, seen) { if (seen) LocalRoaming.library.catalog(choice.sources) else emptyFlow() }
        .collectAsStateWithLifecycle(initialValue = LocalRoaming.library.latest(choice.sources))
    val playing by PlayerManager.isPlayingFlow.collectAsStateWithLifecycle()
    var sheet by rememberSaveable { mutableStateOf<RoamingSheet?>(null) }
    val actions = remember {
        LocalRoamingActions(
            onChoose = LocalRoaming::choose,
            onStart = LocalRoaming.station::start,
            onStop = LocalRoaming.station::stop,
            onPickSources = { sheet = RoamingSheet.SCOPE },
            onPrepare = { sheet = RoamingSheet.PREPARE }
        )
    }
    val saver = rememberRoamingMixSaver()
    LocalRoamingContent(choice, catalog, state, actions, listState, playing, saver) { openMix(it.copy(sources = choice.sources)) }
    sheet?.let { shown -> RoamingSheets(shown, choice, actions.onChoose) { sheet = null } }
}

/** 自动歌单和其他歌单一样，长按一个开始多选 */
@Composable
internal fun LocalRoamingContent(
    choice: RoamingChoice,
    catalog: RoamingCatalog<SongItem>?,
    state: RoamingState<RoamingChoice>,
    actions: LocalRoamingActions,
    listState: LazyListState,
    playing: Boolean = false,
    saver: RoamingMixSaver = rememberRoamingMixSaver(),
    onMixClick: (RoamingChoice) -> Unit
) {
    val mixes = catalog?.takeIf { it.ready }?.mixes.orEmpty()
    val stage = rememberRoamingStage(choice, catalog, active = state.mode != null, playing = playing)
    val selection = rememberRoamingSelection<RoamingChoice>(choice.sources)
    // 选中以后歌单可能又少了歌、凑不成了，只算还在的
    val selected by remember(mixes, selection) { derivedStateOf { mixes.filter { it.choice in selection.keys } } }
    val songs by remember(catalog, selection) { derivedStateOf { catalog?.songsIn(selection.keys).orEmpty() } }
    SelectionTrayHost(selection.active, { songs }, selection::exit, SelectionTools(), Modifier.fillMaxSize()) {
        RoamingList(choice, catalog, state, actions, listState, stage, mixes, selection, onMixClick)
        MixSelectionHeader(mixes, selected, selection, saver)
    }
}

/** 盖在最上面，列表滚到哪都看得到，开始多选时下面的歌单也不会挪位置 */
@Composable
private fun BoxScope.MixSelectionHeader(
    mixes: List<RoamingMix<SongItem>>, selected: List<RoamingMix<SongItem>>, selection: RoamingSelection<RoamingChoice>, saver: RoamingMixSaver
) = AnimatedVisibility(
    visible = selection.active,
    enter = fadeIn() + slideInVertically(NeriMotion.smooth()) { -it },
    exit = fadeOut() + slideOutVertically(NeriMotion.snappy()) { -it },
    modifier = Modifier.align(Alignment.TopCenter).padding(horizontal = 8.dp, vertical = 4.dp)
) {
    val names = selected.map { roamingChoiceLabel(it.choice) }
    Surface(shape = neriRoundedShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        LibrarySelectionHeader(
            selectedCount = selected.size,
            allSelected = selected.isNotEmpty() && selected.size == mixes.size,
            toggleEnabled = true,
            onExit = selection::exit,
            onToggleAll = { selection.toggleAll(mixes.map { it.choice }) },
            onAction = { saver.save(selected.mapIndexed { index, mix -> NamedSongs(names[index], mix.songs) }, onSaved = selection::exit) },
            modifier = Modifier,
            action = stringResource(CoreCommonR.string.local_roaming_save),
            actionEnabled = !saver.saving
        )
    }
}

@Composable
private fun RoamingList(
    choice: RoamingChoice,
    catalog: RoamingCatalog<SongItem>?,
    state: RoamingState<RoamingChoice>,
    actions: LocalRoamingActions,
    listState: LazyListState,
    stage: RoamingStage,
    mixes: List<RoamingMix<SongItem>>,
    selection: RoamingSelection<RoamingChoice>,
    onMixClick: (RoamingChoice) -> Unit
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= WideStage
        val columns = (maxWidth / RecordWidth).toInt().coerceIn(1, MAX_COLUMNS)
        val rows = remember(mixes, columns) { mixes.chunked(columns) }
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp + LocalMiniPlayerHeight.current)
                .aboveSelectionTray(listState),
            verticalArrangement = Arrangement.spacedBy(RecordGap),
            modifier = Modifier.fillMaxSize()
        ) {
            item(key = "roaming_card") { LocalRoamingCard(choice, catalog, state, actions, stage, wide = wide) }
            if (rows.isNotEmpty()) item(key = "roaming_mixes_title") {
                // 位置不做动画：卡片长高时要紧跟着往下走，慢一步就被卡片盖住
                Box(Modifier.animateItem(placementSpec = null).padding(top = NeriDesign.tokens.sectionSpacing - RecordGap).semantics { heading() }) {
                    SectionHeader(Icons.Outlined.LibraryMusic, stringResource(CoreCommonR.string.local_roaming_mixes))
                }
            }
            itemsIndexed(rows, key = { index, _ -> "roaming_mixes_$index" }, contentType = { _, _ -> "mixes" }) { _, row ->
                RecordRow(row, columns, { catalog?.coverOf(it) }, selection, Modifier.animateItem(placementSpec = null), onMixClick)
            }
        }
    }
}

/** 从这么宽起，卡片改成左右两半 */
private val WideStage = 640.dp
private val RecordWidth = 170.dp
private val RecordGap = 10.dp
private const val MAX_COLUMNS = 5

@Composable
private fun RecordRow(
    mixes: List<RoamingMix<SongItem>>, columns: Int, coverOf: (RoamingChoice) -> String?, selection: RoamingSelection<RoamingChoice>,
    modifier: Modifier, onMixClick: (RoamingChoice) -> Unit
) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(RecordGap)) {
        for (mix in mixes) key(mix.choice) {
            RoamingRecord(
                mix, coverOf(mix.choice), selected = (mix.choice in selection.keys).takeIf { selection.active }, modifier = Modifier.weight(1f),
                onHold = { selection.hold(mix.choice) }, onClick = { if (selection.active) selection.toggle(mix.choice) else onMixClick(mix.choice) }
            )
        }
        // 最后一行没排满时，每张还是一样宽
        repeat(columns - mixes.size) { Spacer(Modifier.weight(1f)) }
    }
}

/** 和首页继续播放的歌单是同一种卡片。[selected] 为空是不在多选 */
@Composable
private fun RoamingRecord(
    mix: RoamingMix<SongItem>, cover: String?, selected: Boolean?, modifier: Modifier, onHold: () -> Unit, onClick: () -> Unit
) {
    val context = LocalContext.current
    val interactions = remember { MutableInteractionSource() }
    val offline = remember(context) { context.isOfflineModeNow() }
    val picked by animateFloatAsState(if (selected == true) SELECTED_ALPHA else 0f, NeriMotion.smooth(), label = "roaming-record-picked")
    val tint = MaterialTheme.colorScheme.primary
    Box(
        modifier.clip(homeRecordShape())
            .drawWithContent { drawContent(); drawRect(tint, alpha = picked.coerceIn(0f, 1f)) }
            .then(if (selected == null) Modifier else Modifier.semantics { toggleableState = ToggleableState(selected) })
            .combinedClickable(
                interactions, LocalIndication.current, role = if (selected == null) Role.Button else Role.Checkbox,
                onLongClick = onHold, onClick = hapticClick(context, HapticFeedbackEffect.Click, onClick)
            )
    ) {
        HomeRecordCard(cover, offline, interactions) {
            ContinueCardDetails(roamingChoiceLabel(mix.choice), playlistSongCount(mix.size), Modifier.weight(1f))
            AnimatedVisibility(selected != null, enter = fadeIn() + expandHorizontally(), exit = fadeOut() + shrinkHorizontally()) {
                Checkbox(checked = selected == true, onCheckedChange = null)
            }
        }
    }
}

private const val SELECTED_ALPHA = 0.14f
