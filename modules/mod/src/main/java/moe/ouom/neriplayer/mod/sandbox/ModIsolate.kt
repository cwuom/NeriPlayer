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

/** 一次启动所需的全部输入，脚本顺序为公共运行时、对应类型的 API、模组本体 */
internal class IsolateBoot(
    val bootJson: String,
    val scripts: List<IsolateScript>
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

    @Volatile
    private var engine: ScriptEngine? = null

    @Volatile
    private var stopped = false

    fun start() = submit {
        val created = createEngine(host)
        engine = created
        if (boot.checksOnly) {
            for (script in boot.scripts) created.check(script.source, script.fileName, START_BUDGET_MILLIS)
            outbox.message(CHECKED, null)
            return@submit
        }
        for (script in boot.scripts) created.evaluate(script.source, script.fileName, START_BUDGET_MILLIS)
        created.dispatch("started", null, START_BUDGET_MILLIS)
        // 解析源码会留下大量一次性对象，启动后回收一次，常驻内存能降到引擎基线附近
        created.collectGarbage()
    }

    fun deliver(type: String, payload: String?) = submit {
        engine?.dispatch(type, payload, turnBudgetMillis)
    }

    fun stop() {
        if (stopped) return
        stopped = true
        engine?.cancel()
        runCatching {
            executor.execute {
                timers.values.forEach { it.cancel(false) }
                timers.clear()
                engine?.close()
                engine = null
            }
        }
        executor.shutdown()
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
    private val onStuck: (ModIsolate) -> Unit
) {
    private val running = HashMap<ModIsolate, Long>()
    private var armed = false

    @Synchronized
    fun enter(isolate: ModIsolate) {
        running[isolate] = now()
        arm()
    }

    @Synchronized
    fun exit(isolate: ModIsolate) {
        running.remove(isolate)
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
