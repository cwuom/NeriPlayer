package moe.ouom.neriplayer.mod.store

import java.io.File
import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import moe.ouom.neriplayer.common.io.writeTextAtomically
import moe.ouom.neriplayer.common.logging.NPLogger

/**
 * 记录每个着色器效果的试运行结果
 *
 * 着色器在应用自己的进程里绘制，写坏了可能连同应用一起崩溃。所以第一次显示前先落盘记一笔，
 * 平稳跑完才算通过；如果应用在这期间消失，下次启动时那一笔还在，对应的效果就不再启用
 */
internal class EffectLedger(
    private val file: File, private val clock: () -> Long = System::nanoTime,
    /** 正在试运行的是哪些模组的效果。每次变化先说一声再写进磁盘 */
    private val trying: (modIds: Set<String>) -> Unit = {},
    private val write: (String) -> Unit = file::writeTextAtomically
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val mutableStopped = MutableStateFlow<Set<String>>(emptySet())
    private var record = Record()
        set(value) {
            field = value
            mutableStopped.value = value.stopped
            trying(value.trials.mapTo(HashSet()) { it.substringBefore('/') })
        }
    val stopped: StateFlow<Set<String>> = mutableStopped.asStateFlow()

    /** 返回上次试运行时没能收尾的效果 */
    @Synchronized
    fun load(): Set<String> {
        val saved = read()
        val interrupted = saved.trials
        kept = saved
        record = Record(passed = saved.passed, stopped = saved.stopped + interrupted)
        if (interrupted.isNotEmpty()) save()
        return interrupted
    }

    /** 上次没写成，下次有机会就补上 */
    private var behind = false
    private var triedAt = 0L

    /** 磁盘上的是哪一份 */
    private var kept = Record()

    /** 每个效果现在有几处在用。页面重新来过时，新的一处可能先开始，旧的那处后收尾，不能把新的那一笔也划掉 */
    private val users = HashMap<String, Int>()

    /**
     * 返回 false 表示这一笔没能写进磁盘。那样崩溃以后就查不出是谁，这次不要显示它
     *
     * 每次返回 true 以后都要 [end] 一次
     */
    @Synchronized
    fun begin(key: String): Boolean {
        val before = record
        // 早就通过了的不用再试，只是顺便把上次没写成的补上
        val started = if (key in before.passed) true.also { change(before) } else change(before.copy(trials = before.trials + key))
        if (started) users.merge(key, 1, Int::plus) else record = before
        return started
    }

    /** 平稳地画过一阵了，之后还会接着画 */
    @Synchronized
    fun pass(key: String) {
        change(record.copy(trials = record.trials - key, passed = record.passed + key))
    }

    /** 其中一处不再画了。还没有通过的话，等所有的都不画了才算试完 */
    @Synchronized
    fun end(key: String) {
        val left = users.merge(key, -1, Int::plus) ?: 0
        if (left > 0) return
        users.remove(key)
        change(record.copy(trials = record.trials - key))
    }

    @Synchronized
    fun stop(key: String) {
        change(record.copy(trials = record.trials - key, passed = record.passed - key, stopped = record.stopped + key))
    }

    /** 用户重新打开或更新模组时，之前停掉的效果都再给一次机会。返回的是停掉过的那些，没更新成时用 [stopAgain] 放回去 */
    @Synchronized
    fun forget(modId: String): Set<String> {
        fun Set<String>.others() = filterNotTo(HashSet()) { it.startsWith("$modId/") }
        val old = record
        change(Record(old.passed.others(), old.stopped.others(), old.trials.others()))
        return old.stopped - record.stopped
    }

    @Synchronized
    fun stopAgain(keys: Set<String>) {
        change(record.copy(passed = record.passed - keys, stopped = record.stopped + keys, trials = record.trials - keys))
    }

    private fun change(next: Record): Boolean {
        // 空间满着时，效果每顺畅一阵都会来报一次，不能每次都再写一遍
        if (next == record && !(behind && clock() - triedAt >= RETRY_NANOS)) return true
        record = next
        return save()
    }

    private fun save(): Boolean = try {
        triedAt = clock()
        file.parentFile?.mkdirs()
        write(json.encodeToString(record))
        kept = record
        behind = false
        true
    } catch (error: IOException) {
        NPLogger.w(TAG, "effect trial record could not be saved", error)
        behind = true
        if (isOutdated(kept) && file.delete()) kept = Record()
        false
    }

    /**
     * [old] 里的都已经好好收尾了。留着的话，下次启动会当成没收尾的停掉，不如去掉，最多是再试运行一次
     *
     * 只要还有一个停掉的、或者还在试运行的要靠它，就得留着：错停一个好的可以再打开，崩溃过的不能又自己跑起来
     */
    private fun isOutdated(old: Record): Boolean =
        old.trials.isNotEmpty() && old.stopped.isEmpty() && old.trials.none { it in record.trials || it in record.stopped }

    private fun read(): Record = try {
        if (file.exists()) json.decodeFromString(file.readText()) else Record()
    } catch (error: SerializationException) {
        NPLogger.w(TAG, "effect trial record is unreadable", error)
        Record()
    } catch (error: IOException) {
        NPLogger.w(TAG, "effect trial record could not be read", error)
        Record()
    }

    @Serializable
    private data class Record(
        val passed: Set<String> = emptySet(),
        val stopped: Set<String> = emptySet(),
        val trials: Set<String> = emptySet()
    )

    private companion object {
        const val TAG = "ModEffects"
        const val RETRY_NANOS = 30_000_000_000L
    }
}
