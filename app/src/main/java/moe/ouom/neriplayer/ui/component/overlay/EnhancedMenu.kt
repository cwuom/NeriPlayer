package moe.ouom.neriplayer.ui.component.overlay

import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.rememberTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import kotlin.math.roundToInt
import moe.ouom.neriplayer.ui.animation.LocalPageOnScreen
import moe.ouom.neriplayer.ui.theme.NeriMotion
import moe.ouom.neriplayer.ui.theme.NeriMotion.spring

private val MenuCornerRadius = 22.dp
private val MenuWindowMargin = 12.dp
private val MenuAnchorGap = 6.dp
private val MenuMinWidth = 200.dp
private val MenuMaxWidth = 288.dp
private val MenuBlurRadius = 20.dp
private val MenuElevation = 20.dp
// 和弹窗同一套磨砂，菜单项文字优先可读
private const val MenuTintLight = 0.74f
private const val MenuTintDark = 0.8f

private const val GrowDamping = 0.76f
private const val GrowStiffness = 460f
private const val UnrollDamping = 0.9f
private const val UnrollStiffness = 330f
private const val OpenFadeMillis = 110
private const val CloseMillis = 170
private const val CloseFadeMillis = 130
private const val MenuRestScale = 0.62f
private const val MenuLeaveScale = 0.84f
private const val MenuRestUnroll = 0.28f

/**
 * Clean-style menu. The card grows out of the control that opened it while its far edge unrolls
 * away from that control, and every row settles in as the edge passes it. Closing gathers the card
 * back towards the control without a bounce.
 *
 * The card is measured and placed once at its final size. Everything that moves afterwards - scale,
 * alpha, the unrolling outline and the rows - is layer or draw state, so no frame of the animation
 * measures text again or blurs the backdrop again.
 */
@Composable
internal fun EnhancedDropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier,
    offset: DpOffset,
    frosted: Boolean,
    content: @Composable ColumnScope.() -> Unit
) {
    if (!LocalPageOnScreen.current) return
    val visibleState = remember { MutableTransitionState(false) }
    visibleState.targetState = expanded
    // 展开到一半就关闭时 currentState 仍是 false，只看它会先拆掉弹窗，再重建一张完整的卡片来淡出
    if (visibleState.isIdle && !visibleState.currentState) return

    val frostedSnapshot = rememberFrostedSnapshot(enabled = frosted)
    val hostView = LocalView.current
    val geometry = remember { MenuGeometry() }
    val positionProvider = remember(geometry, hostView) {
        WindowFillingPositionProvider { anchorInWindow, direction ->
            val origin = IntArray(2).also { hostView.rootView.getLocationOnScreen(it) }
            geometry.anchorOnScreen = Rect(
                anchorInWindow.left + origin[0].toFloat(),
                anchorInWindow.top + origin[1].toFloat(),
                anchorInWindow.right + origin[0].toFloat(),
                anchorInWindow.bottom + origin[1].toFloat()
            )
            geometry.ltr = direction == LayoutDirection.Ltr
        }
    }
    Popup(
        onDismissRequest = onDismissRequest,
        popupPositionProvider = positionProvider,
        properties = PopupProperties(focusable = true)
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .onGloballyPositioned { geometry.popupOriginOnScreen = it.positionOnScreen() }
                .pointerInput(Unit) { detectTapGestures(onTap = { onDismissRequest() }) }
        ) {
            EnhancedMenuCard(visibleState, geometry, offset, frostedSnapshot, modifier, content)
        }
    }
}

private class MenuGeometry {
    var anchorOnScreen by mutableStateOf<Rect?>(null)
    var popupOriginOnScreen by mutableStateOf<Offset?>(null)
    var cardOriginOnScreen by mutableStateOf(Offset.Unspecified)
        private set
    var ltr = true

    fun cardPlacedAt(slot: IntRect) {
        cardOriginOnScreen = (popupOriginOnScreen ?: return) + Offset(slot.left.toFloat(), slot.top.toFloat())
    }

    fun localAnchor(): IntRect? {
        val anchor = anchorOnScreen ?: return null
        val origin = popupOriginOnScreen ?: return null
        return IntRect(
            (anchor.left - origin.x).roundToInt(),
            (anchor.top - origin.y).roundToInt(),
            (anchor.right - origin.x).roundToInt(),
            (anchor.bottom - origin.y).roundToInt()
        )
    }
}

/** Puts the popup over the whole window; the card places itself and reports the anchor. */
private class WindowFillingPositionProvider(
    private val onAnchor: (IntRect, LayoutDirection) -> Unit
) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize
    ): IntOffset {
        onAnchor(anchorBounds, layoutDirection)
        return IntOffset.Zero
    }
}

/** Animated values of one menu. They are only read from layer and draw blocks. */
private class MenuMotion(
    private val growth: State<Float>,
    private val unrolled: State<Float>,
    private val fade: State<Float>
) {
    var fromTop by mutableStateOf(true)
    val scale: Float get() = growth.value
    val alpha: Float get() = fade.value.coerceIn(0f, 1f)
    val unroll: Float get() = unrolled.value.coerceIn(0f, 1f)

    /** Reveal of a content row at [top] with [height], both in px inside a card of [cardHeight]. */
    fun row(top: Float, height: Float, cardHeight: Float): Float =
        menuRowReveal(unroll, if (fromTop) top else cardHeight - top - height, height, cardHeight)
}

@Composable
private fun rememberMenuMotion(visibleState: MutableTransitionState<Boolean>): MenuMotion {
    val transition = rememberTransition(visibleState, label = "enhanced-menu")
    val growth = transition.animateFloat(
        transitionSpec = {
            if (targetState) spring(GrowDamping, GrowStiffness) else tween(CloseMillis, easing = NeriMotion.Emphasized)
        },
        label = "enhanced-menu-growth"
    ) { visible -> if (visible) 1f else if (visibleState.currentState) MenuLeaveScale else MenuRestScale }
    val unrolled = transition.animateFloat(
        // 收起时保持整张卡片，只缩小并淡出；再卷回去会显得拖沓
        transitionSpec = { if (targetState) spring(UnrollDamping, UnrollStiffness) else snap(CloseMillis) },
        label = "enhanced-menu-unroll"
    ) { visible -> if (visible) 1f else MenuRestUnroll }
    val fade = transition.animateFloat(
        transitionSpec = { tween(if (targetState) OpenFadeMillis else CloseFadeMillis) },
        label = "enhanced-menu-fade"
    ) { visible -> if (visible) 1f else 0f }
    return remember(growth, unrolled, fade) { MenuMotion(growth, unrolled, fade) }
}

@Composable
private fun EnhancedMenuCard(
    visibleState: MutableTransitionState<Boolean>,
    geometry: MenuGeometry,
    offset: DpOffset,
    frostedSnapshot: FrostedSnapshot?,
    modifier: Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    val motion = rememberMenuMotion(visibleState)
    val colors = MaterialTheme.colorScheme
    val dark = colors.surface.luminance() < 0.5f
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scrollState = rememberScrollState()
    val picker = remember(scope, context, motion) {
        EnhancedMenuPicker(scope, context, motion::row) { visibleState.targetState }
    }
    val highlight = colors.onSurface.copy(alpha = if (dark) 0.12f else 0.075f)
    val glow = if (dark) Color.White.copy(alpha = 0.10f) else colors.onSurface.copy(alpha = 0.06f)

    Box(
        Modifier
            .placeMenuCard(geometry, offset, motion, dark)
            .menuEdge(motion, dark)
            // 卡片空白处的点按不应穿透到外层，触发关闭
            .pointerInput(Unit) { detectTapGestures { } }
    ) {
        FrostedCardBackground(
            snapshot = frostedSnapshot,
            // 圆角由外层的展开轮廓裁剪，磨砂层自己保持矩形，免得每帧重建它的遮罩
            shape = RectangleShape,
            solidColor = colors.surfaceContainerHigh.copy(alpha = if (dark) 0.97f else 0.98f),
            frostTint = colors.surfaceContainerHigh.copy(alpha = if (dark) MenuTintDark else MenuTintLight),
            blurRadius = MenuBlurRadius,
            restOrigin = { geometry.cardOriginOnScreen }
        )
        Column(
            modifier = modifier
                .widthIn(min = MenuMinWidth, max = MenuMaxWidth)
                .width(IntrinsicSize.Max)
                .onGloballyPositioned { picker.container = it }
                .enhancedMenuPickGesture(picker) { scrollState.maxValue == 0 }
                .drawEnhancedMenuHighlight(picker, highlight, glow)
                .verticalScroll(scrollState)
                .padding(vertical = 6.dp)
        ) {
            CompositionLocalProvider(LocalEnhancedMenuPicker provides picker) {
                content()
            }
        }
    }
}

/** Measures the card once, places it in its slot and hands every later change to its layer. */
private fun Modifier.placeMenuCard(
    geometry: MenuGeometry,
    offset: DpOffset,
    motion: MenuMotion,
    dark: Boolean
): Modifier = layout { measurable, constraints ->
    val window = IntSize(constraints.maxWidth, constraints.maxHeight)
    val margin = MenuWindowMargin.roundToPx()
    val card = measurable.measure(
        Constraints(
            maxWidth = (window.width - margin * 2).coerceAtLeast(0),
            maxHeight = (window.height - margin * 2).coerceAtLeast(0)
        )
    )
    val size = IntSize(card.width, card.height)
    layout(window.width, window.height) {
        val anchor = geometry.localAnchor()
        if (anchor == null || size.width <= 0 || size.height <= 0) return@layout
        val slot = placeEnhancedMenu(anchor, window, size, geometry.ltr, menuSpacing(this@layout, offset))
        geometry.cardPlacedAt(slot)
        motion.fromTop = slot.center.y >= anchor.center.y
        val origin = menuGrowthOrigin(anchor, slot)
        card.placeWithLayer(slot.left, slot.top) { menuLayer(motion, origin, dark) }
    }
}

private fun GraphicsLayerScope.menuLayer(motion: MenuMotion, origin: TransformOrigin, dark: Boolean) {
    scaleX = motion.scale
    scaleY = motion.scale
    transformOrigin = origin
    alpha = motion.alpha
    shape = MenuUnrollShape(motion.unroll, motion.fromTop, MenuCornerRadius.toPx())
    clip = true
    shadowElevation = MenuElevation.toPx()
    ambientShadowColor = Color.Black.copy(alpha = 0.08f)
    spotShadowColor = Color.Black.copy(alpha = if (dark) 0.42f else 0.18f)
}

/** Window margin, anchor gap and the caller's offset, in px. */
internal data class MenuSpacing(val margin: Int, val gap: Int, val offsetX: Int, val offsetY: Int)

private fun menuSpacing(density: Density, offset: DpOffset): MenuSpacing = with(density) {
    MenuSpacing(
        margin = MenuWindowMargin.roundToPx(),
        gap = MenuAnchorGap.roundToPx(),
        offsetX = offset.x.roundToPx(),
        offsetY = offset.y.roundToPx()
    )
}

/**
 * Slot of the menu card: below its anchor (above when it does not fit), start-aligned and flipped
 * to end-aligned near the edge, clamped into the window margin
 */
internal fun placeEnhancedMenu(
    anchor: IntRect,
    window: IntSize,
    menu: IntSize,
    ltr: Boolean,
    spacing: MenuSpacing
): IntRect {
    val width = menu.width.coerceAtLeast(1)
    val height = menu.height.coerceAtLeast(1)
    val offsetX = if (ltr) spacing.offsetX else -spacing.offsetX
    val startAligned = if (ltr) anchor.left + offsetX else anchor.right - width + offsetX
    val endAligned = if (ltr) anchor.right - width + offsetX else anchor.left + offsetX
    val maxX = (window.width - spacing.margin - width).coerceAtLeast(spacing.margin)
    val x = listOf(startAligned, endAligned).firstOrNull { it in spacing.margin..maxX }
        ?: startAligned.coerceIn(spacing.margin, maxX)

    val below = anchor.bottom + spacing.gap + spacing.offsetY
    val above = anchor.top - spacing.gap - height - spacing.offsetY
    val maxY = (window.height - spacing.margin - height).coerceAtLeast(spacing.margin)
    val y = when {
        below <= maxY -> below
        above >= spacing.margin -> above
        else -> below.coerceIn(spacing.margin, maxY)
    }
    return IntRect(x, y, x + width, y + height)
}

/**
 * Point the card grows from: the middle of the control that opened it, in fractions of the card.
 * It may lie outside the card, which is what makes the card slide out from under the control. A wide
 * anchor such as a list row keeps the origin inside the card's own width.
 */
internal fun menuGrowthOrigin(anchor: IntRect, slot: IntRect): TransformOrigin {
    val width = slot.width.coerceAtLeast(1)
    val height = slot.height.coerceAtLeast(1)
    return TransformOrigin(
        pivotFractionX = ((anchor.left + anchor.right) / 2f - slot.left).div(width).coerceIn(0f, 1f),
        pivotFractionY = ((anchor.top + anchor.bottom) / 2f - slot.top).div(height).coerceIn(-0.25f, 1.25f)
    )
}

/** Visible part of the card at [unroll]: full width, growing away from the anchored edge. */
internal fun menuUnrollBounds(size: Size, unroll: Float, fromTop: Boolean, radius: Float): RoundRect {
    val corner = radius.coerceIn(0f, size.minDimension / 2f)
    val visible = lerp(corner * 2f, size.height, unroll.coerceIn(0f, 1f)).coerceAtMost(size.height)
    val top = if (fromTop) 0f else size.height - visible
    return RoundRect(0f, top, size.width, top + visible, CornerRadius(corner))
}

/**
 * How far a row has settled in, from the distance between its near edge and the unrolling edge.
 * [distance] is measured from the anchored side of the card. The row at the far end has less room
 * left than the others, so it settles over what there is and is done exactly when the card is.
 */
internal fun menuRowReveal(unroll: Float, distance: Float, rowHeight: Float, cardHeight: Float): Float {
    // 卡片还没量出高度时没有边缘可比，跟着整体进度走
    if (cardHeight <= 0f) return unroll
    val room = cardHeight - distance
    // 要滚动才看得到的行不在卡片里，直接就位
    if (room <= 0f || rowHeight <= 0f) return 1f
    val span = minOf(rowHeight * RowRevealSpan, room)
    return ((unroll * cardHeight - distance) / span).coerceIn(0f, 1f)
}

private const val RowRevealSpan = 1.35f

private data class MenuUnrollShape(
    private val unroll: Float,
    private val fromTop: Boolean,
    private val radius: Float
) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
        Outline.Rounded(menuUnrollBounds(size, unroll, fromTop, radius))
}

/** Hairline that follows the unrolling edge, plus light catching the top of the glass. */
private fun Modifier.menuEdge(motion: MenuMotion, dark: Boolean): Modifier = drawWithCache {
    val sheen = Brush.verticalGradient(
        0f to Color.White.copy(alpha = if (dark) 0.06f else 0.3f),
        0.18f to Color.Transparent
    )
    val line = 0.5.dp.toPx()
    val pen = Stroke(line)
    val ink = if (dark) Color.White.copy(alpha = 0.10f) else Color.Black.copy(alpha = 0.06f)
    val radius = MenuCornerRadius.toPx()
    onDrawWithContent {
        drawContent()
        drawRect(sheen)
        val edge = menuUnrollBounds(size, motion.unroll, motion.fromTop, radius)
        drawRoundRect(
            color = ink,
            topLeft = Offset(line / 2f, edge.top + line / 2f),
            size = Size(edge.width - line, edge.height - line),
            cornerRadius = CornerRadius(edge.topLeftCornerRadius.x - line / 2f),
            style = pen
        )
    }
}
