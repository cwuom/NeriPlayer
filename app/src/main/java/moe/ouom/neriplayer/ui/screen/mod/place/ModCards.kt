package moe.ouom.neriplayer.ui.screen.mod.place

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.flow.filterNotNull
import moe.ouom.neriplayer.core.mod.AppMods
import moe.ouom.neriplayer.core.mod.ModPageLink
import moe.ouom.neriplayer.mod.manifest.ModSubject
import moe.ouom.neriplayer.mod.page.ModBars
import moe.ouom.neriplayer.mod.page.PlacedCard
import moe.ouom.neriplayer.mod.page.cardBlocks
import moe.ouom.neriplayer.ui.feedback.AppFeedback
import moe.ouom.neriplayer.ui.network.rememberOfflineModeState
import moe.ouom.neriplayer.ui.playback.visual.mod.LocalSongMenuMods
import moe.ouom.neriplayer.ui.playback.visual.mod.manifestIconVector
import moe.ouom.neriplayer.ui.screen.mod.page.ModBlockColumn
import moe.ouom.neriplayer.ui.screen.mod.page.rememberModPage
import moe.ouom.neriplayer.ui.screen.mod.page.shown
import moe.ouom.neriplayer.ui.screen.playlist.LocalPlaylistHeroInPane
import moe.ouom.neriplayer.ui.screen.tab.explore.exploreCollapsingHeader
import moe.ouom.neriplayer.ui.screen.tab.explore.rememberExploreCollapsingHeaderState
import moe.ouom.neriplayer.ui.screen.tab.home.SectionHeader
import moe.ouom.neriplayer.ui.screen.tab.settings.page.settingsCardFallbackColor
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.theme.NeriMotion
import moe.ouom.neriplayer.ui.theme.neriRoundedShape

/** [place] 有没有卡片，只看登记过什么，不启动脚本 */
@Composable
internal fun rememberHasModCards(place: String): Boolean = rememberPlacedCards(LocalSongMenuMods.current, place).isNotEmpty()

@Composable
private fun rememberPlacedCards(mods: AppMods?, place: String): List<PlacedCard> {
    if (mods == null) return emptyList()
    val installed by mods.manager.mods.collectAsStateWithLifecycle()
    return remember(installed, place) { ModBars.cards(installed, place) }
}

/**
 * 模组放在 [place] 的卡片，没有时什么也不画
 *
 * 画出来才去问脚本，等着、出错和没有内容时都不占地方。[about] 是这个页面说的歌单、专辑、歌手或者那首歌，
 * [modifier] 是每张卡片外面的留白，[offlineMode] 为空时自己看有没有网
 */
@Composable
internal fun ModCards(place: String, modifier: Modifier = Modifier, about: ModSubject? = null, offlineMode: Boolean? = null) =
    ModCards(place, modifier, about, offlineMode) { card, onOpen -> ModCardTitle(card.title.orEmpty(), card.modName, onOpen) }

/** [title] 画卡片的标题，在首页上和别的分区一样大 */
@Composable
private fun ModCards(
    place: String, modifier: Modifier, about: ModSubject?, offlineMode: Boolean?, title: @Composable (PlacedCard, onOpen: () -> Unit) -> Unit
) {
    val mods = LocalSongMenuMods.current ?: return
    val cards = rememberPlacedCards(mods, place)
    if (cards.isEmpty()) return
    val desk = viewModel(key = "mod-cards") { ModCardDesk() }
    val offline = offlineMode ?: rememberOfflineModeState().value
    val signIn = signInOf(about, mods)
    Column(Modifier.fillMaxWidth()) {
        cards.forEach { card ->
            val name = remember(place, card, about, signIn) { cardKey(place, card, about, signIn) }
            key(name) {
                val kept = remember(desk) { desk.of(name) { ModPageLink(card.modId, mods.manager.pageFor(card.target, about)) } }
                DisposableEffect(desk, kept) {
                    desk.hold(kept)
                    onDispose { desk.release(kept) }
                }
                CompositionLocalProvider(LocalViewModelStoreOwner provides kept) {
                    ModCardSlot(card, kept, mods, offline, modifier) { title(card) { mods.openPage(kept.link.modId, kept.link.target) } }
                }
            }
        }
    }
}

/** [about] 是哪一次登录看到的，不是模组音源里的东西时为空 */
@Composable
private fun signInOf(about: ModSubject?, mods: AppMods): Long? {
    val installed by mods.manager.mods.collectAsStateWithLifecycle()
    val source = (about as? ModSubject.Collection)?.platform ?: return null
    return installed.firstOrNull { it.id == source }?.signIn
}

/** 歌单、专辑和歌手页里的卡片。平板侧栏的底色跟着封面走，卡片自己垫一层，字才看得清 */
@Composable
internal fun ModSubjectCards(subject: ModSubject.Collection?, inset: Dp = 0.dp, offlineMode: Boolean? = null) {
    if (subject == null) return
    val around = if (!LocalPlaylistHeroInPane.current) Modifier.padding(horizontal = inset, vertical = 8.dp)
    else Modifier.padding(horizontal = 12.dp, vertical = 6.dp).clip(NeriDesign.tokens.cardShape).background(settingsCardFallbackColor).padding(12.dp)
    ModCards(subject.kind, around, subject, offlineMode)
}

@Composable
private fun ModCardSlot(card: PlacedCard, kept: KeptCard, mods: AppMods, offlineMode: Boolean, modifier: Modifier, title: @Composable () -> Unit) {
    val page = rememberModPage(kept.link, mods = mods)
    val state = page.shown()
    val blocks = remember(state.blocks) { cardBlocks(state.blocks) }
    val ready = page.available && state.ready && blocks.isNotEmpty()
    // 滚回来的时候已经有内容了，直接就在那里，不用再展开一次
    val shown = remember { MutableTransitionState(ready) }.apply { targetState = ready }
    // 收起来的那一小会儿还画着原来的内容
    var last by remember { mutableStateOf(blocks) }
    if (ready) last = blocks
    AnimatedVisibility(
        shown, enter = fadeIn(NeriMotion.smooth()) + expandVertically(NeriMotion.smooth(), Alignment.Top),
        exit = fadeOut(NeriMotion.smooth()) + shrinkVertically(NeriMotion.smooth(), Alignment.Top)
    ) {
        Column(modifier.fillMaxWidth().testTag("modCard:${card.modId}:${card.id}")) {
            CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
                if (card.title != null) title()
                ModBlockColumn(if (ready) blocks else last, page, offlineMode, Modifier.cutAt(TallestCard), rememberCardSnackbar())
            }
        }
    }
}

/** 点标题打开整页。写明是哪个模组的，不会当成应用自己的内容 */
@Composable
private fun ModCardTitle(title: String, owner: String, onOpen: () -> Unit) = Row(
    Modifier.fillMaxWidth().clip(neriRoundedShape(12.dp)).clickable(role = Role.Button, onClick = onOpen).heightIn(min = 44.dp),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)
) {
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    Text(title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
    Text(
        owner, Modifier.widthIn(max = 140.dp), color = quiet, maxLines = 1, overflow = TextOverflow.Ellipsis,
        style = MaterialTheme.typography.labelMedium
    )
    Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null, Modifier.size(20.dp), tint = quiet)
}

/** 首页的分区标题，右边写着是哪个模组的 */
@Composable
private fun ModHomeTitle(card: PlacedCard, onOpen: () -> Unit) = Row(
    Modifier.fillMaxWidth().padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)
) {
    val icon = remember(card.modIcon) { manifestIconVector(card.modIcon) } ?: Icons.Outlined.Extension
    Box(Modifier.weight(1f)) { SectionHeader(icon, card.title.orEmpty(), onOpen) }
    Text(
        card.modName, Modifier.widthIn(max = 140.dp).padding(top = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
        overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium
    )
}

/** 太高的从下面截断，里面的内容还按原来的高度排，不会被压扁 */
private fun Modifier.cutAt(height: Dp): Modifier = clipToBounds().layout { measurable, constraints ->
    val content = measurable.measure(constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity))
    layout(content.width, minOf(content.height, height.roundToPx())) { content.place(0, 0) }
}

/** 卡片没有自己放提示条的地方，收藏了一首歌这样的提示交给浮在最上层的那种 */
@Composable
private fun rememberCardSnackbar(): SnackbarHostState {
    val host = remember { SnackbarHostState() }
    LaunchedEffect(host) {
        snapshotFlow { host.currentSnackbarData }.filterNotNull().collect {
            AppFeedback.showToast(message = it.visuals.message)
            it.dismiss()
        }
    }
    return host
}

/** 首页的网格在每两项之间都留空。卡片排在最前面，这段空白从顶上的边距里扣，没有内容时看不出多了一项 */
internal fun homeGridTop(padding: Dp, spacing: Dp, hasCards: Boolean): Dp =
    if (hasCards) (padding - spacing).coerceAtLeast(0.dp) else padding

internal fun LazyGridScope.homeModCards(present: Boolean, registerKey: (String) -> String, offlineMode: Boolean) {
    if (present) item(key = registerKey("mod:cards"), span = { GridItemSpan(maxLineSpan) }, contentType = "home:mod-cards") {
        ModCards(ModCardPlaces.HOME, Modifier.padding(top = 8.dp), about = null, offlineMode) { card, onOpen -> ModHomeTitle(card, onOpen) }
    }
}

/** 放在固定标题下面的卡片跟着列表一起滚走，不占住列表的地方。[canScroll] 是列表还有没有下文，一屏放得下时不用收 */
@Composable
internal fun ModCardColumn(place: String, canScroll: () -> Boolean, content: @Composable ColumnScope.() -> Unit) {
    if (!rememberHasModCards(place)) return Column(Modifier.fillMaxSize(), content = content)
    val header = rememberExploreCollapsingHeaderState()
    val listScrolls by rememberUpdatedState(canScroll)
    val connection = remember(header) { ScrollingCards(header.connection) { listScrolls() } }
    Column(Modifier.fillMaxSize().nestedScroll(connection)) {
        Box(Modifier.fillMaxWidth().exploreCollapsingHeader(header)) {
            ModCards(place, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp))
        }
        content()
    }
}

/** 列表自己不用滚的时候卡片也不动，不然收起来以后没有办法再拉出来 */
internal class ScrollingCards(private val header: NestedScrollConnection, private val canScroll: () -> Boolean) : NestedScrollConnection {
    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset =
        if (canScroll()) header.onPreScroll(available, source) else Offset.Zero

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
        header.onPostScroll(consumed, available, source)
}

private val TallestCard = 480.dp
