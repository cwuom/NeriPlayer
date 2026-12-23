package moe.ouom.neriplayer.mod.runtime

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class ModLogLine(val sequence: Long, val timeMillis: Long, val level: Char, val message: String)

/** 每个模组最近的日志，只留在内存里，供管理页查看 */
class ModLogs internal constructor(private val now: () -> Long) {
    private val lines = HashMap<String, ArrayDeque<ModLogLine>>()
    private var sequence = 0L
    private val mutableRevision = MutableStateFlow(0L)

    /** 有新日志时递增，界面据此决定是否重新读取 */
    val revision: StateFlow<Long> = mutableRevision.asStateFlow()

    fun of(modId: String): List<ModLogLine> = synchronized(lines) { lines[modId]?.toList().orEmpty() }

    fun clear(modId: String) {
        synchronized(lines) {
            lines.remove(modId)
            sequence += 1
            mutableRevision.value = sequence
        }
    }

    internal fun append(modId: String, level: Char, message: String) {
        synchronized(lines) {
            val buffer = lines.getOrPut(modId) { ArrayDeque() }
            if (buffer.size >= MAX_LINES) buffer.removeFirst()
            sequence += 1
            buffer.addLast(ModLogLine(sequence, now(), level, message.take(MAX_CHARS)))
            mutableRevision.value = sequence
        }
    }

    private companion object {
        const val MAX_LINES = 300
        const val MAX_CHARS = 4096
    }
}
