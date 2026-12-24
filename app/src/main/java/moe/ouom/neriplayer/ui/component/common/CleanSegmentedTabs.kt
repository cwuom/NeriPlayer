package moe.ouom.neriplayer.ui.component.common

import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.foundation.layout.size
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.ui.haptic.performHapticFeedback
import androidx.compose.ui.platform.LocalContext
import moe.ouom.neriplayer.ui.theme.NeriMotion
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.animation.core.animateFloatAsState
import moe.ouom.neriplayer.ui.theme.LocalHasCustomBackground
import moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassSurface
import moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassRole
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material3.Icon

private const val SEGMENTED_MAX_FIXED_ITEMS = 4
private val SegmentedHeight = 36.dp
private val SegmentedInset = 3.dp
private val SegmentedLabelVerticalPadding = 4.dp
private val SegmentedLabelHorizontalPadding = 4.dp
private const val MIN_LABEL_SCALE = 0.7f
// 字宽不完全随字号等比缩小，留一点余量
private const val LABEL_FIT_MARGIN = 0.97f

/**
 * Clean-style tab selector. Up to four labels render as an equal-width segmented control with
 * a sliding thumb; longer lists fall back to a scrollable capsule row.
 * With [reorder] the capsule row is always used, and its tabs can be long-pressed and dragged;
 * [labels] must then follow `reorder.order`. [icons] are drawn in the capsule row only.
 */
@Composable
fun CleanSegmentedTabs(
    labels: List<String>,
    selectedIndex: Int,
    onSelected: (Int) -> Unit,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    maxFixedItems: Int = SEGMENTED_MAX_FIXED_ITEMS,
    badged: (Int) -> Boolean = { false },
    badgeCount: (Int) -> Int = { 0 },
    reorder: TabReorderState? = null,
    icons: List<ImageVector?> = emptyList()
) {
    if (labels.isEmpty()) return
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    val labelStyle = MaterialTheme.typography.labelLarge
    val labelHeight = remember(labels, labelStyle, density, textMeasurer) {
        labels.maxOf { textMeasurer.measure(it, style = labelStyle, maxLines = 1).size.height }
    }
    val height = maxOf(
        SegmentedHeight,
        with(density) { labelHeight.toDp() } + (SegmentedInset + SegmentedLabelVerticalPadding) * 2
    )
    if (labels.size <= maxFixedItems && reorder == null) {
        FixedSegmentedTabs(labels, selectedIndex, onSelected, modifier.padding(contentPadding), height, badged, badgeCount)
    } else {
        ScrollableCapsuleTabs(labels, selectedIndex, onSelected, modifier, contentPadding, height, badged, badgeCount, reorder, icons)
    }
}

@Composable
private fun FixedSegmentedTabs(
    labels: List<String>,
    selectedIndex: Int,
    onSelected: (Int) -> Unit,
    modifier: Modifier,
    height: Dp,
    badged: (Int) -> Boolean,
    badgeCount: (Int) -> Int
) {
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    CleanTabGlass(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
    ) {
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .padding(SegmentedInset)
    ) {
        val segmentWidth: Dp = maxWidth / labels.size
        val labelStyle = rememberFittingLabelStyle(labels, segmentWidth - SegmentedLabelHorizontalPadding * 2)
        val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
        val thumbOffset = animateFloatAsState(
            targetValue = with(LocalDensity.current) {
                (segmentWidth * selectedIndex.coerceIn(0, labels.lastIndex)).toPx()
            },
            animationSpec = NeriMotion.snappy(0.5f),
            label = "clean_segmented_thumb"
        )
        Box(
            modifier = Modifier
                .width(segmentWidth)
                .fillMaxHeight()
                // 滑块只移动自己的图层，滑动时不触发重组和重新布局
                .graphicsLayer {
                    translationX = if (rtl) -thumbOffset.value else thumbOffset.value
                    shape = CircleShape
                    clip = true
                    shadowElevation = 1.dp.toPx()
                }
                .background(cleanSegmentThumbColor())
        )
        Row(Modifier.fillMaxWidth().fillMaxHeight()) {
            labels.forEachIndexed { index, label ->
                val selected = index == selectedIndex
                val textColor by animateColorAsState(
                    targetValue = if (selected) colors.onSurface else colors.onSurfaceVariant,
                    animationSpec = NeriMotion.smooth(),
                    label = "clean_segmented_text"
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .semantics {
                            role = Role.Tab
                            this.selected = selected
                        }
                        .clip(CircleShape)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) {
                            if (!selected) {
                                context.performHapticFeedback()
                                onSelected(index)
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    TabLabel(
                        label = label,
                        color = textColor,
                        badge = badged(index),
                        badgeCount = badgeCount(index),
                        modifier = Modifier.padding(horizontal = SegmentedLabelHorizontalPadding),
                        style = labelStyle
                    )
                }
            }
        }
    }
    }
}

/** 有的语言标签长，一格放不下时整排一起缩小，各格字号保持一致 */
@Composable
private fun rememberFittingLabelStyle(labels: List<String>, maxWidth: Dp): TextStyle {
    val style = MaterialTheme.typography.labelLarge
    return style.copy(fontSize = style.fontSize * segmentedLabelScale(rememberWidestLabel(labels), maxWidth))
}

@Composable
internal fun rememberWidestLabel(labels: List<String>): Dp {
    val style = MaterialTheme.typography.labelLarge
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    return remember(labels, style, density, textMeasurer) {
        with(density) { labels.maxOf { textMeasurer.measure(it, style = style, maxLines = 1).size.width }.toDp() }
    }
}

internal fun segmentedLabelScale(widest: Dp, available: Dp): Float =
    if (widest <= available) 1f else (available / widest * LABEL_FIT_MARGIN).coerceAtLeast(MIN_LABEL_SCALE)

/**
 * Track for clean tabs. Over a custom background it becomes a real glass region so the
 * advanced blur reaches it; on a plain canvas a faint ink fill is enough and costs nothing.
 */
@Composable
private fun CleanTabGlass(
    modifier: Modifier,
    selected: Boolean = false,
    content: @Composable () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val overBackground = LocalHasCustomBackground.current
    val fill = when {
        selected -> colors.onSurface
        overBackground -> colors.surfaceContainerLow.copy(alpha = 0.5f)
        else -> colors.onSurface.copy(alpha = 0.06f)
    }
    if (overBackground && !selected) {
        AdvancedGlassSurface(
            role = AdvancedGlassRole.ScreenTopTab,
            modifier = modifier,
            shape = CircleShape,
            fallbackColor = fill,
            tintColor = colors.surfaceContainerLow
        ) { content() }
    } else {
        Box(modifier = modifier.clip(CircleShape).background(fill)) { content() }
    }
}

private val EdgeFadeWidth = 28.dp

/**
 * Masks scrolling content toward the edges. Strengths are read at draw time, so the mask can
 * ease in and out as the row reaches either end without recomposing the row.
 */
private fun Modifier.softHorizontalEdgeFade(startFade: () -> Float, endFade: () -> Float): Modifier =
    graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            val width = EdgeFadeWidth.toPx().coerceAtMost(size.width / 2f)
            val start = startFade().coerceIn(0f, 1f)
            val end = endFade().coerceIn(0f, 1f)
            if (start > 0.001f) {
                drawRect(
                    brush = Brush.horizontalGradient(
                        colors = listOf(Color.Black.copy(alpha = 1f - start), Color.Black),
                        startX = 0f,
                        endX = width
                    ),
                    size = Size(width, size.height),
                    blendMode = BlendMode.DstIn
                )
            }
            if (end > 0.001f) {
                drawRect(
                    brush = Brush.horizontalGradient(
                        colors = listOf(Color.Black, Color.Black.copy(alpha = 1f - end)),
                        startX = size.width - width,
                        endX = size.width
                    ),
                    topLeft = Offset(size.width - width, 0f),
                    size = Size(width, size.height),
                    blendMode = BlendMode.DstIn
                )
            }
        }

/** Raised thumb: white on light, a lifted grey on dark so it never reads as a hole. */
@Composable
internal fun cleanSegmentThumbColor(): Color {
    val colors = MaterialTheme.colorScheme
    val dark = colors.surface.luminance() < 0.5f
    return if (dark) {
        lerp(colors.surfaceContainerHighest, colors.onSurface, 0.24f)
    } else {
        colors.surfaceContainerLow
    }
}

@Composable
private fun ScrollableCapsuleTabs(
    labels: List<String>,
    selectedIndex: Int,
    onSelected: (Int) -> Unit,
    modifier: Modifier,
    contentPadding: PaddingValues,
    height: Dp,
    badged: (Int) -> Boolean,
    badgeCount: (Int) -> Int,
    reorder: TabReorderState?,
    icons: List<ImageVector?>
) {
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    val listState = rememberLazyListState()
    // 带 key 的 LazyRow 默认按首个可见项的 key 保持滚动位置，换位后整行会追着那个标签跑；
    // 顺序变化时改成按下标保持
    val shownOrder = reorder?.order
    val anchoredOrder = remember { arrayOf<Any?>(shownOrder) }
    SideEffect {
        if (anchoredOrder[0] != shownOrder) {
            anchoredOrder[0] = shownOrder
            listState.requestScrollToItem(listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset)
        }
    }
    // 松手后再检查一次：拖动中跳过了滚动，选中的标签可能停在只露出一半的位置
    LaunchedEffect(selectedIndex, reorder?.draggingKey) {
        if (selectedIndex !in labels.indices) return@LaunchedEffect
        // 拖动选中的标签时下标会变，此时自动滚动会让整行在手指下乱跑
        if (reorder?.draggingKey != null) return@LaunchedEffect
        // 模组的标签来得晚，下标刚变的时候排版还是上一次的，等这一帧排好再看
        withFrameNanos { }
        val layout = listState.layoutInfo
        val item = layout.visibleItemsInfo.firstOrNull { it.index == selectedIndex }
        val viewportStart = layout.viewportStartOffset
        val viewportEnd = layout.viewportEndOffset
        val fullyVisible = item != null &&
            item.offset >= viewportStart && item.offset + item.size <= viewportEnd
        if (fullyVisible) return@LaunchedEffect
        // reveal a clipped tab by centering it; never yank the row so the tab lands first
        val itemSize = item?.size ?: 0
        val centeredOffset = -((viewportEnd - viewportStart - itemSize) / 2)
        listState.animateScrollToItem(selectedIndex, centeredOffset)
    }
    val startFade by animateFloatAsState(
        targetValue = if (listState.canScrollBackward) 1f else 0f,
        animationSpec = NeriMotion.smooth(),
        label = "clean_capsule_start_fade"
    )
    val endFade by animateFloatAsState(
        targetValue = if (listState.canScrollForward) 1f else 0f,
        animationSpec = NeriMotion.smooth(),
        label = "clean_capsule_end_fade"
    )
    LazyRow(
        state = listState,
        modifier = modifier
            .fillMaxWidth()
            .softHorizontalEdgeFade(startFade = { startFade }, endFade = { endFade }),
        contentPadding = contentPadding,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // 可拖动时按标签身份做 key，换位后每个标签保留自己的动画状态
        val itemKey: ((Int, String) -> Any)? = reorder?.let { state -> { index, _ -> state.order[index].let { (it as? StoredTab)?.storageKey ?: it } } }
        itemsIndexed(labels, key = itemKey) { index, label ->
            val selected = index == selectedIndex
            val content by animateColorAsState(
                targetValue = if (selected) colors.surface else colors.onSurfaceVariant,
                animationSpec = NeriMotion.smooth(),
                label = "clean_capsule_content"
            )
            OptionalReorderableTab(reorder, index) { accessibilityModifier ->
                CleanTabGlass(
                    modifier = Modifier.height(height),
                    selected = selected
                ) {
                    Box(
                        modifier = Modifier
                            .height(height)
                            .semantics { this.selected = selected }
                            .then(accessibilityModifier)
                            .clickable(role = Role.Tab) {
                                if (!selected) {
                                    context.performHapticFeedback()
                                    onSelected(index)
                                }
                            }
                            .padding(horizontal = 16.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        TabLabel(
                            label = label, color = content, badge = badged(index), badgeCount = badgeCount(index),
                            bounded = false, icon = icons.getOrNull(index)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun OptionalReorderableTab(
    reorder: TabReorderState?,
    index: Int,
    content: @Composable (accessibilityModifier: Modifier) -> Unit
) {
    if (reorder == null) {
        content(Modifier)
    } else {
        // 胶囊本身占满整格，垫底也要占满，否则会露出一圈高度不同的轮廓
        ReorderableTabSlot(state = reorder, key = reorder.order[index], liftPillInset = 0.dp, content = content)
    }
}

/**
 * Label with an optional "modified" dot that fades in instead of popping the width.
 * [bounded] must be false inside lazy rows: a weighted child measures to zero width when the
 * parent has no maximum width, which would hide the label entirely.
 */
@Composable
private fun TabLabel(
    label: String,
    color: Color,
    badge: Boolean,
    badgeCount: Int = 0,
    modifier: Modifier = Modifier,
    bounded: Boolean = true,
    style: TextStyle = MaterialTheme.typography.labelLarge,
    icon: ImageVector? = null
) {
    val badgeAlpha by animateFloatAsState(
        targetValue = if (badge || badgeCount > 0) 1f else 0f,
        animationSpec = NeriMotion.smooth(),
        label = "clean_tab_badge"
    )
    val badgeColor = if (badgeCount > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) Icon(icon, contentDescription = null, Modifier.padding(end = 6.dp).size(16.dp), tint = color)
        Text(
            text = label,
            style = style,
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = if (bounded) Modifier.weight(1f, fill = false) else Modifier
        )
        if (badge || badgeCount > 0 || badgeAlpha > 0f) {
            if (badgeCount > 0) {
                Box(
                    Modifier
                        .padding(start = 4.dp)
                        .height(16.dp)
                        .graphicsLayer { alpha = badgeAlpha }
                        .background(badgeColor, CircleShape)
                        .padding(horizontal = 4.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (badgeCount > 99) "99+" else badgeCount.toString(),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onError
                    )
                }
            } else {
                Box(
                    Modifier
                        .padding(start = 4.dp)
                        .size(5.dp)
                        .graphicsLayer { alpha = badgeAlpha }
                        .background(badgeColor, CircleShape)
                )
            }
        }
    }
}
