package moe.ouom.neriplayer.ui.screen.mod.page

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.json.intOrNull
import moe.ouom.neriplayer.mod.page.ModPageOption
import moe.ouom.neriplayer.mod.page.PagerBlock
import moe.ouom.neriplayer.mod.page.PagerPage
import moe.ouom.neriplayer.ui.theme.NeriMotion

/**
 * 左右滑到另一页的过程
 *
 * 一页的内容是列表里的许多项，滚动时照样只画看得见的，所以没有真正的“页”可以滑，
 * 而是让这些项读同一个位置一起挪开，换好内容以后再从另一边进来。[x] 按阅读方向算，负的是往后翻
 */
@Stable
internal class PageTurn(private val scope: CoroutineScope) {
    private val slide = Animatable(0f)
    val x: Float get() = slide.value

    /** 手指拖过了多少。[free] 为 false 时那一边没有别的页，只跟着动一点点 */
    fun drag(by: Float, free: Boolean) {
        scope.launch { slide.snapTo(slide.value + if (free) by else by * STIFF) }
    }

    fun rest() {
        scope.launch { slide.animateTo(0f, NeriMotion.smooth()) }
    }

    /** 整页挪到 [side] 那一边，换好以后从另一边进来 */
    fun leave(side: Int, width: Float, change: () -> Unit) {
        scope.launch {
            slide.animateTo(side * width, NeriMotion.snappy(visibilityThreshold = 1f))
            change()
            slide.snapTo(-side * width)
            slide.animateTo(0f, NeriMotion.smooth())
        }
    }

    /** 点标签换过去时不用等，只从旁边轻轻滑进来 */
    fun arrive(from: Int, width: Float, change: () -> Unit) {
        scope.launch {
            slide.snapTo(from * width * ARRIVE_PART)
            change()
            slide.animateTo(0f, NeriMotion.smooth())
        }
    }

    private companion object {
        const val STIFF = 0.25f
        const val ARRIVE_PART = 0.18f
    }
}

/** 一页里的每个 `pager` 各有一个，内容换过以后还是原来那个 */
@Stable
internal class PageTurns(private val scope: CoroutineScope) {
    private val turns = HashMap<String, PageTurn>()
    operator fun get(key: String): PageTurn = turns.getOrPut(key) { PageTurn(scope) }
}

/** 松手时该去第几页。滑过三分之一或者甩得够快就翻，前后没有了就留在原地 */
internal fun turnedTo(index: Int, count: Int, x: Float, velocity: Float, width: Float): Int {
    val step = when {
        velocity < -TURN_SPEED || velocity <= TURN_SPEED && x < -width / 3 -> 1
        velocity > TURN_SPEED || x > width / 3 -> -1
        else -> 0
    }
    // 往回甩是反悔了
    val undone = step > 0 && x > 0 || step < 0 && x < 0
    return if (undone) index else (index + step).coerceIn(0, (count - 1).coerceAtLeast(0))
}

/** [pager] 里现在这一页的某一项：跟着一起挪，也能从这里开始滑 */
@Composable
internal fun Modifier.turned(pager: PagerBlock?, scene: PageScene): Modifier {
    if (pager == null) return this
    val turn = scene.turns[pager.key]
    val now by rememberUpdatedState(pager)
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val width = with(LocalDensity.current) { scene.width.toPx() }
    return draggable(
        rememberDraggableState { by ->
            val moved = if (rtl) -by else by
            val x = turn.x + moved
            turn.drag(moved, free = if (x < 0) now.index < now.pages.lastIndex else now.index > 0)
        },
        Orientation.Horizontal, enabled = pager.pages.size > 1,
        onDragStopped = { velocity ->
            val next = turnedTo(now.index, now.pages.size, turn.x, if (rtl) -velocity else velocity, width)
            val wanted = now.pages.getOrNull(next)?.option
            if (next == now.index || wanted == null) turn.rest()
            else turn.leave(if (next > now.index) -1 else 1, width) {
                // 挪开的这段时间里脚本可能换过内容，手指按着的这一项也可能不在了，所以看页面现在的样子
                val current = scene.page.state.value.find(now.key) as? PagerBlock
                if (current?.pages.orEmpty().any { it.option.isStill(wanted) }) scene.page.change(now.key, wanted.value)
            }
        }
    ).graphicsLayer { translationX = if (rtl) -turn.x else turn.x }
}

/** 还是不是原来那一页。没写编号的按位置编号，前面少了一页，后面的就会顶上来，所以再看一眼标题 */
private fun ModPageOption.isStill(old: ModPageOption): Boolean = value == old.value && (title == old.title || value.intOrNull == null)

/** 标签在上面，选中哪个由脚本给的值或者用户滑到的那一页决定 */
@Composable
internal fun PagerTabs(block: PagerBlock, scene: PageScene) {
    val width = with(LocalDensity.current) { scene.width.toPx() }
    PageTabRow(block.pages.map(PagerPage::option), block.index) { next ->
        if (next != block.index) scene.turns[block.key].arrive(if (next > block.index) 1 else -1, width) {
            scene.page.change(block.key, block.pages[next].option.value)
        }
    }
}

/** 装在别的内容块里面时没有整页可以滑，点标签换 */
@Composable
internal fun ShortPager(block: PagerBlock, scene: PageScene) {
    PageTabRow(block.pages.map(PagerPage::option), block.index) { scene.page.change(block.key, block.pages[it].option.value) }
    val shown = block.page ?: return
    Column(Modifier.padding(top = 12.dp), Arrangement.spacedBy(12.dp)) {
        joinedSlots(shown.blocks).forEach { group -> Column { group.forEach { key(it.block.key) { PageChild(it.block, scene, slot = it) } } } }
    }
}

private const val TURN_SPEED = 900f
