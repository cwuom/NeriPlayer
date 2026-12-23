package moe.ouom.neriplayer.ui.screen.tab.home

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import java.lang.ref.WeakReference
import moe.ouom.neriplayer.ui.theme.NeriMotion
import moe.ouom.neriplayer.ui.viewmodel.tab.HomeViewModel

/** 首页这一格现在画什么 */
@Immutable
internal sealed interface HomeFace {
    val key: String

    /** 应用自己的首页，模组可能排过它的先后 */
    data object App : HomeFace {
        override val key = "app"
    }

    data object Waiting : HomeFace {
        override val key = "waiting"
    }

    /** 模组的页面。只换了名字的还是同一页，不重新来一遍 */
    data class Page(val owner: HomeOwner) : HomeFace {
        override val key = owner.page?.encode().orEmpty()
    }
}

internal fun homeFace(turn: HomeTurn): HomeFace = when {
    !turn.known -> HomeFace.Waiting
    turn.owner?.page == null -> HomeFace.App
    else -> HomeFace.Page(turn.owner)
}

/** 应用自己的首页和模组的那一页共用的一点状态，离开首页再回来也还在 */
@Stable
internal class HomeStageState {
    private var feeds = WeakReference<HomeViewModel>(null)

    /** 模组的页面正画着时怎么回到它的顶部 */
    var scroller: (suspend () -> Unit)? = null

    fun attach(vm: HomeViewModel) {
        if (feeds.get() !== vm) feeds = WeakReference(vm)
    }

    /** 没人看的推荐不再加载，和断网时一样停下来。换回来时 [HomeFeeds] 会照常刷新 */
    fun pause() {
        feeds.get()?.setOfflineMode(true)
    }

    /** 现在画的是应用自己的首页时返回 false */
    suspend fun scrollToTop(): Boolean {
        val scroll = scroller ?: return false
        scroll()
        return true
    }
}

private val LocalHomeStage = staticCompositionLocalOf<HomeStageState?> { null }

/** 首页看得见的时候才加载推荐 */
@Composable
internal fun HomeFeeds(vm: HomeViewModel, offlineMode: Boolean) {
    val stage = LocalHomeStage.current
    SideEffect { stage?.attach(vm) }
    LaunchedEffect(offlineMode) { vm.setOfflineMode(offlineMode) }
}

/**
 * 首页的外层。有模组的页面时画它，没有时就是 [native]
 *
 * [native] 只在轮到它时才组合，被换掉时不会在后面偷偷加载。[pageModifier] 只加在模组的页面上
 */
@Composable
internal fun HomeStage(
    stage: HomeStageState, offlineMode: Boolean, onOpenSettings: () -> Unit, pageModifier: Modifier = Modifier, native: @Composable () -> Unit
) {
    val turn = rememberHomeTurn()
    val transition = updateTransition(homeFace(turn), label = "home")
    val settled = transition.currentState is HomeFace.Page && transition.targetState is HomeFace.Page
    LaunchedEffect(settled) { if (settled) stage.pause() }
    CompositionLocalProvider(LocalHomeStage provides stage, LocalHomeArrangement provides rememberHomeArrangement(turn)) {
        transition.AnimatedContent(
            Modifier.fillMaxSize(), contentKey = HomeFace::key, transitionSpec = { homeChange(initialState, targetState) }
        ) { face ->
            when (face) {
                HomeFace.App -> native()
                HomeFace.Waiting -> Unit
                is HomeFace.Page -> HomeModPage(face.owner, stage, offlineMode, onOpenSettings, pageModifier)
            }
        }
    }
}

/** 刚打开应用时是谁的首页就直接是谁的，只有真的换了人才有动画。旧的很快让开，两页的字不会叠在一起 */
internal fun homeChange(from: HomeFace, to: HomeFace): ContentTransform =
    if (from == HomeFace.Waiting || to == HomeFace.Waiting) ContentTransform(EnterTransition.None, ExitTransition.None, sizeTransform = null)
    else ContentTransform(
        fadeIn(NeriMotion.smooth()) + scaleIn(NeriMotion.smooth(), initialScale = 0.96f),
        fadeOut(NeriMotion.spring(stiffness = Spring.StiffnessMedium)), sizeTransform = null
    )
