package moe.ouom.neriplayer.ui.screen.playlist.completion

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 同一时间最多让 [limit] 首歌通过，先来的先走
 *
 * [limit] 中途可以改：调大马上多放几首进来，调小时不打断正在做的，做完才慢慢减下来
 */
internal class SongCompletionLanes(private val limit: StateFlow<Int>) {
    private val door = Mutex()
    private val taken = MutableStateFlow(0)

    suspend fun <T> pass(work: suspend () -> T): T {
        door.withLock {
            combine(taken, limit) { now, most -> now < most }.first { it }
            taken.update { it + 1 }
        }
        try {
            return work()
        } finally {
            taken.update { it - 1 }
        }
    }
}
