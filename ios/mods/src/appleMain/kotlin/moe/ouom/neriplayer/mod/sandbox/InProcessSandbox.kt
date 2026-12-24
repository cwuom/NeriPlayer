package moe.ouom.neriplayer.mod.sandbox

import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.Volatile
import kotlin.time.TimeSource
import moe.ouom.neriplayer.mod.engine.NativeScriptEngine
import moe.ouom.neriplayer.mod.engine.ScriptEngine
import moe.ouom.neriplayer.mod.engine.ScriptFailure
import moe.ouom.neriplayer.mod.engine.ScriptHost

internal fun platformConnector(): SandboxConnector = SandboxConnector { InProcessSandbox() }

/**
 * iOS 不允许应用开第二个进程，模组就在应用自己的进程里运行，每个一条专属线程和一个独立的堆
 *
 * 引擎里没有文件、网络和系统接口，脚本唯一的出口仍是发给 ModBroker 的消息，权限在那里核对，和安卓完全一样。
 * 少掉的是进程这层墙：安卓靠它兜住 QuickJS 自身的漏洞，这里只能靠引擎不带即时编译、内存和栈都有上限
 */
internal class InProcessSandbox(hardLimitMillis: Long = HARD_LIMIT_MILLIS) : Sandbox {
    private class Cell(val isolate: ModIsolate, val outbox: GuardedOutbox)

    private val started = TimeSource.Monotonic.markNow()
    private val cells = ConcurrentHashMap<String, Cell>()

    /** 已经停止但还没退出引擎的也在里面，它们同样可能卡住 */
    private val engines = ConcurrentHashMap<ModIsolate, NativeScriptEngine>()
    private val watchdog = TurnWatchdog(hardLimitMillis, { started.elapsedNow().inWholeMilliseconds }, onStuck = ::rescue)

    override fun start(modId: String, boot: IsolateBoot, inbox: IsolateOutbox) {
        val outbox = GuardedOutbox(inbox)
        lateinit var isolate: ModIsolate
        isolate = ModIsolate(boot, outbox, watchdog, { host -> TrackedEngine(isolate, host) })
        cells.put(modId, Cell(isolate, outbox))?.let(::release)
        isolate.start()
    }

    override fun deliver(modId: String, type: String, payload: String?) {
        cells[modId]?.isolate?.deliver(type, payload)
    }

    override fun stop(modId: String) {
        cells.remove(modId)?.let(::release)
    }

    override fun close() {
        cells.values.forEach(::release)
        cells.clear()
    }

    private fun release(cell: Cell) {
        cell.outbox.close()
        cell.isolate.stop()
    }

    /** 安卓此时结束整个隔离进程，别的模组也要跟着重启。这里只处理卡住的那一个 */
    private fun rescue(stuck: ModIsolate) {
        cells.entries.firstOrNull { it.value.isolate === stuck }?.let { (modId, cell) ->
            cell.outbox.fault(ScriptFailure.Interrupted, "script stopped responding")
            stop(modId)
        }
        // 没能拽出来的话，看门狗下一轮还会再报
        engines[stuck]?.abandon()
    }

    private inner class TrackedEngine(private val isolate: ModIsolate, host: ScriptHost, private val engine: NativeScriptEngine = NativeScriptEngine(host)) :
        ScriptEngine by engine {
        init {
            engines[isolate] = engine
        }

        override fun close() {
            engine.close()
            engines.remove(isolate)
        }
    }

    private companion object {
        /** 比引擎自己的单轮预算宽，正常的超时会先由中断检查处理掉 */
        const val HARD_LIMIT_MILLIS = 12_000L
    }
}

/** 脚本发出来的消息先在这里核对大小和层数，停止以后晚到的直接丢掉 */
internal class GuardedOutbox(private val inbox: IsolateOutbox) : IsolateOutbox {
    @Volatile
    private var closed = false

    override fun message(method: String, payload: String?) {
        if (closed) return
        val problem = when {
            payload == null -> null
            payload.length > MAX_MESSAGE_CHARS -> "message is too large"
            isTooDeep(payload) -> "message is nested too deeply"
            else -> null
        }
        if (problem == null) return inbox.message(method, payload)
        closed = true
        inbox.fault(ScriptFailure.OutOfMemory, problem)
    }

    override fun fault(failure: ScriptFailure, message: String) {
        if (!closed) inbox.fault(failure, message.take(MAX_FAULT_CHARS))
    }

    fun close() {
        closed = true
    }

    /** 安卓上层数太多只会抛出栈溢出，在这里会让整个应用崩溃，所以不能放进来 */
    private fun isTooDeep(payload: String): Boolean {
        var depth = 0
        var quoted = false
        var index = 0
        while (index < payload.length) {
            when (payload[index]) {
                '\\' -> if (quoted) index++
                '"' -> quoted = !quoted
                '{', '[' -> if (!quoted && ++depth > MAX_DEPTH) return true
                '}', ']' -> if (!quoted) depth--
            }
            index++
        }
        return false
    }

    private companion object {
        const val MAX_MESSAGE_CHARS = 8 * 1024 * 1024
        const val MAX_FAULT_CHARS = 4096
        const val MAX_DEPTH = 200
    }
}
