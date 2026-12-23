package moe.ouom.neriplayer.core.mod.signal

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem

// 这里只有和系统无关的部分，iOS 版编的是同一份

/** 比「下一首放什么」晚一点问，那边可能刚好排进了一首 */
internal const val ENDING_SETTLE_MILLIS = 2_000L

/**
 * 先送一次现在的样子，之后有变化才送
 *
 * 换了一批模组就从头再来，刚装上的才知道现在是什么样，原来就有的会多收到一次。没有人听时不收集 [states]
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun <T> statesFor(listeners: Flow<List<Any>>, ready: suspend () -> Unit, states: () -> Flow<T>): Flow<T> =
    listeners.distinctUntilChanged().flatMapLatest { all ->
        if (all.isEmpty()) emptyFlow() else flow {
            ready()
            emitAll(states().distinctUntilChanged())
        }
    }

/** 队列里已经有的不再加，同一首也只加一次 */
internal fun newSongs(queue: List<SongItem>, more: List<SongItem>): List<SongItem> {
    val known = queue.mapTo(HashSet(), SongItem::stableKey)
    return more.filter { known.add(it.stableKey()) }
}
