package moe.ouom.neriplayer.mod.crash

import java.io.File
import java.io.IOException
import java.util.Collections
import java.util.IdentityHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import moe.ouom.neriplayer.common.logging.NPLogger

/** 模组交给应用自己的进程做的事。脚本在单独的进程里，只有这几样出错时会连累整个应用 */
@Serializable
enum class ModWork {
    @SerialName("shader")
    Shader,

    @SerialName("sound")
    Sound,

    @SerialName("view")
    View
}

/** 崩溃那一刻和模组有关的情况 */
@Serializable
internal data class ModCrashClues(
    val active: Map<ModWork, Set<String>> = emptyMap(),
    /** 异常是量或画这个模组的内容时抛出来的 */
    val thrownBy: String? = null,
    /** 出错的是画界面的线程 */
    val onMain: Boolean = false,
    val message: String = ""
) {
    /** 界面都在一个线程上画，别的线程出错和屏幕上有什么没有关系 */
    val shownOnMain: Set<String> get() = if (onMain) active[ModWork.View].orEmpty() else emptySet()
}

/**
 * 记着哪些模组正在应用自己的进程里起作用，崩溃以后才说得出是谁
 *
 * 界面的每一处和崩溃处理器都要用到它，所以全应用只有一份。没有模组时什么也不记，也不写文件
 */
object ModCrashWatch {
    private const val TAG = "ModCrash"

    private const val MAX_MESSAGE_CHARS = 500

    private class Passed(val modId: String, val error: Throwable)

    private val active = MutableStateFlow<Map<ModWork, List<String>>>(emptyMap())

    @Volatile
    private var passed: Passed? = null
    private val gate = Any()
    private var files: ModCrashFiles? = null

    fun enter(work: ModWork, modId: String) = active.update { it + (work to it[work].orEmpty() + modId) }

    /** 同一个模组可能有几处同时显示，最后一处离开才算没有了 */
    fun leave(work: ModWork, modId: String) = active.update { it + (work to it[work].orEmpty() - modId) }

    /** 从现在起一直算到应用关掉。用在说不准什么时候真的停下来的事情上。返回时已经写进磁盘，之后才能真的开始 */
    suspend fun join(work: ModWork, modIds: Collection<String>) {
        if (active.value[work].orEmpty().containsAll(modIds)) return
        active.update { it + (work to (it[work].orEmpty() + modIds).distinct()) }
        withContext(Dispatchers.IO) { synchronized(gate) { files?.let { save(it, ModCrashClues(written(active.value))) } } }
    }

    inline fun <T> during(work: ModWork, modId: String, block: () -> T): T {
        enter(work, modId)
        try {
            return block()
        } finally {
            leave(work, modId)
        }
    }

    /** [error] 从 [modId] 的内容里抛了出来。外面还可能接住它，所以这里只记着，真的崩溃时才用 */
    fun passing(modId: String, error: Throwable) {
        // 内容套着内容时，最里面的那个先记
        if (passed?.error !== error) passed = Passed(modId, error)
    }

    /**
     * 原生代码崩溃时来不及写，所以着色器和音效平时有变化就写进 [directory]。模组系统运行期间一直不返回
     *
     * 界面内容只会引起 Kotlin 这边的异常，到时候再写。它随着滚动一直在变，不能每次都写磁盘
     */
    internal suspend fun keep(directory: File) {
        val current = open(ModCrashFiles(directory))
        active.map(::written).distinctUntilChanged().dropWhile { it.isEmpty() }.collect {
            // 崩溃时写下的更完整，不能再被平时的盖掉。排队的时候可能又有变化，写最新的
            synchronized(gate) { if (files === current) save(current, ModCrashClues(written(active.value))) }
        }
    }

    /** 从现在起记得下来了。不碰磁盘 */
    internal fun open(target: ModCrashFiles): ModCrashFiles =
        synchronized(gate) { files?.takeIf { it.directory == target.directory } ?: target.also { files = it } }

    /** 平时要写进磁盘的那些 */
    private fun written(all: Map<ModWork, List<String>>): Map<ModWork, Set<String>> = (all - ModWork.View).asSets()

    /** 应用马上要因为 [error] 退出了 */
    fun crashed(error: Throwable, onMain: Boolean) = synchronized(gate) {
        val target = files ?: return@synchronized
        val clues = cluesOf(error, onMain)
        // 平时那份可能还没来得及更新，和模组无关时也要去掉
        save(target, clues.takeIf { it.active.isNotEmpty() || it.thrownBy != null })
        files = null
    }

    internal fun cluesOf(error: Throwable, onMain: Boolean): ModCrashClues {
        // 内存用完时，正好轮到谁谁就抛出异常，不一定是它占的
        val causes = error.withCauses().takeUnless { all -> all.any { it is OutOfMemoryError } }.orEmpty()
        return ModCrashClues(
            active.value.asSets(), passed?.takeIf { it.error in causes }?.modId, onMain,
            "${error.javaClass.simpleName}: ${error.message.orEmpty()}".take(MAX_MESSAGE_CHARS)
        )
    }

    private fun save(target: ModCrashFiles, clues: ModCrashClues?) = try {
        target.clues = clues
    } catch (error: IOException) {
        NPLogger.w(TAG, "the mods in use could not be written down", error)
        // 旧的那份说的是别的模组，留着会怪错人
        target.clues = null
    }

    private fun Map<ModWork, List<String>>.asSets(): Map<ModWork, Set<String>> = filterValues { it.isNotEmpty() }.mapValues { it.value.toSet() }

    private fun Throwable.withCauses(): Set<Throwable> {
        val seen = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
        var next: Throwable? = this
        while (next != null && seen.add(next)) next = next.cause
        return seen
    }

    /** 只给测试用：全应用只有一份，用例之间要清空 */
    internal fun reset() = synchronized(gate) {
        active.value = emptyMap()
        passed = null
        files = null
    }
}
