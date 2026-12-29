package moe.ouom.neriplayer.mod.sandbox

import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.os.Process
import android.os.RemoteException
import android.os.SharedMemory
import android.os.SystemClock
import android.system.ErrnoException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.json.Json
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.mod.engine.NativeScriptEngine
import moe.ouom.neriplayer.mod.engine.ScriptFailure

/**
 * 运行全部模组脚本的进程，清单里声明为 isolatedProcess
 *
 * 系统给它一个没有任何权限的临时 UID：不能联网、不能读写应用文件、拿不到登录信息。
 * 就算脚本利用 QuickJS 的漏洞跑出了引擎，也只会落在这里，仍然要通过 IModHost 向主进程请求
 */
class ModSandboxService : Service() {
    private val isolates = ConcurrentHashMap<String, ModIsolate>()
    private val hosts = ConcurrentHashMap<ModIsolate, IModHost>()

    private val marks = TurnMarks()

    private val watchdog = TurnWatchdog(HARD_LIMIT_MILLIS, SystemClock::uptimeMillis, onTurn = marks::mark) { stuck ->
        endProcess(hosts[stuck], marks) { Process.killProcess(Process.myPid()) }
    }

    private val binder = object : IModSandbox.Stub() {
        override fun watch(turns: SharedMemory) {
            try {
                marks.open(turns.use(SharedMemory::mapReadWrite))
            } catch (error: ErrnoException) {
                NPLogger.w("ModSandbox", "the turn board could not be opened", error)
            }
        }

        override fun start(modId: String, slot: Int, boot: ParcelText, scripts: List<ParcelText>, files: ParcelText?, host: IModHost) {
            val isolate = ModIsolate(
                boot = IsolateBoot(boot.text, scripts.map { IsolateScript(it.name, it.text) }, files?.let { Json.decodeFromString<Map<String, String>>(it.text) }),
                outbox = BinderOutbox(host) { stop(modId) },
                watchdog = watchdog,
                createEngine = { NativeScriptEngine(it) }
            )
            hosts[isolate] = host
            marks.seat(isolate, slot)
            isolates.put(modId, isolate)?.let(::release)
            isolate.start()
        }

        override fun deliver(modId: String, type: String, payload: ParcelText?) {
            isolates[modId]?.deliver(type, payload?.text)
        }

        override fun stop(modId: String) {
            isolates.remove(modId)?.let(::release)
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        isolates.values.forEach(::release)
        isolates.clear()
        super.onDestroy()
    }

    private fun release(isolate: ModIsolate) {
        hosts.remove(isolate)
        isolate.stop { marks.leave(isolate) }
    }

    private companion object {
        /** 比引擎自己的单轮预算宽，正常的超时会先由中断检查处理掉 */
        const val HARD_LIMIT_MILLIS = 12_000L
    }
}

/**
 * 卡死的脚本停不下来，只能连同整个进程一起结束。先告诉主进程是谁卡住的，它才能只停用这一个，其余模组稍后自动恢复
 *
 * 要说整个进程没了：只说是 [stuck] 出了错的话，主进程还会接着把别的模组交给这个马上要结束的进程
 */
internal fun endProcess(stuck: IModHost?, marks: TurnMarks, kill: () -> Unit) {
    runCatching { stuck?.fault(ScriptFailure.Crashed.ordinal, "script stopped responding") }
    marks.clear()
    kill()
}

internal class BinderOutbox(
    private val host: IModHost,
    private val onDisconnected: () -> Unit
) : IsolateOutbox {
    override fun message(method: String, payload: String?) = deliver {
        if (payload == null || payload.length <= CHUNK_CHARS) {
            host.message(method, payload, false)
        } else {
            for (start in payload.indices step CHUNK_CHARS) {
                val end = minOf(start + CHUNK_CHARS, payload.length)
                host.message(method, payload.substring(start, end), end < payload.length)
            }
        }
    }

    override fun fault(failure: ScriptFailure, message: String) = deliver {
        host.fault(failure.ordinal, message.take(MAX_FAULT_CHARS))
    }

    private inline fun deliver(send: () -> Unit) {
        try {
            send()
        } catch (_: RemoteException) {
            onDisconnected()
        }
    }

    internal companion object {
        const val CHUNK_CHARS = 64 * 1024
        const val MAX_FAULT_CHARS = 4096
    }
}
