package moe.ouom.neriplayer.mod.runtime

import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.mod.manifest.ModTask
import moe.ouom.neriplayer.mod.store.InstalledMod

/**
 * 每隔几小时做一次的事
 *
 * 只在应用开着的时候计时，不唤醒设备；关着的时候错过的，下次打开后补做一次。
 * 没有模组登记任务时这里什么都不做
 */
internal class ModTasks(private val file: File, private val now: () -> Long) {
    /** [code] 认得出模组更新过或改过代码 */
    private class Due(val modId: String, val task: ModTask, val code: String) {
        val key = "$modId/${task.id}"
        val interval = (task.hours.coerceIn(MIN_HOURS, MAX_HOURS) * HOUR_MILLIS).toLong()

        override fun equals(other: Any?) = other is Due && key == other.key && interval == other.interval && code == other.code
        override fun hashCode() = key.hashCode()
    }

    /** 每件事上一次做的时刻 */
    private val done = ConcurrentHashMap<String, Long>()

    @Volatile
    private var current = emptySet<Due>()

    fun load() {
        if (!file.exists()) return
        try {
            done.putAll(Json.decodeFromString<Map<String, Long>>(file.readText()))
        } catch (error: IOException) {
            NPLogger.w(TAG, "task times could not be read", error)
        } catch (error: SerializationException) {
            NPLogger.w(TAG, "task times are damaged", error)
        }
    }

    /**
     * 同一个模组的事一件一件做，不同的模组互不等待。别的模组装上或停用时，正在做的照常做完。
     * 到了时间上一次还没做完的，这一次就不做了。排队时模组更新了或停用了的也不做，新的代码按它自己的时间来
     */
    suspend fun follow(mods: Flow<List<InstalledMod>>, run: suspend (modId: String, taskId: String) -> Unit) = coroutineScope {
        val turns = HashMap<String, Mutex>()
        val unfinished = ConcurrentHashMap.newKeySet<String>()
        mods.map { all -> all.filter(InstalledMod::running).flatMap(::tasksOf) }
            .distinctUntilChanged()
            .onEach { current = it.toSet() }
            .collectLatest { tasks ->
                if (tasks.isNotEmpty()) keepTime(tasks) { due ->
                    val turn = turns.getOrPut(due.modId, ::Mutex)
                    if (unfinished.add(due.key)) launch {
                        try {
                            turn.withLock { if (due in current) run(due.modId, due.task.id) }
                        } finally {
                            unfinished -= due.key
                        }
                    }
                }
            }
    }

    private fun tasksOf(mod: InstalledMod): List<Due> = mod.contributions.tasks.take(MAX_TASKS).map { Due(mod.id, it, mod.sha256) }

    private suspend fun keepTime(tasks: List<Due>, start: (Due) -> Unit) {
        // 第一次见到的从现在算起。时钟往回拨过的也重新算，不然要等很久
        val begin = now()
        tasks.forEach { task -> done.compute(task.key) { _, last -> last?.takeIf { it <= begin } ?: begin } }
        save(tasks)
        // 刚打开应用时先让界面和播放准备好
        delay(SETTLE_MILLIS)
        while (true) {
            for (task in tasks) {
                val time = now()
                val waited = time - done.getValue(task.key)
                if (waited in 0 until task.interval) continue
                // 先记下来再做，做到一半应用被关掉也不会每次打开都重来。时钟往回拨过时只是重新算起
                done[task.key] = time
                save(tasks)
                if (waited > 0) start(task)
            }
            delay(tasks.minOf { done.getValue(it.key) + it.interval - now() }.coerceIn(CHECK_MILLIS, HOUR_MILLIS.toLong()))
        }
    }

    private fun save(tasks: List<Due>) {
        done.keys.retainAll(tasks.map { it.key }.toSet())
        try {
            file.writeText(Json.encodeToString(done.toMap()))
        } catch (error: IOException) {
            NPLogger.w(TAG, "task times could not be saved", error)
        }
    }

    companion object {
        private const val TAG = "ModTasks"
        private const val HOUR_MILLIS = 60 * 60 * 1000f
        private const val MIN_HOURS = 0.5f
        private const val MAX_HOURS = 24f * 30
        private const val MAX_TASKS = 10
        private const val SETTLE_MILLIS = 20_000L
        private const val CHECK_MILLIS = 60_000L

        /** 登记得和实际做的不一样的地方，写进模组的日志，不然作者只能干等 */
        fun problems(tasks: List<ModTask>): List<String> = tasks.take(MAX_TASKS).filter { it.hours !in MIN_HOURS..MAX_HOURS }
            .map { "task ${it.id}: hours must be from $MIN_HOURS to ${MAX_HOURS.toInt()}, ${it.hours} was changed to the nearest" } +
            tasks.drop(MAX_TASKS).map { "task ${it.id} is ignored, a mod can have up to $MAX_TASKS tasks" }
    }
}
