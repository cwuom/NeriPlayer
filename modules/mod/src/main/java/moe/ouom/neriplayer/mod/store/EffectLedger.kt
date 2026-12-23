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
    private val file: File, private val clock: () -> Long = System::nanoTime, private val write: (String) -> Unit = file::writeTextAtomically
) {
    private val json = Json { ignoreUnknownKeys = true }
    private var record = Record()
    private val mutableStopped = MutableStateFlow<Set<String>>(emptySet())
    val stopped: StateFlow<Set<String>> = mutableStopped.asStateFlow()

    /** 返回上次试运行时没能收尾的效果 */
    @Synchronized
    fun load(): Set<String> {
        val saved = read()
        val interrupted = saved.trials
        kept = saved
        record = Record(passed = saved.passed, stopped = saved.stopped + interrupted)
        mutableStopped.value = record.stopped
        if (interrupted.isNotEmpty()) save()
        return interrupted
    }

    /** 上次没写成，下次有机会就补上 */
    private var behind = false
    private var triedAt = 0L

    /** 磁盘上的是哪一份 */
    private var kept = Record()

    /** 只看一眼磁盘上正在试运行的是哪些模组的效果，不算收尾 */
    fun trying(): Set<String> = read().trials.mapTo(HashSet()) { it.substringBefore('/') }

    /** 返回 false 表示这一笔没能写进磁盘。那样崩溃以后就查不出是谁，这次不要显示它 */
    @Synchronized
    fun begin(key: String): Boolean {
        val before = record
        // 早就通过了的不用再试，只是顺便把上次没写成的补上
        if (key in before.passed) return true.also { change(before) }
        if (change(before.copy(trials = before.trials + key))) return true
        record = before
        return false
    }

    @Synchronized
    fun finish(key: String, passed: Boolean) {
        change(record.copy(trials = record.trials - key, passed = if (passed) record.passed + key else record.passed))
    }

    @Synchronized
    fun stop(key: String) {
        change(record.copy(trials = record.trials - key, passed = record.passed - key, stopped = record.stopped + key))
    }

    /** 用户重新打开或更新模组时，之前停掉的效果都再给一次机会 */
    @Synchronized
    fun forget(modId: String) {
        fun Set<String>.others() = filterNotTo(HashSet()) { it.startsWith("$modId/") }
        change(Record(record.passed.others(), record.stopped.others(), record.trials.others()))
    }

    private fun change(next: Record): Boolean {
        // 空间满着时，效果每顺畅一阵都会来报一次，不能每次都再写一遍
        if (next == record && !(behind && clock() - triedAt >= RETRY_NANOS)) return true
        record = next
        mutableStopped.value = next.stopped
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
        // 旧的那份里已经收尾了的，下次启动会被当成没收尾的停掉，不如去掉，最多是再试运行一次。
        // 里面还记着停掉的效果时要留着：错停一个好的可以再打开，崩溃过的不能又自己跑起来
        if (kept.stopped.isEmpty() && !record.trials.containsAll(kept.trials) && file.delete()) kept = Record()
        false
    }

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
