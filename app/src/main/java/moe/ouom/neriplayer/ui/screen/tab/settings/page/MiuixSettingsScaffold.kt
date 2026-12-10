package moe.ouom.neriplayer.ui.screen.tab.settings.page

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import moe.ouom.neriplayer.ui.theme.LocalHasCustomBackground
import moe.ouom.neriplayer.ui.theme.NeriDesign
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.geometry.Rect
import kotlinx.coroutines.delay
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.ui.navigation.LocalMiniPlayerHeight
import moe.ouom.neriplayer.ui.navigation.scrollMainTabToTop
import moe.ouom.neriplayer.ui.navigation.scrollToTopForReselect
import moe.ouom.neriplayer.ui.navigation.scrollToTopOnTitleBarTap
import moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassRole
import moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassSurface
import moe.ouom.neriplayer.ui.effect.glass.LocalAdvancedGlassBackdropRegistrationEnabled
import moe.ouom.neriplayer.ui.effect.glass.LocalAdvancedGlassController
import moe.ouom.neriplayer.ui.screen.tab.settings.navigation.SettingsPageTransitionHost
import moe.ouom.neriplayer.ui.util.currentWindowWidthDp
import moe.ouom.neriplayer.ui.util.shouldAllowCollapsingTopAppBar
import kotlin.time.Duration.Companion.milliseconds

private val MiuixCardShape = RoundedCornerShape(24.dp)
private val MiuixHighlightShape = RoundedCornerShape(18.dp)
private val MiuixSettingsContentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp)
private val MiuixPageRowPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)
private val MiuixSettingsTabletMaxWidth = 920.dp

internal const val SETTINGS_SPLIT_NAVIGATION_PANE_TAG = "settings-split-navigation-pane"
internal const val SETTINGS_SPLIT_DETAIL_PANE_TAG = "settings-split-detail-pane"

internal fun settingsPageRowTestTag(page: SettingsPage): String = "settings-page-row-${page.name}"

private val settingsCardShape: Shape
    @Composable get() = if (NeriDesign.isClean) NeriDesign.tokens.groupShape else MiuixCardShape

/** Opaque tonal cards on a plain canvas; both styles turn translucent only over a custom background */
internal val settingsCardFallbackColor: Color
    @Composable get() {
        val overImage = LocalHasCustomBackground.current
        return if (NeriDesign.isClean) {
            MaterialTheme.colorScheme.surfaceContainerLow.copy(
                alpha = if (overImage) CleanCardOverBackgroundAlpha else 1f
            )
        } else {
            MaterialTheme.colorScheme.surfaceContainer.copy(
                alpha = if (overImage) MaterialCardOverBackgroundAlpha else 1f
            )
        }
    }

private val settingsCardTintColor: Color
    @Composable get() = if (NeriDesign.isClean) {
        MaterialTheme.colorScheme.surfaceContainerLow
    } else {
        MaterialTheme.colorScheme.surfaceContainer
    }

/** Glass only earns its cost over a custom background; on a plain canvas it reads as a flat tint anyway */
private val settingsCardGlassEnabled: Boolean
    @Composable get() = LocalHasCustomBackground.current

private const val MaterialCardOverBackgroundAlpha = 0.82f
private const val CleanCardOverBackgroundAlpha = 0.66f

internal val settingsListSpacing: Dp
    @Composable get() = 16.dp

@Composable
private fun settingsHorizontalPadding(isTabletLayout: Boolean): Dp = when {
    isTabletLayout -> 28.dp
    NeriDesign.isClean -> 16.dp
    else -> 18.dp
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MiuixSettingsHomeScaffold(
    listState: LazyListState,
    topAppBarState: TopAppBarState,
    title: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    content: LazyListScope.() -> Unit
) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(
        state = topAppBarState,
        // follow the finger and stay put; a release snap reads as an unwanted bounce
        snapAnimationSpec = null,
        canScroll = {
            shouldAllowCollapsingTopAppBar(
                canScrollForward = listState.canScrollForward,
                canScrollBackward = listState.canScrollBackward,
                collapsedFraction = topAppBarState.collapsedFraction
            )
        }
    )
    val showExpandedTitleMask = scrollBehavior.state.collapsedFraction < 0.5f
    val miniPlayerHeight = LocalMiniPlayerHeight.current
    val isTabletLayout = currentWindowWidthDp() >= 720.dp
    val horizontalPadding = settingsHorizontalPadding(isTabletLayout)

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Transparent)
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = Color.Transparent,
        // 底部避让由导航宿主和列表留白负责，滚动视口应延伸到系统导航区
        contentWindowInsets = ScaffoldDefaults.contentWindowInsets.only(
            WindowInsetsSides.Top + WindowInsetsSides.Horizontal
        ),
        topBar = {
            LargeTopAppBar(
                title = {
                    // large top app bars compose both title slots, but only one is visible
                    val isExpandedTitleSlot = LocalTextStyle.current.fontSize.value > 24f
                    CompositionLocalProvider(
                        LocalAdvancedGlassBackdropRegistrationEnabled provides
                            if (isExpandedTitleSlot) {
                                showExpandedTitleMask
                            } else {
                                !showExpandedTitleMask
                            }
                    ) {
                        title()
                    }
                },
                modifier = Modifier.scrollToTopOnTitleBarTap {
                    scrollMainTabToTop(topAppBarState) { listState.scrollToTopForReselect() }
                },
                scrollBehavior = scrollBehavior,
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Transparent,
                    scrolledContainerColor = Color.Transparent
                )
            )
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            LazyColumn(
                modifier = Modifier
                    .widthIn(max = MiuixSettingsTabletMaxWidth)
                    .fillMaxSize(),
                state = listState,
                contentPadding = PaddingValues(
                    start = horizontalPadding,
                    end = horizontalPadding,
                    top = 10.dp,
                    bottom = 18.dp + miniPlayerHeight
                ),
                verticalArrangement = Arrangement.spacedBy(settingsListSpacing),
                content = content
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun Modifier.settingsHighlightTarget(
    targetId: String,
    highlightTargetId: String?,
    highlightPulse: Int,
    onHighlightFinished: (() -> Unit)? = null
): Modifier {
    val highlighted = targetId == highlightTargetId && highlightPulse > 0
    val bringIntoViewRequester = remember { BringIntoViewRequester() }
    var highlightActive by remember(targetId) { mutableStateOf(false) }
    var targetSize by remember { mutableStateOf(IntSize.Zero) }
    val density = LocalDensity.current
    // the floating mini player covers the list bottom, so keep the target clear of it
    val bottomClearancePx = with(density) { (LocalMiniPlayerHeight.current + 24.dp).toPx() }
    val topClearancePx = with(density) { 16.dp.toPx() }

    LaunchedEffect(highlighted, highlightPulse) {
        if (!highlighted) {
            highlightActive = false
            return@LaunchedEffect
        }
        repeat(2) {
            bringIntoViewRequester.bringIntoView(
                Rect(
                    left = 0f,
                    top = -topClearancePx,
                    right = targetSize.width.toFloat(),
                    bottom = targetSize.height + bottomClearancePx
                )
            )
            withFrameNanos { }
        }
        delay(80.milliseconds)
        repeat(4) { index ->
            highlightActive = index % 2 == 0
            delay(180.milliseconds)
        }
        highlightActive = false
        onHighlightFinished?.invoke()
    }

    val highlightColor by animateColorAsState(
        targetValue = if (highlightActive) {
            MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)
        } else {
            Color.Transparent
        },
        label = "settings_item_highlight"
    )

    return this
        .onSizeChanged { targetSize = it }
        .bringIntoViewRequester(bringIntoViewRequester)
        .clip(MiuixHighlightShape)
        .background(highlightColor)
}

@Composable
internal fun MiuixSettingsSectionIntro(
    title: String,
    description: String? = null,
    modifier: Modifier = Modifier
) {
    val clean = NeriDesign.isClean
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 16.dp, top = if (clean) 12.dp else 10.dp, end = 16.dp, bottom = 6.dp),
        verticalArrangement = Arrangement.spacedBy(if (clean) 3.dp else 2.dp)
    ) {
        Text(
            text = title,
            style = if (clean) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleSmall,
            color = if (clean) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.primary
        )
        if (description != null) {
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = if (clean) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.primary.copy(alpha = 0.76f)
                }
            )
        }
    }
}

@Composable
internal fun MiuixSettingsPageGroupCard(
    pages: List<SettingsPage>,
    onPageClick: (SettingsPage) -> Unit,
    modifier: Modifier = Modifier,
    selectedPage: SettingsPage? = null
) {
    if (pages.isEmpty()) {
        return
    }

    val clean = NeriDesign.isClean
    val fallbackColor = settingsCardFallbackColor
    val cardShape = settingsCardShape

    ElevatedCard(
        modifier = modifier.fillMaxWidth(),
        shape = cardShape,
        colors = CardDefaults.elevatedCardColors(
            containerColor = Color.Transparent
        ),
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 0.dp)
    ) {
        AdvancedGlassSurface(
            role = AdvancedGlassRole.SettingsGroup,
            modifier = Modifier.fillMaxWidth(),
            enabled = settingsCardGlassEnabled,
            shape = cardShape,
            fallbackColor = fallbackColor,
            tintColor = settingsCardTintColor
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                pages.forEachIndexed { index, page ->
                    MiuixSettingsPageRow(
                        page = page,
                        selected = selectedPage == page,
                        onClick = { onPageClick(page) }
                    )
                    // Material 整组是一块连续色面, 不画分隔线; Clean 保留 iOS 式内缩分隔
                    if (clean && index != pages.lastIndex) {
                        HorizontalDivider(
                            modifier = Modifier.padding(start = 66.dp, end = 16.dp),
                            thickness = 0.5.dp,
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.9f)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MiuixSettingsPageRow(
    page: SettingsPage,
    selected: Boolean,
    onClick: () -> Unit
) {
    val clean = NeriDesign.isClean
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = if (clean) 64.dp else 72.dp)
            .testTag(settingsPageRowTestTag(page))
            .semantics {
                this.selected = selected
            }
            .background(
                when {
                    !selected -> Color.Transparent
                    clean -> MaterialTheme.colorScheme.secondaryContainer
                    else -> MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.72f)
                }
            )
            .clickable(onClick = onClick)
            .padding(MiuixPageRowPadding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (clean) 14.dp else 16.dp)
    ) {
        if (clean) {
            SettingsPageGlyphTile(page = page, size = 32.dp)
        } else Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(
                    if (selected) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.secondaryContainer
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = page.icon,
                contentDescription = stringResource(page.titleRes),
                modifier = Modifier.size(22.dp),
                tint = if (selected) {
                    MaterialTheme.colorScheme.onPrimary
                } else {
                    MaterialTheme.colorScheme.onSecondaryContainer
                }
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Text(
                text = stringResource(page.titleRes),
                style = MaterialTheme.typography.bodyLarge,
                color = if (selected) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurface
                }
            )
            Text(
                text = stringResource(page.descriptionRes),
                style = if (clean) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Icon(
            imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
            contentDescription = null,
            modifier = Modifier.size(24.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.64f)
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MiuixSettingsDetailScaffold(
    title: String,
    onBack: () -> Unit,
    listState: LazyListState,
    topAppBarState: TopAppBarState,
    modifier: Modifier = Modifier,
    showBackButton: Boolean = true,
    content: LazyListScope.() -> Unit
) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(
        state = topAppBarState,
        // follow the finger and stay put; a release snap reads as an unwanted bounce
        snapAnimationSpec = null,
        canScroll = {
            shouldAllowCollapsingTopAppBar(
                canScrollForward = listState.canScrollForward,
                canScrollBackward = listState.canScrollBackward,
                collapsedFraction = topAppBarState.collapsedFraction
            )
        }
    )
    val miniPlayerHeight = LocalMiniPlayerHeight.current
    val isTabletLayout = currentWindowWidthDp() >= 720.dp
    val horizontalPadding = settingsHorizontalPadding(isTabletLayout)

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Transparent)
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = Color.Transparent,
        contentWindowInsets = ScaffoldDefaults.contentWindowInsets.only(
            WindowInsetsSides.Top + WindowInsetsSides.Horizontal
        ),
        topBar = {
            LargeTopAppBar(
                title = { Text(title) },
                navigationIcon = {
                    if (showBackButton) {
                        IconButton(onClick = onBack) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                                contentDescription = stringResource(CoreCommonR.string.action_back)
                            )
                        }
                    }
                },
                modifier = Modifier.scrollToTopOnTitleBarTap {
                    scrollMainTabToTop(topAppBarState) { listState.scrollToTopForReselect() }
                },
                scrollBehavior = scrollBehavior,
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Transparent,
                    scrolledContainerColor = Color.Transparent
                )
            )
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            LazyColumn(
                modifier = Modifier
                    .widthIn(max = MiuixSettingsTabletMaxWidth)
                    .fillMaxSize(),
                state = listState,
                contentPadding = PaddingValues(
                    start = horizontalPadding,
                    end = horizontalPadding,
                    top = 10.dp,
                    bottom = 18.dp + miniPlayerHeight
                ),
                verticalArrangement = Arrangement.spacedBy(settingsListSpacing),
                content = content
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MiuixSettingsResponsiveDetailScaffold(
    title: String,
    onBack: () -> Unit,
    listState: LazyListState,
    topAppBarState: TopAppBarState,
    splitLayout: Boolean,
    modifier: Modifier = Modifier,
    showSplitDetailBackButton: Boolean = false,
    selectedPage: SettingsPage? = null,
    homeListState: LazyListState,
    homeTopAppBarState: TopAppBarState,
    homeTitle: @Composable () -> Unit,
    homeContent: LazyListScope.() -> Unit,
    detailContent: (LazyListScope.(SettingsPage) -> Unit)? = null,
    detailListStates: Map<SettingsPage, LazyListState>? = null,
    detailTopAppBarStates: Map<SettingsPage, TopAppBarState>? = null,
    // 浮在详情页之上、不随列表滚动的内容（例如多选操作条），参数是当前详情页
    overlay: @Composable BoxScope.(SettingsPage?) -> Unit = {},
    content: LazyListScope.() -> Unit
) {
    if (!splitLayout) {
        Box(modifier = modifier.fillMaxSize()) {
            MiuixSettingsDetailScaffold(
                title = title,
                onBack = onBack,
                listState = listState,
                topAppBarState = topAppBarState,
                content = content
            )
            overlay(selectedPage)
        }
        return
    }
    val isolateAdvancedGlassTransitions = LocalAdvancedGlassController.current.isEnabled

    Row(modifier = modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .weight(0.42f)
                .fillMaxHeight()
                .testTag(SETTINGS_SPLIT_NAVIGATION_PANE_TAG)
        ) {
            MiuixSettingsHomeScaffold(
                listState = homeListState,
                topAppBarState = homeTopAppBarState,
                title = homeTitle,
                content = homeContent
            )
        }
        Box(
            modifier = Modifier
                .weight(0.58f)
                .fillMaxHeight()
                .testTag(SETTINGS_SPLIT_DETAIL_PANE_TAG)
        ) {
            if (selectedPage == null) {
                MiuixSettingsDetailScaffold(
                    title = title,
                    onBack = onBack,
                    listState = listState,
                    topAppBarState = topAppBarState,
                    showBackButton = false,
                    content = content
                )
            } else {
                SettingsPageTransitionHost(
                    activePage = selectedPage,
                    isolateAdvancedGlassTransitions = isolateAdvancedGlassTransitions,
                    backEnabled = showSplitDetailBackButton,
                    onBack = onBack
                ) { page ->
                    if (page != null) {
                        MiuixSettingsDetailScaffold(
                            title = stringResource(page.titleRes),
                            onBack = onBack,
                            listState = detailListStates?.getValue(page) ?: listState,
                            topAppBarState = detailTopAppBarStates?.getValue(page) ?: topAppBarState,
                            showBackButton = if (page == selectedPage) {
                                showSplitDetailBackButton
                            } else {
                                page.backTargetPage() != null
                            }
                        ) {
                            if (detailContent == null) {
                                content()
                            } else {
                                detailContent(page)
                            }
                        }
                    }
                }
            }
            overlay(selectedPage)
        }
    }
}

@Composable
internal fun MiuixSettingsHeader(
    icon: ImageVector,
    title: String,
    description: String,
    modifier: Modifier = Modifier,
    page: SettingsPage? = null
) {
    val fallbackColor = if (NeriDesign.isClean) {
        settingsCardFallbackColor
    } else {
        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.48f)
    }
    val cardShape = settingsCardShape

    ElevatedCard(
        modifier = modifier.fillMaxWidth(),
        shape = cardShape,
        colors = CardDefaults.elevatedCardColors(
            containerColor = Color.Transparent
        ),
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 0.dp)
    ) {
        AdvancedGlassSurface(
            role = AdvancedGlassRole.SettingsHeader,
            modifier = Modifier.fillMaxWidth(),
            enabled = settingsCardGlassEnabled,
            shape = cardShape,
            fallbackColor = fallbackColor,
            tintColor = if (NeriDesign.isClean) settingsCardTintColor else MaterialTheme.colorScheme.primaryContainer
        ) {
            if (NeriDesign.isClean && page != null) {
                CleanSettingsHeroContent(page = page, title = title, description = description)
                return@AdvancedGlassSurface
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 22.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = title,
                    tint = MaterialTheme.colorScheme.primary
                )
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        text = description,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

/** Page hero in the system-settings style: the section glyph leads, copy sits centred below. */
@Composable
private fun CleanSettingsHeroContent(page: SettingsPage, title: String, description: String) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        SettingsPageGlyphTile(page = page, size = 52.dp)
        Spacer(Modifier.height(12.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = description,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun MiuixSettingsSectionCard(
    modifier: Modifier = Modifier,
    highlighted: Boolean = false,
    highlightPulse: Int = 0,
    onHighlightFinished: (() -> Unit)? = null,
    content: @Composable () -> Unit
) {
    val fallbackColor = settingsCardFallbackColor
    val cardShape = settingsCardShape
    var highlightActive by remember { mutableStateOf(false) }

    LaunchedEffect(highlighted, highlightPulse) {
        if (!highlighted || highlightPulse <= 0) {
            highlightActive = false
            return@LaunchedEffect
        }
        repeat(4) { index ->
            highlightActive = index % 2 == 0
            delay(180.milliseconds)
        }
        highlightActive = false
        onHighlightFinished?.invoke()
    }

    val highlightColor by animateColorAsState(
        targetValue = if (highlightActive) {
            MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
        } else {
            Color.Transparent
        },
        label = "settings_section_highlight"
    )

    ElevatedCard(
        modifier = modifier
            .fillMaxWidth(),
        shape = cardShape,
        colors = CardDefaults.elevatedCardColors(
            containerColor = Color.Transparent
        ),
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 0.dp)
    ) {
        AdvancedGlassSurface(
            role = AdvancedGlassRole.SettingsSection,
            modifier = Modifier.fillMaxWidth(),
            enabled = settingsCardGlassEnabled,
            shape = cardShape,
            fallbackColor = fallbackColor,
            tintColor = settingsCardTintColor
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(highlightColor)
                    .padding(MiuixSettingsContentPadding)
            ) {
                content()
            }
        }
    }
}

internal fun LazyListScope.miuixSettingsSectionCardItem(
    key: Any,
    highlighted: Boolean = false,
    highlightPulse: Int = 0,
    onHighlightFinished: (() -> Unit)? = null,
    content: @Composable () -> Unit
) {
    item(key = key) {
        MiuixSettingsSectionCard(
            modifier = Modifier.animateItem(),
            highlighted = highlighted,
            highlightPulse = highlightPulse,
            onHighlightFinished = onHighlightFinished,
            content = content
        )
    }
}
