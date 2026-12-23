package moe.ouom.neriplayer.ui.screen.tab.home

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridItemScope
import androidx.compose.foundation.lazy.grid.LazyGridItemSpanScope
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import moe.ouom.neriplayer.mod.page.ModHomes
import moe.ouom.neriplayer.ui.playback.visual.mod.LocalSongMenuMods
import moe.ouom.neriplayer.ui.theme.NeriMotion

/**
 * 模组怎么排应用自己的首页，没有模组要排时原样放过
 *
 * [animated] 从第一次有模组来排开始一直是真的，它不排了以后回到原来的先后也要有动画
 */
@Immutable
internal class HomeArrangement(val owner: HomeOwner? = null, val animated: Boolean = false) {
    /** [isShown] 说哪些部分现在真的有东西，模组藏掉的不能是剩下的全部 */
    fun order(sections: List<String>, isShown: (String) -> Boolean = { true }): List<String> =
        if (owner == null) sections else ModHomes.arrange(sections.filter(isShown), owner.spec)

    companion object {
        val None = HomeArrangement()
    }
}

internal val LocalHomeArrangement = compositionLocalOf { HomeArrangement.None }

@Composable
internal fun rememberHomeArrangement(turn: HomeTurn): HomeArrangement {
    val owner = turn.owner?.takeIf { it.page == null }
    val seen = remember { booleanArrayOf(false) }
    if (owner != null) seen[0] = true
    return remember(owner, seen[0]) { if (seen[0]) HomeArrangement(owner, animated = true) else HomeArrangement.None }
}

/** 排好的先后。停在顶部时换了先后仍然看着顶部，不跟着原来的第一项跑下去 */
@Composable
internal fun HomeArrangement.follow(grid: LazyGridState, sections: List<String>, isShown: (String) -> Boolean = { true }): List<String> {
    if (!animated) return sections
    val order = order(sections, isShown)
    val drawn = remember(grid) { arrayOf(order) }
    SideEffect {
        if (drawn[0] == order) return@SideEffect
        drawn[0] = order
        if (grid.firstVisibleItemIndex == 0 && grid.firstVisibleItemScrollOffset == 0) grid.requestScrollToItem(0)
    }
    ReportHidden(owner, sections.filter(isShown))
    return order
}

/** 模组想全藏起来时没有听它的，写模组的人要能在日志里看到为什么 */
@Composable
private fun ReportHidden(owner: HomeOwner?, shown: List<String>) {
    val desk = LocalSongMenuMods.current?.manager?.homeDesk ?: return
    LaunchedEffect(desk, owner, shown) { owner?.let { desk.checkHidden(it.manifest.id, shown, it.spec) } }
}

/** 和 `item` 一样，模组换了先后时会滑到新的位置 */
internal fun LazyGridScope.homeItem(
    key: Any, span: (LazyGridItemSpanScope.() -> GridItemSpan)? = null, contentType: Any? = null, content: @Composable LazyGridItemScope.() -> Unit
) = item(key, span, contentType) {
    if (!LocalHomeArrangement.current.animated) content()
    else Box(Modifier.animateItem(NeriMotion.smooth(), NeriMotion.smooth(), NeriMotion.smooth()), propagateMinConstraints = true) { content() }
}
