package moe.ouom.neriplayer.ui.component.overlay

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.ui.component.control.cleanCardColor
import moe.ouom.neriplayer.ui.component.control.Switch
import moe.ouom.neriplayer.ui.theme.NeriDesign

/*
 * 底部面板共用的版式：标题固定在上，内容按组放进卡片，按钮固定在底部。
 * 全部面板只用三条左边线：卡片外沿、面板标题、卡片里的文字。
 */

internal val SheetCardInset = 16.dp
internal val SheetTitleInset = 20.dp

/** 卡片内的左右留白；分组标题和脚注缩进到同一条线。 */
internal val SheetRowInset = 16.dp

private const val SheetHeightFraction = 0.7f
private const val CompactSheetHeightFraction = 0.82f
private val CompactWindowHeight = 520.dp
private val SheetFadeHeight = 28.dp
private val CleanSheetCardShape = RoundedCornerShape(20.dp)
private val MaterialSheetCardShape = RoundedCornerShape(24.dp)
private val DialogCardShape = RoundedCornerShape(16.dp)

/**
 * Tallest the content may get. With the drag handle and the navigation bar that makes a sheet of
 * about three quarters of the window, or nearly all of a landscape phone.
 */
internal fun sheetContentMaxHeight(windowHeight: Dp): Dp =
    windowHeight * if (windowHeight < CompactWindowHeight) CompactSheetHeightFraction else SheetHeightFraction

@Composable
internal fun rememberSheetContentMaxHeight(): Dp {
    val window = LocalWindowInfo.current.containerSize
    return with(LocalDensity.current) { sheetContentMaxHeight(window.height.toDp()) }
}

private val sheetCardShape: Shape
    @Composable get() = if (NeriDesign.isClean) CleanSheetCardShape else MaterialSheetCardShape

private val sheetCardColor: Color
    @Composable get() = if (NeriDesign.isClean) cleanCardColor else MaterialTheme.colorScheme.surfaceContainerHigh

@Composable
internal fun SheetHeader(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    trailing: @Composable () -> Unit = {}
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = SheetTitleInset, end = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = title,
                modifier = Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        trailing()
    }
}

/** 一组卡片上方的小标题，和卡片里的文字左对齐。 */
@Composable
internal fun SheetSectionLabel(
    text: String,
    modifier: Modifier = Modifier,
    trailing: @Composable () -> Unit = {}
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 12.dp, bottom = 4.dp)
            .heightIn(min = 36.dp)
            .padding(start = SheetCardInset + SheetRowInset, end = SheetCardInset),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = text,
            modifier = Modifier.weight(1f).semantics { heading() },
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        trailing()
    }
}

/** 把相关的行放进同一张卡片。 */
@Composable
internal fun SheetCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = SheetCardInset)
            .clip(sheetCardShape)
            .background(sheetCardColor),
        content = content
    )
}

/** 弹窗里的卡片。弹窗底色和面板卡片一样亮，所以这里改用略深的底色把行围起来。 */
@Composable
internal fun DialogCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(DialogCardShape)
            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.05f)),
        content = content
    )
}

internal val SheetRowIconGap = 14.dp
private val SheetRowIconSize = 22.dp

/** 图标列之后的文字起点，行与行之间的细线从这里开始。 */
internal val SheetRowTextStart = SheetRowInset + SheetRowIconSize + SheetRowIconGap

/** 卡片里的一行操作。[trailing] 默认是进入下一页的箭头。 */
@Composable
internal fun SheetActionRow(
    title: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    trailing: @Composable () -> Unit = { SheetRowChevron() }
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = modifier
            .fillMaxWidth()
            .insetHairline(sheetHairlineColor, start = SheetRowTextStart)
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 54.dp)
            .padding(horizontal = SheetRowInset, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, Modifier.size(SheetRowIconSize), tint = colors.onSurface)
        Text(
            text = title,
            modifier = Modifier.weight(1f).padding(start = SheetRowIconGap, end = 8.dp),
            style = MaterialTheme.typography.bodyLarge,
            color = colors.onSurface
        )
        trailing()
    }
}

/** 卡片里的一行开关，点整行都能切换。 */
@Composable
internal fun SheetSwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .insetHairline(sheetHairlineColor, start = SheetRowInset)
            .toggleable(checked, role = Role.Switch, onValueChange = onCheckedChange)
            .heightIn(min = 56.dp)
            .padding(horizontal = SheetRowInset, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            modifier = Modifier.weight(1f).padding(end = 12.dp),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface
        )
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
private fun SheetRowChevron() {
    Icon(
        Icons.AutoMirrored.Rounded.KeyboardArrowRight,
        contentDescription = null,
        modifier = Modifier.size(20.dp),
        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
    )
}

/** 醒目但不刺眼的提醒：只有图标和底色用警示色，正文保持正常文字颜色。 */
@Composable
internal fun OverlayNotice(text: String, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(DialogCardShape)
            .background(colors.error.copy(alpha = 0.1f))
            .padding(horizontal = 14.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Icon(Icons.Rounded.WarningAmber, null, Modifier.size(20.dp), tint = colors.error)
        Text(
            text = text,
            modifier = Modifier.weight(1f).align(Alignment.CenterVertically),
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurface
        )
    }
}

/** 面板底部固定的操作区，和正文之间用淡出过渡，不画通栏分割线。 */
@Composable
internal fun SheetActionBar(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Box(
        modifier
            .fillMaxWidth()
            .padding(horizontal = SheetCardInset)
            .padding(top = 12.dp, bottom = 12.dp)
    ) { content() }
}

/** Fades content into the sheet where more of it is hidden, by painting the sheet's own colour. */
internal fun Modifier.sheetEdgeFade(
    color: Color,
    hiddenAbove: () -> Int,
    hiddenBelow: () -> Int
): Modifier = drawWithContent {
    drawContent()
    val height = SheetFadeHeight.toPx().coerceAtMost(size.height / 2f)
    val above = (hiddenAbove() / height).coerceIn(0f, 1f)
    val below = (hiddenBelow() / height).coerceIn(0f, 1f)
    val clear = color.copy(alpha = 0f)
    if (above > 0f) {
        drawRect(
            Brush.verticalGradient(listOf(color.copy(alpha = above), clear), endY = height * 0.6f),
            size = Size(size.width, height * 0.6f)
        )
    }
    if (below > 0f) {
        drawRect(
            Brush.verticalGradient(
                listOf(clear, color.copy(alpha = below)),
                startY = size.height - height,
                endY = size.height
            ),
            topLeft = Offset(0f, size.height - height),
            size = Size(size.width, height)
        )
    }
}

/** 弹窗底色可能是半透明的磨砂，不能盖一层纯色，所以让列表自己的边缘变淡。 */
internal fun Modifier.dialogEdgeFade(hiddenAbove: () -> Boolean, hiddenBelow: () -> Boolean): Modifier =
    graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
        drawContent()
        val height = SheetFadeHeight.toPx().coerceAtMost(size.height / 2f)
        val edge = Size(size.width, height)
        if (hiddenAbove()) {
            drawRect(
                Brush.verticalGradient(listOf(Color.Transparent, Color.Black), endY = height),
                size = edge,
                blendMode = BlendMode.DstIn
            )
        }
        if (hiddenBelow()) {
            val top = size.height - height
            drawRect(
                Brush.verticalGradient(listOf(Color.Black, Color.Transparent), startY = top, endY = size.height),
                topLeft = Offset(0f, top),
                size = edge,
                blendMode = BlendMode.DstIn
            )
        }
    }

internal val sheetHairlineColor: Color
    @Composable get() = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)

/** Separator above a row, left out for whichever row turns out to be first in its card. */
@Composable
internal fun Modifier.insetHairline(color: Color, start: Dp): Modifier {
    var first by remember { mutableStateOf(true) }
    return onPlaced { first = it.positionInParent().y <= 0f }
        .drawHairline(color, start) { !first }
}

internal fun Modifier.drawHairline(color: Color, start: Dp, visible: () -> Boolean): Modifier = drawBehind {
    if (!visible()) return@drawBehind
    val inset = start.toPx()
    val rtl = layoutDirection == LayoutDirection.Rtl
    drawRect(
        color = color,
        topLeft = Offset(if (rtl) 0f else inset, 0f),
        size = Size(size.width - inset, 0.7.dp.toPx())
    )
}
