package moe.ouom.neriplayer.mod.crash

import java.io.File
import java.io.IOException
import java.util.Collections
import java.util.IdentityHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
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

    /** 着色器还在编译，或者只是画一张预览图，屏幕上看不到它 */
    @SerialName("compile")
    Compile,

    /** 着色器还没有平稳地画满一阵 */
    @SerialName("trial")
    Trial,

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
    private const val RETRY_NANOS = 30_000_000_000L

    private class Passed(val modId: String, val error: Throwable)

    /** 每次变化都是新的一份。直接放 Map 的话，换过去又马上换回来不会通知，磁盘上就停在中间那一份 */
    private class InUse(val mods: Map<ModWork, List<String>> = emptyMap()) {
        fun with(work: ModWork, change: (List<String>) -> List<String>) = InUse(mods + (work to change(mods[work].orEmpty())))

        /** 平时要写进磁盘的那些 */
        val kept: Map<ModWork, Set<String>> get() = (mods - ModWork.View).asSets()
    }

    private val active = MutableStateFlow(InUse())

    @Volatile
    private var passed: Passed? = null
    private val gate = Any()
    private var files: ModCrashFiles? = null

    /** 最后写进磁盘的是哪些，写完了才更新。[behind] 表示没有写成，为空表示这次运行还没写过，磁盘上的是上一次的 */
    @Volatile
    private var written: Map<ModWork, Set<String>> = emptyMap()

    @Volatile
    private var behind: Boolean? = null

    /** 上次写磁盘是什么时候 */
    private var triedAt = 0L

    internal var clock: () -> Long = System::nanoTime

    fun enter(work: ModWork, modId: String) = active.update { it.with(work) { mods -> mods + modId } }

    /** 同一个模组可能有几处同时显示，最后一处离开才算没有了 */
    fun leave(work: ModWork, modId: String) = active.update { it.with(work) { mods -> mods - modId } }

    /** 正在试运行着色器的换成 [modIds] 这些。通过没有由记账的那边说了算，所以每次都是整份换掉 */
    internal fun trying(modIds: Set<String>) = active.update { it.with(ModWork.Trial) { modIds.toList() } }

    /** 从现在起一直算到应用关掉。用在说不准什么时候真的停下来的事情上。返回 true 时已经写进磁盘，之后才能真的开始 */
    suspend fun join(work: ModWork, modIds: Collection<String>): Boolean {
        active.update { it.with(work) { mods -> (mods + modIds).distinct() } }
        return settle()
    }

    /** 等到现在用着的都写进磁盘。之后才真的开始画，这样第一帧就出错也查得到。返回 false 时没有写成 */
    suspend fun settle(): Boolean = withContext(Dispatchers.IO) {
        // 写没写过要等别人写完才看得准：正在写的可能是更早的样子，写完就把现在的盖掉了
        catchUp(retry = true)
        behind != true
    }

    /** 让磁盘上的跟上现在的样子。崩溃时写下的更完整，那以后 [files] 是空的，不会再被盖掉 */
    @PublishedApi
    internal fun catchUp(retry: Boolean = false) = synchronized(gate) {
        val now = active.value.kept
        // 没写成的过一阵子再补。空间满着的时候，不能页面每动一下都写一遍
        val late = behind == true && (retry || clock() - triedAt >= RETRY_NANOS)
        val target = files?.takeIf { now != written || late } ?: return@synchronized
        triedAt = clock()
        behind = !save(target, ModCrashClues(now))
        written = now
    }

    inline fun <T> during(work: ModWork, modId: String, block: () -> T): T {
        enter(work, modId)
        try {
            return block()
        } finally {
            leave(work, modId)
        }
    }

    /** 编译或预先画一次 [modId] 的着色器。写进磁盘以后才开始，所以要在后台线程上调用 */
    inline fun <T> compiling(modId: String, block: () -> T): T = during(ModWork.Compile, modId) {
        catchUp(retry = true)
        block()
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
        open(ModCrashFiles(directory))
        active.collect { catchUp() }
    }

    /** 从现在起记得下来了。不碰磁盘 */
    internal fun open(target: ModCrashFiles) = synchronized(gate) {
        if (files?.directory == target.directory) return@synchronized
        files = target
        written = emptyMap()
        behind = null
    }

    /** 用户看过上次的崩溃了，去掉那时的记录。模组系统可能已经启动，这次写过的话，磁盘上就是这次的，要留着 */
    internal fun forgetLast(directory: File) = synchronized(gate) {
        if (files?.directory != directory || behind == null) ModCrashFiles(directory).clues = null
    }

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
            active.value.mods.asSets(), passed?.takeIf { it.error in causes }?.modId, onMain,
            "${error.javaClass.simpleName}: ${error.message.orEmpty()}".take(MAX_MESSAGE_CHARS)
        )
    }

    private fun save(target: ModCrashFiles, clues: ModCrashClues?): Boolean = try {
        target.clues = clues
        true
    } catch (error: IOException) {
        NPLogger.w(TAG, "the mods in use could not be written down", error)
        // 旧的那份说的是别的模组，留着会怪错人
        target.clues = null
        false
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
        active.value = InUse()
        written = emptyMap()
        behind = null
        passed = null
        files = null
        clock = System::nanoTime
    }
}
