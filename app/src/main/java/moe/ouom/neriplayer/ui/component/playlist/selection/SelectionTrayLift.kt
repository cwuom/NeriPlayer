package moe.ouom.neriplayer.ui.component.playlist.selection

import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.ui.animation.LocalPageOnScreen
import kotlin.math.roundToInt

internal val SelectionTrayHeight = 60.dp

/** 窄屏上按钮分成两排时的高度 */
internal val SelectionTrayTallHeight = 108.dp

/** 托盘与下面的迷你播放器之间的空隙 */
internal val SelectionTrayGap = 8.dp

/**
 * 托盘升起了多少，0 是收起，1 是停稳。页面底部的列表留白、悬浮按钮和提示条跟着它一起抬高
 *
 * [height] 只在布局阶段读取，托盘升降时页面不重组。[size] 是托盘自己的高度
 */
@Stable
internal class SelectionTrayLift(val rise: State<Float>, val size: State<Dp> = mutableStateOf(SelectionTrayHeight)) {
    val height: Dp get() = (size.value + SelectionTrayGap) * rise.value.coerceAtLeast(0f)

    /** 整个页面，托盘就在它里面 */
    var page: LayoutCoordinates? = null

    /** 旁边固定着一栏的页面，托盘只停在列表下面，不挡那一栏的按钮。没有时是整页 */
    var column by mutableStateOf(SelectionTrayColumn())
        private set

    fun fit(list: LayoutCoordinates?) {
        val page = page?.takeIf { it.isAttached }
        column = if (page == null || list == null) SelectionTrayColumn() else {
            val bounds = page.localBoundingBoxOf(list, clipBounds = false)
            SelectionTrayColumn(bounds.left.roundToInt().coerceAtLeast(0), (page.size.width - bounds.right).roundToInt().coerceAtLeast(0))
        }
    }
}

/** 列表离页面左右两边各有多少像素 */
internal data class SelectionTrayColumn(val left: Int = 0, val right: Int = 0)

internal val LocalSelectionTrayLift = staticCompositionLocalOf { SelectionTrayLift(mutableFloatStateOf(0f)) }

/** 应用自己的提示条画在页面外面，读不到页面里的 [LocalSelectionTrayLift]，由页面上的托盘来这里登记 */
@Stable
internal class RaisedSelectionTrays {
    private val trays = mutableStateListOf<SelectionTrayLift>()
    private val highest by derivedStateOf { trays.maxByOrNull { it.height } }
    val lift = SelectionTrayLift(
        rise = derivedStateOf { highest?.rise?.value ?: 0f },
        size = derivedStateOf { highest?.size?.value ?: 0.dp }
    )

    /** 有托盘时是它停稳后的高度，升降途中也不变 */
    val reserved: Dp by derivedStateOf { if (lift.height > 0.dp) lift.size.value + SelectionTrayGap else 0.dp }

    /** 切到别的标签页以后这一页还留着，托盘已经看不见，不能再把那边的提示条抬起来 */
    @Composable
    fun Register(tray: SelectionTrayLift) {
        if (!LocalPageOnScreen.current) return
        DisposableEffect(this, tray) {
            trays += tray
            onDispose { trays -= tray }
        }
    }
}

internal val LocalRaisedSelectionTrays = staticCompositionLocalOf { RaisedSelectionTrays() }

/** 旁边固定着一栏时标在列表上，托盘停在列表的正中 */
@Composable
internal fun Modifier.holdsSelectionTray(): Modifier {
    val lift = LocalSelectionTrayLift.current
    DisposableEffect(lift) { onDispose { lift.fit(null) } }
    return onGloballyPositioned(lift::fit)
}

/** 停在页面底部的东西让到托盘上面去，页面上没有托盘时不动 */
@Composable
internal fun Modifier.aboveSelectionTray(): Modifier {
    val lift = LocalSelectionTrayLift.current
    return offset { IntOffset(0, -lift.height.roundToPx()) }
}

/** [list] 底部多留出托盘的高度。本来就停在最底下时跟着托盘一起上移，刚勾选的最后一首不会被挡住 */
@Composable
internal fun PaddingValues.aboveSelectionTray(list: ScrollableState): PaddingValues {
    val lift = LocalSelectionTrayLift.current
    val density = LocalDensity.current
    LaunchedEffect(list, lift, density) { list.followTray(lift, density) }
    return remember(this, lift) { LiftedPadding(this, lift) }
}

private suspend fun ScrollableState.followTray(lift: SelectionTrayLift, density: Density) {
    var atEnd = false
    var followed = 0.dp
    snapshotFlow { lift.height to canScrollForward }.collect { (height, more) ->
        if (height == 0.dp) atEnd = !more
        if (atEnd && height > followed) dispatchRawDelta(with(density) { (height - followed).toPx() })
        followed = height
    }
}

private class LiftedPadding(private val base: PaddingValues, private val lift: SelectionTrayLift) : PaddingValues {
    override fun calculateLeftPadding(layoutDirection: LayoutDirection): Dp = base.calculateLeftPadding(layoutDirection)

    override fun calculateTopPadding(): Dp = base.calculateTopPadding()

    override fun calculateRightPadding(layoutDirection: LayoutDirection): Dp = base.calculateRightPadding(layoutDirection)

    override fun calculateBottomPadding(): Dp = base.calculateBottomPadding() + lift.height
}
