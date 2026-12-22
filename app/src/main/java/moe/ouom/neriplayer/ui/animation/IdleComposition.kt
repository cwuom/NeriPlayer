package moe.ouom.neriplayer.ui.animation

import android.os.Looper
import android.os.MessageQueue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.layout.SubcomposeLayoutState
import androidx.compose.ui.layout.SubcomposeLayoutState.PausedPrecomposition
import androidx.compose.ui.layout.SubcomposeSlotReusePolicy
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/** 一片组合最多占用的主线程时间；120Hz 下一帧是 8.3ms，留出一半以上给真正的绘制 */
private const val COMPOSITION_SLICE_NANOS = 3_000_000L
private const val QUIET_POLL_MS = 240L

/** 数据多半在内容搭好之后几秒内才到，隔这么久各补一次 */
internal val CatchUpDelaysMs = longArrayOf(2_500L, 6_000L)

/** 分片推进到完成；每一片都先等 [awaitTurn]，[isCurrent] 为 false 时放弃并返回 false */
internal suspend fun PausedPrecomposition.resumeInSlices(
    awaitTurn: suspend () -> Unit,
    isCurrent: () -> Boolean
): Boolean {
    while (true) {
        awaitTurn()
        if (!isCurrent()) return false
        // 等待期间状态变化会让已完成的组合重新变成未完成，所以每轮都重新判断
        if (isComplete) return true
        val deadline = System.nanoTime() + COMPOSITION_SLICE_NANOS
        resume { System.nanoTime() >= deadline }
    }
}

/** 等到主线程没有待处理的消息，并且 [isQuiet] 认为现在不会打扰用户 */
internal suspend fun awaitQuietMainThread(isQuiet: () -> Boolean) {
    awaitMainThreadIdle()
    while (!isQuiet()) {
        delay(QUIET_POLL_MS)
        awaitMainThreadIdle()
    }
}

/** 主线程消息处理完、正要休眠时才返回，不和帧绘制抢时间 */
private suspend fun awaitMainThreadIdle() {
    val queue = Looper.myQueue()
    suspendCancellableCoroutine { continuation ->
        val handler = MessageQueue.IdleHandler {
            continuation.resume(Unit)
            false
        }
        queue.addIdleHandler(handler)
        continuation.invokeOnCancellation { queue.removeIdleHandler(handler) }
    }
}

/**
 * 预先组合、但还没有出现的内容
 *
 * 出现之前只有一份没有提交的组合：不产生节点，不运行副作用，期间状态变化也只是记下来，
 * 等下一次空闲或真正出现时再补算
 */
@Stable
internal class PreparedContentState {
    val slots = SubcomposeLayoutState(SubcomposeSlotReusePolicy(0))
    private var pending: PausedPrecomposition? = null

    suspend fun prepare(content: @Composable () -> Unit, awaitTurn: suspend () -> Unit) {
        awaitTurn()
        val composition = pending ?: slots.createPausedPrecomposition(PreparedSlot, content).also { pending = it }
        composition.resumeInSlices(awaitTurn) { pending === composition }
        CatchUpDelaysMs.forEach { wait ->
            delay(wait)
            composition.resumeInSlices(awaitTurn) { pending === composition }
        }
    }

    /** 真正出现时由布局接手，剩下没组合完的部分会在那次测量里补齐 */
    fun handOver() {
        pending = null
    }

    fun discard() {
        pending?.cancel()
        pending = null
    }

    companion object {
        const val PreparedSlot = "prepared"
    }
}

/**
 * [shown] 为 true 时与直接调用 [content] 等价；为 false 时在空闲时间把它提前组合好，
 * 出现的那一帧就只剩提交和布局。[prepareKey] 变化后会再找空闲补算一次
 */
@Composable
internal fun PreparedContentHost(
    shown: () -> Boolean,
    prepares: Boolean,
    prepareKey: Any?,
    isQuiet: () -> Boolean,
    startDelayMillis: Long,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    val state = remember { PreparedContentState() }
    val latestContent by rememberUpdatedState(content)
    val latestQuiet by rememberUpdatedState(isQuiet)
    val slot: @Composable () -> Unit = remember { { latestContent() } }
    SubcomposeLayout(state.slots, modifier) { constraints ->
        val placeables = if (shown()) {
            state.handOver()
            subcompose(PreparedContentState.PreparedSlot, slot).map { it.measure(constraints) }
        } else {
            emptyList()
        }
        layout(constraints.maxWidth, constraints.maxHeight) {
            placeables.forEach { it.place(0, 0) }
        }
    }
    PrepareWhileHidden(state, slot, shown, prepares, prepareKey, startDelayMillis) { latestQuiet() }
}

@Composable
private fun PrepareWhileHidden(
    state: PreparedContentState,
    slot: @Composable () -> Unit,
    shown: () -> Boolean,
    prepares: Boolean,
    prepareKey: Any?,
    startDelayMillis: Long,
    isQuiet: () -> Boolean
) {
    val hidden = !shown()
    LaunchedEffect(state, hidden, prepares, prepareKey) {
        if (!hidden) return@LaunchedEffect
        if (!prepares) {
            state.discard()
            return@LaunchedEffect
        }
        delay(startDelayMillis)
        // 上一次显示留下的子组合要等一次测量才释放，新的不能抢在它前面占用槽位
        withFrameNanos { }
        state.prepare(slot) { awaitQuietMainThread(isQuiet) }
    }
}
