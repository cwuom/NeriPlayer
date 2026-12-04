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
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.graphicsLayer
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
import sh.calvin.reorderable.ReorderableColumn
import sh.calvin.reorderable.ReorderableColumnScope
import sh.calvin.reorderable.ReorderableListItemScope

private val ReorderLiftShape = RoundedCornerShape(16.dp)
private const val ReorderLiftScale = 0.025f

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
        modifier = modifier,
        verticalArrangement = verticalArrangement
    ) { index, item, isDragging ->
        content(index, item, isDragging)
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
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(48.dp)
            .draggableHandle(
                onDragStarted = { context.performHapticFeedback(HapticFeedbackEffect.Click) }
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

/** 被拖动的行浮起：放大一点、加阴影和底色，松手后用同一条弹簧落回。 */
@Composable
internal fun ReorderDragLift(
    isDragging: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    val lift by animateFloatAsState(
        targetValue = if (isDragging) 1f else 0f,
        animationSpec = NeriMotion.smooth(),
        label = "settings_reorder_lift"
    )
    val liftColor = MaterialTheme.colorScheme.surfaceContainerHighest
    Box(
        modifier = modifier
            .graphicsLayer {
                val scale = 1f + ReorderLiftScale * lift
                scaleX = scale
                scaleY = scale
                shadowElevation = 10.dp.toPx() * lift
                shape = ReorderLiftShape
                clip = false
            }
            .drawBehind {
                if (lift > 0f) {
                    drawRoundRect(
                        color = liftColor.copy(alpha = liftColor.alpha * lift),
                        cornerRadius = CornerRadius(16.dp.toPx())
                    )
                }
            }
    ) {
        content()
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
