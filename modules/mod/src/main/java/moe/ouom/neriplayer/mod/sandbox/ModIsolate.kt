package moe.ouom.neriplayer.mod.sandbox

import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeUnit
import moe.ouom.neriplayer.mod.engine.ScriptEngine
import moe.ouom.neriplayer.mod.engine.ScriptException
import moe.ouom.neriplayer.mod.engine.ScriptFailure
import moe.ouom.neriplayer.mod.engine.ScriptHost
import moe.ouom.neriplayer.mod.pack.ModCode
import moe.ouom.neriplayer.mod.pack.PackPaths

/** 一次启动所需的全部输入，脚本顺序为公共运行时、对应类型的 API、模组本体 */
internal class IsolateBoot(
    val bootJson: String,
    val scripts: List<IsolateScript>,
    /** 模组由几个文件组成时，能被引用的那些：路径和内容。单个脚本的模组为空 */
    val files: Map<String, String>? = null
) {
    /** 没有启动参数就只检查语法。没装运行时，脚本就算执行也什么都做不了，何况这里不执行 */
    val checksOnly: Boolean get() = bootJson.isEmpty()
}

internal class IsolateScript(val fileName: String, val source: String)

/** 隔离进程发往主进程的消息，实现方要能在脚本线程上安全调用 */
internal interface IsolateOutbox {
    fun message(method: String, payload: String?)
    fun fault(failure: ScriptFailure, message: String)
}

/**
 * 一个正在运行的模组：独立的 QuickJS 堆加一条专属线程
 *
 * 所有脚本代码只在 [executor] 上执行，外部方法都可以从任意线程调用
 */
internal class ModIsolate(
    private val boot: IsolateBoot,
    private val outbox: IsolateOutbox,
    private val watchdog: TurnWatchdog,
    private val createEngine: (ScriptHost) -> ScriptEngine,
    private val turnBudgetMillis: Long = TURN_BUDGET_MILLIS,
    private val executor: ScheduledExecutorService = newIsolateExecutor()
) {
    private val timers = HashMap<Long, Future<*>>()
    private val imported = HashSet<String>()

    @Volatile
    private var engine: ScriptEngine? = null

    @Volatile
    private var stopped = false

    fun start() = submit {
        val created = createEngine(host)
        engine = created
        val entry = boot.scripts.last()
        if (boot.checksOnly) {
            check(created, entry)
            outbox.message(CHECKED, null)
            return@submit
        }
        for (script in boot.scripts) {
            created.evaluate(script.source, script.fileName, START_BUDGET_MILLIS, isModule = script === entry && boot.files != null)
        }
        created.dispatch("started", null, START_BUDGET_MILLIS)
        // 解析源码会留下大量一次性对象，启动后回收一次，常驻内存能降到引擎基线附近
        created.collectGarbage()
    }

    /** 从入口出发能走到的文件一次就都查了，剩下没有人引用的再一个一个查 */
    private fun check(engine: ScriptEngine, entry: IsolateScript) {
        engine.check(entry.source, entry.fileName, START_BUDGET_MILLIS, isModule = boot.files != null)
        boot.files.orEmpty().forEach { (path, source) ->
            val waiting = PackPaths.isScript(path) && path != entry.fileName && path !in imported
            if (waiting) engine.check(source, path, START_BUDGET_MILLIS, isModule = true)
        }
    }

    fun deliver(type: String, payload: String?) = submit {
        engine?.dispatch(type, payload, turnBudgetMillis)
    }

    /** 不等它停下来就返回。[onGone] 在正执行的那一轮和收拾都结束以后，在它自己的线程上调用 */
    fun stop(onGone: () -> Unit = {}) {
        if (stopped) return
        stopped = true
        engine?.cancel()
        runCatching {
            executor.execute {
                // 释放引擎也是在执行原生代码，出了事同样要查得到
                watchdog.enter(this)
                try {
                    timers.values.forEach { it.cancel(false) }
                    timers.clear()
                    engine?.close()
                    engine = null
                } finally {
                    watchdog.exit(this)
                    onGone()
                    // 只能在这里关。Android 的线程池一关，还排着队的全都取消，这一件也不会做，引擎的内存就再也还不回去
                    executor.shutdown()
                }
            }
        }
    }

    private fun submit(turn: () -> Unit) {
        try {
            executor.execute { runTurn(turn) }
        } catch (_: RejectedExecutionException) {
            // 已经停止，晚到的消息直接丢弃
        }
    }

    private fun runTurn(turn: () -> Unit) {
        if (stopped) return
        watchdog.enter(this)
        try {
            turn()
        } catch (error: ScriptException) {
            if (!stopped) outbox.fault(error.failure, error.message.orEmpty())
        } finally {
            watchdog.exit(this)
        }
    }

    private val host = object : ScriptHost {
        override fun call(method: String, payload: String?): String? {
            when (method) {
                "boot" -> return boot.bootJson
                "module" -> return module(payload.orEmpty())
                "utf8.decode" -> return ScriptTransforms.decodeUtf8(payload.orEmpty())
                "timer.set" -> scheduleTimer(payload.orEmpty())
                "timer.clear" -> payload?.toLongOrNull()?.let(timers::remove)?.cancel(false)
                else -> outbox.message(method, payload)
            }
            return null
        }

        override fun transform(
            operation: String,
            text: String?,
            first: ByteArray?,
            second: ByteArray?,
            third: ByteArray?
        ): ByteArray = ScriptTransforms.apply(operation, text, first, second, third)
    }

    /** 引用不到时说清楚原因，写代码的人直接就能改对 */
    private fun module(path: String): String {
        val files = boot.files ?: throw IllegalArgumentException("this mod is a single file. Pack it as a ZIP to import '$path'")
        files[path]?.let { source -> return source.also { imported += path } }
        val hint = when {
            "$path.js" in files -> ". Did you mean '$path.js'?"
            PackPaths.extension(path) !in PackPaths.IMPORTABLE -> ". Only ${PackPaths.IMPORTABLE.joinToString()} files can be imported, read others with neri.assets"
            else -> files.keys.firstOrNull { it.equals(path, ignoreCase = true) }?.let { ". Did you mean '$it'?" }
                ?: ". Texts over ${ModCode.MAX_TEXT_BYTES / 1024} KB are read with neri.assets".takeUnless { PackPaths.isScript(path) }.orEmpty()
        }
        throw IllegalArgumentException("there is no file '$path' to import in this mod$hint")
    }

    /** 格式为 "id,延迟毫秒,是否重复"，由 core.js 拼出 */
    private fun scheduleTimer(specification: String) {
        val parts = specification.split(',')
        val id = parts[0].toLong()
        val delay = parts[1].toDouble().toLong().coerceIn(0L, MAX_TIMER_DELAY_MILLIS)
        val repeating = parts[2] == "1"
        check(timers.size < MAX_TIMERS) { "too many active timers" }
        val fire = Runnable {
            runTurn {
                if (!repeating) timers.remove(id)
                engine?.dispatch("timer", id.toString(), turnBudgetMillis)
            }
        }
        timers[id] = if (repeating) {
            executor.scheduleWithFixedDelay(fire, delay, delay.coerceAtLeast(MINIMUM_INTERVAL_MILLIS), TimeUnit.MILLISECONDS)
        } else {
            executor.schedule(fire, delay, TimeUnit.MILLISECONDS)
        }
    }

    companion object {
        /** 语法没有问题时的回答，有问题时是一次 fault */
        const val CHECKED = "checked"

        /** 混淆过的脚本启动时要先还原字符串表，比平时的一轮慢得多 */
        const val START_BUDGET_MILLIS = 8_000L
        const val TURN_BUDGET_MILLIS = 4_000L
        const val MINIMUM_INTERVAL_MILLIS = 250L
        private const val MAX_TIMERS = 256
        private const val MAX_TIMER_DELAY_MILLIS = 24L * 60 * 60 * 1000
        private const val THREAD_STACK_BYTES = 1024L * 1024

        private fun newIsolateExecutor(): ScheduledExecutorService {
            val threads = ThreadFactory { Thread(null, it, "neri-mod", THREAD_STACK_BYTES).apply { isDaemon = true } }
            return ScheduledThreadPoolExecutor(1, threads).apply {
                removeOnCancelPolicy = true
                executeExistingDelayedTasksAfterShutdownPolicy = false
                continueExistingPeriodicTasksAfterShutdownPolicy = false
            }
        }
    }
}

/**
 * QuickJS 只在字节码的检查点上响应中断，个别内建函数可以长时间不经过检查点
 * （例如对超长伪数组调用 indexOf）。超过硬上限时唯一可靠的办法是结束整个隔离进程
 */
internal class TurnWatchdog(
    private val hardLimitMillis: Long,
    private val now: () -> Long,
    private val scheduler: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "neri-mod-watchdog").apply { isDaemon = true }
    },
    private val onTurn: (ModIsolate, running: Boolean) -> Unit = { _, _ -> },
    private val onStuck: (ModIsolate) -> Unit
) {
    private val running = HashMap<ModIsolate, Long>()
    private var armed = false

    @Synchronized
    fun enter(isolate: ModIsolate) {
        running[isolate] = now()
        onTurn(isolate, true)
        arm()
    }

    @Synchronized
    fun exit(isolate: ModIsolate) {
        running.remove(isolate)
        onTurn(isolate, false)
    }

    // 只有脚本正在执行时才会排下一次检查，空闲时没有任何周期唤醒
    private fun arm() {
        if (armed) return
        armed = true
        scheduler.schedule(::check, hardLimitMillis, TimeUnit.MILLISECONDS)
    }

    private fun check() {
        val stuck = synchronized(this) {
            armed = false
            val current = now()
            running.entries.firstOrNull { current - it.value >= hardLimitMillis }?.key.also {
                if (it == null && running.isNotEmpty()) arm()
            }
        }
        if (stuck != null) onStuck(stuck)
    }
}
