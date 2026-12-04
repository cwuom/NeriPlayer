package moe.ouom.neriplayer.ui.screen.tab.settings.appearance

/*
 * NeriPlayer - A unified Android player for streaming music and videos from multiple online platforms.
 * Copyright (C) 2025-2025 NeriPlayer developers
 * https://github.com/cwuom/NeriPlayer
 *
 * This software is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 3 of the License, or
 * (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the GNU
 * General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this software.  If not, see <https://www.gnu.org/licenses/>.
 *
 * File: moe.ouom.neriplayer.ui.screen.tab.settings.appearance.HomeSectionOrderEditor
 * Created: 2026/11/20
 */

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.settings.home.moveHomeSectionItem
import moe.ouom.neriplayer.ui.haptic.HapticFeedbackEffect
import moe.ouom.neriplayer.ui.haptic.performHapticFeedback
import moe.ouom.neriplayer.ui.theme.NeriMotion
import sh.calvin.reorderable.DragGestureDetector
import sh.calvin.reorderable.ReorderableColumn
import sh.calvin.reorderable.ReorderableColumnScope
import sh.calvin.reorderable.ReorderableListItemScope

private val ReorderLiftShape = RoundedCornerShape(16.dp)
private const val ReorderLiftScale = 0.025f
private val UnboundedDragRange = Float.NEGATIVE_INFINITY..Float.POSITIVE_INFINITY

/** 列表或行在 root 坐标里的上下边，拖动开始时用来算被拖行最多能移多远。 */
private class ReorderEdges {
    var top = 0f
    var bottom = 0f
}

private fun Modifier.trackEdges(edges: ReorderEdges) = onGloballyPositioned { coordinates ->
    edges.top = coordinates.positionInRoot().y
    edges.bottom = edges.top + coordinates.size.height
}

private val LocalReorderColumnEdges = staticCompositionLocalOf<ReorderEdges?> { null }
private val LocalReorderDragRange = staticCompositionLocalOf { { UnboundedDragRange } }

/**
 * 设置页里的可拖拽排序列表，每越过一行给一次轻触感。
 */
@Composable
internal fun <T> HomeReorderableColumn(
    items: List<T>,
    onReorder: (List<T>) -> Unit,
    modifier: Modifier = Modifier,
    verticalArrangement: Arrangement.Vertical = Arrangement.Top,
    content: @Composable ReorderableColumnScope.(index: Int, item: T, isDragging: Boolean) -> Unit
) {
    val context = LocalContext.current
    val columnEdges = remember { ReorderEdges() }
    CompositionLocalProvider(LocalReorderColumnEdges provides columnEdges) {
        ReorderableColumn(
            list = items,
            onSettle = { fromIndex, toIndex ->
                if (fromIndex == toIndex) return@ReorderableColumn
                if (fromIndex !in items.indices || toIndex !in items.indices) return@ReorderableColumn
                val reordered = items.toMutableList()
                val moved = reordered.removeAt(fromIndex)
                reordered.add(toIndex, moved)
                onReorder(reordered.toList())
            },
            onMove = { context.performHapticFeedback(HapticFeedbackEffect.Tick) },
            modifier = modifier.trackEdges(columnEdges),
            verticalArrangement = verticalArrangement
        ) { index, item, isDragging ->
            content(index, item, isDragging)
        }
    }
}

/**
 * 拖拽手柄：按下即可拖动。上移和下移留给读屏的自定义操作，不再弹菜单。
 */
@Composable
internal fun ReorderableListItemScope.HomeReorderHandleIcon(
    title: String,
    items: List<String>,
    index: Int,
    onReorder: (List<String>) -> Unit
) {
    val context = LocalContext.current
    val description = stringResource(CoreCommonR.string.home_reorder_section, title)
    val moveUp = stringResource(CoreCommonR.string.home_move_up)
    val moveDown = stringResource(CoreCommonR.string.home_move_down)
    val dragRange = LocalReorderDragRange.current
    val dragDetector = remember(dragRange) { BoundedDragGestureDetector(dragRange) }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(48.dp)
            .draggableHandle(
                onDragStarted = { context.performHapticFeedback(HapticFeedbackEffect.Click) },
                dragGestureDetector = dragDetector
            )
            .semantics {
                contentDescription = description
                customActions = listOfNotNull(
                    CustomAccessibilityAction(moveUp) {
                        onReorder(moveHomeSectionItem(items, index, index - 1))
                        true
                    }.takeIf { index > 0 },
                    CustomAccessibilityAction(moveDown) {
                        onReorder(moveHomeSectionItem(items, index, index + 1))
                        true
                    }.takeIf { index < items.lastIndex }
                )
            }
    ) {
        Icon(
            imageVector = Icons.Filled.DragHandle,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp)
        )
    }
}

/**
 * 被拖动的行浮起：放大一点、加阴影和底色，松手后落回。
 * 同时把这一行能拖动的范围交给里面的手柄，被拖行不会越出列表、被外层卡片裁掉。
 */
@Composable
internal fun ReorderDragLift(
    isDragging: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    val lift by animateFloatAsState(
        targetValue = if (isDragging) 1f else 0f,
        // 拿起要立刻有反馈，行已经在跟手移动了
        animationSpec = NeriMotion.snappy(),
        label = "settings_reorder_lift"
    )
    val liftColor = MaterialTheme.colorScheme.surfaceContainerHighest
    val columnEdges = LocalReorderColumnEdges.current
    val itemEdges = remember { ReorderEdges() }
    val dragRange = remember(columnEdges) {
        {
            if (columnEdges == null) {
                UnboundedDragRange
            } else {
                minOf(0f, columnEdges.top - itemEdges.top)..maxOf(0f, columnEdges.bottom - itemEdges.bottom)
            }
        }
    }
    Box(
        modifier = modifier
            .trackEdges(itemEdges)
            .graphicsLayer {
                val scale = 1f + ReorderLiftScale * lift
                scaleX = scale
                scaleY = scale
                shadowElevation = 10.dp.toPx() * lift
                shape = ReorderLiftShape
                clip = false
            }
            .drawBehind {
                // 拿起时底色直接不透明，否则会透出下面那行的文字；只在落下时淡出
                val backgroundAlpha = if (isDragging) 1f else lift
                if (backgroundAlpha > 0f) {
                    drawRoundRect(
                        color = liftColor.copy(alpha = liftColor.alpha * backgroundAlpha),
                        cornerRadius = CornerRadius(16.dp.toPx())
                    )
                }
            }
    ) {
        CompositionLocalProvider(LocalReorderDragRange provides dragRange) {
            content()
        }
    }
}

/**
 * 按下即拖，但把纵向位移限制在 [range] 给出的范围内（拖动开始时读取）。
 * 手指拖出范围后行停在边上，手指回到范围内才继续跟手，而不是立刻往回走。
 */
private class BoundedDragGestureDetector(
    private val range: () -> ClosedFloatingPointRange<Float>
) : DragGestureDetector {
    override suspend fun PointerInputScope.detect(
        onDragStart: (Offset) -> Unit,
        onDragEnd: () -> Unit,
        onDragCancel: () -> Unit,
        onDrag: (change: PointerInputChange, dragAmount: Offset) -> Unit
    ) {
        val clamp = ReorderDragClamp()
        detectDragGestures(
            onDragStart = { position ->
                clamp.start(range())
                onDragStart(position)
            },
            onDragEnd = onDragEnd,
            onDragCancel = onDragCancel,
            onDrag = { change, amount -> onDrag(change, Offset(amount.x, clamp.consume(amount.y))) }
        )
    }
}

/** 记录手指的总位移，只放行让被拖行留在范围内的那部分。 */
internal class ReorderDragClamp {
    private var range = UnboundedDragRange
    private var finger = 0f
    private var applied = 0f

    fun start(range: ClosedFloatingPointRange<Float>) {
        this.range = range
        finger = 0f
        applied = 0f
    }

    fun consume(delta: Float): Float {
        finger += delta
        val target = finger.coerceIn(range)
        val step = target - applied
        applied = target
        return step
    }
}

/** 排序列表里的普通行容器。 */
@Composable
internal fun HomeReorderableRow(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Column(modifier = modifier) {
        content()
    }
}
