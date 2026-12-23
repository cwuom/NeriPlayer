package moe.ouom.neriplayer.ui.screen.mod.reference

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.QueueMusic
import androidx.compose.material.icons.outlined.AcUnit
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.ForkRight
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.WebAsset
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.mod.authoring.manual.ApiGroup
import moe.ouom.neriplayer.mod.authoring.manual.ApiManual
import moe.ouom.neriplayer.mod.authoring.manual.ApiTopic
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.screen.mod.ModIconTile
import moe.ouom.neriplayer.ui.screen.mod.create.CARD
import moe.ouom.neriplayer.ui.screen.mod.create.pressable
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextField

/** 先按想做的事分类，点进一类看到每个接口，再点开看它下面能做什么。[embedded] 表示在编辑器的面板里，没有自己的标题栏 */
@Composable
internal fun ModReferenceBrowser(manual: ApiManual, state: ModReferenceState, use: ModReferenceUse, embedded: Boolean, modifier: Modifier = Modifier) {
    val home = rememberLazyGridState()
    if (embedded) BackHandler(state.page() != ModReferencePage.Home) { state.back() }
    Column(modifier) {
        ModReferenceSearch(state)
        AnimatedContent(state.page(), Modifier.weight(1f).fillMaxWidth(), { pageTransition() }, label = "mod-reference") { page ->
            when (page) {
                ModReferencePage.Home -> ModReferenceGrid(home) { groups(manual, state) }
                is ModReferencePage.Group -> {
                    val group = remember(manual, page) { manual.groups.firstOrNull { it.name == page.name } }
                    val grid = rememberLazyGridState()
                    ModReferenceJump(group, state, grid)
                    ModReferenceGrid(grid) { group?.let { group(it, manual, state, use, embedded) } }
                }
                ModReferencePage.Search -> ModReferenceResults(manual, state, use)
            }
        }
    }
}

/** 从别的地方跳过来时，直接停在要看的那一条 */
@Composable
private fun ModReferenceJump(group: ApiGroup?, state: ModReferenceState, grid: LazyGridState) = LaunchedEffect(state.wanted, group) {
    val index = group?.topics?.indexOfFirst { it.name == state.wanted } ?: return@LaunchedEffect
    if (index < 0) return@LaunchedEffect
    // 最前面一项是这一类的说明
    grid.scrollToItem(index + 1)
    state.arrived()
}

private fun AnimatedContentTransitionScope<ModReferencePage>.pageTransition(): ContentTransform {
    // 边打字边搜索时不要左右晃
    val searching = targetState == ModReferencePage.Search || initialState == ModReferencePage.Search
    if (searching) return (fadeIn() togetherWith fadeOut()).using(SizeTransform(clip = false))
    val direction = if (targetState.depth > initialState.depth) 1 else -1
    return (slideInHorizontally { direction * it / SLIDE_PART } + fadeIn() togetherWith slideOutHorizontally { -direction * it / SLIDE_PART } + fadeOut())
        .using(SizeTransform(clip = false))
}

@Composable
private fun ModReferenceSearch(state: ModReferenceState) = Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), Alignment.Center) {
    MiuixSettingsTextField(
        state.query, { state.query = it }, Modifier.widthIn(max = TOPIC_WIDTH).fillMaxWidth(), singleLine = true,
        placeholder = { Text(stringResource(CoreCommonR.string.mod_reference_search)) },
        leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
        trailingIcon = if (state.query.isEmpty()) null else ({
            HapticIconButton({ state.query = "" }) { Icon(Icons.Outlined.Close, stringResource(CoreCommonR.string.settings_search_clear_query)) }
        })
    )
}

@Composable
private fun ModReferenceGrid(state: LazyGridState, content: LazyGridScope.() -> Unit) = LazyVerticalGrid(
    GridCells.Adaptive(300.dp), Modifier.fillMaxSize(), state, PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
    horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content
)

/** 一行字太长不好读，宽屏上收窄居中 */
private fun LazyGridScope.wide(key: String, content: @Composable () -> Unit) = item(key, { GridItemSpan(maxLineSpan) }) {
    Box(Modifier.fillMaxWidth(), Alignment.Center) { Box(Modifier.widthIn(max = TOPIC_WIDTH).fillMaxWidth()) { content() } }
}

@Composable
private fun ModReferenceNote(text: String) = Text(
    text, Modifier.padding(horizontal = 4.dp, vertical = 4.dp), style = MaterialTheme.typography.bodyMedium,
    color = MaterialTheme.colorScheme.onSurfaceVariant
)

// ---------- 分类 ----------

private fun LazyGridScope.groups(manual: ApiManual, state: ModReferenceState) {
    item("intro", { GridItemSpan(maxLineSpan) }) { ModReferenceNote(stringResource(CoreCommonR.string.mod_reference_intro, manual.topics.size)) }
    items(manual.groups, key = ApiGroup::name) { group -> ModReferenceGroupCard(group, manual) { state.open(group.name) } }
}

/** 这一类能做什么，里面有哪些接口，不用点进去就看得到 */
@Composable
private fun ModReferenceGroupCard(group: ApiGroup, manual: ApiManual, onOpen: () -> Unit) = Surface(
    Modifier.fillMaxWidth().pressable(CARD, onClick = onOpen), CARD, MaterialTheme.colorScheme.surfaceContainerLow
) {
    val colors = MaterialTheme.colorScheme
    val names = remember(group) { group.topics.flatMap(manual::names).distinct().joinToString("  ") }
    Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        ModIconTile(groupIcon(group.name), 44.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(group.title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                Text("${group.topics.size}", style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
            }
            Text(group.about, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            Text(
                names, style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace, color = colors.primary,
                maxLines = 2, overflow = TextOverflow.Ellipsis
            )
        }
    }
}

private fun groupIcon(name: String): ImageVector = when (name) {
    "source" -> Icons.Outlined.LibraryMusic
    "hooks" -> Icons.Outlined.ForkRight
    "menu" -> Icons.Outlined.MoreHoriz
    "pages" -> Icons.Outlined.WebAsset
    "looks" -> Icons.Outlined.Palette
    "player" -> Icons.Outlined.PlayCircle
    "audio" -> Icons.Outlined.GraphicEq
    "library" -> Icons.AutoMirrored.Outlined.QueueMusic
    "history" -> Icons.Outlined.History
    "settings" -> Icons.Outlined.Tune
    "network" -> Icons.Outlined.Language
    "storage" -> Icons.Outlined.Save
    "crypto" -> Icons.Outlined.Lock
    "app" -> Icons.Outlined.BugReport
    "js" -> Icons.Outlined.Code
    "lx" -> Icons.Outlined.AcUnit
    "header" -> Icons.Outlined.Description
    else -> Icons.Outlined.Shield
}

// ---------- 一类里的接口 ----------

private fun LazyGridScope.group(group: ApiGroup, manual: ApiManual, state: ModReferenceState, use: ModReferenceUse, embedded: Boolean) {
    wide("about") { if (embedded) ModReferenceHeading(group, state) else ModReferenceNote(group.about) }
    topics(group.topics, manual, state, use)
}

private fun LazyGridScope.topics(topics: List<ApiTopic>, manual: ApiManual, state: ModReferenceState, use: ModReferenceUse) =
    topics.forEach { topic -> wide(topic.name) { ModReferenceTopicCard(topic, manual, state, use) } }

@Composable
private fun ModReferenceHeading(group: ApiGroup, state: ModReferenceState) = Row(verticalAlignment = Alignment.CenterVertically) {
    HapticIconButton({ state.back() }) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(CoreCommonR.string.action_back)) }
    Column {
        Text(group.title, style = MaterialTheme.typography.titleMedium)
        Text(group.about, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ModReferenceResults(manual: ApiManual, state: ModReferenceState, use: ModReferenceUse) {
    val found = remember(manual, state.query) { manual.search(state.query) }
    ModReferenceGrid(rememberLazyGridState()) {
        if (found.isEmpty()) wide("none") { ModReferenceNote(stringResource(CoreCommonR.string.mod_reference_none)) }
        topics(found, manual, state, use)
    }
}

private const val SLIDE_PART = 6
private val TOPIC_WIDTH = 720.dp
