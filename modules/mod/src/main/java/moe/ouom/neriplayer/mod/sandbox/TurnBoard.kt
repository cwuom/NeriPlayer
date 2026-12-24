package moe.ouom.neriplayer.mod.sandbox

import android.os.SharedMemory
import java.nio.ByteBuffer
import moe.ouom.neriplayer.common.logging.NPLogger

/**
 * 隔离进程里每个模组这一刻是不是正在执行代码，一个模组一个字节
 *
 * 放在两个进程共用的内存里：那边整个崩掉时来不及说话，这边照样读得到是谁。
 * 这边只读，内容是对面写的，最多让人看错是哪个模组
 */
internal class TurnBoard(
    /** 系统没有给内存时为空，那样只是崩溃以后查不出是谁 */
    val memory: SharedMemory?,
    private val cells: ByteBuffer,
    private val release: () -> Unit = {}
) : AutoCloseable {
    private val slots = HashMap<String, Int>()
    private var closed = false

    /** 模组在板上的位置，超出 [cells] 的不会被记录 */
    @Synchronized
    fun slotOf(modId: String): Int = slots.getOrPut(modId) { slots.size }

    @Synchronized
    fun running(): Set<String> =
        if (closed) emptySet() else slots.filterValues { it < cells.capacity() && cells.get(it) != IDLE }.keys.toSet()

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        release()
    }

    companion object {
        private const val SLOTS = 1024
        private const val IDLE: Byte = 0

        /** 只是用来查是谁的，不管为什么要不到内存，模组都照样运行 */
        fun create(share: () -> TurnBoard = ::shared): TurnBoard = try {
            share()
        } catch (error: Exception) {
            NPLogger.w("ModSandbox", "no memory for the turn board", error)
            TurnBoard(null, ByteBuffer.allocate(SLOTS))
        }

        private fun shared(): TurnBoard {
            val memory = SharedMemory.create("neri-mod-turns", SLOTS)
            val cells = try {
                memory.mapReadOnly()
            } catch (error: Exception) {
                memory.close()
                throw error
            }
            return TurnBoard(memory, cells) {
                SharedMemory.unmap(cells)
                memory.close()
            }
        }
    }
}

/** 隔离进程里写的那一头。脚本线程、看门狗和 Binder 线程都会来，所以一次只能有一个在写 */
internal class TurnMarks {
    private val slots = HashMap<ModIsolate, Int>()

    /** 同一个模组刚停下又启动时，新旧两个在同一个位置上，都停了才算没在运行 */
    private val running = HashSet<ModIsolate>()

    /** 主进程没有给内存时为空，什么也不记 */
    private var cells: ByteBuffer? = null

    @Synchronized
    fun open(board: ByteBuffer) {
        cells = board
    }

    @Synchronized
    fun seat(isolate: ModIsolate, slot: Int) {
        slots[isolate] = slot
    }

    /** [isolate] 的线程已经做完最后一件事。只是叫它停下时还不能走：它可能还在执行，这时出事仍然要算上它 */
    @Synchronized
    fun leave(isolate: ModIsolate) {
        mark(isolate, false)
        slots.remove(isolate)
    }

    /** 进程马上要因为其中一个结束，是谁已经说过了，正好也在运行的那些不用跟着担 */
    @Synchronized
    fun clear() {
        val board = cells ?: return
        cells = null
        for (slot in 0 until board.capacity()) board.put(slot, 0)
    }

    @Synchronized
    fun mark(isolate: ModIsolate, isRunning: Boolean) {
        val slot = slots[isolate] ?: return
        if (isRunning) running += isolate else running -= isolate
        val board = cells ?: return
        if (slot < board.capacity()) board.put(slot, if (running.any { slots[it] == slot }) 1 else 0)
    }
}
