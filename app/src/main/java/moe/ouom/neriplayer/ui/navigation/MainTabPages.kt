package moe.ouom.neriplayer.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.layout.SubcomposeLayoutState
import androidx.compose.ui.layout.SubcomposeSlotReusePolicy
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Constraints
import kotlinx.coroutines.delay
import moe.ouom.neriplayer.ui.animation.CatchUpDelaysMs
import moe.ouom.neriplayer.ui.animation.awaitQuietMainThread
import moe.ouom.neriplayer.ui.animation.resumeInSlices

private const val PREWARM_START_DELAY_MS = 1_200L

/** 系统报过内存吃紧之后，隔这么久才看一次有没有缓过来 */
private const val MEMORY_CHECK_INTERVAL_MS = 30_000L

/**
 * 离开的标签页怎么处理。默认离开即销毁；[keepsHiddenPages] 保留组合只停摆放和绘制，
 * 切回来不用重建。[prewarmRoutes] 里没去过的页面在界面空闲时分片搭好
 */
@Immutable
internal data class MainTabRetention(
    val keepsHiddenPages: Boolean = false,
    val prewarmRoutes: List<String> = emptyList()
)

/**
 * 一个标签页的组合实例
 *
 * [restored] 表示这一页曾被销毁、现在从保存的状态重建，只在重建后的第一帧有效；
 * [alive] 为 false 后内容立即离开组合，已保存的状态留给下一个实例
 */
@Stable
internal class MainTabPage(
    val route: String,
    restored: Boolean,
    content: @Composable (MainTabPage) -> Unit
) {
    val glassOwner = MainTabGlassOwner(route)
    var restored by mutableStateOf(restored)
        private set
    var alive by mutableStateOf(true)
        private set
    var hasFocus = false

    /** 每一页只建一次，子组合据此判断内容没有换过 */
    val slot: @Composable () -> Unit = { if (alive) content(this) }

    fun consumeRestored() {
        restored = false
    }

    fun retire() {
        alive = false
    }
}

/**
 * 已组合的标签页。[pageFor] 在测量时取用；没有显示的页面要么由 [retention] 保留，
 * 要么随测量结束释放。外观变化会让每一页都整体重算，这时先丢掉看不见的，空闲后再搭
 */
@Stable
internal class MainTabPagePool(private val content: @Composable (MainTabPage) -> Unit) {
    /** 不同标签页的内容毫无共同之处，互相复用节点只会更慢 */
    val slots = SubcomposeLayoutState(SubcomposeSlotReusePolicy(0))
    private val composed = linkedMapOf<String, MainTabPage>()
    private val prewarmed = linkedMapOf<String, PrewarmedPage>()
    private val everComposed = mutableSetOf<String>()
    private var appearance: Any? = null
    private var constraints: Constraints? = null
    private var memoryTight = false

    /** 测量读取它，丢弃隐藏页面后重新测量才会真正释放对应的子组合 */
    var generation by mutableIntStateOf(0)
        private set

    fun pagesFor(
        visibleRoutes: List<String>,
        keepsHiddenPages: Boolean,
        constraints: Constraints
    ): Collection<MainTabPage> {
        generation
        this.constraints = constraints
        if (!keepsHiddenPages) composed.keys.retainAll(visibleRoutes.toSet())
        visibleRoutes.forEach(::pageFor)
        return composed.values
    }

    private fun pageFor(route: String): MainTabPage = composed.getOrPut(route) {
        // 预先搭到一半的页面也直接接手，子组合会把剩下的部分补完
        prewarmed.remove(route)?.page ?: createPage(route)
    }

    private fun createPage(route: String): MainTabPage =
        MainTabPage(route, restored = !everComposed.add(route), content = content)

    /** 组合期调用：隐藏页面要赶在新外观传到它们之前退场，否则这一帧会白算好几页 */
    fun onAppearance(current: Any, visibleRoutes: () -> List<String>) {
        val previous = appearance
        appearance = current
        if (previous != null && previous != current) dropHidden(visibleRoutes())
    }

    fun dropHidden(visibleRoutes: List<String>) {
        val hidden = composed.keys - visibleRoutes.toSet()
        if (hidden.isEmpty() && prewarmed.isEmpty()) return
        hidden.forEach { route -> composed.remove(route)?.retire() }
        prewarmed.values.forEach { it.discard() }
        prewarmed.clear()
        generation++
    }

    /** 腾出来的内存要留给系统，[awaitMemory] 确认缓过来之前不再预先搭页面 */
    fun releaseForMemory(visibleRoutes: List<String>) {
        memoryTight = true
        dropHidden(visibleRoutes)
    }

    suspend fun awaitMemory(isLow: () -> Boolean) {
        while (memoryTight) {
            delay(MEMORY_CHECK_INTERVAL_MS)
            memoryTight = isLow()
        }
    }

    /** 分片搭好一页并先量一遍；每一片都先等 [awaitTurn]，中途用户切过去就停手 */
    suspend fun prewarm(route: String, awaitTurn: suspend () -> Unit) {
        awaitTurn()
        if (route in composed || route in prewarmed) return
        val page = createPage(route)
        val pending = slots.createPausedPrecomposition(route, page.slot)
        val entry = PrewarmedPage(page, pending::cancel)
        prewarmed[route] = entry
        if (!pending.resumeInSlices(awaitTurn) { prewarmed[route] === entry }) return
        val handle = pending.apply()
        entry.discard = handle::dispose
        entry.premeasure = { constraints -> repeat(handle.placeablesCount) { handle.premeasure(it, constraints) } }
        premeasure(entry, awaitTurn)
    }

    /** 搭好之后才到的数据会让页面重新变成没量过的样子；没有变化时这一遍几乎不花时间 */
    suspend fun catchUp(awaitTurn: suspend () -> Unit) {
        prewarmed.values.toList().forEach { premeasure(it, awaitTurn) }
    }

    private suspend fun premeasure(entry: PrewarmedPage, awaitTurn: suspend () -> Unit) {
        awaitTurn()
        val measureWith = constraints
        if (prewarmed[entry.page.route] === entry && measureWith != null) entry.premeasure(measureWith)
    }

    private class PrewarmedPage(val page: MainTabPage, var discard: () -> Unit) {
        var premeasure: (Constraints) -> Unit = {}
    }
}

/** 依次搭好还没去过的标签页；外观变化丢掉的页面也由它补回来 */
@Composable
internal fun MainTabPrewarmEffect(
    pool: MainTabPagePool,
    retention: MainTabRetention,
    isQuiet: () -> Boolean
) {
    val quiet by rememberUpdatedState(isQuiet)
    val context = LocalContext.current.applicationContext
    val memoryIsLow = remember(context) { systemMemoryCheck(context) }
    LaunchedEffect(pool, retention, pool.generation) {
        if (!retention.keepsHiddenPages) return@LaunchedEffect
        delay(PREWARM_START_DELAY_MS)
        // 丢弃后的旧子组合要等一次测量才释放，新的不能抢在它前面占用同一个槽位
        withFrameNanos { }
        val awaitTurn: suspend () -> Unit = {
            pool.awaitMemory(memoryIsLow)
            awaitQuietMainThread(quiet)
        }
        retention.prewarmRoutes.forEach { route -> pool.prewarm(route, awaitTurn) }
        CatchUpDelaysMs.forEach { wait ->
            delay(wait)
            pool.catchUp(awaitTurn)
        }
    }
}

@Composable
internal fun MainTabMemoryPressureEffect(pool: MainTabPagePool, visibleRoutes: () -> List<String>) {
    val context = LocalContext.current.applicationContext
    val latestVisibleRoutes by rememberUpdatedState(visibleRoutes)
    DisposableEffect(pool, context) {
        val callbacks = MainTabMemoryCallbacks { pool.releaseForMemory(latestVisibleRoutes()) }
        context.registerComponentCallbacks(callbacks)
        onDispose { context.unregisterComponentCallbacks(callbacks) }
    }
}
